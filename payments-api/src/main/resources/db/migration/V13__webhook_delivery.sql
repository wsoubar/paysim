CREATE TABLE webhook_delivery (
    id BIGSERIAL PRIMARY KEY,
    endpoint_id UUID NOT NULL,
    event_id UUID NOT NULL,
    event_type VARCHAR(64) NOT NULL,
    payload JSONB NOT NULL,
    attempts INTEGER NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMPTZ NOT NULL,
    claim_token UUID,
    claimed_at TIMESTAMPTZ,
    delivered_at TIMESTAMPTZ,
    exhausted_at TIMESTAMPTZ,
    last_error VARCHAR(512),
    CONSTRAINT uq_webhook_delivery_endpoint_event UNIQUE(endpoint_id, event_id)
);
CREATE INDEX ix_webhook_delivery_due ON webhook_delivery(next_attempt_at) WHERE delivered_at IS NULL AND exhausted_at IS NULL;
