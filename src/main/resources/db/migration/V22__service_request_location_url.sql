ALTER TABLE service_requests
    ALTER COLUMN exact_location DROP NOT NULL,
    ADD COLUMN location_url VARCHAR(2048),
    ADD CONSTRAINT ck_service_request_location_present CHECK (exact_location IS NOT NULL OR location_url IS NOT NULL);

-- Location links are private and must be removed with the exact address when shared history is anonymized.
CREATE FUNCTION clear_anonymized_request_location_url() RETURNS TRIGGER
LANGUAGE plpgsql
AS $$
BEGIN
    IF EXISTS (SELECT 1 FROM accounts WHERE id = NEW.customer_id AND history_only) THEN
        NEW.location_url := NULL;
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER clear_anonymized_request_location_url
    BEFORE UPDATE OF customer_id ON service_requests
    FOR EACH ROW
    WHEN (OLD.customer_id IS DISTINCT FROM NEW.customer_id AND OLD.location_url IS NOT NULL)
    EXECUTE FUNCTION clear_anonymized_request_location_url();
