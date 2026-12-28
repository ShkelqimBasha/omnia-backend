SET NAMES utf8mb4;

/*
 * When an order, or its payment, last changed. The database sets both columns itself on every
 * change, whichever code makes it, so the integration API can hand an outside system "everything
 * that changed since the last time you asked". TIMESTAMP, so the value does not depend on a
 * connection's time zone. Existing rows start at the time they were made (or paid).
 */
ALTER TABLE orders
    ADD COLUMN updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6);

UPDATE orders SET updated_at = COALESCE(created_at, updated_at);

ALTER TABLE payments
    ADD COLUMN updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6);

UPDATE payments SET updated_at = COALESCE(paid_at, created_at, updated_at);
