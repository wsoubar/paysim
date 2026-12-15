-- Fase 3A (1.3): claim do relay do outbox.
--
-- claimed_at/claim_token formam um lease por lote: a transação de claim
-- seleciona com FOR UPDATE SKIP LOCKED e grava o lease; a publicação ao
-- broker acontece fora dessa transação. Se o relay cair entre publicar e
-- marcar published_at, o evento permanece não publicado e volta a ficar
-- elegível quando o lease expira (claimed_at anterior ao corte), sendo
-- republicado — duplicata aceita no modelo at-least-once; consumidores
-- deduplicam por event_id.

ALTER TABLE outbox_event ADD COLUMN claimed_at  TIMESTAMPTZ;
ALTER TABLE outbox_event ADD COLUMN claim_token UUID;

CREATE INDEX idx_outbox_event_unpublished_head
    ON outbox_event (aggregate_type, aggregate_id, id)
    WHERE published_at IS NULL;
