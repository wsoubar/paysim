package com.paysim.payments.domain;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * Registro append-only de cada mudança de estado do pagamento.
 *
 * <p>A criação também é registrada, com {@code fromStatus} nulo e
 * {@code toStatus = PENDING}.</p>
 */
@Entity
@Table(name = "payment_status_history")
public class PaymentStatusHistory {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "payment_id", nullable = false)
    private UUID paymentId;

    @Enumerated(EnumType.STRING)
    @Column(name = "from_status", length = 16)
    private PaymentStatus fromStatus;

    @Enumerated(EnumType.STRING)
    @Column(name = "to_status", nullable = false, length = 16)
    private PaymentStatus toStatus;

    @Column(length = 255)
    private String reason;

    @Column(name = "occurred_at", nullable = false)
    private Instant occurredAt;

    protected PaymentStatusHistory() {
        // JPA
    }

    private PaymentStatusHistory(
            UUID paymentId,
            PaymentStatus fromStatus,
            PaymentStatus toStatus,
            String reason,
            Instant occurredAt) {
        this.paymentId = Objects.requireNonNull(paymentId, "paymentId");
        this.fromStatus = fromStatus;
        this.toStatus = Objects.requireNonNull(toStatus, "toStatus");
        this.reason = reason;
        this.occurredAt = Objects.requireNonNull(occurredAt, "occurredAt");
    }

    public static PaymentStatusHistory creation(UUID paymentId, Instant occurredAt) {
        return new PaymentStatusHistory(
                paymentId, null, PaymentStatus.PENDING, "payment_created", occurredAt);
    }

    public static PaymentStatusHistory transition(
            UUID paymentId,
            PaymentStatus fromStatus,
            PaymentStatus toStatus,
            String reason,
            Instant occurredAt) {
        return new PaymentStatusHistory(paymentId, fromStatus, toStatus, reason, occurredAt);
    }

    public Long getId() {
        return id;
    }

    public UUID getPaymentId() {
        return paymentId;
    }

    public PaymentStatus getFromStatus() {
        return fromStatus;
    }

    public PaymentStatus getToStatus() {
        return toStatus;
    }

    public String getReason() {
        return reason;
    }

    public Instant getOccurredAt() {
        return occurredAt;
    }
}
