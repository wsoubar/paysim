package com.paysim.payments.domain;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * Registro append-only de uma tentativa de chamada ao PSP.
 *
 * <p>Não guarda payloads do PSP nem dados sensíveis: apenas operação, número da
 * tentativa, resultado classificado e códigos de erro.</p>
 */
@Entity
@Table(name = "payment_attempt")
public class PaymentAttempt {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "payment_id", nullable = false)
    private UUID paymentId;

    @Column(nullable = false, length = 16)
    private String operation;

    @Column(name = "attempt_number", nullable = false)
    private int attemptNumber;

    @Column(nullable = false, length = 32)
    private String outcome;

    @Column(name = "psp_reference", length = 64)
    private String pspReference;

    @Column(name = "error_code", length = 64)
    private String errorCode;

    @Column(length = 512)
    private String detail;

    @Column(name = "http_status")
    private Integer httpStatus;

    @Column(name = "started_at", nullable = false)
    private Instant startedAt;

    @Column(name = "finished_at", nullable = false)
    private Instant finishedAt;

    protected PaymentAttempt() {
        // JPA
    }

    private PaymentAttempt(
            UUID paymentId,
            String operation,
            int attemptNumber,
            String outcome,
            String pspReference,
            String errorCode,
            String detail,
            Integer httpStatus,
            Instant startedAt,
            Instant finishedAt) {
        this.paymentId = Objects.requireNonNull(paymentId, "paymentId");
        this.operation = Objects.requireNonNull(operation, "operation");
        this.attemptNumber = attemptNumber;
        this.outcome = Objects.requireNonNull(outcome, "outcome");
        this.pspReference = pspReference;
        this.errorCode = errorCode;
        this.detail = truncate(detail);
        this.httpStatus = httpStatus;
        this.startedAt = Objects.requireNonNull(startedAt, "startedAt");
        this.finishedAt = Objects.requireNonNull(finishedAt, "finishedAt");
    }

    public static PaymentAttempt record(
            UUID paymentId,
            String operation,
            int attemptNumber,
            String outcome,
            String pspReference,
            String errorCode,
            String detail,
            Integer httpStatus,
            Instant startedAt,
            Instant finishedAt) {
        return new PaymentAttempt(
                paymentId,
                operation,
                attemptNumber,
                outcome,
                pspReference,
                errorCode,
                detail,
                httpStatus,
                startedAt,
                finishedAt);
    }

    private static String truncate(String value) {
        if (value == null || value.length() <= 512) {
            return value;
        }
        return value.substring(0, 512);
    }

    public Long getId() {
        return id;
    }

    public UUID getPaymentId() {
        return paymentId;
    }

    public String getOperation() {
        return operation;
    }

    public int getAttemptNumber() {
        return attemptNumber;
    }

    public String getOutcome() {
        return outcome;
    }

    public String getPspReference() {
        return pspReference;
    }

    public String getErrorCode() {
        return errorCode;
    }

    public String getDetail() {
        return detail;
    }

    public Integer getHttpStatus() {
        return httpStatus;
    }

    public Instant getStartedAt() {
        return startedAt;
    }

    public Instant getFinishedAt() {
        return finishedAt;
    }
}
