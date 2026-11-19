ALTER TABLE accounts
    ALTER COLUMN email DROP NOT NULL;

ALTER TABLE accounts
    ADD COLUMN email_login_verification_required BOOLEAN NOT NULL DEFAULT FALSE;

ALTER TABLE accounts
    ADD CONSTRAINT ck_accounts_contact_present CHECK (email IS NOT NULL OR phone IS NOT NULL);

ALTER TABLE phone_otp_challenges
    ALTER COLUMN account_id DROP NOT NULL;

ALTER TABLE phone_otp_challenges
    ADD COLUMN purpose VARCHAR(32) NOT NULL DEFAULT 'CONTACT_VERIFICATION',
    ADD COLUMN request_fingerprint VARCHAR(64),
    ADD COLUMN exchange_token_hash VARCHAR(64),
    ADD COLUMN exchange_expires_at TIMESTAMPTZ,
    ADD COLUMN consumed_at TIMESTAMPTZ;

ALTER TABLE phone_otp_challenges
    ADD CONSTRAINT ck_phone_otp_purpose
        CHECK (purpose IN ('CONTACT_VERIFICATION', 'AUTHENTICATION')),
    ADD CONSTRAINT ck_phone_otp_exchange
        CHECK (
            (exchange_token_hash IS NULL AND exchange_expires_at IS NULL)
            OR
            (exchange_token_hash IS NOT NULL AND exchange_expires_at IS NOT NULL AND used_at IS NOT NULL)
        ),
    ADD CONSTRAINT ck_phone_otp_account_purpose
        CHECK (
            (purpose = 'CONTACT_VERIFICATION' AND account_id IS NOT NULL)
            OR purpose = 'AUTHENTICATION'
        );

CREATE INDEX idx_phone_otp_fingerprint_created
    ON phone_otp_challenges (request_fingerprint, created_at DESC)
    WHERE request_fingerprint IS NOT NULL;

CREATE TABLE email_verification_challenges (
    id UUID PRIMARY KEY,
    account_id UUID NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
    email VARCHAR(320) NOT NULL,
    token_hash VARCHAR(64) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    used_at TIMESTAMPTZ,
    invalidated_at TIMESTAMPTZ,
    CONSTRAINT ck_email_verification_expiry CHECK (expires_at > created_at),
    CONSTRAINT ck_email_verification_terminal_state CHECK (used_at IS NULL OR invalidated_at IS NULL)
);

CREATE INDEX idx_email_verification_account_created
    ON email_verification_challenges (account_id, created_at DESC);

CREATE INDEX idx_email_verification_email_created
    ON email_verification_challenges (email, created_at DESC);
