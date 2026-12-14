-- Fase 1: comerciantes e credenciais de integração.
--
-- Apenas o hash SHA-256 da API key é persistido. A chave em texto puro é
-- devolvida uma única vez no momento da criação do comerciante.

CREATE TABLE merchant (
    id           UUID         PRIMARY KEY,
    name         VARCHAR(120) NOT NULL,
    api_key_hash VARCHAR(64)  NOT NULL,
    active       BOOLEAN      NOT NULL DEFAULT TRUE,
    created_at   TIMESTAMPTZ  NOT NULL
);

CREATE UNIQUE INDEX uq_merchant_api_key_hash ON merchant (api_key_hash);
