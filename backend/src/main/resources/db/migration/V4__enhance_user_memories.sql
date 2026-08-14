ALTER TABLE user_memories ADD COLUMN memory_type VARCHAR(40) NOT NULL DEFAULT 'GENERAL';
ALTER TABLE user_memories ADD COLUMN confidence INT NOT NULL DEFAULT 60;
ALTER TABLE user_memories ADD COLUMN source_session_id BIGINT;
ALTER TABLE user_memories ADD COLUMN source_message_ids VARCHAR(500);
ALTER TABLE user_memories ADD COLUMN last_observed_at TIMESTAMP;
ALTER TABLE user_memories ADD COLUMN status VARCHAR(32) NOT NULL DEFAULT 'ACTIVE';

CREATE INDEX idx_user_memories_user_status ON user_memories (user_id, status);
CREATE INDEX idx_user_memories_user_type ON user_memories (user_id, memory_type);
CREATE INDEX idx_user_memories_user_key ON user_memories (user_id, memory_key);
