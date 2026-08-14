ALTER TABLE chat_sessions ADD COLUMN memory_summary TEXT;
ALTER TABLE chat_sessions ADD COLUMN summarized_message_count INT NOT NULL DEFAULT 0;
