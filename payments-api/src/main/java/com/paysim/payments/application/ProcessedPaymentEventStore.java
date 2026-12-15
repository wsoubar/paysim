package com.paysim.payments.application;

import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Persiste a deduplicação de eventos processados pelo módulo de pagamentos. */
@Repository
public class ProcessedPaymentEventStore {

    private final JdbcTemplate jdbcTemplate;

    public ProcessedPaymentEventStore(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public boolean exists(String consumer, UUID eventId) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM payment_processed_event WHERE consumer = ? AND event_id = ?",
                Integer.class, consumer, eventId);
        return count != null && count > 0;
    }

    /** Insere na transação corrente; não abre nem delimita transação própria. */
    public boolean markProcessed(String consumer, UUID eventId) {
        int inserted = jdbcTemplate.update("""
                INSERT INTO payment_processed_event (consumer, event_id)
                VALUES (?, ?)
                ON CONFLICT (consumer, event_id) DO NOTHING
                """, consumer, eventId);
        return inserted == 1;
    }
}
