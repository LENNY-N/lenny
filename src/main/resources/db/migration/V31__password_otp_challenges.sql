CREATE TABLE password_otp_challenges (
    id UUID PRIMARY KEY,
    account_id UUID NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
    purpose VARCHAR(16) NOT NULL CHECK (purpose IN ('RESET', 'CHANGE')),
    channel VARCHAR(8) NOT NULL CHECK (channel IN ('EMAIL', 'PHONE')),
    credential_version INTEGER NOT NULL,
    code_hash BYTEA NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    attempts INTEGER NOT NULL DEFAULT 0 CHECK (attempts BETWEEN 0 AND 5),
    used_at TIMESTAMPTZ
);

CREATE INDEX idx_password_otp_account_purpose_created
    ON password_otp_challenges(account_id, purpose, created_at DESC);
