SET NAMES utf8mb4;

/*
 * A product's identifier in the seller's own system (their stock or order tool), set through the
 * integration API. One shop cannot use the same external id twice; shops are independent of each
 * other. The column is ASCII and compared byte for byte, so "ab-1" and "AB-1" are two ids.
 * Products created in the app or on the website have none (NULL).
 */
ALTER TABLE products
    ADD COLUMN external_id VARCHAR(100) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD CONSTRAINT uk_products_org_external_id UNIQUE (organization_id, external_id);
