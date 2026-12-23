SET NAMES utf8mb4;

/*
 * Orders placed without an account (cash on delivery): user_id is NULL on the checkout and its orders.
 * Existing rows are not changed.
 * guest_phone: the buyer's normalized mobile number, counted for the per-phone limit.
 * guest_request_key: sent by the web once per attempt, so a repeated request returns the same checkout.
 */
ALTER TABLE checkout_groups
    MODIFY COLUMN user_id BIGINT NULL,
    ADD COLUMN guest_phone VARCHAR(20) NULL,
    ADD COLUMN guest_request_key VARCHAR(36) NULL,
    ADD CONSTRAINT uk_checkout_groups_guest_key UNIQUE (guest_request_key),
    ADD KEY idx_checkout_groups_guest_phone (guest_phone, created_at);

ALTER TABLE orders
    MODIFY COLUMN user_id BIGINT NULL;
