ALTER TABLE accounts
    ADD COLUMN history_only BOOLEAN NOT NULL DEFAULT FALSE,
    DROP CONSTRAINT ck_accounts_contact_present,
    ADD CONSTRAINT ck_accounts_contact_present CHECK (
        (NOT history_only AND (email IS NOT NULL OR phone IS NOT NULL))
        OR (history_only AND email IS NULL AND phone IS NULL AND password_hash IS NULL
            AND status = 'DEACTIVATED' AND NOT email_verified AND NOT phone_verified)
    );

CREATE TABLE account_file_deletions (
    storage_key VARCHAR(512) PRIMARY KEY,
    retry_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX idx_account_file_deletions_retry
    ON account_file_deletions (retry_at, storage_key);

-- Move shared references to a fresh, credential-free account and remove the original.
-- The caller must authenticate and authorize the original account before invoking this function.
CREATE FUNCTION delete_marketplace_account(target UUID, anonymous UUID) RETURNS VOID
LANGUAGE plpgsql
AS $$
BEGIN
    PERFORM 1 FROM accounts WHERE id = target AND status = 'ACTIVE' AND NOT history_only FOR UPDATE;
    IF NOT FOUND OR NOT EXISTS (
        SELECT 1 FROM account_roles WHERE account_id = target AND role IN ('CUSTOMER', 'SERVICE_PROVIDER')
    ) OR EXISTS (SELECT 1 FROM account_roles WHERE account_id = target AND role = 'ADMIN') THEN
        RAISE EXCEPTION 'Account is not eligible for self-service deletion';
    END IF;

    INSERT INTO accounts (id, status, history_only, created_at, updated_at)
    VALUES (anonymous, 'DEACTIVATED', TRUE, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP);

    UPDATE service_requests SET status = 'CANCELLED',
        cancelled_at = CURRENT_TIMESTAMP, updated_at = CURRENT_TIMESTAMP
    WHERE status IN ('DRAFT', 'AWAITING_POSTING_FEE', 'OPEN')
      AND (customer_id = target OR (provider_id = target AND request_type = 'DIRECT_INVITATION'));

    UPDATE invitations SET status = 'WITHDRAWN', updated_at = CURRENT_TIMESTAMP
    WHERE status = 'PENDING'
      AND (provider_id = target OR request_id IN (SELECT id FROM service_requests WHERE customer_id = target));

    UPDATE proposals SET status = 'EXPIRED', updated_at = CURRENT_TIMESTAMP
    WHERE status = 'PENDING'
      AND (provider_id = target OR request_id IN (SELECT id FROM service_requests WHERE customer_id = target));

    UPDATE service_requests SET customer_id = anonymous, description = '[Removed]',
        general_area = '[Removed]', exact_location = '[Removed]', special_instructions = NULL
    WHERE customer_id = target;
    UPDATE service_requests SET provider_id = anonymous WHERE provider_id = target;
    UPDATE invitations SET provider_id = anonymous WHERE provider_id = target;
    UPDATE proposals SET provider_id = anonymous, provider_message = '[Removed]',
        expected_timeline = '[Removed]', conditions = NULL WHERE provider_id = target;
    UPDATE posting_fee_transactions SET customer_id = anonymous WHERE customer_id = target;

    UPDATE bookings SET customer_id = anonymous WHERE customer_id = target;
    UPDATE bookings SET provider_id = anonymous WHERE provider_id = target;
    UPDATE bookings SET cancellation_actor_id = anonymous, cancellation_reason = NULL
    WHERE cancellation_actor_id = target;
    UPDATE booking_status_history SET actor_account_id = anonymous, reason = NULL WHERE actor_account_id = target;
    UPDATE booking_feedback SET rater_account_id = anonymous, comment = NULL WHERE rater_account_id = target;
    UPDATE booking_feedback SET ratee_account_id = anonymous WHERE ratee_account_id = target;
    UPDATE booking_feedback SET moderated_by = anonymous WHERE moderated_by = target;

    UPDATE conversations SET customer_id = anonymous, state = 'CLOSED' WHERE customer_id = target;
    UPDATE conversations SET provider_id = anonymous, state = 'CLOSED' WHERE provider_id = target;
    UPDATE messages SET sender_account_id = anonymous, body = '[Removed]' WHERE sender_account_id = target;
    UPDATE user_reports SET reporter_account_id = anonymous, description = '[Removed]' WHERE reporter_account_id = target;
    UPDATE user_reports SET reported_account_id = anonymous WHERE reported_account_id = target;
    UPDATE user_reports SET related_entity_id = anonymous WHERE related_entity_type = 'USER' AND related_entity_id = target;
    UPDATE user_reports SET reviewed_by = anonymous WHERE reviewed_by = target;
    UPDATE support_cases SET creator_account_id = anonymous, description = '[Removed]' WHERE creator_account_id = target;
    UPDATE support_cases SET assigned_admin_id = anonymous WHERE assigned_admin_id = target;
    DELETE FROM user_blocks WHERE blocker_account_id = target OR blocked_account_id = target;

    UPDATE verification_decisions SET reviewer_admin_id = anonymous WHERE reviewer_admin_id = target;
    UPDATE marketplace_verifications SET reviewer_admin_id = anonymous WHERE reviewer_admin_id = target;
    UPDATE marketplace_activity_events SET actor_id = anonymous WHERE actor_id = target;
    UPDATE marketplace_activity_events SET aggregate_id = anonymous WHERE aggregate_id = target;
    UPDATE platform_audit_events SET actor_account_id = anonymous WHERE actor_account_id = target;
    UPDATE platform_audit_events SET subject_id = anonymous WHERE subject_id = target;
    UPDATE notifications SET related_entity_id = anonymous WHERE related_entity_id = target;
    INSERT INTO platform_audit_events (id, actor_account_id, event_type, subject_type, subject_id, occurred_at)
    VALUES (gen_random_uuid(), NULL, 'ACCOUNT_DELETED', 'ACCOUNT', anonymous, CURRENT_TIMESTAMP);

    -- Remove public pre-authentication challenges that do not carry an account foreign key.
    DELETE FROM phone_otp_challenges
    WHERE purpose = 'AUTHENTICATION' AND phone = (SELECT phone FROM accounts WHERE id = target);

    -- Remove database access to files and durably queue storage deletion in the same transaction.
    INSERT INTO account_file_deletions (storage_key)
    SELECT storage_key FROM protected_objects WHERE created_by = target
    ON CONFLICT DO NOTHING;
    UPDATE customer_profiles SET profile_photo_object_id = NULL
    WHERE profile_photo_object_id IN (SELECT id FROM protected_objects WHERE created_by = target);
    UPDATE provider_profiles SET profile_photo_object_id = NULL
    WHERE profile_photo_object_id IN (SELECT id FROM protected_objects WHERE created_by = target);
    DELETE FROM request_attachments WHERE protected_object_id IN (SELECT id FROM protected_objects WHERE created_by = target);
    DELETE FROM verification_evidence WHERE protected_object_id IN (SELECT id FROM protected_objects WHERE created_by = target);
    DELETE FROM protected_objects WHERE created_by = target;

    -- Cascades remove account-owned identity state, profiles, preferences and verification records.
    DELETE FROM accounts WHERE id = target;
END;
$$;

REVOKE EXECUTE ON FUNCTION delete_marketplace_account(UUID, UUID) FROM PUBLIC;
