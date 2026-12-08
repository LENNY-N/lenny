ALTER TABLE accounts
    ADD COLUMN date_of_birth DATE,
    ADD COLUMN gender VARCHAR(32),
    ADD CONSTRAINT ck_accounts_gender CHECK (gender IN ('FEMALE', 'MALE', 'NON_BINARY', 'OTHER', 'PREFER_NOT_TO_SAY'));
