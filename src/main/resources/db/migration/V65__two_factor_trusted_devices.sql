-- Two-step sign-in: a device where the user entered the code and asked not to be asked again
-- for a week. Only the SHA-256 of the device's token is stored. Rows are removed when two-step
-- sign-in is turned off and whenever all of the user's sessions are ended (password change or
-- reset, admin block).
CREATE TABLE user_two_factor_trusted_device (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    token_hash CHAR(64) NOT NULL,
    created_at DATETIME(6) NOT NULL,
    expires_at DATETIME(6) NOT NULL,
    CONSTRAINT fk_two_factor_trusted_device_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE,
    CONSTRAINT uk_two_factor_trusted_device UNIQUE (token_hash)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;

CREATE INDEX idx_two_factor_trusted_device_user ON user_two_factor_trusted_device (user_id);
