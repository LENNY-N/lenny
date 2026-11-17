ALTER TABLE provider_profiles
    ADD COLUMN full_name VARCHAR(160);

CREATE TABLE phone_otp_challenges (
    id UUID PRIMARY KEY,
    account_id UUID NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
    phone VARCHAR(32) NOT NULL,
    otp_hash VARCHAR(64) NOT NULL,
    attempt_count INTEGER NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    used_at TIMESTAMPTZ,
    invalidated_at TIMESTAMPTZ,
    CONSTRAINT ck_phone_otp_attempt_count CHECK (attempt_count >= 0),
    CONSTRAINT ck_phone_otp_expiry CHECK (expires_at > created_at),
    CONSTRAINT ck_phone_otp_terminal_state CHECK (used_at IS NULL OR invalidated_at IS NULL)
);

CREATE INDEX idx_phone_otp_account_created
    ON phone_otp_challenges (account_id, created_at DESC);

CREATE INDEX idx_phone_otp_phone_created
    ON phone_otp_challenges (phone, created_at DESC);
