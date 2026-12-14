package com.paysim.payments.application;

import java.time.Instant;
import java.util.UUID;

/**
 * Resultado de uma criação idempotente: status HTTP, corpo JSON (armazenado ou
 * recém-gerado), se houve replay e o pagamento associado.
 */
public record IdempotentResponse(int status, String body, boolean replayed, UUID paymentId) {}
