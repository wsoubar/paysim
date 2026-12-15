package com.paysim.payments.infrastructure.kafka;

import java.time.Duration;

import org.apache.kafka.common.TopicPartition;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.ExponentialBackOffWithMaxRetries;

/** Retry limitado e DLT para o consumidor de comandos de autorização. */
@Configuration(proxyBeanMethods = false)
public class PaymentAuthorizationErrorHandlerConfiguration {

    @Bean
    DeadLetterPublishingRecoverer authorizationDeadLetterRecoverer(
            KafkaTemplate<String, String> kafkaTemplate,
            @Value("${paysim.kafka.authorization.dlt-send-timeout:PT5S}") Duration sendTimeout) {
        DeadLetterPublishingRecoverer recoverer = new DeadLetterPublishingRecoverer(
                kafkaTemplate,
                (record, exception) -> new TopicPartition(
                        PaymentKafkaTopicsConfiguration.AUTHORIZATION_REQUESTS_DLT_TOPIC,
                        record.partition()));
        recoverer.setFailIfSendResultIsError(true);
        recoverer.setWaitForSendResultTimeout(sendTimeout);
        return recoverer;
    }

    @Bean
    DefaultErrorHandler authorizationRequestErrorHandler(
            DeadLetterPublishingRecoverer authorizationDeadLetterRecoverer,
            @Value("${paysim.kafka.authorization.retry.max-retries:2}") int maxRetries,
            @Value("${paysim.kafka.authorization.retry.initial-interval-ms:100}") long initialIntervalMs,
            @Value("${paysim.kafka.authorization.retry.max-interval-ms:1000}") long maxIntervalMs) {
        ExponentialBackOffWithMaxRetries backOff =
                new ExponentialBackOffWithMaxRetries(maxRetries);
        backOff.setInitialInterval(initialIntervalMs);
        backOff.setMultiplier(2.0);
        backOff.setMaxInterval(maxIntervalMs);

        DefaultErrorHandler handler = new DefaultErrorHandler(
                authorizationDeadLetterRecoverer, backOff);
        handler.addNotRetryableExceptions(InvalidAuthorizationRequestException.class);
        // O offset só é confirmado quando o listener termina ou a DLT confirma.
        handler.setAckAfterHandle(true);
        return handler;
    }
}
