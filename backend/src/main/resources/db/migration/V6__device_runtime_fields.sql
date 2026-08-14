ALTER TABLE devices ADD COLUMN client_id VARCHAR(100);
ALTER TABLE devices ADD COLUMN last_seen_at TIMESTAMP;
ALTER TABLE devices ADD COLUMN last_bind_code VARCHAR(10);
ALTER TABLE devices ADD COLUMN bind_code_expires_at TIMESTAMP;

CREATE INDEX idx_devices_client_id ON devices (client_id);

CREATE INDEX idx_device_bindings_user_status ON device_bindings (user_id, status);

CREATE INDEX idx_device_bindings_device_status ON device_bindings (device_pk, status);
