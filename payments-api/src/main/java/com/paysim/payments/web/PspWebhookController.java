package com.paysim.payments.web;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import com.paysim.shared.error.ApiException;

import com.paysim.payments.application.PspWebhookService;

/** Recebe notificações assinadas do PSP. */
@RestController
@RequestMapping("/v1/webhooks/psp")
public class PspWebhookController {
    private final PspWebhookService service;
    private final Clock clock;
    private final String secret;

    public PspWebhookController(PspWebhookService service, Clock clock,
            @Value("${paysim.psp.webhook-secret:}") String secret) {
        this.service = service;
        this.clock = clock;
        this.secret = secret;
    }

    @PostMapping
    public ResponseEntity<Void> receive(@RequestBody byte[] rawBody,
            @RequestHeader("X-PSP-Timestamp") long timestamp,
            @RequestHeader("X-PSP-Signature") String signature) {
        long now = clock.instant().getEpochSecond();
        if (secret.isBlank() || timestamp < now - 300 || timestamp > now + 300
                || !validSignature(timestamp, rawBody, signature)) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "invalid_webhook_signature",
                    "Invalid webhook signature or timestamp.");
        }
        service.accept(rawBody);
        return ResponseEntity.ok().build();
    }

    private boolean validSignature(long timestamp, byte[] body, String supplied) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            mac.update((timestamp + ".").getBytes(StandardCharsets.UTF_8));
            byte[] expected = mac.doFinal(body);
            String value = supplied.startsWith("v1=") ? supplied.substring(3) : "";
            return MessageDigest.isEqual(expected, HexFormat.of().parseHex(value));
        } catch (Exception ex) {
            return false;
        }
    }
}
