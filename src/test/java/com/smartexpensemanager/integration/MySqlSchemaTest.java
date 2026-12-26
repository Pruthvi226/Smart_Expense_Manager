package com.smartexpensemanager.integration;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;


import org.springframework.test.context.ActiveProfiles;
import static org.assertj.core.api.Assertions.assertThat;

/** CI supplies a disposable MySQL instance; production profile runs Flyway then Hibernate validate. */
@SpringBootTest(properties = {
        "management.health.mail.enabled=false",
        "spring.autoconfigure.exclude=org.springframework.boot.autoconfigure.kafka.KafkaAutoConfiguration"
})
@ActiveProfiles(value = "prod", inheritProfiles = false)
@EnabledIfEnvironmentVariable(named = "RUN_MYSQL_SCHEMA_TESTS", matches = "true")
class MySqlSchemaTest extends ApplicationIntegrationTest {
    @Autowired Flyway flyway;


    @Test void versionedSchemaMigratesAndMatchesEntityMappings() {
        assertThat(flyway.info().applied()).hasSize(5);
        assertThat(flyway.info().pending()).isEmpty();
    }

    @Autowired com.smartexpensemanager.scheduler.SchedulerService scheduler;

    @Test void failedRecurringDateIsRetriedOnceAcrossCompetingRunners() throws Exception {
        var today = java.time.LocalDate.now();
        String email = java.util.UUID.randomUUID() + "@example.com";
        jdbc.update("INSERT INTO users (name,email,password) VALUES ('Scheduled', ?, 'unused')", email);
        long owner = jdbc.queryForObject("SELECT id FROM users WHERE email=?", Long.class, email);
        jdbc.update("INSERT INTO recurring_transactions (user_id,name,type,amount,category,frequency,next_run_date) " +
                "VALUES (?, 'Bus', 'EXPENSE', 20, 'Travel', 'WEEKLY', ?)", owner, today);
        long rule = jdbc.queryForObject("SELECT id FROM recurring_transactions WHERE user_id=?", Long.class, owner);
        jdbc.update("INSERT INTO recurring_executions (recurring_id,user_id,execution_date,status) VALUES (?,?,?,'FAILED')",
                rule, owner, today);
        assertThat(dashboards.getDashboardSummary(owner).getTotalExpenses()).isEqualByComparingTo("0");
        var start = new java.util.concurrent.CyclicBarrier(2);
        java.util.concurrent.Callable<Void> task = () -> {
            start.await(10, java.util.concurrent.TimeUnit.SECONDS);
            scheduler.processRecurringTransactions();
            return null;
        };
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var a = pool.submit(task);
            var b = pool.submit(task);
            a.get(30, java.util.concurrent.TimeUnit.SECONDS);
            b.get(30, java.util.concurrent.TimeUnit.SECONDS);
        }
        scheduler.processRecurringTransactions();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM expenses WHERE user_id=?", Integer.class, owner)).isOne();
        assertThat(jdbc.queryForObject("SELECT status FROM recurring_executions WHERE recurring_id=?", String.class, rule))
                .isEqualTo("SUCCESS");
        assertThat(jdbc.queryForObject("SELECT next_run_date FROM recurring_transactions WHERE id=?", java.sql.Date.class, rule)
                .toLocalDate()).isEqualTo(today.plusWeeks(1));
        assertThat(dashboards.getDashboardSummary(owner).getTotalExpenses()).isEqualByComparingTo("20");
    }
}
