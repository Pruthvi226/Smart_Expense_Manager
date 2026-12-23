-- Legacy tokens cannot authorize sessions without a signed sid. They expire normally.
ALTER TABLE refresh_tokens ADD COLUMN session_id VARCHAR(36) NULL,
    ADD UNIQUE KEY uk_refresh_session (session_id),
    ADD INDEX ix_refresh_expiry (expiry_date);

CREATE TABLE event_outbox (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    event_id VARCHAR(36) NOT NULL UNIQUE,
    topic VARCHAR(100) NOT NULL,
    message_key VARCHAR(64) NOT NULL,
    payload TEXT NOT NULL,
    available_at DATETIME(6) NOT NULL,
    attempts INT NOT NULL,
    INDEX ix_outbox_ready (available_at, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
