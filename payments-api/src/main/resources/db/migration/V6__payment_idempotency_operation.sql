-- Fase 2: idempotência por operação.
--
-- A mesma Idempotency-Key do cliente pode ser reutilizada em operações
-- diferentes (criação, captura, cancelamento). A unicidade passa a incluir a
-- operação e a linha guarda o recurso afetado (payment_id).

ALTER TABLE payment_idempotency_key
    DROP CONSTRAINT uq_payment_idempotency_merchant_key;

ALTER TABLE payment_idempotency_key
    ADD COLUMN resource_id UUID;

ALTER TABLE payment_idempotency_key
    ADD CONSTRAINT uq_payment_idempotency_merchant_operation_key
        UNIQUE (merchant_id, operation, idempotency_key);

CREATE INDEX idx_payment_idempotency_resource
    ON payment_idempotency_key (resource_id);
