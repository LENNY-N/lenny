ALTER TABLE provider_profiles
    ADD COLUMN qualifications JSONB NOT NULL DEFAULT '[]'::jsonb,
    ADD COLUMN previous_work JSONB NOT NULL DEFAULT '[]'::jsonb;
