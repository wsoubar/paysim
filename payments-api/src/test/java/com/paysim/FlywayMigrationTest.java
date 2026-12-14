package com.paysim;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class FlywayMigrationTest extends AbstractIntegrationTest {

    @Test
    void baselineMigrationWasAppliedSuccessfully() {
        assertApplied("1");
    }

    @ParameterizedTest
    @ValueSource(strings = {"2", "3", "4", "5", "6"})
    void phaseOneMigrationsWereAppliedSuccessfully(String version) {
        assertApplied(version);
    }

    @Test
    void phaseOneTablesExist() {
        Integer tables = jdbcTemplate.queryForObject(
                "select count(*) from information_schema.tables "
                        + "where table_schema = 'public' "
                        + "and table_name in ('merchant', 'payment', "
                        + "'payment_status_history', 'payment_idempotency_key', 'payment_attempt')",
                Integer.class);

        assertThat(tables).isEqualTo(5);
    }

    @Test
    void noMigrationFailed() {
        Integer failed = jdbcTemplate.queryForObject(
                "select count(*) from flyway_schema_history where success = false",
                Integer.class);

        assertThat(failed).isZero();
    }

    private void assertApplied(String version) {
        Integer applied = jdbcTemplate.queryForObject(
                "select count(*) from flyway_schema_history "
                        + "where version = ? and success = true",
                Integer.class,
                version);

        assertThat(applied).isEqualTo(1);
    }
}
