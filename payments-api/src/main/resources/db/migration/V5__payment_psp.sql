-- Fase 2: integração síncrona com o PSP.
--
-- O pagamento guarda a referência devolvida pelo PSP, o código de recusa e o
-- último erro de integração. Cada tentativa de chamada ao PSP é registrada em
-- payment_attempt, que é append-only e serve de trilha de auditoria/diagnóstico.
-- Não há FK entre payment_attempt e payment pelo mesmo motivo de
-- payment_status_history: o módulo é dono das duas tabelas.

ALTER TABLE payment
    ADD COLUMN psp_reference  VARCHAR(64),
    ADD COLUMN decline_code   VARCHAR(64),
    ADD COLUMN last_psp_error VARCHAR(64);

CREATE TABLE payment_attempt (
    id             BIGSERIAL    PRIMARY KEY,
    payment_id     UUID         NOT NULL,
    operation      VARCHAR(16)  NOT NULL,
    attempt_number INTEGER      NOT NULL,
    outcome        VARCHAR(32)  NOT NULL,
    psp_reference  VARCHAR(64),
    error_code     VARCHAR(64),
    detail         VARCHAR(512),
    http_status    INTEGER,
    started_at     TIMESTAMPTZ  NOT NULL,
    finished_at    TIMESTAMPTZ  NOT NULL,
    CONSTRAINT ck_payment_attempt_operation CHECK (
        operation IN ('AUTHORIZE', 'CAPTURE', 'CANCEL', 'LOOKUP')
    ),
    CONSTRAINT ck_payment_attempt_number CHECK (attempt_number > 0)
);

CREATE INDEX idx_payment_attempt_payment
    ON payment_attempt (payment_id, id);
