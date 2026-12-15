package com.paysim.payments.domain;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * Linha do transactional outbox de pagamentos.
 *
 * <p>Gravada na mesma transação da transição efetiva que a originou: se a
 * transação desfaz, o evento desfaz junto. {@code published_at} só é
 * definido pelo relay depois da confirmação do broker (etapa 1.3); até lá a
 * linha permanece pendente.</p>
 */
@Entity
@Table(name = "outbox_event")
public class OutboxEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "event_id", nullable = false, unique = true)
    private UUID eventId;

    @Column(name = "aggregate_type", nullable = false, length = 32)
    private String aggregateType;

    @Column(name = "aggregate_id", nullable = false)
    private UUID aggregateId;

    @Column(name = "event_type", nullable = false, length = 64)
    private String eventType;

    @Column(name = "envelope_version", nullable = false)
    private int envelopeVersion;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(columnDefinition = "jsonb", nullable = false)
    private Map<String, Object> payload;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "published_at")
    private Instant publishedAt;

    @Column(nullable = false)
    private int attempts;

    @Column(name = "last_error", length = 512)
    private String lastError;

    @Column(name = "claimed_at")
    private Instant claimedAt;

    @Column(name = "claim_token")
    private UUID claimToken;

    protected OutboxEvent() {
        // JPA
    }

    public static OutboxEvent pending(
            UUID eventId,
            String aggregateType,
            UUID aggregateId,
            String eventType,
            int envelopeVersion,
            Map<String, Object> payload,
            Instant createdAt) {
        OutboxEvent event = new OutboxEvent();
        event.eventId = Objects.requireNonNull(eventId, "eventId");
        event.aggregateType = Objects.requireNonNull(aggregateType, "aggregateType");
        event.aggregateId = Objects.requireNonNull(aggregateId, "aggregateId");
        event.eventType = Objects.requireNonNull(eventType, "eventType");
        event.envelopeVersion = envelopeVersion;
        event.payload = payload == null ? null : new LinkedHashMap<>(payload);
        event.createdAt = Objects.requireNonNull(createdAt, "createdAt");
        event.attempts = 0;
        return event;
    }

    public Long getId() {
        return id;
    }

    public UUID getEventId() {
        return eventId;
    }

    public String getAggregateType() {
        return aggregateType;
    }

    public UUID getAggregateId() {
        return aggregateId;
    }

    public String getEventType() {
        return eventType;
    }

    public int getEnvelopeVersion() {
        return envelopeVersion;
    }

    public Map<String, Object> getPayload() {
        return payload == null
                ? null
                : new LinkedHashMap<>(payload);
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getPublishedAt() {
        return publishedAt;
    }

    public int getAttempts() {
        return attempts;
    }

    public String getLastError() {
        return lastError;
    }

    public Instant getClaimedAt() {
        return claimedAt;
    }

    public UUID getClaimToken() {
        return claimToken;
    }
}
