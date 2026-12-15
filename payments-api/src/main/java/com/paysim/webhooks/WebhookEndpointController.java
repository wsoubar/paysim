package com.paysim.webhooks;

import java.net.URI;
import java.time.Clock;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.security.SecureRandom;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.beans.factory.annotation.Value;

import com.paysim.merchants.api.MerchantPrincipal;
import com.paysim.shared.error.ApiException;

@RestController
@RequestMapping("/v1/webhook-endpoints")
public class WebhookEndpointController {
    private static final Set<String> ALLOWED_EVENTS = Set.of(
            "payment.authorized", "payment.declined", "payment.failed",
            "payment.captured", "payment.canceled");
    private static final Set<String> ENDPOINT_PROFILES = Set.of("local", "dev", "test");
    private static final Set<String> LOCAL_PROFILES = Set.of("local", "test");

    private final WebhookEndpointRepository repository;
    private final WebhookSecretCipher cipher;
    private final Environment environment;
    private final Clock clock;
    private final String devAllowedHost;
    private final SecureRandom random = new SecureRandom();

    public WebhookEndpointController(
            WebhookEndpointRepository repository,
            WebhookSecretCipher cipher,
            Environment environment,
            Clock clock,
            @Value("${paysim.webhooks.dev-allowed-host:}") String devAllowedHost) {
        this.repository = repository;
        this.cipher = cipher;
        this.environment = environment;
        this.clock = clock;
        this.devAllowedHost = devAllowedHost;
    }

    @PostMapping
    public ResponseEntity<Created> create(
            @Valid @RequestBody CreateRequest body, HttpServletRequest request) {
        if (!environment.acceptsProfiles(Profiles.of(ENDPOINT_PROFILES.toArray(String[]::new)))) {
            throw ApiException.serviceUnavailable(
                    "webhooks_disabled",
                    "Webhook endpoints are disabled until public SSRF protections are configured.");
        }

        URI uri = parseUri(body.url());
        validateUrl(uri);
        if (!ALLOWED_EVENTS.containsAll(body.events())) {
            throw ApiException.badRequest("invalid_webhook_events", "Unsupported webhook event type.");
        }

        MerchantPrincipal merchant = (MerchantPrincipal) request.getAttribute(
                MerchantPrincipal.REQUEST_ATTRIBUTE);
        byte[] secretBytes = new byte[32];
        random.nextBytes(secretBytes);
        String secret = "whsec_" + Base64.getUrlEncoder().withoutPadding().encodeToString(secretBytes);

        WebhookSecretCipher.Encrypted encrypted;
        try {
            encrypted = cipher.encrypt(secret);
        } catch (WebhookEncryptionConfigurationException exception) {
            throw ApiException.serviceUnavailable(
                    "webhook_encryption_unavailable", exception.getMessage());
        }

        UUID id = UUID.randomUUID();
        var createdAt = clock.instant();
        repository.save(new WebhookEndpoint(
                id, merchant.merchantId(), uri.toString(), body.events(),
                encrypted.ciphertext(), encrypted.nonce(), createdAt));
        return ResponseEntity.created(URI.create("/v1/webhook-endpoints/" + id))
                .body(new Created(id, uri.toString(), body.events(), secret, createdAt));
    }

    @GetMapping
    public List<Summary> list(HttpServletRequest request) {
        MerchantPrincipal merchant = (MerchantPrincipal) request.getAttribute(
                MerchantPrincipal.REQUEST_ATTRIBUTE);
        return repository.findAllByMerchantIdOrderByCreatedAt(merchant.merchantId()).stream()
                .map(endpoint -> new Summary(
                        endpoint.getId(), endpoint.getUrl(), endpoint.getSubscribedEvents(),
                        endpoint.isActive(), endpoint.getCreatedAt()))
                .toList();
    }

    private URI parseUri(String rawUrl) {
        try {
            return URI.create(rawUrl.trim());
        } catch (IllegalArgumentException exception) {
            throw ApiException.badRequest("invalid_webhook_url", "Webhook URL is invalid.");
        }
    }

    private void validateUrl(URI uri) {
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase();
        String host = uri.getHost();
        boolean localHost = host != null && Set.of("localhost", "127.0.0.1", "::1")
                .contains(host.toLowerCase());
        boolean localProfile = environment.acceptsProfiles(Profiles.of(LOCAL_PROFILES.toArray(String[]::new)));
        boolean devProfile = environment.acceptsProfiles(Profiles.of("dev"));
        boolean configuredDevHost = devAllowedHost != null && !devAllowedHost.isBlank()
                && normalizeHost(host).equals(normalizeHost(devAllowedHost));
        boolean allowedHost = localProfile ? localHost
                : devProfile && (localHost || configuredDevHost);
        if (!Set.of("http", "https").contains(scheme) || host == null
                || uri.getUserInfo() != null || !allowedHost) {
            throw ApiException.badRequest(
                    "invalid_webhook_url",
                    "Webhook URL host is not allowed for this profile; local/test accept loopback, dev accepts loopback or paysim.webhooks.dev-allowed-host.");
        }
    }

    private String normalizeHost(String host) {
        if (host == null) return "";
        String normalized = host.toLowerCase();
        if (normalized.startsWith("[") && normalized.endsWith("]")) {
            normalized = normalized.substring(1, normalized.length() - 1);
        }
        return normalized.endsWith(".") ? normalized.substring(0, normalized.length() - 1) : normalized;
    }

    public record CreateRequest(
            @NotBlank @Size(max = 2048) String url,
            @NotEmpty Set<@NotBlank String> events) { }

    public record Created(UUID id, String url, Set<String> events, String secret, java.time.Instant createdAt) { }

    public record Summary(UUID id, String url, Set<String> events, boolean active, java.time.Instant createdAt) { }
}
