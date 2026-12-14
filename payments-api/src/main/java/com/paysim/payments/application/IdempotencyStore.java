package com.paysim.payments.application;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Persistência da idempotência com SQL explícito.
 *
 * <p>A garantia de exclusividade vem da constraint única
 * {@code (merchant_id, operation, idempotency_key)}. A reserva usa
 * {@code INSERT ... ON CONFLICT DO NOTHING}; a leitura de uma reserva
 * existente usa {@code SELECT ... FOR UPDATE} para esperar a transação
 * vencedora terminar.</p>
 */
@Repository
public class IdempotencyStore {

    private static final String INSERT_RESERVATION = """
            INSERT INTO payment_idempotency_key
                (id, merchant_id, idempotency_key, operation, request_hash,
                 resource_id, response_status, response_body, created_at, expires_at)
            VALUES (?, ?, ?, ?, ?, ?, NULL, NULL, ?, ?)
            ON CONFLICT (merchant_id, operation, idempotency_key) DO NOTHING
            """;

    private static final String SELECT_COLUMNS = """
            SELECT id, request_hash, resource_id, response_status, response_body,
                   expires_at
            FROM payment_idempotency_key
            WHERE merchant_id = ? AND operation = ? AND idempotency_key = ?
            """;

    private static final String SELECT_FOR_UPDATE = SELECT_COLUMNS + " FOR UPDATE";

    private static final String TAKE_OVER = """
            UPDATE payment_idempotency_key
            SET request_hash = ?, resource_id = ?, response_status = NULL,
                response_body = NULL, created_at = ?, expires_at = ?
            WHERE id = ?
            """;

    private static final String COMPLETE = """
            UPDATE payment_idempotency_key
            SET response_status = ?, response_body = ?
            WHERE id = ?
            """;

    private static final String RELEASE =
            "DELETE FROM payment_idempotency_key WHERE id = ?";

    private final JdbcTemplate jdbcTemplate;

    public IdempotencyStore(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * Tenta reservar a chave. Retorna {@code true} apenas para a transação que
     * inseriu a linha; chamadas concorrentes retornam {@code false}.
     */
    public boolean reserve(
            UUID id,
            UUID merchantId,
            String idempotencyKey,
            String operation,
            String requestHash,
            UUID resourceId,
            Instant now,
            Instant expiresAt) {
        int inserted = jdbcTemplate.update(
                INSERT_RESERVATION,
                id,
                merchantId,
                idempotencyKey,
                operation,
                requestHash,
                resourceId,
                Timestamp.from(now),
                Timestamp.from(expiresAt));
        return inserted == 1;
    }

    public Optional<IdempotencyRow> lockExisting(
            UUID merchantId, String operation, String idempotencyKey) {
        List<IdempotencyRow> rows = jdbcTemplate.query(
                SELECT_FOR_UPDATE,
                (rs, rowNum) -> map(rs),
                merchantId,
                operation,
                idempotencyKey);
        return rows.stream().findFirst();
    }

    public Optional<IdempotencyRow> find(
            UUID merchantId, String operation, String idempotencyKey) {
        List<IdempotencyRow> rows = jdbcTemplate.query(
                SELECT_COLUMNS,
                (rs, rowNum) -> map(rs),
                merchantId,
                operation,
                idempotencyKey);
        return rows.stream().findFirst();
    }

    /**
     * Assume uma reserva expirada. Deve ser chamado com a linha já bloqueada
     * por {@link #lockExisting(UUID, String, String)} na mesma transação.
     */
    public void takeOver(
            UUID id,
            String requestHash,
            UUID resourceId,
            Instant now,
            Instant expiresAt) {
        jdbcTemplate.update(
                TAKE_OVER,
                requestHash,
                resourceId,
                Timestamp.from(now),
                Timestamp.from(expiresAt),
                id);
    }

    public void complete(UUID id, int responseStatus, String responseBody) {
        jdbcTemplate.update(COMPLETE, responseStatus, responseBody, id);
    }

    /**
     * Libera uma reserva cujo resultado não será cacheado (erro de negócio,
     * indisponibilidade ou falha inesperada), permitindo um novo retry.
     */
    public void release(UUID id) {
        jdbcTemplate.update(RELEASE, id);
    }

    private static IdempotencyRow map(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new IdempotencyRow(
                rs.getObject("id", UUID.class),
                rs.getString("request_hash"),
                rs.getObject("resource_id", UUID.class),
                rs.getObject("response_status", Integer.class),
                rs.getString("response_body"),
                rs.getTimestamp("expires_at").toInstant());
    }

    public record IdempotencyRow(
            UUID id,
            String requestHash,
            UUID resourceId,
            Integer responseStatus,
            String responseBody,
            Instant expiresAt) {}
}
