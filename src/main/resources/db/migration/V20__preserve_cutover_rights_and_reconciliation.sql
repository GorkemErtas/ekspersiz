-- Local entitlement evidence, not inferred store transaction ownership.
-- Writers must be stopped for the V19/V20 cutover; see docs/billing/CREDIT_SYSTEM.md.
CREATE TABLE credit_subscription_cutover_rights (
    customer_id VARCHAR(36) NOT NULL,
    resource VARCHAR(16) NOT NULL CHECK (resource IN ('ANALYSIS', 'ASSISTANT')),
    plan VARCHAR(16) NOT NULL CHECK (plan IN ('PLUS', 'PRO', 'BUSINESS')),
    period_start TIMESTAMP NOT NULL,
    first_allocation BOOLEAN NOT NULL,
    claimed_period_key VARCHAR(64),
    PRIMARY KEY (customer_id, resource),
    FOREIGN KEY (claimed_period_key, resource)
        REFERENCES credit_subscription_periods(period_key, resource)
);

-- Preserve possible earlier allocations without assigning them to any guessed receipt.
CREATE TABLE credit_subscription_legacy_allocations (
    account_id VARCHAR(80) NOT NULL REFERENCES credit_accounts(id),
    resource VARCHAR(16) NOT NULL CHECK (resource IN ('ANALYSIS', 'ASSISTANT')),
    period_start TIMESTAMP NOT NULL,
    subscription_period_key VARCHAR(64),
    PRIMARY KEY (account_id, resource, period_start),
    FOREIGN KEY (subscription_period_key, resource)
        REFERENCES credit_subscription_periods(period_key, resource)
);
INSERT INTO credit_subscription_legacy_allocations(account_id,resource,period_start,subscription_period_key)
SELECT account_id,resource,period_start,subscription_period_key FROM credit_wallets
WHERE resource IN ('ANALYSIS','ASSISTANT') AND period_start IS NOT NULL;
INSERT INTO credit_subscription_legacy_allocations(account_id,resource,period_start)
SELECT account_id,resource,
       substring(event_key FROM length('period:' || account_id || ':' || resource || ':')+1)::timestamp
FROM credit_events
WHERE resource IN ('ANALYSIS','ASSISTANT') AND reason IN ('SUBSCRIPTION','LEGACY_PERIOD')
  AND left(event_key,length('period:' || account_id || ':' || resource || ':')) = 'period:' || account_id || ':' || resource || ':'
ON CONFLICT DO NOTHING;
CREATE INDEX credit_unbound_legacy_period ON credit_subscription_legacy_allocations(resource,period_start)
    WHERE subscription_period_key IS NULL;

WITH incumbents AS (
    SELECT u.billing_customer_id AS customer_id, u.subscription_plan AS plan,
           u.subscription_started_at AS period_start,
           CASE WHEN u.subscription_plan = 'BUSINESS' THEN (
               SELECT 'business:' || m.business_account_id FROM business_members m
               JOIN business_accounts b ON b.id = m.business_account_id
               WHERE m.user_id = u.id AND m.role = 'OWNER' AND NOT b.sandbox
           ) ELSE 'user:' || u.id END AS account_id
    FROM users u LEFT JOIN billing_subscriptions s ON s.user_id = u.id
    WHERE u.billing_customer_id IS NOT NULL
      AND u.subscription_plan IN ('PLUS', 'PRO', 'BUSINESS')
      AND u.subscription_started_at IS NOT NULL
      AND u.subscription_expires_at > CURRENT_TIMESTAMP
      AND NOT COALESCE(s.sandbox, FALSE)
      AND (u.subscription_plan <> 'BUSINESS' OR NOT EXISTS (
          SELECT 1 FROM business_members m JOIN business_accounts b ON b.id=m.business_account_id
          WHERE m.user_id=u.id AND b.sandbox))
)
INSERT INTO credit_subscription_cutover_rights(customer_id, resource, plan, period_start, first_allocation)
SELECT i.customer_id, r.resource, i.plan, i.period_start,
       NOT EXISTS (SELECT 1 FROM credit_subscription_legacy_allocations a WHERE a.account_id=i.account_id
                   AND a.resource=r.resource AND a.period_start=i.period_start)
FROM incumbents i CROSS JOIN (VALUES ('ANALYSIS'), ('ASSISTANT')) r(resource);

-- Verified webhook lineage is independent of customer ownership and raw restore transaction IDs.
CREATE TABLE credit_subscription_receipts (
    environment VARCHAR(16) NOT NULL CHECK (environment='PRODUCTION'),
    store VARCHAR(30) NOT NULL,
    transaction_id VARCHAR(200) NOT NULL,
    original_transaction_id VARCHAR(200) NOT NULL,
    product_id VARCHAR(120) NOT NULL,
    purchased_at TIMESTAMP WITH TIME ZONE NOT NULL,
    PRIMARY KEY (environment,store,transaction_id)
);
CREATE TABLE credit_subscription_period_identity (
    environment VARCHAR(16) NOT NULL CHECK (environment='PRODUCTION'),
    store VARCHAR(30) NOT NULL,
    original_transaction_id VARCHAR(200) NOT NULL,
    purchased_at TIMESTAMP WITH TIME ZONE NOT NULL,
    resource VARCHAR(16) NOT NULL,
    period_key VARCHAR(64) NOT NULL,
    PRIMARY KEY (environment,store,original_transaction_id,purchased_at,resource),
    FOREIGN KEY (period_key,resource) REFERENCES credit_subscription_periods(period_key,resource)
);
CREATE INDEX credit_subscription_period_lookup ON credit_subscription_periods(store,purchased_at,resource);

ALTER TABLE credit_purchases
    ADD COLUMN state_recorded_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    ADD COLUMN state_snapshot_at TIMESTAMP WITH TIME ZONE;
-- Stable initial default avoids rewriting old rows; future records need actual observation time.
ALTER TABLE credit_purchases ALTER COLUMN state_recorded_at SET DEFAULT clock_timestamp();
