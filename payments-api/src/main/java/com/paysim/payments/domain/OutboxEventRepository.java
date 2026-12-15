package com.paysim.payments.domain;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * Persistência do outbox de pagamentos. A escrita participa da transação
 * ambiente aberta pelo serviço de aplicação (mesma transação da transição
 * efetiva); a leitura para publicação é responsabilidade do relay (1.3).
 */
public interface OutboxEventRepository extends JpaRepository<OutboxEvent, Long> {

    /**
     * Cabeças elegíveis ao claim do relay: o evento não publicado mais
     * antigo de cada agregado, sem claim válido. Um evento posterior nunca
     * é elegível enquanto um anterior do mesmo agregado estiver não
     * publicado — `FOR UPDATE SKIP LOCKED` apenas pula linhas travadas por
     * outra transação; quem garante a ordem por pagamento é esta
     * elegibilidade de cabeça + a chave `payment_id` no broker. Deve ser
     * chamado dentro de uma transação, que também faz o {@link #claim}.
     */
    @Query(value = """
            SELECT o.id
            FROM outbox_event o
            WHERE o.published_at IS NULL
              AND (o.claimed_at IS NULL OR o.claimed_at < :leaseCutoff)
              AND NOT EXISTS (
                  SELECT 1
                  FROM outbox_event earlier
                  WHERE earlier.aggregate_type = o.aggregate_type
                    AND earlier.aggregate_id = o.aggregate_id
                    AND earlier.id < o.id
                    AND earlier.published_at IS NULL
              )
            ORDER BY o.id ASC
            LIMIT :limit
            FOR UPDATE SKIP LOCKED
            """, nativeQuery = true)
    List<Long> findEligibleHeadIdsForUpdate(
            @Param("leaseCutoff") Instant leaseCutoff, @Param("limit") int limit);

    @Modifying
    @Query("UPDATE OutboxEvent e SET e.claimedAt = :now, e.claimToken = :token "
            + "WHERE e.id IN :ids AND e.publishedAt IS NULL")
    int claim(
            @Param("ids") Collection<Long> ids,
            @Param("token") UUID token,
            @Param("now") Instant now);

    List<OutboxEvent> findByClaimTokenAndPublishedAtIsNullOrderByIdAsc(UUID claimToken);

    /**
     * Marca um evento como publicado somente se o claim ainda é nosso.
     * Retorna 0 quando outro relay reivindicou/publicou antes (o ACK já
     * aconteceu; duplicata é aceita no modelo at-least-once).
     */
    @Modifying
    @Query("UPDATE OutboxEvent e SET e.publishedAt = :now, e.claimedAt = NULL, "
            + "e.claimToken = NULL, e.attempts = e.attempts + 1, e.lastError = NULL "
            + "WHERE e.id = :id AND e.claimToken = :token AND e.publishedAt IS NULL")
    int markPublished(
            @Param("id") Long id, @Param("token") UUID token, @Param("now") Instant now);

    /**
     * Registra a falha da tentativa, limpa o claim e mantém o evento
     * elegível para a próxima rodada do relay.
     */
    @Modifying
    @Query("UPDATE OutboxEvent e SET e.attempts = e.attempts + 1, e.lastError = :error, "
            + "e.claimedAt = NULL, e.claimToken = NULL "
            + "WHERE e.id = :id AND e.claimToken = :token AND e.publishedAt IS NULL")
    int recordFailure(
            @Param("id") Long id, @Param("token") UUID token, @Param("error") String error);
}
