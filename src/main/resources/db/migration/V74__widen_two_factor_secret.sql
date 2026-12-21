SET NAMES utf8mb4;

/*
 * Widen user_two_factor.secret so TOTP secrets can be stored encrypted at rest
 * (AES-256-GCM ciphertext with version prefix).
 */
ALTER TABLE user_two_factor
    MODIFY COLUMN secret VARCHAR(255) NOT NULL;
