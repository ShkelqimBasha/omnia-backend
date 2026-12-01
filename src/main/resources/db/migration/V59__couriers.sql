-- Couriers: an existing account that delivers for Omnia (organization_id NULL) or for one shop.
CREATE TABLE couriers (
 id BIGINT AUTO_INCREMENT PRIMARY KEY,
 user_id BIGINT NOT NULL,
 organization_id BIGINT NULL,
 -- organization_id, or 0 for Omnia, so the unique key also covers Omnia couriers (NULLs never
 -- collide). Written by the application on insert.
 scope_id BIGINT NOT NULL,
 active BOOLEAN NOT NULL DEFAULT TRUE,
 added_by_user_id BIGINT NULL,
 created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
 updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
 UNIQUE KEY uk_courier_scope(user_id, scope_id),
 KEY ix_courier_org(organization_id, active),
 CONSTRAINT fk_courier_user FOREIGN KEY(user_id) REFERENCES users(id) ON DELETE CASCADE,
 CONSTRAINT fk_courier_org FOREIGN KEY(organization_id) REFERENCES organizations(id) ON DELETE CASCADE
);

-- One delivery per order: who carries it and how far it got.
-- ASSIGNED -> PICKED_UP -> ON_THE_WAY -> DELIVERED, or FAILED (with a reason) and then again.
CREATE TABLE order_deliveries (
 order_id BIGINT PRIMARY KEY,
 courier_id BIGINT NOT NULL,
 status VARCHAR(16) NOT NULL DEFAULT 'ASSIGNED',
 failure_reason VARCHAR(300) NULL,
 cash_collected DECIMAL(10,2) NULL,
 assigned_by_user_id BIGINT NULL,
 assigned_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
 picked_up_at TIMESTAMP NULL,
 delivered_at TIMESTAMP NULL,
 updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
 KEY ix_delivery_courier(courier_id, status),
 CONSTRAINT fk_delivery_order FOREIGN KEY(order_id) REFERENCES orders(id) ON DELETE CASCADE,
 CONSTRAINT fk_delivery_courier FOREIGN KEY(courier_id) REFERENCES couriers(id)
);
