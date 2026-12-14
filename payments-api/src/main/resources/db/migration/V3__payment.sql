-- Fase 1: pagamentos e histórico de estados.
--
-- O merchant_id é apenas uma referência lógica (sem FK) para preservar a
-- independência física dos módulos. O índice em (merchant_id, created_at)
-- atende listagens paginadas por comerciante. O valor máximo é validado tanto
-- na aplicação quanto no banco.

CREATE TABLE payment (
    id            UUID         PRIMARY KEY,
    merchant_id   UUID         NOT NULL,
    amount_cents  BIGINT       NOT NULL,
    currency      VARCHAR(3)   NOT NULL,
    method        VARCHAR(16)  NOT NULL,
    payment_token VARCHAR(64)  NOT NULL,
    description   VARCHAR(255),
    status        VARCHAR(16)  NOT NULL,
    metadata      JSONB,
    created_at    TIMESTAMPTZ  NOT NULL,
    updated_at    TIMESTAMPTZ  NOT NULL,
    version       BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT ck_payment_amount_positive CHECK (amount_cents > 0),
    CONSTRAINT ck_payment_amount_max CHECK (amount_cents <= 1000000000),
    CONSTRAINT ck_payment_currency CHECK (currency IN ('BRL')),
    CONSTRAINT ck_payment_method CHECK (method IN ('CARD')),
    CONSTRAINT ck_payment_token_format CHECK (payment_token LIKE 'tok_%'),
    CONSTRAINT ck_payment_status CHECK (status IN (
        'PENDING', 'AUTHORIZED', 'CAPTURED', 'SETTLED',
        'DECLINED', 'FAILED', 'REFUNDED', 'CANCELED'
    ))
);

CREATE INDEX idx_payment_merchant_created_at
    ON payment (merchant_id, created_at DESC, id DESC);

CREATE INDEX idx_payment_merchant_status
    ON payment (merchant_id, status);

CREATE TABLE payment_status_history (
    id          BIGSERIAL    PRIMARY KEY,
    payment_id  UUID         NOT NULL,
    from_status VARCHAR(16),
    to_status   VARCHAR(16)  NOT NULL,
    reason      VARCHAR(255),
    occurred_at TIMESTAMPTZ  NOT NULL,
    CONSTRAINT ck_payment_status_history_to CHECK (to_status IN (
        'PENDING', 'AUTHORIZED', 'CAPTURED', 'SETTLED',
        'DECLINED', 'FAILED', 'REFUNDED', 'CANCELED'
    )),
    CONSTRAINT ck_payment_status_history_from CHECK (
        from_status IS NULL OR from_status IN (
            'PENDING', 'AUTHORIZED', 'CAPTURED', 'SETTLED',
            'DECLINED', 'FAILED', 'REFUNDED', 'CANCELED'
        )
    )
);

CREATE INDEX idx_payment_status_history_payment
    ON payment_status_history (payment_id, occurred_at, id);
