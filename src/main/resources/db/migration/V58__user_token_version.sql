-- Every access token carries the user's token version; raising it ends all existing access tokens
-- at once (logout, password change or reset, account deletion, admin block or role change).
ALTER TABLE users ADD COLUMN token_version INT NOT NULL DEFAULT 0;
