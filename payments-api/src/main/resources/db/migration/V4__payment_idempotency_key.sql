-- Fase 1: idempotência de criação de pagamentos.
--
-- A unicidade (merchant_id, idempotency_key) é a garantia final contra
-- duplicidade sob concorrência. A reserva é feita com INSERT ... ON CONFLICT
-- DO NOTHING dentro da mesma transação que cria o pagamento, o histórico e a
-- resposta armazenada. Se a transação falhar, a reserva também é desfeita.

CREATE TABLE payment_idempotency_key (
    id              UUID         PRIMARY KEY,
    merchant_id     UUID         NOT NULL,
    idempotency_key VARCHAR(255) NOT NULL,
    operation       VARCHAR(64)  NOT NULL,
    request_hash    VARCHAR(64)  NOT NULL,
    response_status INTEGER,
    response_body   TEXT,
    created_at      TIMESTAMPTZ  NOT NULL,
    expires_at      TIMESTAMPTZ  NOT NULL,
    CONSTRAINT uq_payment_idempotency_merchant_key
        UNIQUE (merchant_id, idempotency_key),
    CONSTRAINT ck_payment_idempotency_response_pair CHECK (
        (response_status IS NULL AND response_body IS NULL)
        OR (response_status IS NOT NULL AND response_body IS NOT NULL)
    )
);

CREATE INDEX idx_payment_idempotency_expires_at
    ON payment_idempotency_key (expires_at);
