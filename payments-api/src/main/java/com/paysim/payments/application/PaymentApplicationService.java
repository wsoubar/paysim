package com.paysim.payments.application;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import jakarta.persistence.criteria.Predicate;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import com.paysim.payments.api.CancelPaymentRequest;
import com.paysim.payments.api.CreatePaymentRequest;
import com.paysim.payments.api.PaymentResponse;
import com.paysim.payments.api.ReconcileResponse;
import com.paysim.payments.application.psp.PspGateway;
import com.paysim.payments.application.psp.PspGateway.Outcome;
import com.paysim.payments.application.psp.PspGateway.PspAttempt;
import com.paysim.payments.application.psp.PspGateway.PspAuthorizationCommand;
import com.paysim.payments.application.psp.PspGateway.PspAuthorizationSnapshot;
import com.paysim.payments.application.psp.PspGateway.PspCallResult;
import com.paysim.payments.application.psp.PspGateway.PspCancelCommand;
import com.paysim.payments.application.psp.PspGateway.PspCaptureCommand;
import com.paysim.payments.application.psp.PspGateway.PspLookupResult;
import com.paysim.payments.application.psp.PspGateway.PspStatus;
import com.paysim.payments.domain.Currency;
import com.paysim.payments.domain.Payment;
import com.paysim.payments.domain.PaymentAttempt;
import com.paysim.payments.domain.PaymentAttemptRepository;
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
 * <p>O fluxo que chama o PSP nunca mantém transação de banco aberta: a chave
 * idempotente e o pagamento PENDING são gravados em uma transação curta (tx1),
 * a chamada HTTP acontece fora de transação e o resultado é aplicado em outra
 * transação curta (tx2). Se a tx2 falhar, o pagamento permanece PENDING e pode
 * ser resolvido pela conciliação administrativa.</p>
 */
@Service
public class PaymentApplicationService {

    static final String CREATE_OPERATION = "CREATE_PAYMENT";
    static final String CAPTURE_OPERATION = "CAPTURE_PAYMENT";
    static final String CANCEL_OPERATION = "CANCEL_PAYMENT";
    private static final String AUTHORIZATION_CONSUMER = "payments-authorization";
    private static final String PSP_WEBHOOK_CONSUMER = "payments-psp-webhook";

    private static final int MAX_IDEMPOTENCY_ATTEMPTS = 3;
    private static final long IDEMPOTENCY_POLL_MILLIS = 50;

    private final PaymentRepository paymentRepository;
    private final PaymentStatusHistoryRepository historyRepository;
    private final PaymentAttemptRepository attemptRepository;
    private final IdempotencyStore idempotencyStore;
    private final IdempotencyKeyValidator idempotencyKeyValidator;
    private final RequestHasher requestHasher;
    private final PspGateway pspGateway;
    private final PaymentEventRecorder eventRecorder;
    private final ProcessedPaymentEventStore processedPaymentEventStore;
    private final PspWebhookInboxStore pspWebhookInboxStore;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final TransactionTemplate transactionTemplate;
    private final Duration idempotencyTtl;
    private final Duration idempotencyWait;

    public PaymentApplicationService(
            PaymentRepository paymentRepository,
            PaymentStatusHistoryRepository historyRepository,
            PaymentAttemptRepository attemptRepository,
            IdempotencyStore idempotencyStore,
            IdempotencyKeyValidator idempotencyKeyValidator,
            RequestHasher requestHasher,
            PspGateway pspGateway,
            PaymentEventRecorder eventRecorder,
            ProcessedPaymentEventStore processedPaymentEventStore,
            PspWebhookInboxStore pspWebhookInboxStore,
            ObjectMapper objectMapper,
            Clock clock,
            PlatformTransactionManager transactionManager,
            @Value("${paysim.idempotency.ttl:PT24H}") Duration idempotencyTtl,
            @Value("${paysim.psp.idempotency-wait:PT3S}") Duration idempotencyWait) {
        this.paymentRepository = paymentRepository;
        this.historyRepository = historyRepository;
        this.attemptRepository = attemptRepository;
        this.idempotencyStore = idempotencyStore;
        this.idempotencyKeyValidator = idempotencyKeyValidator;
        this.requestHasher = requestHasher;
        this.pspGateway = pspGateway;
        this.eventRecorder = eventRecorder;
        this.processedPaymentEventStore = processedPaymentEventStore;
        this.pspWebhookInboxStore = pspWebhookInboxStore;
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.idempotencyTtl = idempotencyTtl;
        this.idempotencyWait = idempotencyWait;
    }

