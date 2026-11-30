package com.gorkem.vehicle_inspector.service.billing;

import com.gorkem.vehicle_inspector.client.RevenueCatPurchase;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;

/** All methods are invoked in short transactions. Leases never retain a connection or a row lock. */
@Component
public class BillingReconciliationStore {
    private final JdbcTemplate jdbc;
    private final String zone;
    public BillingReconciliationStore(JdbcTemplate jdbc,java.time.Clock clock) { this.jdbc=jdbc;this.zone=clock.getZone().getId(); }
    public record Attempt(long userId, UUID token, long revision, Instant startedAt) {}
    public void signal(long userId, Instant eventAt, boolean production) {
        ensure(userId);
        jdbc.update("""
            UPDATE billing_reconciliation SET revision=revision+1,
              signal_at=GREATEST(signal_at,?),
              next_attempt_at=CASE WHEN ? THEN clock_timestamp() ELSE next_attempt_at END,
              tracked_until=CASE WHEN ? THEN clock_timestamp()+INTERVAL '30 days' ELSE tracked_until END
            WHERE user_id=?
            """,ts(eventAt),production,production,userId);
    }
    private void ensure(long userId) {
        jdbc.update("INSERT INTO billing_reconciliation(user_id) VALUES (?) ON CONFLICT DO NOTHING",userId);
    }
    public Attempt claim(long userId) {
        return claim(userId,false);
    }
    public Attempt claimDue(long userId) {
        return claim(userId,true);
    }
    private Attempt claim(long userId,boolean dueOnly) {
        ensure(userId);
        UUID token=UUID.randomUUID();
        var rows=jdbc.query("""
            UPDATE billing_reconciliation SET lease_token=?,lease_until=clock_timestamp()+INTERVAL '90 seconds'
            WHERE user_id=? AND (lease_until IS NULL OR lease_until<clock_timestamp())
              AND (NOT ? OR next_attempt_at<=clock_timestamp())
            RETURNING revision,clock_timestamp() AS started_at
            """,(rs,n)->new Attempt(userId,token,rs.getLong("revision"),rs.getTimestamp("started_at").toInstant()),token,userId,dueOnly);
        return rows.isEmpty()?null:rows.getFirst();
    }
    /** Locks the version row through financial persistence. Incoming signals invalidate in-flight fetches. */
    public boolean accept(Attempt attempt, Instant observedAt) {
        if (observedAt==null) return false;
        return jdbc.update("""
            UPDATE billing_reconciliation SET last_snapshot_at=?,revision=revision+1
            WHERE user_id=? AND lease_token=? AND revision=? AND lease_until>clock_timestamp()
              AND (last_snapshot_at IS NULL OR last_snapshot_at<?)
              AND (signal_at IS NULL OR signal_at<=?)
            """,ts(observedAt),attempt.userId(),attempt.token(),attempt.revision(),ts(observedAt),ts(observedAt))==1;
    }
    public void success(Attempt attempt, boolean partial,boolean providerFailure) {
        jdbc.update("""
            UPDATE billing_reconciliation SET lease_token=NULL,lease_until=NULL,
              failure_count=CASE WHEN ? THEN LEAST(failure_count+1,20) ELSE 0 END,
              last_success_at=clock_timestamp(),next_attempt_at=CASE
                WHEN EXISTS(SELECT 1 FROM billing_subscriptions b WHERE b.user_id=? AND NOT b.sandbox
                  AND b.product_id IS NOT NULL AND b.current_period_ends_at>(clock_timestamp() AT TIME ZONE ?)-INTERVAL '30 days')
                  OR tracked_until>clock_timestamp() THEN clock_timestamp()+(? * INTERVAL '1 minute')
                WHEN EXISTS(SELECT 1 FROM credit_purchases p JOIN users u ON u.billing_customer_id=p.customer_id
                  WHERE u.id=? AND p.environment='PRODUCTION' AND p.account_id IS NOT NULL AND p.quantity>0)
                  THEN clock_timestamp()+(? * INTERVAL '1 minute')
                ELSE NULL END
            WHERE user_id=? AND lease_token=?
            """,providerFailure,attempt.userId(),zone,partial?60:360,attempt.userId(),partial?60:1440,attempt.userId(),attempt.token());
        if(partial) jdbc.update("""
            UPDATE billing_reconciliation SET next_attempt_at=clock_timestamp()
              +((CASE WHEN ? THEN LEAST(21600,60*power(2,LEAST(failure_count-1,9))) ELSE 60 END)+random()*15)*INTERVAL '1 second'
            WHERE user_id=? AND next_attempt_at IS NOT NULL
            """,providerFailure,attempt.userId());
        // A renewal should not wait a full cadence after the paid/grace boundary.
        jdbc.update("""
            UPDATE billing_reconciliation r SET next_attempt_at=LEAST(r.next_attempt_at,
                GREATEST(clock_timestamp()+INTERVAL '5 minutes',(b.current_period_ends_at AT TIME ZONE ?)+INTERVAL '1 minute'))
            FROM billing_subscriptions b WHERE b.user_id=r.user_id AND r.user_id=? AND NOT b.sandbox
              AND b.product_id IS NOT NULL AND b.current_period_ends_at>(clock_timestamp() AT TIME ZONE ?)
            """,zone,attempt.userId(),zone);
    }
    public void sandboxOnly(Attempt attempt) {
        jdbc.update("""
            UPDATE billing_reconciliation r SET tracked_until=NULL,next_attempt_at=NULL
            WHERE user_id=? AND lease_token=?
              AND NOT EXISTS(SELECT 1 FROM billing_subscriptions b WHERE b.user_id=r.user_id AND NOT b.sandbox AND b.product_id IS NOT NULL)
              AND NOT EXISTS(SELECT 1 FROM credit_purchases p JOIN users u ON u.billing_customer_id=p.customer_id
                WHERE u.id=r.user_id AND p.environment='PRODUCTION' AND p.account_id IS NOT NULL AND p.quantity>0)
            """,attempt.userId(),attempt.token());
    }
    public void failed(Attempt attempt, boolean stale) {
        jdbc.update("""
            UPDATE billing_reconciliation SET lease_token=NULL,lease_until=NULL,
              failure_count=LEAST(failure_count+1,20),
              next_attempt_at=CASE WHEN next_attempt_at IS NOT NULL OR tracked_until>clock_timestamp()
                OR EXISTS(SELECT 1 FROM billing_subscriptions b WHERE b.user_id=billing_reconciliation.user_id
                  AND NOT b.sandbox AND b.product_id IS NOT NULL)
                THEN clock_timestamp()+(CASE WHEN ? AND revision<>? THEN 5
                ELSE LEAST(21600,60*power(2,LEAST(failure_count,9))) END
                + random()*15)*INTERVAL '1 second' ELSE NULL END
            WHERE user_id=? AND lease_token=?
            """,stale,attempt.revision(),attempt.userId(),attempt.token());
    }
    /** Indexed paid sources only. Also discovers rows written by an overlapping previous backend. */
    public void discover() {
        jdbc.update("""
            INSERT INTO billing_reconciliation(user_id,next_attempt_at)
            SELECT user_id,clock_timestamp() FROM billing_subscriptions
            WHERE NOT sandbox AND product_id IS NOT NULL AND
              current_period_ends_at>(clock_timestamp() AT TIME ZONE ?)-INTERVAL '30 days'
              AND NOT EXISTS(SELECT 1 FROM billing_reconciliation r
                WHERE r.user_id=billing_subscriptions.user_id AND r.next_attempt_at IS NOT NULL)
            ON CONFLICT(user_id) DO UPDATE SET next_attempt_at=EXCLUDED.next_attempt_at
              WHERE billing_reconciliation.next_attempt_at IS NULL
            """,zone);
        jdbc.update("""
            INSERT INTO billing_reconciliation(user_id,next_attempt_at)
            SELECT DISTINCT u.id,statement_timestamp() FROM credit_purchases p
            JOIN users u ON u.billing_customer_id=p.customer_id
            WHERE p.environment='PRODUCTION' AND p.account_id IS NOT NULL AND p.quantity>0
              AND NOT EXISTS(SELECT 1 FROM billing_reconciliation r WHERE r.user_id=u.id AND r.next_attempt_at IS NOT NULL)
            ON CONFLICT(user_id) DO UPDATE SET next_attempt_at=EXCLUDED.next_attempt_at
              WHERE billing_reconciliation.next_attempt_at IS NULL
            """);
    }
    public List<Long> due(int limit) {
        return jdbc.queryForList("""
            SELECT user_id FROM billing_reconciliation WHERE next_attempt_at<=clock_timestamp()
              AND (lease_until IS NULL OR lease_until<clock_timestamp()) ORDER BY next_attempt_at LIMIT ?
            """,Long.class,limit);
    }
    public Map<String,Object> backlog() {
        return jdbc.queryForMap("""
            SELECT count(*) AS pending, COALESCE(EXTRACT(EPOCH FROM clock_timestamp()-MIN(next_attempt_at)),0) AS lag_seconds,
              (SELECT count(*) FROM credit_purchases p JOIN users u ON u.billing_customer_id=p.customer_id
                WHERE p.environment='PRODUCTION' AND p.account_id IS NOT NULL
                AND p.quantity>0 AND (p.store IS NULL OR p.store_purchased_at IS NULL)) AS unverifiable_purchases
            FROM billing_reconciliation WHERE next_attempt_at<=clock_timestamp()
            """);
    }
    public List<RevenueCatPurchase> purchases(String customerId) {
        return jdbc.query("""
            SELECT product_id,transaction_id,store_purchased_at,store FROM credit_purchases
            WHERE customer_id=? AND environment='PRODUCTION' AND account_id IS NOT NULL AND quantity>0
              AND store IS NOT NULL AND store_purchased_at IS NOT NULL
              AND (state_checked_at IS NULL OR state_checked_at<clock_timestamp()-INTERVAL '1 day')
              AND (state_attempted_at IS NULL OR state_attempted_at<clock_timestamp()-INTERVAL '1 minute')
            ORDER BY state_attempted_at NULLS FIRST,transaction_id LIMIT 4
            """,(rs,n)->new RevenueCatPurchase(rs.getString(1),rs.getString(2),rs.getTimestamp(3).toInstant(),false,rs.getString(4)),customerId);
    }
    public Set<String> requiredStates(List<RevenueCatPurchase> purchases) {
        var ids=purchases.stream().filter(p -> !p.refundStateKnown()).map(RevenueCatPurchase::transactionId).distinct().toList();
        if(ids.isEmpty()) return Set.of();
        var rows=new org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate(jdbc).queryForList("""
            SELECT transaction_id,environment,product_id FROM credit_purchases WHERE transaction_id IN (:ids)
              AND account_id IS NOT NULL
              AND (refunded OR state_checked_at IS NULL OR state_checked_at<clock_timestamp()-INTERVAL '1 day')
            """,Map.of("ids",ids));
        Set<String> needed=new HashSet<>();
        for(var row:rows) needed.add(("SANDBOX".equals(row.get("environment"))?"SANDBOX:":"PRODUCTION:")+row.get("transaction_id")+":"+row.get("product_id"));
        return needed;
    }
    public void attempted(RevenueCatPurchase p) {
        jdbc.update("UPDATE credit_purchases SET state_attempted_at=clock_timestamp() WHERE transaction_id=? AND product_id=? AND environment=?",
                p.transactionId(),p.productId(),p.sandbox()?"SANDBOX":"PRODUCTION");
    }
    public void metadata(RevenueCatPurchase p, boolean checked) {
        if(p.store()==null || p.purchasedAt()==null) return;
        jdbc.update("""
            UPDATE credit_purchases SET store=COALESCE(store,?),store_purchased_at=COALESCE(store_purchased_at,?),
              state_checked_at=CASE WHEN ? THEN clock_timestamp() ELSE state_checked_at END
            WHERE transaction_id=? AND product_id=? AND environment=?
              AND (store IS NULL OR store=?) AND (store_purchased_at IS NULL OR store_purchased_at=?)
            """,p.store(),ts(p.purchasedAt()),checked,p.transactionId(),p.productId(),p.sandbox()?"SANDBOX":"PRODUCTION",p.store(),ts(p.purchasedAt()));
    }
    public boolean requestSlot(int intervalMillis) {
        return jdbc.update("""
            UPDATE billing_provider_rate_limit SET next_request_at=clock_timestamp()+(? * INTERVAL '1 millisecond')
            WHERE singleton AND next_request_at<=clock_timestamp()
            """,intervalMillis)==1;
    }
    public void cooldown(long seconds) {
        jdbc.update("UPDATE billing_provider_rate_limit SET next_request_at=GREATEST(next_request_at,clock_timestamp()+(? * INTERVAL '1 second')) WHERE singleton",Math.min(86400,Math.max(1,seconds)));
    }
    private static Timestamp ts(Instant at) { return at==null?null:Timestamp.from(at); }
}
