ALTER TABLE provider_profiles
    ADD COLUMN professional_title VARCHAR(160),
    ADD COLUMN qualification_summary VARCHAR(240),
    ADD COLUMN starting_rate_etb NUMERIC(12, 2),
    ADD CONSTRAINT provider_profiles_starting_rate_etb_nonnegative CHECK (starting_rate_etb >= 0);
