SET NAMES utf8mb4;

/*
 * "Na shkruani për çmimin": a product listed without a price.
 *
 * price_on_request = TRUE: the buyer sees no price and writes to the seller instead of buying.
 * For such a row price is stored as 0.00 and discount_price as NULL (price stays NOT NULL), and
 * the product can never go in a cart or an order. Clients that do not send the feature token
 * "price-on-request" in X-Omnia-Features do not get these products in the public reads.
 *
 * Existing products keep FALSE: nothing changes for them.
 */

ALTER TABLE products
    ADD COLUMN price_on_request BOOLEAN NOT NULL DEFAULT FALSE;
