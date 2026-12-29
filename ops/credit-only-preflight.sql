-- Read-only review of V23 data. Run again after draining all writers.
BEGIN READ ONLY;
SET LOCAL statement_timeout = '10s';
SELECT version FROM flyway_schema_history WHERE success ORDER BY installed_rank DESC LIMIT 1;
SELECT 'user_rights' AS category, count(*) AS blockers FROM users
WHERE subscription_plan <> 'FREE' OR subscription_expires_at > CURRENT_TIMESTAMP
UNION ALL SELECT 'billing_obligations', count(*) FROM billing_subscriptions
WHERE status NOT IN ('NONE','EXPIRED') OR auto_renewing OR current_period_ends_at > CURRENT_TIMESTAMP
UNION ALL SELECT 'assistant_rights', count(*) FROM ai_assistant_access
WHERE subscription_expires_at > CURRENT_TIMESTAMP OR (subscription_started_at IS NOT NULL AND subscription_expires_at IS NULL) OR trial_expires_at > CURRENT_TIMESTAMP
UNION ALL SELECT 'periodic_wallets', count(*) FROM credit_wallets WHERE periodic <> 0 OR period_active
UNION ALL SELECT 'reservations', count(*) FROM credit_reservations WHERE state = 'RESERVED' OR periodic <> 0
UNION ALL SELECT 'assistant_reservations', count(*) FROM ai_assistant_quota_reservations WHERE status = 'RESERVED'
UNION ALL SELECT 'period_history', count(*) FROM credit_subscription_periods
UNION ALL SELECT 'receipt_history', count(*) FROM credit_subscription_receipts
UNION ALL SELECT 'cutover_rights', count(*) FROM credit_subscription_cutover_rights
UNION ALL SELECT 'legacy_allocations', count(*) FROM credit_subscription_legacy_allocations
UNION ALL SELECT 'period_identity', count(*) FROM credit_subscription_period_identity
UNION ALL SELECT 'leases', count(*) FROM billing_reconciliation WHERE lease_until > clock_timestamp()
UNION ALL SELECT 'unsafe_open_intents', count(*) FROM credit_purchase_intents i
LEFT JOIN credit_accounts a ON a.id = i.account_id
LEFT JOIN users u ON u.id = a.user_id
WHERE i.expires_at > CURRENT_TIMESTAMP AND (
    i.product_id !~ '^eksper_((analysis|assistant)_(1|5|10|20|50)|slot_1)$'
    OR i.created_at >= i.expires_at
    OR u.billing_customer_id IS DISTINCT FROM i.customer_id
    OR i.account_id IS DISTINCT FROM 'user:' || u.id
)
UNION ALL SELECT 'pending_attribution', count(*) FROM credit_purchases WHERE attribution_pending
UNION ALL SELECT 'capacity', count(*) FROM (
    SELECT v.user_id FROM vehicles v LEFT JOIN credit_wallets w
      ON w.account_id = 'user:' || v.user_id AND w.resource = 'SLOT'
    WHERE NOT v.archived GROUP BY v.user_id, w.permanent, w.debt
    HAVING count(*) > 1 + GREATEST(0, COALESCE(w.permanent - w.debt, 0))
) over_capacity;
-- Open personal intents are inventory, not reservations. They must survive V24 unchanged.
SELECT count(*) AS open_intents, max(expires_at) AS latest_expiry
FROM credit_purchase_intents WHERE expires_at > CURRENT_TIMESTAMP;
SELECT resource, count(*), sum(permanent), sum(debt) FROM credit_wallets GROUP BY resource;
SELECT environment, refunded, count(*), sum(quantity) FROM credit_purchases GROUP BY environment, refunded;
SELECT environment, count(*) AS purchases_missing_store_evidence FROM credit_purchases
WHERE account_id IS NOT NULL AND quantity > 0
  AND (store IS NULL OR store_purchased_at IS NULL)
GROUP BY environment;
SELECT count(*) AS historical_billing_records FROM billing_subscriptions;
SELECT count(*) AS vehicles FROM vehicles;
ROLLBACK;
