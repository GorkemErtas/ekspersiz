package com.gorkem.vehicle_inspector.service.billing;

import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;

/** Shared production-period budget. All calls participate in the caller's wallet transaction. */
public final class SubscriptionPeriodCredits {
    private static final org.slf4j.Logger LOG=org.slf4j.LoggerFactory.getLogger(SubscriptionPeriodCredits.class);
    private final JdbcTemplate jdbc;

    public SubscriptionPeriodCredits(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public record Period(String key, long remaining, long allocated) {}

    public Period bind(String account, String resource, Map<String, Object> wallet,
            Map<String, Object> subscription, LocalDateTime start, long quantity, LocalDateTime now) {
        String store = text(subscription.get("store"));
        String transaction = text(subscription.get("store_transaction_id"));
        var purchasedAt = (Timestamp) subscription.get("period_purchased_at");
        if (store == null || transaction == null || purchasedAt == null) return null;
        store = store.toLowerCase(Locale.ROOT);
        String key = digest("PRODUCTION\n" + store + "\n" + transaction);
        boolean legacy = wallet.get("subscription_period_key") == null
                && wallet.get("legacy_period_start") != null
                && start.equals(((Timestamp) wallet.get("legacy_period_start")).toLocalDateTime())
                && start.equals(((Timestamp) wallet.get("period_start")).toLocalDateTime());
        Timestamp installedAt = jdbc.queryForObject("SELECT installed_at FROM credit_subscription_cutover WHERE singleton", Timestamp.class);
        // Old receipts have no global historical allocation evidence. Only existing issued
        // balances may be adopted; a transfer cannot mint a guessed fresh historical quota.
        long fresh = !legacy && purchasedAt.toInstant().isAfter(installedAt.toInstant()) ? quantity : 0;
        int inserted = jdbc.update("""
                INSERT INTO credit_subscription_periods(period_key,resource,environment,store,transaction_id,
                    original_transaction_id,product_id,purchased_at,allocated,remaining,reconciled)
                VALUES (?,?,'PRODUCTION',?,?,?,?,?,?,?,?) ON CONFLICT DO NOTHING
                """, key, resource, store, transaction, subscription.get("original_transaction_id"),
                subscription.get("product_id"), purchasedAt, fresh, fresh, fresh>0);
        var period = lock(key, resource);
        if (!purchasedAt.toInstant().equals(((Timestamp) period.get("purchased_at")).toInstant()))
            throw new IllegalStateException("Abonelik dönem kimliği ve satın alma tarihi uyuşmuyor.");
        if (inserted > 0 && fresh > 0) {
            jdbc.update("""
                    INSERT INTO credit_events(event_key,account_id,resource,amount,reason)
                    VALUES (?,?,?,?,'SUBSCRIPTION')
                    """, "subscription-period:" + key + ":" + resource, account, resource, fresh);
        }
        if (inserted>0 && fresh==0 && !legacy)
            LOG.warn("Historical subscription period requires reconciliation periodKey={} resource={}",key,resource);
        if (legacy) {
            long remaining = ((Number) wallet.get("periodic")).longValue();
            Long held = jdbc.queryForObject("""
                    SELECT COALESCE(SUM(periodic),0) FROM credit_reservations
                    WHERE account_id=? AND resource=? AND period_start=? AND state='RESERVED'
                      AND subscription_period_key IS NULL
                    """, Long.class, account, resource, start);
            jdbc.update("""
                    UPDATE credit_subscription_periods SET remaining=remaining+?,allocated=allocated+?,reconciled=TRUE
                    WHERE period_key=? AND resource=?
                    """, remaining, remaining + held, key, resource);
            jdbc.update("""
                    UPDATE credit_reservations SET subscription_period_key=?
                    WHERE account_id=? AND resource=? AND period_start=? AND state='RESERVED'
                      AND periodic=1 AND subscription_period_key IS NULL
                    """, key, account, resource, start);
            jdbc.update("""
                    INSERT INTO credit_events(event_key,account_id,resource,amount,reason)
                    VALUES (?,?,?,0,'SUBSCRIPTION_ADOPTION') ON CONFLICT DO NOTHING
                    """, "subscription-adopt:" + key + ":" + resource + ":" + account, account, resource);
        }
        // The period row serializes expiration with reservation/release, even across accounts.
        var expired = jdbc.queryForList("""
                UPDATE credit_reservations SET state='RELEASED'
                WHERE subscription_period_key=? AND resource=? AND state='RESERVED' AND expires_at<=?
                RETURNING periodic
                """, key, resource, now);
        long returned = expired.stream().mapToLong(r -> ((Number) r.get("periodic")).longValue()).sum();
        if (returned > 0) restore(key, resource, returned);
        period = jdbc.queryForMap("SELECT allocated,remaining FROM credit_subscription_periods WHERE period_key=? AND resource=?", key, resource);
        return new Period(key, ((Number) period.get("remaining")).longValue(), ((Number) period.get("allocated")).longValue());
    }

    public void reserve(String key, String resource) {
        if (jdbc.update("UPDATE credit_subscription_periods SET remaining=remaining-1 WHERE period_key=? AND resource=? AND remaining>0", key, resource) != 1)
            throw new IllegalStateException("Ortak abonelik dönem kredisi tükendi.");
    }

    public void lockPeriod(String key, String resource) { lock(key, resource); }

    public void restore(String key, String resource, long amount) {
        jdbc.update("UPDATE credit_subscription_periods SET remaining=remaining+? WHERE period_key=? AND resource=?", amount, key, resource);
    }

    private Map<String, Object> lock(String key, String resource) {
        return jdbc.queryForMap("SELECT * FROM credit_subscription_periods WHERE period_key=? AND resource=? FOR UPDATE", key, resource);
    }

    public static String digest(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    private static String text(Object value) {
        return value instanceof String s && !s.isBlank() ? s.trim() : null;
    }
}
