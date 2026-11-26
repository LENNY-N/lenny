ALTER TABLE posting_fee_transactions
    ADD COLUMN cbe_reference VARCHAR(32),
    ADD COLUMN cbe_payer_account_hint VARCHAR(5),
    ADD COLUMN cbe_attempts SMALLINT NOT NULL DEFAULT 0 CHECK (cbe_attempts BETWEEN 0 AND 4),
    ADD COLUMN cbe_next_attempt_at TIMESTAMPTZ,
    ADD COLUMN cbe_lease_id UUID,
    ADD COLUMN cbe_lease_until TIMESTAMPTZ;

CREATE INDEX idx_cbe_posting_fee_due
    ON posting_fee_transactions (cbe_next_attempt_at, id)
    WHERE provider_identifier = 'cbe' AND status = 'PENDING';

CREATE INDEX idx_cbe_posting_fee_customer
    ON posting_fee_transactions (customer_id, created_at)
    WHERE provider_identifier = 'cbe';
