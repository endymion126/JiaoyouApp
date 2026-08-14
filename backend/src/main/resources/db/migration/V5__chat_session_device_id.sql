ALTER TABLE chat_sessions ADD COLUMN device_id VARCHAR(100);

CREATE INDEX idx_chat_sessions_user_source_device ON chat_sessions (user_id, source, device_id, status);