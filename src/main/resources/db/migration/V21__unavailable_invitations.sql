ALTER TABLE invitations DROP CONSTRAINT ck_invitation_status;
ALTER TABLE invitations ADD CONSTRAINT ck_invitation_status
    CHECK (status IN ('PENDING', 'ACCEPTED', 'DECLINED', 'WITHDRAWN', 'EXPIRED', 'UNAVAILABLE'));

CREATE INDEX idx_service_requests_open_direct_customer_category
    ON service_requests (customer_id, category_id, id)
    WHERE request_type = 'DIRECT_INVITATION' AND status = 'OPEN';
