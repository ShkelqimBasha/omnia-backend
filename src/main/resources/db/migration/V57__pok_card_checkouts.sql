-- Card, Apple Pay and Google Pay checkouts through POK Payments (https://docs.pokpay.io).
-- One row per checkout group. Payments of the group use method 'CARD'.
CREATE TABLE pok_checkouts (
 id CHAR(36) PRIMARY KEY,
 user_id BIGINT NOT NULL,
 request_key CHAR(36) NOT NULL,
 request_hash CHAR(64) NOT NULL,
 checkout_group_id BIGINT NOT NULL,
 amount DECIMAL(10,2) NOT NULL,
 currency CHAR(3) NOT NULL DEFAULT 'EUR',
 -- staging | production: a checkout is only ever sent to the POK environment it was created in.
 environment VARCHAR(16) NOT NULL,
 pok_order_id CHAR(36) NULL,
 -- CREATING → PENDING → PAID | ABANDONED; PAID → REFUNDED | REVIEW (partial refund or mismatch)
 state VARCHAR(24) NOT NULL DEFAULT 'CREATING',
 card_brand VARCHAR(24) NULL,
 card_last4 CHAR(4) NULL,
 created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
 updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
 UNIQUE KEY uk_pok_user_request(user_id,request_key),
 UNIQUE KEY uk_pok_checkout(checkout_group_id),
 UNIQUE KEY uk_pok_order(pok_order_id),
 KEY ix_pok_reconcile(state,updated_at),
 CONSTRAINT fk_pok_user FOREIGN KEY(user_id) REFERENCES users(id),
 CONSTRAINT fk_pok_checkout FOREIGN KEY(checkout_group_id) REFERENCES checkout_groups(id)
);

-- Signed POK order events already handled (X-RPay-Event-Id); repeats are ignored.
CREATE TABLE pok_webhook_events (
 event_id VARCHAR(64) PRIMARY KEY,
 event_type VARCHAR(40) NOT NULL,
 pok_order_id CHAR(36) NULL,
 received_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);
