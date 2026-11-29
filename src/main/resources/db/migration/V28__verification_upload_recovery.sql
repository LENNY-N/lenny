-- An upload reserves these IDs before writing protected bytes. The metadata
-- transaction locks and removes the reservations when it commits.
CREATE TABLE verification_upload_recovery (
    object_id UUID PRIMARY KEY,
    verification_id UUID NOT NULL,
    retry_at TIMESTAMPTZ NOT NULL
);

CREATE INDEX idx_verification_upload_recovery_retry
    ON verification_upload_recovery (retry_at, object_id);
