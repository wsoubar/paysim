package com.paysim.payments.application;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import jakarta.persistence.criteria.Predicate;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.paysim.payments.api.CreatePaymentRequest;
import com.paysim.payments.api.PaymentResponse;
import com.paysim.payments.domain.Currency;
import com.paysim.payments.domain.Payment;
import com.paysim.payments.domain.PaymentMethod;
import com.paysim.payments.domain.PaymentRepository;
import com.paysim.payments.domain.PaymentStatus;
import com.paysim.payments.domain.PaymentStatusHistory;
import com.paysim.payments.domain.PaymentStatusHistoryRepository;
import com.paysim.shared.error.ApiException;

import tools.jackson.databind.ObjectMapper;

/**
 * Casos de uso de pagamento.
 *
 * <p>A criação idempotente reserva a chave, cria o pagamento, grava o
 * histórico e armazena a resposta na mesma transação. Uma falha em qualquer
 * etapa desfaz a reserva, permitindo que o retry com a mesma chave funcione.</p>
 */
@Service
public class PaymentApplicationService {

    static final String CREATE_OPERATION = "CREATE_PAYMENT";
    private static final int MAX_IDEMPOTENCY_ATTEMPTS = 3;

    private final PaymentRepository paymentRepository;
    private final PaymentStatusHistoryRepository historyRepository;
    private final IdempotencyStore idempotencyStore;
    private final IdempotencyKeyValidator idempotencyKeyValidator;
    private final RequestHasher requestHasher;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final Duration idempotencyTtl;

    public PaymentApplicationService(
            PaymentRepository paymentRepository,
            PaymentStatusHistoryRepository historyRepository,
            IdempotencyStore idempotencyStore,
            IdempotencyKeyValidator idempotencyKeyValidator,
            RequestHasher requestHasher,
            ObjectMapper objectMapper,
            Clock clock,
            @Value("${paysim.idempotency.ttl:PT24H}") Duration idempotencyTtl) {
        this.paymentRepository = paymentRepository;
        this.historyRepository = historyRepository;
        this.idempotencyStore = idempotencyStore;
        this.idempotencyKeyValidator = idempotencyKeyValidator;
        this.requestHasher = requestHasher;
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.idempotencyTtl = idempotencyTtl;
    }

    @Transactional
    public IdempotentResponse create(
            UUID merchantId, String rawIdempotencyKey, CreatePaymentRequest request) {
        String idempotencyKey = idempotencyKeyValidator.validate(rawIdempotencyKey);
        String requestHash = requestHasher.hash(CREATE_OPERATION, request);

        for (int attempt = 0; attempt < MAX_IDEMPOTENCY_ATTEMPTS; attempt++) {
            Instant now = clock.instant();
            Instant expiresAt = now.plus(idempotencyTtl);

            UUID reservationId = UUID.randomUUID();
            boolean reserved = idempotencyStore.reserve(
                    reservationId,
                    merchantId,
                    idempotencyKey,
                    CREATE_OPERATION,
                    requestHash,
                    now,
                    expiresAt);

            if (reserved) {
                return createPaymentAndComplete(
                        reservationId, merchantId, request, now);
            }

            IdempotencyStore.IdempotencyRow existing = idempotencyStore
                    .lockExisting(merchantId, idempotencyKey)
                    .orElse(null);

            if (existing == null) {
                // A transação dona da reserva abortou entre o INSERT e o SELECT.
                continue;
            }

            if (!existing.expiresAt().isAfter(now)) {
                // Reserva expirada: assumimos a chave sob o lock da linha.
                idempotencyStore.takeOver(
                        existing.id(), CREATE_OPERATION, requestHash, now, expiresAt);
                return createPaymentAndComplete(
                        existing.id(), merchantId, request, now);
            }

            if (!existing.requestHash().equals(requestHash)) {
                throw ApiException.unprocessable(
                        "idempotency_conflict",
                        "Idempotency-Key was already used with a different request body.");
            }

            if (existing.responseStatus() == null || existing.responseBody() == null) {
                throw new IllegalStateException(
                        "Idempotency reservation was committed without a stored response");
            }

            return new IdempotentResponse(
                    existing.responseStatus(), existing.responseBody(), true, null);
        }

        throw new IllegalStateException("Could not resolve idempotency key after retries");
    }

    private IdempotentResponse createPaymentAndComplete(
            UUID reservationId,
            UUID merchantId,
            CreatePaymentRequest request,
            Instant now) {
        Payment payment = Payment.create(
                merchantId,
                request.amountCents(),
                Currency.valueOf(request.currency()),
                PaymentMethod.valueOf(request.method()),
                request.paymentToken(),
                normalize(request.description()),
                request.metadata(),
                now);

        paymentRepository.save(payment);
        historyRepository.save(PaymentStatusHistory.creation(payment.getId(), now));

        String body = objectMapper.writeValueAsString(PaymentResponse.from(payment));
        idempotencyStore.complete(reservationId, 201, body);

        return new IdempotentResponse(201, body, false, payment.getId());
    }

    @Transactional(readOnly = true)
    public PaymentResponse get(UUID merchantId, UUID paymentId) {
        return paymentRepository
                .findByIdAndMerchantId(paymentId, merchantId)
                .map(PaymentResponse::from)
                .orElseThrow(() -> paymentNotFound(paymentId));
    }

    @Transactional(readOnly = true)
    public Page<PaymentResponse> list(
            UUID merchantId,
            PaymentStatus status,
            Instant from,
            Instant to,
            int page,
            int size) {
        Specification<Payment> specification = (root, query, criteriaBuilder) -> {
            List<Predicate> predicates = new ArrayList<>();
            predicates.add(criteriaBuilder.equal(root.get("merchantId"), merchantId));
            if (status != null) {
                predicates.add(criteriaBuilder.equal(root.get("status"), status));
            }
            if (from != null) {
                predicates.add(criteriaBuilder.greaterThanOrEqualTo(root.get("createdAt"), from));
            }
            if (to != null) {
                predicates.add(criteriaBuilder.lessThan(root.get("createdAt"), to));
            }
            return criteriaBuilder.and(predicates.toArray(Predicate[]::new));
        };

        PageRequest pageRequest = PageRequest.of(
                page,
                size,
                Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("id")));

        return paymentRepository.findAll(specification, pageRequest).map(PaymentResponse::from);
    }

    @Transactional
    public PaymentResponse transition(UUID paymentId, String targetStatus, String reason) {
        Payment payment = paymentRepository
                .findById(paymentId)
                .orElseThrow(() -> paymentNotFound(paymentId));

        PaymentStatus target = parseStatus(targetStatus);
        PaymentStatus from = payment.getStatus();
        Instant now = clock.instant();

        payment.transitionTo(target, now);
        historyRepository.save(PaymentStatusHistory.transition(
                payment.getId(), from, target, normalize(reason), now));

        return PaymentResponse.from(payment);
    }

    private static PaymentStatus parseStatus(String value) {
        try {
            return PaymentStatus.valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (RuntimeException ex) {
            throw ApiException.badRequest(
                    "invalid_status", "Unknown payment status: " + value + ".");
        }
    }

    private static String normalize(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static ApiException paymentNotFound(UUID paymentId) {
        return ApiException.notFound(
                "payment_not_found", "Payment " + paymentId + " was not found.");
    }
}
