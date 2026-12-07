ALTER TABLE messages ADD COLUMN client_message_id UUID;

CREATE UNIQUE INDEX uq_messages_client_message_id
    ON messages (conversation_id, sender_account_id, client_message_id)
    WHERE client_message_id IS NOT NULL;

-- Account deletion can move multiple senders' messages to the same history account.
-- Those messages can no longer be retried by their original senders.
CREATE FUNCTION clear_message_client_id_on_sender_change() RETURNS TRIGGER
LANGUAGE plpgsql
AS $$
BEGIN
    NEW.client_message_id := NULL;
    RETURN NEW;
END;
$$;

CREATE TRIGGER clear_message_client_id_on_sender_change
    BEFORE UPDATE OF sender_account_id ON messages
    FOR EACH ROW
    WHEN (OLD.sender_account_id IS DISTINCT FROM NEW.sender_account_id)
    EXECUTE FUNCTION clear_message_client_id_on_sender_change();
