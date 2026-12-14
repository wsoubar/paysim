package com.paysim.payments.infrastructure.psp;

import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.nio.channels.UnresolvedAddressException;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import com.paysim.payments.application.psp.PspGateway.PspAuthorizationCommand;
import com.paysim.payments.application.psp.PspGateway.PspCancelCommand;
import com.paysim.payments.application.psp.PspGateway.PspCaptureCommand;

/**
 * Cliente HTTP isolado do PSP. Nenhum DTO deste pacote vaza para o domínio.
 */
@Component
class PspApiClient {

    private final RestClient restClient;

    PspApiClient(RestClient pspRestClient) {
        this.restClient = pspRestClient;
    }

    PspApiResponse authorize(PspAuthorizationCommand command) {
        PspAuthorizationApiRequest body = new PspAuthorizationApiRequest(
                command.amountCents(),
                command.currency(),
                command.paymentToken(),
                command.paymentId().toString(),
                command.description());
        return execute(() -> restClient.post()
                .uri("/psp/v1/authorizations")
                .header("Idempotency-Key", command.pspIdempotencyKey())
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .body(PspApiResponse.class));
    }

    PspApiResponse capture(PspCaptureCommand command) {
        return execute(() -> restClient.post()
                .uri("/psp/v1/authorizations/{pspReference}/captures", command.pspReference())
                .header("Idempotency-Key", command.pspIdempotencyKey())
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of())
                .retrieve()
                .body(PspApiResponse.class));
    }

    PspApiResponse cancel(PspCancelCommand command) {
        return execute(() -> restClient.post()
                .uri("/psp/v1/authorizations/{pspReference}/cancellations", command.pspReference())
                .header("Idempotency-Key", command.pspIdempotencyKey())
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of())
                .retrieve()
                .body(PspApiResponse.class));
    }

    Optional<PspApiResponse> findByReference(UUID paymentId) {
        try {
            return Optional.ofNullable(execute(() -> restClient.get()
                    .uri("/psp/v1/authorizations/by-reference/{reference}", paymentId.toString())
                    .retrieve()
                    .body(PspApiResponse.class)));
        } catch (PspClientException ex) {
            if (ex.status() == 404) {
                return Optional.empty();
            }
            throw ex;
        }
    }

    private PspApiResponse execute(Supplier<PspApiResponse> call) {
        try {
            PspApiResponse response = call.get();
            if (response == null || response.pspReference() == null) {
                throw new PspProtocolException("PSP returned an empty response");
            }
            return response;
        } catch (RestClientResponseException ex) {
            int status = ex.getStatusCode().value();
            if (status >= 500) {
                throw new PspServerException(status, "PSP responded with HTTP " + status);
            }
            if (status >= 400) {
                throw new PspClientException(
                        status, "psp_http_" + status, "PSP rejected the request with HTTP " + status);
            }
            throw new PspProtocolException("Unexpected PSP HTTP status " + status, ex);
        } catch (ResourceAccessException ex) {
            throw translateTransport(ex);
        } catch (RestClientException ex) {
            throw new PspProtocolException("Could not decode the PSP response", ex);
        }
    }

    private static PspTransportException translateTransport(ResourceAccessException ex) {
        Throwable cause = ex.getCause() == null ? ex : ex.getCause();
        if (hasCause(cause, HttpConnectTimeoutException.class)
                || hasCause(cause, ConnectException.class)
                || hasCause(cause, UnknownHostException.class)
                || hasCause(cause, NoRouteToHostException.class)
                || hasCause(cause, UnresolvedAddressException.class)) {
            return new PspTransportException(
                    "psp_unavailable", "PSP is unreachable", true, ex);
        }
        if (hasCause(cause, HttpTimeoutException.class)
                || hasCause(cause, SocketTimeoutException.class)
                || hasCause(cause, TimeoutException.class)) {
            return new PspTransportException(
                    "psp_timeout", "PSP did not respond before the read timeout", false, ex);
        }
        return new PspTransportException(
                "psp_io_error", "I/O failure while calling the PSP", false, ex);
    }

    private static boolean hasCause(Throwable throwable, Class<? extends Throwable> type) {
        Throwable current = throwable;
        while (current != null) {
            if (type.isInstance(current)) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }
}