    public IdempotentResponse create(
            UUID merchantId, String rawIdempotencyKey, CreatePaymentRequest request) {
        String idempotencyKey = idempotencyKeyValidator.validate(rawIdempotencyKey);
        String requestHash = requestHasher.hash(CREATE_OPERATION, request);

        Reservation reservation = reserveCreate(
                merchantId, idempotencyKey, requestHash, request);
        return reservation.replay();
    }

    /** Processa autorização de pagamento PENDING; a chamada externa ocorre sem tx. */
    public void authorizePending(UUID paymentId) {
        authorizePending(paymentId, null);
    }

    /** Processa uma solicitação idempotente recebida pelo consumidor de autorização. */
    public boolean authorizePending(UUID paymentId, UUID eventId) {
        if (eventId != null && processedPaymentEventStore.exists(
                AUTHORIZATION_CONSUMER, eventId)) {
            return true;
        }
        Payment initial = paymentRepository.findById(paymentId)
                .orElseThrow(() -> paymentNotFound(paymentId));
        if (initial.getStatus() != PaymentStatus.PENDING) {
            if (eventId == null) {
                return true;
            }
            return transactionTemplate.execute(status -> {
                processedPaymentEventStore.markProcessed(AUTHORIZATION_CONSUMER, eventId);
                return true;
            });
        }
        PspAuthorizationCommand command = new PspAuthorizationCommand(
                initial.getId(), initial.getAmountCents(), initial.getCurrency().name(),
                initial.getPaymentToken(), normalize(initial.getDescription()));
        PspCallResult result = pspGateway.authorize(command);
        return transactionTemplate.execute(status -> {
            Payment payment = paymentRepository.findById(paymentId)
                    .orElseThrow(() -> paymentNotFound(paymentId));
            if (payment.getStatus() != PaymentStatus.PENDING) {
                if (eventId != null) {
                    processedPaymentEventStore.markProcessed(
                            AUTHORIZATION_CONSUMER, eventId);
                }
                return true;
            }
            if (payment.getLastPspError() != null
                    && (result.outcome() == Outcome.UNAVAILABLE
                            || result.outcome() == Outcome.REJECTED)) {
                saveAttempts(paymentId, "AUTHORIZE", result.attempts());
                payment.recordPspError(result.errorCode(), clock.instant());
                paymentRepository.save(payment);
                return false;
            }
            applyAuthorizationResult(payment, result);
            paymentRepository.save(payment);
            if (payment.getStatus() == PaymentStatus.PENDING) {
                return false;
            }
            if (eventId != null && !processedPaymentEventStore.markProcessed(
                    AUTHORIZATION_CONSUMER, eventId)) {
                status.setRollbackOnly();
            }
            return true;
        });
    }

    /** Aplica callback autenticado do PSP e deduplica na mesma transação. */
    public boolean applyPspWebhook(UUID eventId, UUID paymentId, String eventType,
            Instant occurredAt, String pspReference, long amountCents, String currency,
            String status, String declineCode, String payload) {
        return transactionTemplate.execute(tx -> {
            // A reserva de event_id ocorre dentro da mesma tx dos efeitos; a
            // constraint primária serializa entregas concorrentes.
            if (!pspWebhookInboxStore.insert(eventId, occurredAt, payload)) {
                return false;
            }
            Payment payment = paymentRepository.findById(paymentId)
                    .orElseThrow(() -> paymentNotFound(paymentId));
            if (payment.getAmountCents() != amountCents
                    || !payment.getCurrency().name().equals(currency)
                    || payment.getPspReference() != null
                            && !payment.getPspReference().equals(pspReference)) {
                throw ApiException.badRequest("invalid_psp_webhook", "PSP webhook does not match payment.");
            }
            PspStatus pspStatus = switch (eventType) {
                case "payment.authorized" -> PspStatus.AUTHORIZED;
                case "payment.declined" -> PspStatus.DECLINED;
                case "payment.captured" -> PspStatus.CAPTURED;
                case "payment.canceled" -> PspStatus.CANCELED;
                default -> throw ApiException.badRequest("invalid_psp_webhook", "Unsupported PSP event.");
            };
            if (!status.equals(pspStatus.name())) {
                throw ApiException.badRequest("invalid_psp_webhook", "PSP event status does not match type.");
            }
            // applySnapshot só altera referência/estado nos estados compatíveis.
            if (payment.getStatus() == PaymentStatus.PENDING
                    || payment.getStatus() == PaymentStatus.AUTHORIZED) {
                applySnapshot(payment, new PspAuthorizationSnapshot(pspReference, pspStatus, declineCode));
                paymentRepository.save(payment);
            }
            return true;
        });
    }

