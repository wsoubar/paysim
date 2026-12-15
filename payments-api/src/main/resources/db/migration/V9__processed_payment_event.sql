CREATE TABLE payment_processed_event (
    consumer   TEXT        NOT NULL,
    event_id   UUID        NOT NULL,
    processed_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (consumer, event_id)
);
