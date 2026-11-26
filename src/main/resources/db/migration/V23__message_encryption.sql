ALTER TABLE messages
    ALTER COLUMN body DROP NOT NULL,
    ADD COLUMN encrypted_body BYTEA,
    ADD CONSTRAINT ck_message_body_storage CHECK ((body IS NULL) <> (encrypted_body IS NULL));

-- The account deletion function writes a redacted body while moving the sender to a history account.
CREATE FUNCTION redact_encrypted_message_on_account_deletion() RETURNS TRIGGER
LANGUAGE plpgsql
AS $$
BEGIN
    NEW.encrypted_body := NULL;
    RETURN NEW;
END;
$$;

CREATE TRIGGER redact_encrypted_message_on_account_deletion
    BEFORE UPDATE OF sender_account_id ON messages
    FOR EACH ROW
    WHEN (OLD.sender_account_id IS DISTINCT FROM NEW.sender_account_id AND NEW.body = '[Removed]')
    EXECUTE FUNCTION redact_encrypted_message_on_account_deletion();
