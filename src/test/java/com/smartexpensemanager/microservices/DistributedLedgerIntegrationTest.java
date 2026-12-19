package com.smartexpensemanager.microservices;

import com.smartexpensemanager.service.IdempotencyService;
import java.util.concurrent.atomic.AtomicLong;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.doThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Real service boundary, transaction manager, persistence and HTTP replay journal. */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:distributed-ledger;DB_CLOSE_DELAY=-1;MODE=MYSQL;NON_KEYWORDS=MONTH,YEAR",
        "app.distributed.role=ledger",
        "app.distributed.gateway-token=ledger-integration-gateway-token-at-least-32-characters",
        "app.distributed.deletion-token=ledger-integration-deletion-token-at-least-32-characters",
        "app.microservices.enabled=true",
        "app.microservices.dispatch-ms=3600000"
})
@ActiveProfiles("test")
@AutoConfigureMockMvc
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class DistributedLedgerIntegrationTest {
    private static final String GATEWAY = "ledger-integration-gateway-token-at-least-32-characters";
    private static final AtomicLong NEXT_ACTOR = new AtomicLong(80000);
    @Autowired MockMvc mvc;
    @Autowired DataSource dataSource;
    @Autowired JdbcTemplate db;
    @Autowired DistributedLedgerService ledger;
    @Autowired MicroserviceOutbox outbox;
    @Autowired PlatformTransactionManager transactions;
    @SpyBean IdempotencyService journal;
    @MockBean MicroserviceClient remote;
    @MockBean JavaMailSender mail;

    @BeforeAll void initializeJdbcTables() {
        new ResourceDatabasePopulator(new ClassPathResource("db/h2-init.sql"),
                new ClassPathResource("db/migration/V5__microservice_outbox.sql"),
                new ClassPathResource("db/migration/V6__distributed_ledger_actors.sql")).execute(dataSource);
    }

    private MockHttpServletRequestBuilder expense(long actor, String key, String title) {
        return post("/api/v1/expenses").header("X-SEM-Gateway-Token", GATEWAY)
                .header("X-SEM-Actor", actor).header("Idempotency-Key", key)
                .contentType("application/json").content("{\"title\":\"" + title +
                        "\",\"amount\":6000,\"category\":\"Food\",\"expenseDate\":\"2026-01-15\"}");
    }

    @Test void keyedMutationAndNotificationCommitOnceAndRejectChangedPayload() throws Exception {
        long actor = NEXT_ACTOR.incrementAndGet();
        String body = mvc.perform(expense(actor, "once", "Lunch"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        mvc.perform(expense(actor, "once", "Lunch")).andExpect(status().isCreated())
                .andExpect(content().json(body));
        mvc.perform(expense(actor, "once", "Changed lunch")).andExpect(status().isConflict());
        assertThat(count("expenses", actor)).isEqualTo(1);
        assertThat(count("idempotency_keys", actor)).isEqualTo(1);
        assertThat(count("microservice_outbox", actor)).isEqualTo(1);
    }

    @Test void journalFailureRollsBackFinancialMutationAndOutboxBeforeReturningSuccess() throws Exception {
        long actor = NEXT_ACTOR.incrementAndGet();
        doThrow(new IllegalStateException("Synthetic journal failure")).when(journal)
                .saveKey(eq(actor), eq("rollback"), anyString(), anyInt(), anyString());
        mvc.perform(expense(actor, "rollback", "Must roll back")).andExpect(status().isServiceUnavailable());
        assertThat(count("expenses", actor)).isZero();
        assertThat(count("microservice_outbox", actor)).isZero();
        assertThat(count("idempotency_keys", actor)).isZero();
    }

    @Test void expiredReplayKeyCanBeReusedWithNewPayload() throws Exception {
        long actor = NEXT_ACTOR.incrementAndGet();
        mvc.perform(expense(actor, "expires", "Original lunch")).andExpect(status().isCreated());
        db.update("UPDATE idempotency_keys SET expires_at=? WHERE user_id=?",
                java.time.LocalDateTime.now().minusSeconds(1), actor);
        mvc.perform(expense(actor, "expires", "New lunch")).andExpect(status().isCreated());
        assertThat(count("expenses", actor)).isEqualTo(2);
        assertThat(count("idempotency_keys", actor)).isEqualTo(1);
    }

    @Test void deletionIsReplaySafeAndTombstoneRejectsStaleGatewayRequests() throws Exception {
        long actor = NEXT_ACTOR.incrementAndGet();
        mvc.perform(expense(actor, "delete", "To delete")).andExpect(status().isCreated());
        ledger.delete(actor);
        ledger.delete(actor);
        assertThat(ledger.ensureActor(actor)).isFalse();
        assertThat(db.queryForObject("SELECT COUNT(*) FROM users WHERE id=?", Integer.class, actor)).isZero();
        assertThat(count("expenses", actor)).isZero();
        assertThat(count("microservice_outbox", actor)).isZero();
        mvc.perform(expense(actor, "stale", "Cannot recreate")).andExpect(status().isUnauthorized());
    }

    @Test void outboxDeletionEventSurvivesWithoutTheIdentityRowAndRollsBackWithItsTransaction() {
        long actor = NEXT_ACTOR.incrementAndGet();
        assertThatThrownBy(() -> new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            outbox.deleteUser(actor);
            throw new IllegalStateException("Synthetic deletion rollback");
        })).isInstanceOf(IllegalStateException.class);
        assertThat(count("microservice_outbox", actor)).isZero();
        new TransactionTemplate(transactions).executeWithoutResult(tx -> outbox.deleteUser(actor));
        assertThat(count("microservice_outbox", actor)).isEqualTo(1);
    }

    @Test void ledgerRequiresGatewayCredentialsAndRejectsIdentityRoutes() throws Exception {
        mvc.perform(get("/api/v1/expenses")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/v1/auth/login").contentType("application/json").content("{}"))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/internal/v1/ledger/deletion").contentType("application/json")
                .header("X-SEM-Gateway-Token", GATEWAY).content("{\"userId\":80001}"))
                .andExpect(status().isUnauthorized());
    }

    private int count(String table, long actor) {
        return db.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE user_id=?", Integer.class, actor);
    }
}
