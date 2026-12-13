SET NAMES utf8mb4;

/*
 * "Ndiq dyqanin": a signed-in buyer follows a shop (organization).
 *
 * One row per buyer and shop (PUT/DELETE /api/organizations/{orgId}/follow). The follower count
 * of a shop is the number of its rows whose user is not deleted. No notifications are sent.
 *
 * created_at: when the buyer started following (UTC); kept when the follow is repeated.
 */

CREATE TABLE shop_follows (
    user_id BIGINT NOT NULL,
    organization_id BIGINT NOT NULL,
    created_at DATETIME(6) NOT NULL,
    PRIMARY KEY (user_id, organization_id),
    CONSTRAINT fk_shop_follows_user
        FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE,
    CONSTRAINT fk_shop_follows_organization
        FOREIGN KEY (organization_id) REFERENCES organizations (id) ON DELETE CASCADE,
    INDEX idx_shop_follows_organization (organization_id)
);
