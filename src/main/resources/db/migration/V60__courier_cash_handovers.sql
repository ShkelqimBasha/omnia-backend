-- Cash a courier hands over to Omnia (Omnia couriers) or to their shop: what they still hold is
-- the cash they collected on delivered orders minus what they handed over.
CREATE TABLE courier_cash_handovers (
 id BIGINT AUTO_INCREMENT PRIMARY KEY,
 courier_id BIGINT NOT NULL,
 amount DECIMAL(10,2) NOT NULL,
 note VARCHAR(200) NULL,
 received_by_user_id BIGINT NULL,
 created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
 KEY ix_handover_courier(courier_id, created_at),
 CONSTRAINT fk_handover_courier FOREIGN KEY(courier_id) REFERENCES couriers(id) ON DELETE CASCADE
);
