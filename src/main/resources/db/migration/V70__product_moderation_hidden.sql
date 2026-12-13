SET NAMES utf8mb4;

/*
 * "Riaktivizo": a company can put its own deactivated product back in the
 * catalog. A product the platform took down (a report decided "hide", or an
 * administrator deactivated it) is marked here, and only a platform
 * administrator can reactivate it.
 */
ALTER TABLE products
    ADD COLUMN moderation_hidden BOOLEAN NOT NULL DEFAULT FALSE AFTER status;

/* Products already hidden by a report stay with the administrator. */
UPDATE products p
SET p.moderation_hidden = TRUE
WHERE p.status = 'INACTIVE'
  AND EXISTS (
      SELECT 1
      FROM product_reports r
      WHERE r.product_id = p.id
        AND r.status = 'HIDDEN'
  );
