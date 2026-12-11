SET NAMES utf8mb4;

/*
 * Cart reminder ("Ke lënë diçka në shportë").
 *
 * One row per buyer with something in the cart. The web cart lives in the browser and reports
 * itself with PUT /api/cart/reminder; the server cart (Android) writes the row on every change.
 * A scheduled job sends one notice about a day after the last change. Creating an order deletes
 * the row.
 *
 * updated_at:  last time the cart changed (UTC).
 * reminded_at: last reminder written for this user (UTC); kept across cart changes.
 */

CREATE TABLE cart_reminders (
    user_id BIGINT NOT NULL PRIMARY KEY,
    item_count INT NOT NULL,
    product_id BIGINT NULL,
    updated_at DATETIME(6) NOT NULL,
    reminded_at DATETIME(6) NULL,
    CONSTRAINT fk_cart_reminder_user FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE,
    CONSTRAINT fk_cart_reminder_product FOREIGN KEY (product_id) REFERENCES products(id) ON DELETE SET NULL,
    CONSTRAINT chk_cart_reminder_count CHECK (item_count > 0),
    INDEX idx_cart_reminder_updated (updated_at)
);

/*
 * Push devices record their platform, so a cart reminder is pushed to browsers only: the web sends
 * "platform": "WEB" with PUT /api/push/devices, the Android app sends nothing. Existing rows (and
 * browsers that have not registered again yet) count as ANDROID.
 */
ALTER TABLE push_devices
    ADD COLUMN platform VARCHAR(10) NOT NULL DEFAULT 'ANDROID';
