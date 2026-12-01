ALTER TABLE accounts ADD COLUMN marketplace_mode VARCHAR(32)
    CHECK (marketplace_mode IN ('CUSTOMER', 'SERVICE_PROVIDER'));

-- A provider's coverage can be citywide. Their customer district is collected separately in that case.
ALTER TABLE customer_profiles DROP CONSTRAINT ck_customer_profiles_service_area_id;
ALTER TABLE customer_profiles ADD CONSTRAINT ck_customer_profiles_service_area_id
    CHECK (service_area_id ~ '^[a-z0-9]+(-[a-z0-9]+)*$' OR (service_area_id = '' AND NOT setup_complete));

ALTER TABLE service_requests ADD CONSTRAINT ck_request_distinct_participants
    CHECK (provider_id IS NULL OR customer_id <> provider_id);
ALTER TABLE bookings ADD CONSTRAINT ck_booking_distinct_participants
    CHECK (customer_id <> provider_id);
