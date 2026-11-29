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
        String original=text(subscription.get("original_transaction_id"));
        var receipts=jdbc.queryForList("SELECT original_transaction_id FROM credit_subscription_receipts WHERE environment='PRODUCTION' AND store=? AND transaction_id=? AND purchased_at=? AND product_id=?",
                store,transaction,purchasedAt,subscription.get("product_id"));
        if (!receipts.isEmpty()) {
            String verified=(String)receipts.getFirst().get("original_transaction_id");
            if (original!=null && !original.equals(verified)) throw identityPending();
            original=verified;
        }
        if (original!=null) {
            // A verified lineage + paid start remains the same when a restore changes the raw transaction ID.
            jdbc.queryForObject("SELECT pg_advisory_xact_lock(hashtextextended(?,0))",Object.class,
                    "subscription-identity:"+store+":"+original+":"+purchasedAt.toInstant());
            var identities=jdbc.queryForList("SELECT period_key FROM credit_subscription_period_identity WHERE environment='PRODUCTION' AND store=? AND original_transaction_id=? AND purchased_at=? AND resource=?",
                    store,original,purchasedAt,resource);
            if (!identities.isEmpty()) key=(String)identities.getFirst().get("period_key");
            else {
                var known=jdbc.queryForList("""
                        SELECT p.period_key FROM credit_subscription_periods p
                        LEFT JOIN credit_subscription_receipts r ON r.environment=p.environment AND r.store=p.store
                            AND r.transaction_id=p.transaction_id AND r.purchased_at=p.purchased_at AND r.product_id=p.product_id
                        WHERE p.store=? AND p.purchased_at=? AND p.resource=?
                          AND (p.original_transaction_id=? OR r.original_transaction_id=?)
                        """,store,purchasedAt,resource,original,original);
                if (known.size()>1) throw identityPending();
                if (!known.isEmpty()) key=(String)known.getFirst().get("period_key");
            }
        }
        boolean legacy = wallet.get("subscription_period_key") == null
                && wallet.get("legacy_period_start") != null
                && start.equals(((Timestamp) wallet.get("legacy_period_start")).toLocalDateTime())
                && start.equals(((Timestamp) wallet.get("period_start")).toLocalDateTime());
        if (wallet.get("subscription_period_key")!=null && !key.equals(wallet.get("subscription_period_key"))
                && start.equals(((Timestamp)wallet.get("period_start")).toLocalDateTime())) throw identityPending();
        Timestamp installedAt = jdbc.queryForObject("SELECT installed_at FROM credit_subscription_cutover WHERE singleton", Timestamp.class);
        // Old receipts have no global historical allocation evidence. Only existing issued
        // balances may be adopted; a transfer cannot mint a guessed fresh historical quota.
        long fresh = !legacy && purchasedAt.toInstant().isAfter(installedAt.toInstant()) ? quantity : 0;
        int inserted = jdbc.update("""
                INSERT INTO credit_subscription_periods(period_key,resource,environment,store,transaction_id,
                    original_transaction_id,product_id,purchased_at,allocated,remaining,reconciled)
                VALUES (?,?,'PRODUCTION',?,?,?,?,?,?,?,?) ON CONFLICT DO NOTHING
                """, key, resource, store, transaction, original,
                subscription.get("product_id"), purchasedAt, fresh, fresh, fresh>0);
        var period = lock(key, resource);
        if (!purchasedAt.toInstant().equals(((Timestamp) period.get("purchased_at")).toInstant()))
            throw new IllegalStateException("Abonelik dönem kimliği ve satın alma tarihi uyuşmuyor.");
        if (inserted>0 && APPLE_STORES.contains(store)
                && Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM credit_subscription_periods WHERE store=? AND purchased_at=? AND resource=? AND period_key<>? AND (? OR original_transaction_id IS NULL))",
                        Boolean.class,store,purchasedAt,resource,key,original==null))) throw identityPending();
        if (original!=null) {
            String previous=text(period.get("original_transaction_id"));
            if (previous!=null && !original.equals(previous)) throw identityPending();
            jdbc.update("UPDATE credit_subscription_periods SET original_transaction_id=? WHERE period_key=? AND resource=?",original,key,resource);
            jdbc.update("INSERT INTO credit_subscription_period_identity(environment,store,original_transaction_id,purchased_at,resource,period_key) VALUES ('PRODUCTION',?,?,?,?,?) ON CONFLICT DO NOTHING",
                    store,original,purchasedAt,resource,key);
        }
        if (inserted > 0 && fresh > 0) {
            requireNoUnboundAllocation(account,resource,start);
            jdbc.update("""
                    INSERT INTO credit_events(event_key,account_id,resource,amount,reason)
                    VALUES (?,?,?,?,'SUBSCRIPTION')
                    """, "subscription-period:" + key + ":" + resource, account, resource, fresh);
        }
        // A customer already entitled at cutover may not have opened a wallet yet.
        // This snapshot is keyed by the same canonical customer, never by a guessed receipt owner.
        var claims=jdbc.queryForList("""
                SELECT * FROM credit_subscription_cutover_rights
                WHERE customer_id=? AND resource=? AND plan=? AND period_start=? FOR UPDATE
                """, subscription.get("billing_customer_id"),resource,subscription.get("subscription_plan"),start);
        if (!legacy && !claims.isEmpty() && Boolean.TRUE.equals(claims.getFirst().get("first_allocation"))
                && claims.getFirst().get("claimed_period_key")==null && !Boolean.TRUE.equals(period.get("reconciled"))) {
            requireNoUnboundAllocation(account,resource,start);
            jdbc.update("UPDATE credit_subscription_periods SET allocated=?,remaining=?,reconciled=TRUE WHERE period_key=? AND resource=?",
                    quantity,quantity,key,resource);
            jdbc.update("INSERT INTO credit_events(event_key,account_id,resource,amount,reason) VALUES (?,?,?,?,'SUBSCRIPTION')",
                    "subscription-period:"+key+":"+resource,account,resource,quantity);
        }
        if (!claims.isEmpty())
            jdbc.update("UPDATE credit_subscription_cutover_rights SET claimed_period_key=? WHERE customer_id=? AND resource=? AND claimed_period_key IS NULL",
                    key,subscription.get("billing_customer_id"),resource);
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
            jdbc.update("UPDATE credit_subscription_legacy_allocations SET subscription_period_key=? WHERE account_id=? AND resource=? AND period_start=? AND subscription_period_key IS NULL",
                    key,account,resource,start);
        }
        // The period row serializes expiration with reservation/release, even across accounts.
        var expired = jdbc.queryForList("""
                UPDATE credit_reservations SET state='RELEASED'
                WHERE subscription_period_key=? AND resource=? AND state='RESERVED' AND expires_at<=?
                RETURNING periodic
                """, key, resource, now);
        long returned = expired.stream().mapToLong(r -> ((Number) r.get("periodic")).longValue()).sum();
        if (returned > 0) restore(key, resource, returned);
        period = jdbc.queryForMap("SELECT allocated,remaining,reconciled FROM credit_subscription_periods WHERE period_key=? AND resource=?", key, resource);
        if (inserted>0 && !Boolean.TRUE.equals(period.get("reconciled")))
            LOG.warn("Historical subscription period requires reconciliation periodKey={} resource={}",key,resource);
        return new Period(key, ((Number) period.get("remaining")).longValue(), ((Number) period.get("allocated")).longValue());
    }

    public void reserve(String key, String resource) {
        if (jdbc.update("UPDATE credit_subscription_periods SET remaining=remaining-1 WHERE period_key=? AND resource=? AND remaining>0", key, resource) != 1)
            throw new IllegalStateException("Ortak abonelik dönem kredisi tükendi.");
    }

    private void requireNoUnboundAllocation(String account,String resource,LocalDateTime start) {
        if (Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM credit_subscription_legacy_allocations WHERE resource=? AND period_start=? AND account_id<>? AND subscription_period_key IS NULL)",
                Boolean.class,resource,start,account)))
            throw new com.gorkem.vehicle_inspector.exception.BillingProviderException(
                    "Bu dönemin önceki kredi tahsisi uzlaştırılmalı. Mevcut haklarınız korunuyor; lütfen destek ile iletişime geçin.",null);
    }

    private static final java.util.Set<String> APPLE_STORES=java.util.Set.of("app_store","mac_app_store");
    private com.gorkem.vehicle_inspector.exception.BillingProviderException identityPending() {
        return new com.gorkem.vehicle_inspector.exception.BillingProviderException(
                "Restore işleminin abonelik dönem kimliği doğrulanmalı. Mevcut kredileriniz korunuyor; yeniden ödeme yapmadan destek ile iletişime geçin.",null);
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
