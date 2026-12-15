CREATE TABLE payment_psp_webhook_inbox (
    event_id UUID PRIMARY KEY,
    received_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    occurred_at TIMESTAMPTZ NOT NULL,
    payload JSONB NOT NULL
);