    public IdempotentResponse capture(
            UUID merchantId, UUID paymentId, String rawIdempotencyKey) {
        String idempotencyKey = idempotencyKeyValidator.validate(rawIdempotencyKey);
        String requestHash = requestHasher.hash(
                CAPTURE_OPERATION, Map.of("payment_id", paymentId.toString()));

        Reservation reservation = reserveOperation(
                merchantId, idempotencyKey, CAPTURE_OPERATION, requestHash, paymentId);
        if (reservation.replay() != null) {
            return reservation.replay();
        }

        Payment payment = loadForMerchant(merchantId, paymentId);
        if (payment.getStatus() != PaymentStatus.AUTHORIZED
                || payment.getPspReference() == null) {
            idempotencyStore.release(reservation.reservationId());
            throw invalidTransition(
                    "Only AUTHORIZED payments with a PSP reference can be captured.");
        }

        PspCallResult result;
        try {
            result = pspGateway.capture(
                    new PspCaptureCommand(paymentId, payment.getPspReference()));
        } catch (RuntimeException ex) {
            idempotencyStore.release(reservation.reservationId());
            throw ex;
        }

        OperationResult operationResult = applyWithOptimisticRetry(
                () -> applyCaptureResult(
                        reservation.reservationId(), merchantId, paymentId, result));
        if (operationResult.error() != null) {
            idempotencyStore.release(reservation.reservationId());
            throw operationResult.error();
        }
        return operationResult.response();
    }

    public IdempotentResponse cancel(
            UUID merchantId,
            UUID paymentId,
            String rawIdempotencyKey,
            CancelPaymentRequest request) {
        String idempotencyKey = idempotencyKeyValidator.validate(rawIdempotencyKey);
        String requestHash = requestHasher.hash(
                CANCEL_OPERATION, Map.of("payment_id", paymentId.toString()));
        String reason = request == null ? null : normalize(request.reason());

        Reservation reservation = reserveOperation(
                merchantId, idempotencyKey, CANCEL_OPERATION, requestHash, paymentId);
        if (reservation.replay() != null) {
            return reservation.replay();
        }

        Payment payment = loadForMerchant(merchantId, paymentId);
        PaymentStatus status = payment.getStatus();

        if (status == PaymentStatus.PENDING && payment.getPspReference() == null) {
            idempotencyStore.release(reservation.reservationId());
            throw ApiException.conflict(
                    "authorization_in_progress",
                    "The payment is still awaiting an authorization result. Retry cancellation after it resolves.");
        }

        if (status != PaymentStatus.PENDING && status != PaymentStatus.AUTHORIZED) {
            idempotencyStore.release(reservation.reservationId());
            throw invalidTransition(
                    "Only PENDING or AUTHORIZED payments can be canceled.");
        }
        if (payment.getPspReference() == null) {
            idempotencyStore.release(reservation.reservationId());
            throw invalidTransition(
                    "The payment has no PSP reference to cancel.");
        }

        PspCallResult result;
        try {
            result = pspGateway.cancel(new PspCancelCommand(
                    paymentId,
                    payment.getPspReference(),
                    reason == null ? "canceled_by_merchant" : reason));
        } catch (RuntimeException ex) {
            idempotencyStore.release(reservation.reservationId());
            throw ex;
        }

        OperationResult operationResult = applyWithOptimisticRetry(
                () -> applyCancelResult(
                        reservation.reservationId(),
                        merchantId,
                        paymentId,
                        reason,
                        result));
        if (operationResult.error() != null) {
            idempotencyStore.release(reservation.reservationId());
            throw operationResult.error();
        }
        return operationResult.response();
    }

