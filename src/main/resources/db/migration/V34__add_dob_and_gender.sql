ALTER TABLE customer_profiles
    ADD COLUMN date_of_birth DATE,
    ADD COLUMN gender VARCHAR(16),
    ADD CONSTRAINT ck_customer_profiles_gender
        CHECK (gender IS NULL OR gender IN ('MALE', 'FEMALE'));

ALTER TABLE provider_profiles
    ADD COLUMN date_of_birth DATE,
    ADD COLUMN gender VARCHAR(16),
    ADD CONSTRAINT ck_provider_profiles_gender
        CHECK (gender IS NULL OR gender IN ('MALE', 'FEMALE'));
