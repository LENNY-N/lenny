CREATE TABLE push_devices (
    installation_id VARCHAR(22) PRIMARY KEY,
    account_id UUID NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
    session_id UUID NOT NULL UNIQUE REFERENCES refresh_sessions(id) ON DELETE CASCADE DEFERRABLE INITIALLY DEFERRED,
    project_id VARCHAR(64) NOT NULL,
    registered_at TIMESTAMPTZ NOT NULL
);

CREATE INDEX idx_push_devices_account ON push_devices (account_id);

CREATE TABLE push_deliveries (
    notification_id UUID NOT NULL REFERENCES notifications(id) ON DELETE CASCADE DEFERRABLE INITIALLY DEFERRED,
    installation_id VARCHAR(22) NOT NULL REFERENCES push_devices(installation_id) ON DELETE CASCADE,
    next_attempt_at TIMESTAMPTZ NOT NULL,
    attempts INTEGER NOT NULL DEFAULT 0,
    PRIMARY KEY (notification_id, installation_id)
);

CREATE INDEX idx_push_deliveries_due ON push_deliveries (next_attempt_at);
