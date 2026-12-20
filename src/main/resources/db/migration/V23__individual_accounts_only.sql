-- Transactional contract migration. Stop old writers and drain paid work before Flyway.
-- Acquire locks before checking. Never cascade into audit tables or assign an owner.
SET LOCAL lock_timeout = '5s';
LOCK TABLE
    business_accounts, business_members, business_invitations,
    ai_assistant_business_daily_usage, vehicles, analysis_usages,
    ai_assistant_quota_reservations, damage_inspections, users,
    credit_accounts, credit_subscription_cutover_rights, credit_reservations,
    billing_subscriptions, credit_purchase_intents, credit_purchases,
    analysis_credit_transactions, credit_subscription_periods, credit_subscription_receipts IN ACCESS EXCLUSIVE MODE;

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM business_accounts)
       OR EXISTS (SELECT 1 FROM business_members)
       OR EXISTS (SELECT 1 FROM business_invitations)
       OR EXISTS (SELECT 1 FROM ai_assistant_business_daily_usage)
       OR EXISTS (SELECT 1 FROM vehicles WHERE business_account_id IS NOT NULL OR user_id IS NULL)
       OR EXISTS (SELECT 1 FROM analysis_usages WHERE business_account_id IS NOT NULL OR user_id IS NULL)
       OR EXISTS (SELECT 1 FROM ai_assistant_quota_reservations WHERE business_account_id IS NOT NULL OR status = 'RESERVED')
       OR EXISTS (SELECT 1 FROM damage_inspections WHERE report_access_source = 'BUSINESS')
       OR EXISTS (SELECT 1 FROM users WHERE subscription_plan NOT IN ('FREE', 'PLUS', 'PRO'))
       OR EXISTS (SELECT 1 FROM credit_accounts WHERE business_id IS NOT NULL OR id !~ '^user:[0-9]+$' OR (user_id IS NOT NULL AND id <> 'user:' || user_id))
       OR EXISTS (SELECT 1 FROM credit_subscription_cutover_rights WHERE plan NOT IN ('PLUS', 'PRO'))
       OR EXISTS (SELECT 1 FROM credit_reservations WHERE state = 'RESERVED' OR (user_id IS NOT NULL AND account_id <> 'user:' || user_id))
       OR EXISTS (SELECT 1 FROM billing_subscriptions WHERE product_id ILIKE '%business%' OR (sandbox AND status IN ('ACTIVE', 'CANCELLED', 'BILLING_ISSUE')))
       OR EXISTS (SELECT 1 FROM credit_purchase_intents WHERE product_id ILIKE '%business%')
       OR EXISTS (SELECT 1 FROM credit_purchases WHERE product_id ILIKE '%business%' OR attribution_pending)
       OR EXISTS (SELECT 1 FROM analysis_credit_transactions WHERE product_id ILIKE '%business%')
       OR EXISTS (SELECT 1 FROM credit_subscription_periods WHERE product_id ILIKE '%business%')
       OR EXISTS (SELECT 1 FROM credit_subscription_receipts WHERE product_id ILIKE '%business%')
    THEN
        RAISE EXCEPTION 'Individual cutover blocked. Run ops/individual-account-preflight.sql on V22 and resolve obligations before retrying.';
    END IF;
END
$$;

ALTER TABLE vehicles ALTER COLUMN user_id SET NOT NULL, DROP COLUMN business_account_id;
ALTER TABLE analysis_usages ALTER COLUMN user_id SET NOT NULL,
    DROP CONSTRAINT chk_analysis_usage_owner, DROP COLUMN business_account_id;
ALTER TABLE ai_assistant_quota_reservations DROP COLUMN business_account_id;
-- Deleted customers keep their financial account and historic user:<id> key.
ALTER TABLE credit_accounts DROP COLUMN business_id,
    ADD CONSTRAINT credit_account_user_key CHECK (
        id ~ '^user:[0-9]+$' AND (user_id IS NULL OR id = 'user:' || user_id));
ALTER TABLE users DROP CONSTRAINT users_subscription_plan_check,
    ADD CONSTRAINT users_subscription_plan_check CHECK (subscription_plan IN ('FREE', 'PLUS', 'PRO'));
ALTER TABLE credit_subscription_cutover_rights DROP CONSTRAINT credit_subscription_cutover_rights_plan_check,
    ADD CONSTRAINT credit_subscription_cutover_rights_plan_check CHECK (plan IN ('PLUS', 'PRO'));

DROP TABLE ai_assistant_business_daily_usage, business_invitations, business_members;
DROP TABLE business_accounts;
DROP FUNCTION preserve_business_environment();
