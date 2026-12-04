SET NAMES utf8mb4;

/*
 * New main category "Aksesorë" (watches, jewellery, bags, sunglasses…), kind ACCESSORIES, asked for
 * by the owner on 2026-12-04. Listed after "Atlete & Këpucë"; the categories after it move one place.
 * Matched by name, never by id, and idempotent.
 */

UPDATE categories
SET sort_order = sort_order + 1
WHERE parent_id IS NULL
  AND sort_order >= 3
  AND NOT EXISTS (SELECT 1 FROM (SELECT id FROM categories WHERE LOWER(TRIM(name)) = LOWER('Aksesorë')) existing);

INSERT INTO categories (parent_id, name, description, image_url, status, kind, sort_order)
SELECT NULL, 'Aksesorë', 'Orë, bizhuteri, çanta, syze dhe aksesorë të tjerë për çdo stil.', NULL, 'ACTIVE', 'ACCESSORIES', 3
WHERE NOT EXISTS (SELECT 1 FROM categories WHERE LOWER(TRIM(name)) = LOWER('Aksesorë'));

/* Shops that may already sell clothing may sell accessories too, with the same rights. */
INSERT INTO organization_category_permissions (organization_id, category_id, can_create, can_update, can_delete, status, granted_by)
SELECT p.organization_id, a.id, p.can_create, p.can_update, p.can_delete, p.status, p.granted_by
FROM organization_category_permissions p
         JOIN categories v ON v.id = p.category_id AND LOWER(TRIM(v.name)) = LOWER('Veshje')
         JOIN categories a ON LOWER(TRIM(a.name)) = LOWER('Aksesorë')
WHERE NOT EXISTS (SELECT 1 FROM organization_category_permissions x
                  WHERE x.organization_id = p.organization_id AND x.category_id = a.id);
