-- Additive only. Existing money, debt, purchase ownership and period balances stay intact.
ALTER TABLE billing_subscriptions
    ADD COLUMN store_transaction_id VARCHAR(200),
    ADD COLUMN original_transaction_id VARCHAR(200),
    ADD COLUMN period_purchased_at TIMESTAMP WITH TIME ZONE;

ALTER TABLE credit_purchases
    ADD COLUMN state_event_at TIMESTAMP WITH TIME ZONE,
    ADD COLUMN state_event_type VARCHAR(32),
    ADD COLUMN state_revision BIGINT NOT NULL DEFAULT 0 CHECK (state_revision >= 0),
    ADD COLUMN attribution_pending BOOLEAN NOT NULL DEFAULT FALSE;

CREATE TABLE credit_subscription_cutover (
    singleton BOOLEAN PRIMARY KEY DEFAULT TRUE CHECK (singleton),
    installed_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);
INSERT INTO credit_subscription_cutover(singleton) VALUES (TRUE);

-- A store transaction identifies one paid subscription period across customer aliases/transfers.
-- Neither an app user ID nor a purchase timestamp is treated as proof of historical ownership.
CREATE TABLE credit_subscription_periods (
    period_key VARCHAR(64) NOT NULL,
    resource VARCHAR(16) NOT NULL CHECK (resource IN ('ANALYSIS', 'ASSISTANT')),
    environment VARCHAR(16) NOT NULL CHECK (environment = 'PRODUCTION'),
    store VARCHAR(30) NOT NULL,
    transaction_id VARCHAR(200) NOT NULL,
    original_transaction_id VARCHAR(200),
    product_id VARCHAR(120) NOT NULL,
    purchased_at TIMESTAMP WITH TIME ZONE NOT NULL,
    allocated BIGINT NOT NULL CHECK (allocated >= 0),
    remaining BIGINT NOT NULL CHECK (remaining >= 0 AND remaining <= allocated),
    reconciled BOOLEAN NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (period_key, resource),
    UNIQUE (environment, store, transaction_id, resource)
);

ALTER TABLE credit_wallets
    ADD COLUMN period_active BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN subscription_period_key VARCHAR(64),
    ADD COLUMN legacy_period_start TIMESTAMP,
    ADD CONSTRAINT fk_wallet_subscription_period FOREIGN KEY (subscription_period_key, resource)
        REFERENCES credit_subscription_periods(period_key, resource);

-- Preserve evidence of already issued budgets. No receipt IDs/owners are backfilled by inference.
UPDATE credit_wallets SET legacy_period_start = period_start
WHERE resource IN ('ANALYSIS', 'ASSISTANT');

ALTER TABLE credit_reservations
    ADD COLUMN subscription_period_key VARCHAR(64),
    ADD CONSTRAINT fk_reservation_subscription_period FOREIGN KEY (subscription_period_key, resource)
        REFERENCES credit_subscription_periods(period_key, resource),
    ADD CONSTRAINT ck_subscription_reservation_source CHECK
        (subscription_period_key IS NULL OR (periodic = 1 AND permanent = 0));
CREATE INDEX credit_subscription_reservation_expiry
    ON credit_reservations(subscription_period_key, resource, expires_at)
    WHERE state = 'RESERVED' AND subscription_period_key IS NOT NULL;
