ALTER TABLE accounts DROP CONSTRAINT ck_accounts_gender;

-- Existing unsupported selections must be collected again instead of guessing a gender.
UPDATE customer_profiles SET setup_complete = false
WHERE account_id IN (SELECT id FROM accounts WHERE gender NOT IN ('MALE', 'FEMALE'));
UPDATE provider_profiles SET setup_complete = false
WHERE account_id IN (SELECT id FROM accounts WHERE gender NOT IN ('MALE', 'FEMALE'));
UPDATE accounts SET gender = NULL, updated_at = CURRENT_TIMESTAMP
WHERE gender NOT IN ('MALE', 'FEMALE');

ALTER TABLE accounts ADD CONSTRAINT ck_accounts_gender CHECK (gender IN ('MALE', 'FEMALE'));
