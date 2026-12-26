-- Transactional outbox (ADR-023): "Delete with data" is written with the deletion, sent to the broker and deleted.
CREATE TABLE outbox (
    event_id    uuid PRIMARY KEY,
    exchange    text NOT NULL,
    routing_key text NOT NULL,
    body        text NOT NULL,
    created_at  timestamptz NOT NULL DEFAULT now()
);
