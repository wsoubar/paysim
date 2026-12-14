package com.paysim.psp.api;

import java.time.Instant;

public record PspRequestLog(
        long sequence,
        String method,
        String path,
        String operation,
        String idempotencyKey,
        String reference,
        String pspReference,
        int status,
        String scenario,
        Instant receivedAt) {
}
