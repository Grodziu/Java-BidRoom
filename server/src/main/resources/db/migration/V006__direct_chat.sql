ALTER TABLE chat_message
    ADD COLUMN recipient_id BIGINT NULL REFERENCES app_user(id);

ALTER TABLE chat_message
    ADD CONSTRAINT chk_chat_scope CHECK (NOT (auction_id IS NOT NULL AND recipient_id IS NOT NULL));

CREATE INDEX idx_chat_global_only_id
    ON chat_message (id DESC)
    WHERE auction_id IS NULL AND recipient_id IS NULL;

CREATE INDEX idx_chat_direct_pair
    ON chat_message (LEAST(sender_id, recipient_id), GREATEST(sender_id, recipient_id), id DESC)
    WHERE recipient_id IS NOT NULL;
