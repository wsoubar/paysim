package com.paysim.psp.domain;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ScenarioResolverTest {

    @Test
    void resolvesAmountSuffixes() {
        assertThat(ScenarioResolver.resolve(1000, "tok_abc")).isEqualTo(Scenario.APPROVED);
        assertThat(ScenarioResolver.resolve(1005, "tok_abc")).isEqualTo(Scenario.DECLINED);
        assertThat(ScenarioResolver.resolve(1051, "tok_abc")).isEqualTo(Scenario.TIMEOUT);
        assertThat(ScenarioResolver.resolve(1052, "tok_abc"))
                .isEqualTo(Scenario.INTERMITTENT_ERROR);
        assertThat(ScenarioResolver.resolve(1077, "tok_abc"))
                .isEqualTo(Scenario.RESERVED_FOR_PHASE_3);
        assertThat(ScenarioResolver.resolve(1234, "tok_abc")).isEqualTo(Scenario.APPROVED);
    }

    @Test
    void resolvesSpecialTokens() {
        assertThat(ScenarioResolver.resolve(1000, "tok_declined_0002"))
                .isEqualTo(Scenario.DECLINED);
        assertThat(ScenarioResolver.resolve(1000, "tok_timeout")).isEqualTo(Scenario.TIMEOUT);
        assertThat(ScenarioResolver.resolve(1000, "tok_timeout_lost"))
                .isEqualTo(Scenario.TIMEOUT_LOST);
        assertThat(ScenarioResolver.resolve(1000, "tok_error_500"))
                .isEqualTo(Scenario.ERROR_500_ALWAYS);
        assertThat(ScenarioResolver.resolve(1000, "tok_delayed_webhook"))
                .isEqualTo(Scenario.DELAYED_WEBHOOK);
        assertThat(ScenarioResolver.resolve(1000, "tok_duplicate_webhook"))
                .isEqualTo(Scenario.DUPLICATE_WEBHOOK);
    }

    @Test
    void tokenWinsOverAmount() {
        assertThat(ScenarioResolver.resolve(1051, "tok_declined_0002"))
                .isEqualTo(Scenario.DECLINED);
        assertThat(ScenarioResolver.resolve(1000, "tok_timeout")).isEqualTo(Scenario.TIMEOUT);
    }
}
