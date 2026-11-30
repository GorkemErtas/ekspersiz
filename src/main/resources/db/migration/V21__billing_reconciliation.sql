-- Operational metadata only. No ownership, balances, debts or subscription rights are rewritten.
CREATE TABLE billing_reconciliation (
    user_id BIGINT PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
    revision BIGINT NOT NULL DEFAULT 0,
    lease_token UUID,
    lease_until TIMESTAMPTZ,
    last_snapshot_at TIMESTAMPTZ,
    signal_at TIMESTAMPTZ,
    next_attempt_at TIMESTAMPTZ,
    tracked_until TIMESTAMPTZ,
    last_success_at TIMESTAMPTZ,
    failure_count INTEGER NOT NULL DEFAULT 0 CHECK (failure_count >= 0),
    CHECK ((lease_token IS NULL) = (lease_until IS NULL))
);
CREATE INDEX billing_reconciliation_due ON billing_reconciliation(next_attempt_at)
    WHERE next_attempt_at IS NOT NULL;
CREATE TABLE billing_provider_rate_limit (
    singleton BOOLEAN PRIMARY KEY DEFAULT TRUE CHECK(singleton),
    next_request_at TIMESTAMPTZ NOT NULL DEFAULT '-infinity'
);
INSERT INTO billing_provider_rate_limit(singleton) VALUES(TRUE);

-- Only verified provider metadata may populate these columns; historic ownership is not inferred.
ALTER TABLE credit_purchases ADD COLUMN store TEXT;
ALTER TABLE credit_purchases ADD COLUMN store_purchased_at TIMESTAMPTZ;
ALTER TABLE credit_purchases ADD COLUMN state_checked_at TIMESTAMPTZ;
ALTER TABLE credit_purchases ADD COLUMN state_attempted_at TIMESTAMPTZ;
CREATE INDEX credit_purchases_reconciliation_customer ON credit_purchases(customer_id,state_checked_at)
    WHERE environment='PRODUCTION' AND account_id IS NOT NULL AND quantity > 0;
CREATE INDEX billing_subscriptions_reconciliation ON billing_subscriptions(user_id)
    WHERE NOT sandbox AND product_id IS NOT NULL;

-- Fence overlapping V20 writers too; they do not know about the new lease/version protocol.
CREATE FUNCTION billing_subscription_reconciliation_signal() RETURNS TRIGGER LANGUAGE plpgsql AS $$
BEGIN
    INSERT INTO billing_reconciliation(user_id,revision,next_attempt_at,tracked_until)
    VALUES (NEW.user_id,1,CASE WHEN NOT NEW.sandbox AND NEW.product_id IS NOT NULL THEN clock_timestamp() END,NULL)
    ON CONFLICT(user_id) DO UPDATE SET revision=billing_reconciliation.revision+1,
      next_attempt_at=COALESCE(billing_reconciliation.next_attempt_at,EXCLUDED.next_attempt_at);
    RETURN NEW;
END;
$$;
CREATE TRIGGER billing_subscription_reconciliation_signal
    AFTER INSERT OR UPDATE ON billing_subscriptions
    FOR EACH ROW EXECUTE FUNCTION billing_subscription_reconciliation_signal();
