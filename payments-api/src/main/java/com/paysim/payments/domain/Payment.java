package com.paysim.payments.domain;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * Pagamento de um comerciante.
 *
 * <p>O {@code merchant_id} é uma referência lógica, sem FK, para preservar a
 * independência física entre os módulos (ADR-0003 e ADR-0008). O valor é
 * sempre inteiro em centavos e a mudança de estado passa exclusivamente por
 * {@link #transitionTo(PaymentStatus, Instant)}.</p>
 */
@Entity
@Table(name = "payment")
public class Payment {

    @Id
    private UUID id;

    @Column(name = "merchant_id", nullable = false)
    private UUID merchantId;

    @Column(name = "amount_cents", nullable = false)
    private long amountCents;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 3)
    private Currency currency;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private PaymentMethod method;

    @Column(name = "payment_token", nullable = false, length = 64)
    private String paymentToken;

    @Column(length = 255)
    private String description;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private PaymentStatus status;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(columnDefinition = "jsonb")
    private Map<String, Object> metadata;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Column(name = "psp_reference", length = 64)
    private String pspReference;

    @Column(name = "decline_code", length = 64)
    private String declineCode;

    @Column(name = "last_psp_error", length = 64)
    private String lastPspError;

    @Version
    @Column(nullable = false)
    private long version;

    protected Payment() {
        // JPA
    }

    public static Payment create(
            UUID merchantId,
            long amountCents,
            Currency currency,
            PaymentMethod method,
            String paymentToken,
            String description,
            Map<String, Object> metadata,
            Instant now) {
        return createWithId(
                UUID.randomUUID(),
                merchantId,
                amountCents,
                currency,
                method,
                paymentToken,
                description,
                metadata,
                now);
    }

    public static Payment createWithId(
            UUID id,
            UUID merchantId,
            long amountCents,
            Currency currency,
            PaymentMethod method,
            String paymentToken,
            String description,
            Map<String, Object> metadata,
            Instant now) {
        Payment payment = new Payment();
        payment.id = Objects.requireNonNull(id, "id");
        payment.merchantId = Objects.requireNonNull(merchantId, "merchantId");
        payment.amountCents = amountCents;
        payment.currency = Objects.requireNonNull(currency, "currency");
        payment.method = Objects.requireNonNull(method, "method");
        payment.paymentToken = Objects.requireNonNull(paymentToken, "paymentToken");
        payment.description = description;
        payment.status = PaymentStatus.PENDING;
        payment.metadata = metadata == null ? null : new LinkedHashMap<>(metadata);
        payment.createdAt = Objects.requireNonNull(now, "now");
        payment.updatedAt = now;
        return payment;
    }

    /**
     * Único caminho para mudar o estado. Transição inválida não altera nada.
     */
    public void transitionTo(PaymentStatus target, Instant now) {
        if (!status.canTransitionTo(target)) {
            throw new InvalidPaymentTransitionException(status, target);
        }
        this.status = target;
        this.updatedAt = Objects.requireNonNull(now, "now");
    }

    /**
     * Guarda a referência externa do PSP. Não altera o estado por si só.
     */
    public void assignPspReference(String pspReference) {
        this.pspReference = pspReference;
    }

    public void assignDeclineCode(String declineCode) {
        this.declineCode = declineCode;
    }

    /**
     * Registra o último erro de integração sem mudar o estado. Usado quando o
     * resultado é desconhecido e o pagamento permanece aguardando conciliação.
     */
    public void recordPspError(String code, Instant now) {
        this.lastPspError = code;
        this.updatedAt = Objects.requireNonNull(now, "now");
    }

    public void clearPspError() {
        this.lastPspError = null;
    }

    public UUID getId() {
        return id;
    }

    public UUID getMerchantId() {
        return merchantId;
    }

    public long getAmountCents() {
        return amountCents;
    }

    public Currency getCurrency() {
        return currency;
    }

    public PaymentMethod getMethod() {
        return method;
    }

    public String getPaymentToken() {
        return paymentToken;
    }

    public String getDescription() {
        return description;
    }

    public PaymentStatus getStatus() {
        return status;
    }

    public Map<String, Object> getMetadata() {
        return metadata == null
                ? null
                : Collections.unmodifiableMap(new LinkedHashMap<>(metadata));
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public String getPspReference() {
        return pspReference;
    }

    public String getDeclineCode() {
        return declineCode;
    }

    public String getLastPspError() {
        return lastPspError;
    }

    public long getVersion() {
        return version;
    }
}
