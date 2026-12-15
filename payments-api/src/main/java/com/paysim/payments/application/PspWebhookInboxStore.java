package com.paysim.payments.application;

import java.time.Instant;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Inbox durável para deduplicar entregas do PSP. Usa a transação do chamador. */
@Repository
public class PspWebhookInboxStore {

    private final JdbcTemplate jdbcTemplate;

    public PspWebhookInboxStore(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public boolean insert(UUID eventId, Instant occurredAt, String payload) {
        return jdbcTemplate.update("""
                INSERT INTO payment_psp_webhook_inbox (event_id, occurred_at, payload)
                VALUES (?, ?, CAST(? AS jsonb))
                ON CONFLICT (event_id) DO NOTHING
                """, eventId, java.sql.Timestamp.from(occurredAt), payload) == 1;
    }
}
