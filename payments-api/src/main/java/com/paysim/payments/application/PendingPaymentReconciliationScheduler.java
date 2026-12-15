package com.paysim.payments.application;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.paysim.payments.domain.Payment;
import com.paysim.payments.domain.PaymentRepository;
import com.paysim.payments.domain.PaymentStatus;

/** Reconciliation sweep for old PENDING payments; each PSP lookup remains outside a DB transaction. */
@Component
public class PendingPaymentReconciliationScheduler {

    private static final Logger log =
            LoggerFactory.getLogger(PendingPaymentReconciliationScheduler.class);

    private final PaymentRepository paymentRepository;
    private final PaymentApplicationService paymentApplicationService;
    private final Clock clock;
    private final Duration minimumAge;
    private final int batchSize;
    private final boolean enabled;

    public PendingPaymentReconciliationScheduler(
            PaymentRepository paymentRepository,
            PaymentApplicationService paymentApplicationService,
            Clock clock,
            @Value("${paysim.payments.reconciliation.minimum-age:PT5M}") Duration minimumAge,
            @Value("${paysim.payments.reconciliation.batch-size:100}") int batchSize,
            @Value("${paysim.payments.reconciliation.enabled:true}") boolean enabled) {
        if (minimumAge.isNegative() || minimumAge.isZero()) {
            throw new IllegalArgumentException("reconciliation minimum-age must be positive");
        }
        if (batchSize < 1) {
            throw new IllegalArgumentException("reconciliation batch-size must be positive");
        }
        this.paymentRepository = paymentRepository;
        this.paymentApplicationService = paymentApplicationService;
        this.clock = clock;
        this.minimumAge = minimumAge;
        this.batchSize = batchSize;
        this.enabled = enabled;
    }

    @Scheduled(fixedDelayString = "${paysim.payments.reconciliation.poll-delay-ms:30000}")
    public int scheduledScan() {
        return enabled ? scanOnce() : 0;
    }

    /** Runs one complete, bounded-memory pass and is exposed for deterministic integration tests. */
    public int scanOnce() {
        Instant cutoff = clock.instant().minus(minimumAge);
        PageRequest page = PageRequest.of(0, batchSize);
        List<Payment> candidates = paymentRepository
                .findByStatusAndCreatedAtBeforeOrderByCreatedAtAscIdAsc(
                        PaymentStatus.PENDING, cutoff, page);
        Instant cursorCreatedAt = null;
        UUID cursorId = null;
        int scanned = 0;

        while (!candidates.isEmpty()) {
            for (Payment candidate : candidates) {
                try {
                    paymentApplicationService.reconcile(candidate.getId());
                } catch (RuntimeException ex) {
                    // Uma falha operacional em um pagamento não bloqueia os seguintes.
                    log.warn("Scheduled reconciliation failed for payment {}", candidate.getId(), ex);
                }
                scanned++;
            }

            Payment last = candidates.getLast();
            cursorCreatedAt = last.getCreatedAt();
            cursorId = last.getId();
            candidates = paymentRepository.findAfterReconciliationCursor(
                    PaymentStatus.PENDING, cutoff, cursorCreatedAt, cursorId, page);
        }
        return scanned;
    }
}
