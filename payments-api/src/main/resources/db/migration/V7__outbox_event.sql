-- Fase 3A (1.1): transactional outbox.
--
-- Cada evento de resultado de pagamento é gravado na mesma transação da
-- transição efetiva (criação autorizada/recusada/falha, captura,
-- cancelamento e conciliação). Se a transação desfaz, o evento desfaz junto;
-- se ela comita, o evento fica durável para o relay publicar (1.3).
-- published_at só é definido após a confirmação do broker; id é sequencial
-- para preservar a ordem de gravação, e event_id é a identidade estável no
-- envelope versionado. Referências são lógicas, sem FK entre módulos.

CREATE TABLE outbox_event (
    id               BIGSERIAL    PRIMARY KEY,
    event_id         UUID         NOT NULL,
    aggregate_type   VARCHAR(32)  NOT NULL,
    aggregate_id     UUID         NOT NULL,
    event_type       VARCHAR(64)  NOT NULL,
    envelope_version INTEGER      NOT NULL,
    payload          JSONB        NOT NULL,
    created_at       TIMESTAMPTZ  NOT NULL,
    published_at     TIMESTAMPTZ,
    attempts         INTEGER      NOT NULL DEFAULT 0,
    last_error       VARCHAR(512),
    CONSTRAINT uq_outbox_event_event_id UNIQUE (event_id),
    CONSTRAINT ck_outbox_event_envelope_version CHECK (envelope_version > 0),
    CONSTRAINT ck_outbox_event_attempts CHECK (attempts >= 0)
);

CREATE INDEX idx_outbox_event_unpublished
    ON outbox_event (id)
    WHERE published_at IS NULL;

CREATE INDEX idx_outbox_event_aggregate
    ON outbox_event (aggregate_id, id);
