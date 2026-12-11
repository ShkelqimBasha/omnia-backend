SET NAMES utf8mb4;

/*
 * Colours for clothing and shoes.
 *
 * A product may list colours (product_colors). Its sizes are then one
 * product_variants row per (colour, size), still named 'SIZE', each with its
 * own stock. color = '' means "no colour": every existing row keeps working.
 *
 * Colour names compare byte by byte in the database (utf8mb4_bin), so "Roze"
 * and "Rozë" are different colours; the application refuses names that differ
 * only by upper/lower case.
 */

/* One ALTER: the new unique key takes over as the index of the product_id foreign key. */
ALTER TABLE product_variants
    ADD COLUMN color VARCHAR(40) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL DEFAULT '' AFTER variant_value,
    DROP INDEX uk_product_variants_product_name_value,
    ADD CONSTRAINT uk_product_variants_product_name_value_color
        UNIQUE (product_id, variant_name, variant_value, color);

CREATE TABLE product_colors (
    id         BIGINT      NOT NULL AUTO_INCREMENT,
    product_id BIGINT      NOT NULL,
    name       VARCHAR(40) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    hex        CHAR(7)     CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    image_id   BIGINT      NULL,
    position   INT         NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    CONSTRAINT uk_product_colors_product_name UNIQUE (product_id, name),
    CONSTRAINT fk_product_colors_product
        FOREIGN KEY (product_id) REFERENCES products (id) ON DELETE CASCADE,
    CONSTRAINT fk_product_colors_image
        FOREIGN KEY (image_id) REFERENCES product_images (id) ON DELETE SET NULL
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;
