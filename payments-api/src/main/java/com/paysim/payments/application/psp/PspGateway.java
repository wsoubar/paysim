package com.paysim.payments.application.psp;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Porta de saída para o provedor externo.
 *
 * <p>O domínio e a aplicação não conhecem o contrato HTTP do PSP. O adaptador
 * traduz DTOs do PSP para estes tipos e classifica o resultado em resolvido,
 * desconhecido, rejeitado ou indisponível.</p>
 */
public interface PspGateway {

    PspCallResult authorize(PspAuthorizationCommand command);

    PspCallResult capture(PspCaptureCommand command);

    PspCallResult cancel(PspCancelCommand command);

    PspLookupResult findByReference(UUID paymentId);

    enum PspStatus {
        AUTHORIZED,
        DECLINED,
        CAPTURED,
        CANCELED;

        public static Optional<PspStatus> from(String value) {
            if (value == null) {
                return Optional.empty();
            }
            for (PspStatus status : values()) {
                if (status.name().equalsIgnoreCase(value.trim())) {
                    return Optional.of(status);
                }
            }
            return Optional.empty();
        }
    }

    enum Outcome {
        RESOLVED,
        UNKNOWN,
        REJECTED,
        UNAVAILABLE
    }

    record PspAuthorizationCommand(
            UUID paymentId,
            long amountCents,
            String currency,
            String paymentToken,
            String description) {

        public String pspIdempotencyKey() {
            return "auth-" + paymentId;
        }
    }

    record PspCaptureCommand(UUID paymentId, String pspReference) {

        public String pspIdempotencyKey() {
            return "capture-" + paymentId;
        }
    }

    record PspCancelCommand(UUID paymentId, String pspReference, String reason) {

        public String pspIdempotencyKey() {
            return "cancel-" + paymentId;
        }
    }

    record PspAttempt(
            int attemptNumber,
            String outcome,
            String pspReference,
            String errorCode,
            String detail,
            Integer httpStatus,
            Instant startedAt,
            Instant finishedAt) {
    }

    record PspCallResult(
            Outcome outcome,
            PspStatus status,
            String pspReference,
            String declineCode,
            String errorCode,
            String detail,
            List<PspAttempt> attempts) {

        public static PspCallResult resolved(
                PspStatus status,
                String pspReference,
                String declineCode,
                List<PspAttempt> attempts) {
            return new PspCallResult(
                    Outcome.RESOLVED, status, pspReference, declineCode, null, null, attempts);
        }

        public static PspCallResult unknown(
                String errorCode, String detail, List<PspAttempt> attempts) {
            return new PspCallResult(
                    Outcome.UNKNOWN, null, null, null, errorCode, detail, attempts);
        }

        public static PspCallResult rejected(
                String errorCode, String detail, List<PspAttempt> attempts) {
            return new PspCallResult(
                    Outcome.REJECTED, null, null, null, errorCode, detail, attempts);
        }

        public static PspCallResult unavailable(
                String errorCode, String detail, List<PspAttempt> attempts) {
            return new PspCallResult(
                    Outcome.UNAVAILABLE, null, null, null, errorCode, detail, attempts);
        }
    }

    record PspAuthorizationSnapshot(
            String pspReference,
            PspStatus status,
            String declineCode) {
    }

    record PspLookupResult(
            Optional<PspAuthorizationSnapshot> authorization,
            String errorCode,
            List<PspAttempt> attempts) {

        public static PspLookupResult found(
                PspAuthorizationSnapshot snapshot, List<PspAttempt> attempts) {
            return new PspLookupResult(Optional.of(snapshot), null, attempts);
        }

        public static PspLookupResult missing(List<PspAttempt> attempts) {
            return new PspLookupResult(Optional.empty(), "not_found", attempts);
        }

        public static PspLookupResult unavailable(
                String errorCode, List<PspAttempt> attempts) {
            return new PspLookupResult(Optional.empty(), errorCode, attempts);
        }
    }
}
