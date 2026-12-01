-- Devices (browsers, phones) a user has signed in from. A sign-in from a device that is not here
-- sends an e-mail to admins and shop managers.
CREATE TABLE login_devices (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    device_hash CHAR(64) NOT NULL,
    label VARCHAR(120) NOT NULL,
    first_seen DATETIME(6) NOT NULL,
    last_seen DATETIME(6) NOT NULL,
    CONSTRAINT fk_login_device_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE,
    CONSTRAINT uk_login_device UNIQUE (user_id, device_hash)
);
