package com.paysim.payments.infrastructure.kafka;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.paysim.payments.application.OutboxRelay;

/**
 * Disparo periódico do relay do outbox. Desligado no perfil de teste, onde
 * os testes chamam o relay manualmente contra um broker real.
 */
@Component
@ConditionalOnProperty(
        name = "paysim.outbox.relay.enabled", havingValue = "true", matchIfMissing = true)
public class OutboxRelayScheduler {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelayScheduler.class);

    private static final int MAX_BATCHES_PER_TICK = 1000;

    private final OutboxRelay relay;

    public OutboxRelayScheduler(OutboxRelay relay) {
        this.relay = relay;
    }

    @Scheduled(fixedDelayString = "${paysim.outbox.relay.poll-delay-ms:1000}")
    void tick() {
        try {
            for (int batch = 0; batch < MAX_BATCHES_PER_TICK; batch++) {
                if (relay.publishBatch() == 0) {
                    break;
                }
            }
        } catch (RuntimeException ex) {
            // O lote falhou antes/depois de publicar: os eventos continuam
            // elegíveis (claim expira ou foi limpo na falha) na próxima rodada.
            log.warn("Outbox relay tick failed; pending events remain eligible", ex);
        }
    }
}
