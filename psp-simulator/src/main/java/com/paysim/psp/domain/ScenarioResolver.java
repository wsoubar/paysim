package com.paysim.psp.domain;

import java.util.Locale;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Resolve o cenário de uma autorização.
 *
 * <p>O token mágico vence o valor mágico. Se ambos forem mágicos e
 * divergirem, o token vence e um aviso é registrado.</p>
 */
public final class ScenarioResolver {

    private static final Logger log = LoggerFactory.getLogger(ScenarioResolver.class);

    private ScenarioResolver() {
    }

    public static Scenario resolve(long amountCents, String paymentToken) {
        Scenario byToken = byToken(paymentToken);
        Scenario byAmount = byAmount(amountCents);

        if (byToken != null && byAmount != null && byToken != byAmount) {
            log.warn("Token scenario {} wins over amount scenario {} for token {} amount {}",
                    byToken, byAmount, paymentToken, amountCents);
        }
        if (byToken != null) {
            return byToken;
        }
        return byAmount == null ? Scenario.APPROVED : byAmount;
    }

    static Scenario byToken(String token) {
        if (token == null) {
            return null;
        }
        return switch (token.toLowerCase(Locale.ROOT)) {
            case "tok_declined_0002" -> Scenario.DECLINED;
            case "tok_timeout" -> Scenario.TIMEOUT;
            case "tok_timeout_lost" -> Scenario.TIMEOUT_LOST;
            case "tok_error_500" -> Scenario.ERROR_500_ALWAYS;
            case "tok_approved" -> Scenario.APPROVED;
            case "tok_delayed_webhook" -> Scenario.DELAYED_WEBHOOK;
            case "tok_duplicate_webhook" -> Scenario.DUPLICATE_WEBHOOK;
            default -> null;
        };
    }

    static Scenario byAmount(long amountCents) {
        int suffix = (int) Math.floorMod(amountCents, 100);
        return switch (suffix) {
            case 0 -> Scenario.APPROVED;
            case 5 -> Scenario.DECLINED;
            case 51 -> Scenario.TIMEOUT;
            case 52 -> Scenario.INTERMITTENT_ERROR;
            case 77 -> Scenario.RESERVED_FOR_PHASE_3;
            default -> null;
        };
    }
}
