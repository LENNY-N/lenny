-- Make email nullable (phone-only accounts are now allowed)
ALTER TABLE accounts ALTER COLUMN email DROP NOT NULL;

-- Drop the old plain unique constraints on email and phone, replace with partial unique indexes
-- (original constraints: uq_accounts_email, uq_accounts_phone)
ALTER TABLE accounts DROP CONSTRAINT uq_accounts_email;
ALTER TABLE accounts DROP CONSTRAINT uq_accounts_phone;

-- Partial unique index: email uniqueness only where email is not null
CREATE UNIQUE INDEX uq_accounts_email ON accounts (email) WHERE email IS NOT NULL;
-- Partial unique index: phone uniqueness only where phone is not null
CREATE UNIQUE INDEX uq_accounts_phone ON accounts (phone) WHERE phone IS NOT NULL;

-- At least one of email or phone must be present
ALTER TABLE accounts ADD CONSTRAINT ck_accounts_identifier
    CHECK (email IS NOT NULL OR phone IS NOT NULL);
