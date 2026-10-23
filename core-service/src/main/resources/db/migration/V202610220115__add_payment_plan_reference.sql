ALTER TABLE payment_transactions
    ADD COLUMN plan_id UUID NOT NULL REFERENCES plans (id),
    ADD COLUMN request_hash VARCHAR(64) NOT NULL,
    ADD COLUMN checkout_url VARCHAR(1000),
    ADD COLUMN expires_at TIMESTAMPTZ;

CREATE INDEX ix_payment_transactions_plan
    ON payment_transactions (plan_id);