    public ReconcileResponse reconcile(UUID paymentId) {
        Payment initial = paymentRepository
                .findById(paymentId)
                .orElseThrow(() -> paymentNotFound(paymentId));

        if (initial.getStatus() != PaymentStatus.PENDING
                && initial.getStatus() != PaymentStatus.AUTHORIZED) {
            return new ReconcileResponse(
                    PaymentResponse.from(initial), false, null, "already_resolved");
        }

        // Pagamento AUTHORIZED sem erro pendente já reflete o estado do PSP.
        // Com lastPspError (ex.: captura com resultado desconhecido), é preciso
        // consultar o PSP: ele pode ter capturado apesar do timeout local.
        if (initial.getStatus() == PaymentStatus.AUTHORIZED
                && initial.getPspReference() != null
                && initial.getLastPspError() == null) {
            return new ReconcileResponse(
                    PaymentResponse.from(initial), false, null, "already_resolved");
        }

        long initialVersion = initial.getVersion();
        PspLookupResult lookup = pspGateway.findByReference(paymentId);

        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                return transactionTemplate.execute(status ->
                        applyLookup(paymentId, initialVersion, lookup));
            } catch (OptimisticLockingFailureException ex) {
                if (attempt == 1) {
                    throw ApiException.conflict(
                            "concurrent_modification",
                            "The payment changed during reconciliation. Try again.");
                }
            }
        }
        throw new IllegalStateException("Could not reconcile payment " + paymentId);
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

    // --- criação ---------------------------------------------------------

    private Reservation reserveCreate(
            UUID merchantId,
            String idempotencyKey,
            String requestHash,
            CreatePaymentRequest request) {
        for (int attempt = 0; attempt < MAX_IDEMPOTENCY_ATTEMPTS; attempt++) {
            Instant now = clock.instant();
            Instant expiresAt = now.plus(idempotencyTtl);
            UUID reservationId = UUID.randomUUID();
            UUID paymentId = UUID.randomUUID();

            Reservation outcome = transactionTemplate.execute(status -> {
                if (idempotencyStore.reserve(
                        reservationId,
                        merchantId,
                        idempotencyKey,
                        CREATE_OPERATION,
                        requestHash,
                        paymentId,
                        now,
                        expiresAt)) {
                    Payment payment = createPendingPayment(paymentId, merchantId, request, now);
                    eventRecorder.recordAuthorizationRequested(payment, now);
                    return Reservation.ofResponse(completed(reservationId, payment, 202));
                }

                IdempotencyStore.IdempotencyRow existing = idempotencyStore
                        .lockExisting(merchantId, CREATE_OPERATION, idempotencyKey)
                        .orElse(null);

                if (existing == null) {
                    return Reservation.ofRetry();
                }
                if (!existing.expiresAt().isAfter(now)) {
                    idempotencyStore.takeOver(
                            existing.id(), requestHash, paymentId, now, expiresAt);
                    Payment payment = createPendingPayment(paymentId, merchantId, request, now);
                    eventRecorder.recordAuthorizationRequested(payment, now);
                    return Reservation.ofResponse(completed(existing.id(), payment, 202));
                }
                if (!existing.requestHash().equals(requestHash)) {
                    throw idempotencyConflict();
                }
                if (existing.responseStatus() == null || existing.responseBody() == null) {
                    return Reservation.ofInProgress(existing.id(), existing.resourceId());
                }
                return Reservation.ofResponse(replayOf(existing));
            });

            if (outcome.replay() != null) {
                return outcome;
            }
            if (outcome.retry()) {
                continue;
            }
            if (outcome.inProgress()) {
                IdempotentResponse replay = awaitCompletion(
                        merchantId, CREATE_OPERATION, idempotencyKey);
                if (replay != null) {
                    return Reservation.ofResponse(replay);
                }
                continue;
            }
            return outcome;
        }

        throw new IllegalStateException(
                "Could not resolve the idempotency key after retries");
    }

    private Reservation reserveOperation(
            UUID merchantId,
            String idempotencyKey,
            String operation,
            String requestHash,
            UUID paymentId) {
        for (int attempt = 0; attempt < MAX_IDEMPOTENCY_ATTEMPTS; attempt++) {
            Instant now = clock.instant();
            Instant expiresAt = now.plus(idempotencyTtl);
            UUID reservationId = UUID.randomUUID();

            Reservation outcome = transactionTemplate.execute(status -> {
                if (idempotencyStore.reserve(
                        reservationId,
                        merchantId,
                        idempotencyKey,
                        operation,
                        requestHash,
                        paymentId,
                        now,
                        expiresAt)) {
                    return Reservation.ofCreated(reservationId, paymentId);
                }

                IdempotencyStore.IdempotencyRow existing = idempotencyStore
                        .lockExisting(merchantId, operation, idempotencyKey)
                        .orElse(null);

                if (existing == null) {
                    return Reservation.ofRetry();
                }
                if (!existing.expiresAt().isAfter(now)) {
                    idempotencyStore.takeOver(
                            existing.id(), requestHash, paymentId, now, expiresAt);
                    return Reservation.ofCreated(existing.id(), paymentId);
                }
                if (!existing.requestHash().equals(requestHash)) {
                    throw idempotencyConflict();
                }
                if (existing.responseStatus() == null || existing.responseBody() == null) {
                    return Reservation.ofInProgress(existing.id(), existing.resourceId());
                }
                return Reservation.ofResponse(replayOf(existing));
            });

            if (outcome.replay() != null) {
                return outcome;
            }
            if (outcome.retry()) {
                continue;
            }
            if (outcome.inProgress()) {
                IdempotentResponse replay = awaitCompletion(
                        merchantId, operation, idempotencyKey);
                if (replay != null) {
                    return Reservation.ofResponse(replay);
                }
                continue;
            }
            return outcome;
        }

        throw new IllegalStateException(
                "Could not resolve the idempotency key after retries");
    }

    private Payment createPendingPayment(
            UUID paymentId,
            UUID merchantId,
            CreatePaymentRequest request,
            Instant now) {
        Payment payment = Payment.createWithId(
                paymentId,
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
        return payment;
    }

    private void applyAuthorizationResult(Payment payment, PspCallResult result) {
        Instant now = clock.instant();
        saveAttempts(payment.getId(), "AUTHORIZE", result.attempts());
        switch (result.outcome()) {
            case RESOLVED -> applyAuthorization(payment, result, now);
            case UNAVAILABLE -> {
                payment.recordPspError(result.errorCode(), now);
                transition(payment, PaymentStatus.FAILED, "psp_unavailable", now);
            }
            case REJECTED -> {
                payment.recordPspError(result.errorCode(), now);
                transition(payment, PaymentStatus.FAILED, "psp_rejected", now);
            }
            case UNKNOWN -> payment.recordPspError(result.errorCode(), now);
        }
    }

    private void applyAuthorization(Payment payment, PspCallResult result, Instant now) {
        if (result.status() == PspStatus.AUTHORIZED) {
            payment.assignPspReference(result.pspReference());
            payment.clearPspError();
            transition(payment, PaymentStatus.AUTHORIZED, "psp_authorized", now);
        } else if (result.status() == PspStatus.DECLINED) {
            payment.assignPspReference(result.pspReference());
            payment.assignDeclineCode(result.declineCode());
            payment.clearPspError();
            transition(payment, PaymentStatus.DECLINED, "psp_declined", now);
        } else {
            // O PSP devolveu um estado que não faz sentido para autorização.
            payment.recordPspError("unexpected_psp_status", now);
        }
    }

    // --- captura e cancelamento -----------------------------------------

    private OperationResult applyCaptureResult(
            UUID reservationId,
            UUID merchantId,
            UUID paymentId,
            PspCallResult result) {
        Payment payment = loadForMerchant(merchantId, paymentId);
        Instant now = clock.instant();
        saveAttempts(paymentId, "CAPTURE", result.attempts());

        if (result.outcome() == Outcome.RESOLVED
                && result.status() == PspStatus.CAPTURED) {
            if (payment.getStatus() == PaymentStatus.AUTHORIZED) {
                payment.assignPspReference(result.pspReference());
                payment.clearPspError();
                transition(payment, PaymentStatus.CAPTURED, "psp_captured", now);
            } else if (payment.getStatus() != PaymentStatus.CAPTURED) {
                payment.recordPspError("invalid_local_state", now);
                paymentRepository.save(payment);
                return OperationResult.completed(completed(reservationId, payment, 202));
            }
            paymentRepository.save(payment);
            return OperationResult.completed(completed(reservationId, payment, 200));
        }

        if (result.outcome() == Outcome.REJECTED) {
            payment.recordPspError(result.errorCode(), now);
            paymentRepository.save(payment);
            return OperationResult.failed(ApiException.unprocessable(
                    "psp_rejected",
                    "The PSP rejected the capture: " + safeDetail(result)));
        }

        if (result.outcome() == Outcome.UNAVAILABLE) {
            payment.recordPspError(result.errorCode(), now);
            paymentRepository.save(payment);
            return OperationResult.failed(ApiException.serviceUnavailable(
                    "psp_unavailable",
                    "The PSP is unavailable; the capture was not sent."));
        }

        payment.recordPspError(
                result.outcome() == Outcome.UNKNOWN
                        ? result.errorCode()
                        : "unexpected_psp_status",
                now);
        paymentRepository.save(payment);
        return OperationResult.completed(completed(reservationId, payment, 202));
    }

    private OperationResult applyCancelResult(
            UUID reservationId,
            UUID merchantId,
            UUID paymentId,
            String reason,
            PspCallResult result) {
        Payment payment = loadForMerchant(merchantId, paymentId);
        Instant now = clock.instant();
        saveAttempts(paymentId, "CANCEL", result.attempts());

        if (result.outcome() == Outcome.RESOLVED
                && result.status() == PspStatus.CANCELED) {
            if (payment.getStatus() == PaymentStatus.PENDING
                    || payment.getStatus() == PaymentStatus.AUTHORIZED) {
                payment.assignPspReference(result.pspReference());
                payment.clearPspError();
                transition(payment, PaymentStatus.CANCELED,
                        reason == null ? "psp_canceled" : reason, now);
            } else if (payment.getStatus() != PaymentStatus.CANCELED) {
                payment.recordPspError("invalid_local_state", now);
                paymentRepository.save(payment);
                return OperationResult.completed(completed(reservationId, payment, 202));
            }
            paymentRepository.save(payment);
            return OperationResult.completed(completed(reservationId, payment, 200));
        }

        if (result.outcome() == Outcome.REJECTED) {
            payment.recordPspError(result.errorCode(), now);
            paymentRepository.save(payment);
            return OperationResult.failed(ApiException.unprocessable(
                    "psp_rejected",
                    "The PSP rejected the cancellation: " + safeDetail(result)));
        }

        if (result.outcome() == Outcome.UNAVAILABLE) {
            payment.recordPspError(result.errorCode(), now);
            paymentRepository.save(payment);
            return OperationResult.failed(ApiException.serviceUnavailable(
                    "psp_unavailable",
                    "The PSP is unavailable; the cancellation was not sent."));
        }

        payment.recordPspError(
                result.outcome() == Outcome.UNKNOWN
                        ? result.errorCode()
                        : "unexpected_psp_status",
                now);
        paymentRepository.save(payment);
        return OperationResult.completed(completed(reservationId, payment, 202));
    }

    // --- conciliação -----------------------------------------------------

    private ReconcileResponse applyLookup(
            UUID paymentId, long expectedVersion, PspLookupResult lookup) {
        Payment payment = paymentRepository
                .findById(paymentId)
                .orElseThrow(() -> paymentNotFound(paymentId));

        if (payment.getVersion() != expectedVersion) {
            return new ReconcileResponse(
                    PaymentResponse.from(payment), false, null, "payment_changed_during_lookup");
        }
        if (payment.getStatus() != PaymentStatus.PENDING
                && payment.getStatus() != PaymentStatus.AUTHORIZED) {
            return new ReconcileResponse(
                    PaymentResponse.from(payment), false, null, "already_resolved");
        }

        saveAttempts(paymentId, "LOOKUP", lookup.attempts());

        if (lookup.authorization().isEmpty()) {
            String reason = lookup.errorCode() == null ? "psp_not_found" : lookup.errorCode();
            if (ErrorCodes.PSP_NOT_FOUND.equals(reason)) {
                return new ReconcileResponse(
                        PaymentResponse.from(payment), false, null, "psp_not_found");
            }
            payment.recordPspError(reason, clock.instant());
            paymentRepository.save(payment);
            return new ReconcileResponse(
                    PaymentResponse.from(payment), false, null, reason);
        }

        PspAuthorizationSnapshot snapshot = lookup.authorization().orElseThrow();
        boolean reconciled = applySnapshot(payment, snapshot);
        paymentRepository.save(payment);

        return new ReconcileResponse(
                PaymentResponse.from(payment),
                reconciled,
                snapshot.status().name(),
                reconciled ? "psp_status_applied" : "no_state_change");
    }

    private boolean applySnapshot(Payment payment, PspAuthorizationSnapshot snapshot) {
        Instant now = clock.instant();
        PaymentStatus status = payment.getStatus();

        return switch (snapshot.status()) {
            case AUTHORIZED -> {
                if (status == PaymentStatus.PENDING) {
                    payment.assignPspReference(snapshot.pspReference());
                    payment.clearPspError();
                    transition(payment, PaymentStatus.AUTHORIZED,
                            "reconciled_authorized", now);
                    yield true;
                }
                if (status == PaymentStatus.AUTHORIZED && payment.getPspReference() == null) {
                    // Repara pagamentos AUTHORIZED legados sem criar transição/evento duplicado.
                    payment.assignPspReference(snapshot.pspReference());
                }
                yield false;
            }
            case DECLINED -> {
                if (status == PaymentStatus.PENDING) {
                    payment.assignPspReference(snapshot.pspReference());
                    payment.assignDeclineCode(snapshot.declineCode());
                    payment.clearPspError();
                    transition(payment, PaymentStatus.DECLINED,
                            "reconciled_declined", now);
                    yield true;
                }
                yield false;
            }
            case CAPTURED -> {
                if (status == PaymentStatus.PENDING) {
                    payment.assignPspReference(snapshot.pspReference());
                    payment.clearPspError();
                    transition(payment, PaymentStatus.AUTHORIZED,
                            "reconciled_authorized", now);
                    transition(payment, PaymentStatus.CAPTURED,
                            "reconciled_captured", now);
                    yield true;
                }
                if (status == PaymentStatus.AUTHORIZED) {
                    payment.assignPspReference(snapshot.pspReference());
                    payment.clearPspError();
                    transition(payment, PaymentStatus.CAPTURED,
                            "reconciled_captured", now);
                    yield true;
                }
                yield false;
            }
            case CANCELED -> {
                if (status == PaymentStatus.PENDING || status == PaymentStatus.AUTHORIZED) {
                    payment.assignPspReference(snapshot.pspReference());
                    payment.clearPspError();
                    transition(payment, PaymentStatus.CANCELED,
                            "reconciled_canceled", now);
                    yield true;
                }
                yield false;
            }
        };
    }

    // --- helpers ---------------------------------------------------------

    private OperationResult applyWithOptimisticRetry(
            java.util.function.Supplier<OperationResult> action) {
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                return transactionTemplate.execute(status -> action.get());
            } catch (OptimisticLockingFailureException ex) {
                if (attempt == 1) {
                    throw ApiException.conflict(
                            "concurrent_modification",
                            "The payment changed concurrently. Refresh and try again.");
                }
            }
        }
        throw new IllegalStateException("Could not apply the PSP result");
    }

    private IdempotentResponse completed(
            UUID reservationId, Payment payment, int httpStatus) {
        String body = objectMapper.writeValueAsString(PaymentResponse.from(payment));
        idempotencyStore.complete(reservationId, httpStatus, body);
        return new IdempotentResponse(httpStatus, body, false, payment.getId());
    }

    private void transition(
            Payment payment, PaymentStatus target, String reason, Instant now) {
        PaymentStatus from = payment.getStatus();
        payment.transitionTo(target, now);
        String normalizedReason = normalize(reason);
        historyRepository.save(PaymentStatusHistory.transition(
                payment.getId(), from, target, normalizedReason, now));
        // Na mesma transação da transição e do histórico: commit persiste os
        // três; rollback desfaz os três.
        eventRecorder.recordTransition(payment, from, target, normalizedReason, now);
    }

    private void saveAttempts(UUID paymentId, String operation, List<PspAttempt> attempts) {
        if (attempts == null || attempts.isEmpty()) {
            return;
        }
        List<PaymentAttempt> entities = attempts.stream()
                .map(attempt -> PaymentAttempt.record(
                        paymentId,
                        operation,
                        attempt.attemptNumber(),
                        attempt.outcome(),
                        attempt.pspReference(),
                        attempt.errorCode(),
                        attempt.detail(),
                        attempt.httpStatus(),
                        attempt.startedAt(),
                        attempt.finishedAt()))
                .toList();
        attemptRepository.saveAll(entities);
    }

    private IdempotentResponse awaitCompletion(
            UUID merchantId, String operation, String idempotencyKey) {
        long deadline = System.nanoTime() + idempotencyWait.toNanos();
        while (System.nanoTime() < deadline) {
            Optional<IdempotencyStore.IdempotencyRow> row = idempotencyStore.find(
                    merchantId, operation, idempotencyKey);
            if (row.isEmpty()) {
                return null;
            }
            if (row.get().responseStatus() != null && row.get().responseBody() != null) {
                return replayOf(row.get());
            }
            sleep(IDEMPOTENCY_POLL_MILLIS);
        }

        Optional<IdempotencyStore.IdempotencyRow> row = idempotencyStore.find(
                merchantId, operation, idempotencyKey);
        if (row.isEmpty()) {
            return null;
        }
        if (row.get().responseStatus() != null && row.get().responseBody() != null) {
            return replayOf(row.get());
        }
        throw ApiException.conflict(
                "idempotency_in_progress",
                "Another request with the same Idempotency-Key is still being processed.");
    }

    private static IdempotentResponse replayOf(IdempotencyStore.IdempotencyRow row) {
        return new IdempotentResponse(
                row.responseStatus(), row.responseBody(), true, row.resourceId());
    }

    private void releaseQuietly(UUID reservationId) {
        try {
            idempotencyStore.release(reservationId);
        } catch (RuntimeException ignored) {
            // A liberação é best effort; o TTL ainda expira a reserva.
        }
    }

    private Payment loadForMerchant(UUID merchantId, UUID paymentId) {
        return paymentRepository
                .findByIdAndMerchantId(paymentId, merchantId)
                .orElseThrow(() -> paymentNotFound(paymentId));
    }

    private static String safeDetail(PspCallResult result) {
        return result.detail() == null || result.detail().isBlank()
                ? result.errorCode() == null ? "unknown error" : result.errorCode()
                : result.detail();
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for idempotency", ex);
        }
    }

    private static String normalize(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static ApiException idempotencyConflict() {
        return ApiException.unprocessable(
                "idempotency_conflict",
                "Idempotency-Key was already used with a different request body.");
    }

    private static ApiException invalidTransition(String detail) {
        return ApiException.conflict("invalid_transition", detail);
    }

    private static ApiException paymentNotFound(UUID paymentId) {
        return ApiException.notFound(
                "payment_not_found", "Payment " + paymentId + " was not found.");
    }

    private record Reservation(
            UUID reservationId,
            UUID paymentId,
            IdempotentResponse replay,
            boolean inProgress,
            boolean retry) {

        static Reservation ofCreated(UUID reservationId, UUID paymentId) {
            return new Reservation(reservationId, paymentId, null, false, false);
        }

        static Reservation ofResponse(IdempotentResponse replay) {
            return new Reservation(null, replay.paymentId(), replay, false, false);
        }

        static Reservation ofInProgress(UUID reservationId, UUID paymentId) {
            return new Reservation(reservationId, paymentId, null, true, false);
        }

        static Reservation ofRetry() {
            return new Reservation(null, null, null, false, true);
        }
    }

    private record OperationResult(IdempotentResponse response, ApiException error) {

        static OperationResult completed(IdempotentResponse response) {
            return new OperationResult(response, null);
        }

        static OperationResult failed(ApiException error) {
            return new OperationResult(null, error);
        }
    }

    private static final class ErrorCodes {
        private static final String PSP_NOT_FOUND = "not_found";

        private ErrorCodes() {}
    }
}
