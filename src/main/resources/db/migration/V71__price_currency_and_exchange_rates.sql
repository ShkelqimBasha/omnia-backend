SET NAMES utf8mb4;

/*
 * A seller sets the price either in Lek or in euro.
 *
 * exchange_rates: units of the currency per 1 EUR, refreshed once a day (ExchangeRates). The seed
 * is what the web used as fixed rates; its date is old on purpose, so the first start reads fresh
 * rates.
 *
 * products.price_currency = 'ALL': price_lek (and discount_price_lek) is what the seller typed and
 * never moves; price / discount_price stay euro, as everywhere else, and are recomputed from the
 * Lek amount after every rates refresh (whole euro, half up).
 * products.price_currency = 'EUR' (every existing product): as before, the Lek columns are NULL.
 *
 * order_items.unit_price_lek: for a Lek-priced product, the Lek unit price the buyer saw when
 * ordering. orders.lek_rate: Lek per 1 EUR when the order was created. Both NULL on older rows.
 * Totals and payments stay in euro.
 */

CREATE TABLE exchange_rates (
    code       VARCHAR(3)    NOT NULL,
    rate       DECIMAL(12,4) NOT NULL,
    updated_at DATETIME(6)   NOT NULL,
    PRIMARY KEY (code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

INSERT INTO exchange_rates (code, rate, updated_at) VALUES
    ('ALL', 89.9100, '2026-01-01 00:00:00.000000'),
    ('USD', 1.0964,  '2026-01-01 00:00:00.000000'),
    ('GBP', 0.8371,  '2026-01-01 00:00:00.000000');

ALTER TABLE products
    ADD COLUMN price_currency VARCHAR(3) NOT NULL DEFAULT 'EUR',
    ADD COLUMN price_lek DECIMAL(12,2) NULL,
    ADD COLUMN discount_price_lek DECIMAL(12,2) NULL;

ALTER TABLE order_items
    ADD COLUMN unit_price_lek DECIMAL(12,2) NULL;

ALTER TABLE orders
    ADD COLUMN lek_rate DECIMAL(12,4) NULL;
