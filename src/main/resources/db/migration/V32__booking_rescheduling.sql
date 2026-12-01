CREATE TABLE booking_reschedules (
    id UUID PRIMARY KEY,
    booking_id UUID NOT NULL REFERENCES bookings(id) ON DELETE CASCADE,
    proposed_by VARCHAR(8) NOT NULL CHECK (proposed_by IN ('CUSTOMER', 'PROVIDER')),
    proposed_start TIMESTAMPTZ NOT NULL,
    proposed_end TIMESTAMPTZ NOT NULL CHECK (proposed_end > proposed_start),
    reason VARCHAR(500),
    status VARCHAR(9) NOT NULL CHECK (status IN ('PENDING', 'ACCEPTED', 'DECLINED', 'WITHDRAWN', 'EXPIRED')),
    created_at TIMESTAMPTZ NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL CHECK (expires_at > created_at),
    decided_at TIMESTAMPTZ,
    CHECK ((status = 'PENDING') = (decided_at IS NULL))
);

CREATE UNIQUE INDEX idx_booking_reschedules_pending ON booking_reschedules(booking_id) WHERE status = 'PENDING';
CREATE INDEX idx_booking_reschedules_latest ON booking_reschedules(booking_id, created_at DESC, id DESC);

-- Remove free-text proposals written by a deleted participant while retaining scheduling history.
CREATE FUNCTION redact_booking_reschedule_on_account_deletion() RETURNS TRIGGER
LANGUAGE plpgsql
AS $$
BEGIN
    UPDATE booking_reschedules
    SET reason = CASE
            WHEN (proposed_by = 'CUSTOMER' AND OLD.customer_id IS DISTINCT FROM NEW.customer_id)
              OR (proposed_by = 'PROVIDER' AND OLD.provider_id IS DISTINCT FROM NEW.provider_id)
            THEN NULL ELSE reason END,
        status = CASE WHEN status = 'PENDING' THEN 'EXPIRED' ELSE status END,
        decided_at = CASE WHEN status = 'PENDING' THEN least(expires_at, current_timestamp) ELSE decided_at END
    WHERE booking_id = NEW.id;
    RETURN NEW;
END;
$$;

CREATE TRIGGER redact_booking_reschedule_on_account_deletion
    AFTER UPDATE OF customer_id, provider_id ON bookings
    FOR EACH ROW WHEN (OLD.customer_id IS DISTINCT FROM NEW.customer_id OR OLD.provider_id IS DISTINCT FROM NEW.provider_id)
    EXECUTE FUNCTION redact_booking_reschedule_on_account_deletion();

CREATE INDEX idx_marketplace_activity_invitation_response ON marketplace_activity_events(aggregate_id, occurred_at)
    WHERE aggregate_type = 'INVITATION' AND event_type IN ('INVITATION_ACCEPTED', 'INVITATION_DECLINED');
