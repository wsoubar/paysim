package com.paysim.shared.config;

import java.time.Clock;
import java.time.Duration;

import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Relógio único da aplicação.
 *
 * <p>Todo código de produção deve obter o tempo via {@link Clock} injetado,
 * nunca por {@code Instant.now()} direto. Isso permite controlar o tempo em
 * testes de expiração de idempotência.</p>
 *
 * <p>O relógio é truncado em microssegundos porque o PostgreSQL armazena
 * {@code timestamptz} com precisão de microssegundos. Sem o truncamento, o
 * corpo armazenado para replay idempotente poderia conter nanossegundos que
 * nunca voltariam em uma leitura posterior do banco.</p>
 */
@Configuration(proxyBeanMethods = false)
public class ClockConfiguration {

    private static final Duration MICROSECOND = Duration.ofNanos(1_000);

    @Bean
    @ConditionalOnMissingBean
    Clock clock() {
        return Clock.tick(Clock.systemUTC(), MICROSECOND);
    }
}
