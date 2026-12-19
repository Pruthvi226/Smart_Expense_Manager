-- Financial storage belongs to the ledger; this table contains only opaque subjects.
CREATE TABLE distributed_ledger_actors (
    user_id BIGINT PRIMARY KEY,
    deleted BOOLEAN NOT NULL DEFAULT FALSE
);
