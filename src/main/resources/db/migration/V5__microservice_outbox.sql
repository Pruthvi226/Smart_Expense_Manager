CREATE TABLE microservice_outbox (
    id VARCHAR(36) PRIMARY KEY,
    user_id BIGINT NOT NULL,
    payload TEXT NOT NULL,
    created_at TIMESTAMP NOT NULL,
    next_attempt_at TIMESTAMP NOT NULL,
    attempts INT NOT NULL DEFAULT 0
);
CREATE INDEX idx_microservice_outbox_due ON microservice_outbox(next_attempt_at, created_at);
CREATE INDEX idx_microservice_outbox_user ON microservice_outbox(user_id);
