ALTER TABLE verification_upload_recovery
    ADD COLUMN write_state VARCHAR(16) NOT NULL DEFAULT 'RESERVED',
    ADD CONSTRAINT ck_verification_upload_write_state
        CHECK (write_state IN ('RESERVED', 'SETTLED', 'UNCERTAIN'));
