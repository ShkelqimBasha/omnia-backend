SET NAMES utf8mb4;

/*
 * Visits of the public web pages, for the platform admin's overview.
 *
 * No personal data: no IP, no user id, no cookie. A visitor is a hash that only holds for one day:
 * SHA-256 of that day's random salt and a key the web derives from the request. visit_salts keeps
 * the salt of the current day only (older rows are deleted), so yesterday's hashes cannot be
 * recomputed or linked to today's.
 *
 * day is the calendar day in Europe/Tirane. source is where the visitor came from (INSTAGRAM,
 * TIKTOK, FACEBOOK, GOOGLE, DIRECT, OTHER) or INTERNAL for a page opened from another page of
 * the site. product_id is set for /produkt/{id}; no foreign key, a deleted product keeps its count.
 */

CREATE TABLE page_views (
    id           BIGINT       NOT NULL AUTO_INCREMENT,
    day          DATE         NOT NULL,
    viewed_at    DATETIME(6)  NOT NULL,
    visitor_hash CHAR(64)     NOT NULL,
    path         VARCHAR(200) NOT NULL,
    product_id   BIGINT       NULL,
    source       VARCHAR(12)  NOT NULL,
    PRIMARY KEY (id),
    KEY idx_page_views_day_visitor (day, visitor_hash),
    KEY idx_page_views_day_product (day, product_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE visit_salts (
    day  DATE     NOT NULL,
    salt CHAR(64) NOT NULL,
    PRIMARY KEY (day)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
