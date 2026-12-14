package com.paysim.payments.infrastructure.psp;

import java.net.http.HttpClient;

import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.core.IntervalFunction;
import io.github.resilience4j.micrometer.tagged.TaggedCircuitBreakerMetrics;
import io.github.resilience4j.micrometer.tagged.TaggedRetryMetrics;
import io.github.resilience4j.retry.RetryConfig;
import io.github.resilience4j.retry.RetryRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/**
 * Cliente HTTP e políticas de resiliência do PSP.
 *
 * <p>O Retry fica por fora do CircuitBreaker: cada tentativa consulta o
 * circuit breaker e conta nas métricas. {@code CallNotPermittedException} não
 * é retentada.</p>
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(PspProperties.class)
public class PspClientConfiguration {

    static final String INSTANCE_NAME = "psp";

    @Bean
    RestClient pspRestClient(PspProperties properties) {
        HttpClient httpClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(properties.connectTimeout())
                .build();
        JdkClientHttpRequestFactory requestFactory =
                new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(properties.readTimeout());

        return RestClient.builder()
                .baseUrl(properties.baseUrl())
                .requestFactory(requestFactory)
                .build();
    }

    @Bean
    CircuitBreakerRegistry pspCircuitBreakerRegistry(PspProperties properties) {
        PspProperties.CircuitBreaker config = properties.circuitBreaker();
        CircuitBreakerConfig circuitBreakerConfig = CircuitBreakerConfig.custom()
                .slidingWindowType(CircuitBreakerConfig.SlidingWindowType.COUNT_BASED)
                .slidingWindowSize(config.slidingWindowSize())
                .minimumNumberOfCalls(config.minimumNumberOfCalls())
                .failureRateThreshold(config.failureRateThreshold())
                .waitDurationInOpenState(config.waitDurationInOpenState())
                .permittedNumberOfCallsInHalfOpenState(
                        config.permittedNumberOfCallsInHalfOpenState())
                .recordException(PspClientConfiguration::isInfrastructureFailure)
                .build();
        return CircuitBreakerRegistry.of(circuitBreakerConfig);
    }

    @Bean
    RetryRegistry pspRetryRegistry(PspProperties properties) {
        PspProperties.Retry retry = properties.retry();
        RetryConfig retryConfig = RetryConfig.custom()
                .maxAttempts(retry.maxAttempts())
                .intervalFunction(IntervalFunction.ofExponentialRandomBackoff(
                        retry.initialBackoff(),
                        2.0,
                        retry.jitter(),
                        retry.maxBackoff()))
                .retryExceptions(
                        PspTransportException.class,
                        PspServerException.class)
                .ignoreExceptions(
                        io.github.resilience4j.circuitbreaker.CallNotPermittedException.class,
                        PspClientException.class,
                        PspProtocolException.class)
                .build();
        return RetryRegistry.of(retryConfig);
    }

    @Bean
    MeterBinder pspResilienceMetrics(
            CircuitBreakerRegistry circuitBreakerRegistry,
            RetryRegistry retryRegistry) {
        return meterRegistry -> {
            TaggedCircuitBreakerMetrics
                    .ofCircuitBreakerRegistry(circuitBreakerRegistry)
                    .bindTo(meterRegistry);
            TaggedRetryMetrics
                    .ofRetryRegistry(retryRegistry)
                    .bindTo(meterRegistry);
        };
    }

    static boolean isInfrastructureFailure(Throwable throwable) {
        return throwable instanceof PspTransportException
                || throwable instanceof PspServerException
                || throwable instanceof PspProtocolException;
    }
}
