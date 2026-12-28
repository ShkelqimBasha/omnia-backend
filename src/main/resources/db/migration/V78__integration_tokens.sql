SET NAMES utf8mb4;

/*
 * API tokens for outside systems (stock and order tools a seller uses).
 * A token belongs to ONE shop, is limited to the listed scopes, and is stored only as a SHA-256 hash:
 * the raw value is shown once, when it is created. token_prefix is the start of the raw token, kept
 * so the owner can tell their tokens apart. A revoked token stays as a row, for the record.
 */
CREATE TABLE integration_tokens (
    id BIGINT NOT NULL AUTO_INCREMENT,
    organization_id BIGINT NOT NULL,
    name VARCHAR(80) NOT NULL,
    token_prefix VARCHAR(16) NOT NULL,
    token_hash CHAR(64) NOT NULL,
    scopes VARCHAR(200) NOT NULL,
    created_by BIGINT NULL,
    created_at DATETIME(6) NOT NULL,
    last_used_at DATETIME(6) NULL,
    revoked_at DATETIME(6) NULL,
    revoked_by BIGINT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_integration_tokens_hash UNIQUE (token_hash),
    KEY idx_integration_tokens_org (organization_id, revoked_at),
    CONSTRAINT fk_integration_tokens_org FOREIGN KEY (organization_id) REFERENCES organizations (id) ON DELETE CASCADE,
    CONSTRAINT fk_integration_tokens_created_by FOREIGN KEY (created_by) REFERENCES users (id) ON DELETE SET NULL,
    CONSTRAINT fk_integration_tokens_revoked_by FOREIGN KEY (revoked_by) REFERENCES users (id) ON DELETE SET NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
