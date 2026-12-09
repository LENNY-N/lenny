-- Stable pagination of real accounts, including deactivated accounts.
CREATE INDEX idx_accounts_admin_directory_order
    ON accounts (created_at DESC, id DESC) WHERE NOT history_only;
