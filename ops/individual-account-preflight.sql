-- Run on V22. Any nonzero count blocks cutover. Check provider obligations separately.
BEGIN TRANSACTION ISOLATION LEVEL REPEATABLE READ READ ONLY;
SELECT 'business_accounts' AS category, count(*) AS blockers FROM business_accounts
UNION ALL
SELECT 'business_members' AS category, count(*) AS blockers FROM business_members
UNION ALL
SELECT 'business_invitations' AS category, count(*) AS blockers FROM business_invitations
UNION ALL
SELECT 'ai_assistant_business_daily_usage' AS category, count(*) AS blockers FROM ai_assistant_business_daily_usage
UNION ALL
SELECT 'vehicles' AS category, count(*) AS blockers FROM vehicles
WHERE business_account_id IS NOT NULL OR user_id IS NULL
UNION ALL
SELECT 'analysis_usages' AS category, count(*) AS blockers FROM analysis_usages
WHERE business_account_id IS NOT NULL OR user_id IS NULL
UNION ALL
SELECT 'ai_assistant_quota_reservations' AS category, count(*) AS blockers FROM ai_assistant_quota_reservations
WHERE business_account_id IS NOT NULL OR status = 'RESERVED'
UNION ALL
SELECT 'damage_inspections' AS category, count(*) AS blockers FROM damage_inspections
WHERE report_access_source = 'BUSINESS'
UNION ALL
SELECT 'users' AS category, count(*) AS blockers FROM users
WHERE subscription_plan NOT IN ('FREE', 'PLUS', 'PRO')
UNION ALL
SELECT 'credit_accounts' AS category, count(*) AS blockers FROM credit_accounts
WHERE business_id IS NOT NULL OR id !~ '^user:[0-9]+$' OR (user_id IS NOT NULL AND id <> 'user:' || user_id)
UNION ALL
SELECT 'credit_subscription_cutover_rights' AS category, count(*) AS blockers FROM credit_subscription_cutover_rights
WHERE plan NOT IN ('PLUS', 'PRO')
UNION ALL
SELECT 'credit_reservations' AS category, count(*) AS blockers FROM credit_reservations
WHERE state = 'RESERVED' OR (user_id IS NOT NULL AND account_id <> 'user:' || user_id)
UNION ALL
SELECT 'billing_subscriptions' AS category, count(*) AS blockers FROM billing_subscriptions
WHERE product_id ILIKE '%business%' OR (sandbox AND status IN ('ACTIVE', 'CANCELLED', 'BILLING_ISSUE'))
UNION ALL
SELECT 'credit_purchase_intents' AS category, count(*) AS blockers FROM credit_purchase_intents
WHERE product_id ILIKE '%business%'
UNION ALL
SELECT 'credit_purchases' AS category, count(*) AS blockers FROM credit_purchases
WHERE product_id ILIKE '%business%' OR attribution_pending
UNION ALL
SELECT 'analysis_credit_transactions' AS category, count(*) AS blockers FROM analysis_credit_transactions
WHERE product_id ILIKE '%business%'
UNION ALL
SELECT 'credit_subscription_periods' AS category, count(*) AS blockers FROM credit_subscription_periods
WHERE product_id ILIKE '%business%'
UNION ALL
SELECT 'credit_subscription_receipts' AS category, count(*) AS blockers FROM credit_subscription_receipts
WHERE product_id ILIKE '%business%';
SELECT resource, count(*) AS wallets, sum(permanent) AS permanent, sum(periodic) AS periodic, sum(debt) AS debt
FROM credit_wallets WHERE account_id LIKE 'business:%' GROUP BY resource;
SELECT environment, refunded, count(*) FROM credit_purchases
WHERE account_id LIKE 'business:%' OR product_id ILIKE '%business%' OR attribution_pending
GROUP BY environment, refunded;
COMMIT;
