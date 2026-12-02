-- One row per conversation. Idempotent, and valid on H2, MySQL and PostgreSQL.
-- Timestamps are epoch milliseconds (UTC), so no driver or session time zone can shift them.
CREATE TABLE IF NOT EXISTS conversation_title (
    conversation_id VARCHAR(36)  NOT NULL,
    title           VARCHAR(255) NOT NULL,
    source          VARCHAR(16)  NOT NULL,
    message_count   INT          NOT NULL,
    model           VARCHAR(100),
    created_at      BIGINT       NOT NULL,
    updated_at      BIGINT       NOT NULL,
    PRIMARY KEY (conversation_id)
);
