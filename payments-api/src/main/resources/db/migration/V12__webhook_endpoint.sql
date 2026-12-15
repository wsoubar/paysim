CREATE TABLE webhook_endpoint (
    id UUID PRIMARY KEY,
    merchant_id UUID NOT NULL,
    url VARCHAR(2048) NOT NULL,
    subscribed_events TEXT[] NOT NULL,
    secret_ciphertext BYTEA NOT NULL,
    secret_nonce BYTEA NOT NULL,
    active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMPTZ NOT NULL
);

CREATE INDEX ix_webhook_endpoint_merchant ON webhook_endpoint (merchant_id, created_at);
