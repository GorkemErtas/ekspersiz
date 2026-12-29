-- Contract migration. Stop the previous writers and drain paid work before deploying.
SET LOCAL lock_timeout = '5s';
LOCK TABLE users, vehicles, billing_subscriptions, ai_assistant_access, ai_assistant_quota_reservations,
    credit_accounts, credit_wallets, credit_reservations, credit_purchases, credit_purchase_intents,
    billing_reconciliation, credit_subscription_periods, credit_subscription_receipts,
    credit_subscription_cutover_rights, credit_subscription_legacy_allocations,
    credit_subscription_period_identity IN ACCESS EXCLUSIVE MODE;

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM users WHERE subscription_plan <> 'FREE'
            OR subscription_expires_at > CURRENT_TIMESTAMP)
       OR EXISTS (SELECT 1 FROM billing_subscriptions WHERE status NOT IN ('NONE','EXPIRED')
            OR auto_renewing OR current_period_ends_at > CURRENT_TIMESTAMP)
       OR EXISTS (SELECT 1 FROM ai_assistant_access WHERE subscription_expires_at > CURRENT_TIMESTAMP
            OR (subscription_started_at IS NOT NULL AND subscription_expires_at IS NULL)
            OR trial_expires_at > CURRENT_TIMESTAMP)
       OR EXISTS (SELECT 1 FROM credit_wallets WHERE periodic <> 0 OR period_active)
       OR EXISTS (SELECT 1 FROM credit_reservations WHERE state = 'RESERVED' OR periodic <> 0)
       OR EXISTS (SELECT 1 FROM ai_assistant_quota_reservations WHERE status = 'RESERVED')
       OR EXISTS (SELECT 1 FROM credit_subscription_periods)
       OR EXISTS (SELECT 1 FROM credit_subscription_receipts)
       OR EXISTS (SELECT 1 FROM credit_subscription_cutover_rights)
       OR EXISTS (SELECT 1 FROM credit_subscription_legacy_allocations)
       OR EXISTS (SELECT 1 FROM credit_subscription_period_identity)
       OR EXISTS (SELECT 1 FROM billing_reconciliation WHERE lease_until > clock_timestamp())
       -- Keep valid individual intents unchanged. Delayed deliveries use the store purchase
       -- timestamp and the original customer, product and account, even after expiry.
       OR EXISTS (
           SELECT 1 FROM credit_purchase_intents i
           LEFT JOIN credit_accounts a ON a.id = i.account_id
           LEFT JOIN users u ON u.id = a.user_id
           WHERE i.expires_at > CURRENT_TIMESTAMP AND (
               i.product_id !~ '^eksper_((analysis|assistant)_(1|5|10|20|50)|slot_1)$'
               OR i.created_at >= i.expires_at
               OR u.billing_customer_id IS DISTINCT FROM i.customer_id
               OR i.account_id IS DISTINCT FROM 'user:' || u.id
           )
       )
       OR EXISTS (SELECT 1 FROM credit_purchases WHERE attribution_pending)
       OR EXISTS (
           SELECT 1 FROM vehicles v LEFT JOIN credit_wallets w
             ON w.account_id = 'user:' || v.user_id AND w.resource = 'SLOT'
           WHERE NOT v.archived
           GROUP BY v.user_id, w.permanent, w.debt
           HAVING count(*) > 1 + GREATEST(0, COALESCE(w.permanent - w.debt, 0))
       ) THEN
        RAISE EXCEPTION 'Credit-only cutover blocked: unresolved rights, financial history, capacity or in-flight work';
    END IF;
END $$;

-- Keep historical financial evidence, without retaining a live entitlement or management URL.
CREATE TABLE retired_billing_receipts (
    id BIGINT PRIMARY KEY,
    user_id BIGINT REFERENCES users(id) ON DELETE SET NULL,
    product_id VARCHAR(100),
    store VARCHAR(30),
    sandbox BOOLEAN NOT NULL,
    store_transaction_id VARCHAR(200),
    original_transaction_id VARCHAR(200),
    purchased_at TIMESTAMPTZ,
    period_started_at TIMESTAMP,
    period_ended_at TIMESTAMP,
    last_verified_at TIMESTAMP NOT NULL
);
INSERT INTO retired_billing_receipts
SELECT id, user_id, product_id, store, sandbox, store_transaction_id, original_transaction_id,
       period_purchased_at, current_period_started_at, current_period_ends_at, last_synced_at
FROM billing_subscriptions;
DROP TABLE billing_subscriptions;
DROP FUNCTION billing_subscription_reconciliation_signal();

ALTER TABLE users DROP COLUMN subscription_plan, DROP COLUMN subscription_started_at,
    DROP COLUMN subscription_expires_at;
ALTER TABLE ai_assistant_access DROP COLUMN subscription_started_at, DROP COLUMN subscription_expires_at,
    DROP COLUMN trial_started_at, DROP COLUMN trial_expires_at, DROP COLUMN status;
ALTER TABLE ai_assistant_daily_usage DROP COLUMN successful_questions;
DROP TABLE ai_assistant_quota_reservations;

-- The existing cutover timestamp fences late refunds. Never reset it during migration.
ALTER TABLE credit_subscription_cutover RENAME TO credit_purchase_cutover;
ALTER TABLE credit_reservations DROP COLUMN subscription_period_key, DROP COLUMN periodic,
    DROP COLUMN period_start;
ALTER TABLE credit_wallets DROP COLUMN subscription_period_key, DROP COLUMN period_active,
    DROP COLUMN legacy_period_start, DROP COLUMN periodic, DROP COLUMN period_start, DROP COLUMN period_end;
DROP TABLE credit_subscription_period_identity, credit_subscription_legacy_allocations,
    credit_subscription_cutover_rights, credit_subscription_receipts, credit_subscription_periods;
