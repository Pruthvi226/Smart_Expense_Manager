package com.smartexpensemanager.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartexpensemanager.entity.Notification;
import com.smartexpensemanager.entity.User;
import com.smartexpensemanager.repository.NotificationRepository;
import com.smartexpensemanager.repository.UserRepository;
import com.smartexpensemanager.event.PasswordResetRequestedEvent;
import com.smartexpensemanager.kafka.KafkaProducerService;
import com.smartexpensemanager.event.ExpenseCreatedEvent;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.time.LocalDate;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Real security chain + transactional services + H2; no paid or external integrations. */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:integrationdb;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE;MODE=MYSQL;NON_KEYWORDS=MONTH,YEAR",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password="
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
@RecordApplicationEvents
class ApplicationIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired UserRepository users;
    @Autowired NotificationRepository notifications;
    @Autowired ApplicationEvents events;
    @Autowired PlatformTransactionManager transactions;
    @Autowired KafkaProducerService publisher;
    @MockBean JavaMailSender mail;

    private final java.util.Map<String, jakarta.servlet.http.Cookie> cookies = new java.util.HashMap<>();

    private JsonNode session(org.springframework.mock.web.MockHttpServletResponse response) throws Exception {
        JsonNode auth = json.readTree(response.getContentAsString());
        assertThat(auth.has("refreshToken")).isFalse();
        var cookie = response.getCookie("sem_refresh");
        assertThat(cookie).isNotNull();
        assertThat(cookie.isHttpOnly()).isTrue();
        assertThat(cookie.getSecure()).isTrue();
        assertThat(cookie.getAttribute("SameSite")).isEqualTo("Strict");
        cookies.put(auth.get("sessionId").asText(), cookie);
        return auth;
    }

    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder refresh(JsonNode auth) {
        String sid = auth.get("sessionId").asText();
        return post("/api/v1/auth/refresh").cookie(cookies.get(sid)).header("X-Session-Id", sid);
    }

    private JsonNode register(String email) throws Exception {
        String body = json.writeValueAsString(java.util.Map.of("name", "Test User", "email", email,
                "password", "StrongPassword123!"));
        return session(mvc.perform(post("/api/v1/auth/register").contentType("application/json").content(body))
                .andExpect(status().isCreated()).andReturn().getResponse());
    }

    private String email() { return "test-" + UUID.randomUUID() + "@example.com"; }
    private String expense() throws Exception {
        return json.writeValueAsString(java.util.Map.of("title", "Lunch", "amount", 125.50,
                "category", "Food", "expenseDate", LocalDate.now().toString()));
    }

    @Test void rotationAndLogoutAreDeviceScoped() throws Exception {
        String email = email();
        JsonNode first = register(email);
        String loginBody = json.writeValueAsString(java.util.Map.of("email", email, "password", "StrongPassword123!"));
        JsonNode second = session(mvc.perform(post("/api/v1/auth/login").contentType("application/json")
                .content(loginBody)).andExpect(status().isOk()).andReturn().getResponse());
        assertThat(first.get("sessionId")).isNotEqualTo(second.get("sessionId"));
        mvc.perform(post("/api/v1/auth/refresh").cookie(cookies.get(second.get("sessionId").asText())))
                .andExpect(status().isForbidden());
        var rotated = mvc.perform(refresh(second)).andExpect(status().isOk())
                .andExpect(jsonPath("$.refreshToken").doesNotExist()).andReturn().getResponse();
        mvc.perform(refresh(second)).andExpect(status().isForbidden());
        cookies.put(second.get("sessionId").asText(), rotated.getCookie("sem_refresh"));
        String bearer = "Bearer " + second.get("token").asText();
        mvc.perform(post("/api/v1/auth/logout").header("Authorization", bearer))
                .andExpect(status().isOk()).andExpect(cookie().maxAge("sem_refresh", 0));
        mvc.perform(get("/api/v1/users/profile").header("Authorization", bearer)).andExpect(status().isUnauthorized());
        mvc.perform(refresh(second)).andExpect(status().isForbidden());
        mvc.perform(refresh(first)).andExpect(status().isOk());
    }

    @Test void concurrentFirstRequestsShareOneResultAndStaleUpdatesConflict() throws Exception {
        String bearer = "Bearer " + register(email()).get("token").asText();
        String key = UUID.randomUUID().toString();
        var start = new java.util.concurrent.CyclicBarrier(2);
        java.util.concurrent.Callable<String> create = () -> {
            start.await(10, java.util.concurrent.TimeUnit.SECONDS);
            return mvc.perform(post("/api/v1/expenses").header("Authorization", bearer)
                    .header("Idempotency-Key", key).contentType("application/json").content(expense()))
                    .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        };
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var one = pool.submit(create);
            var two = pool.submit(create);
            String result = one.get();
            assertThat(two.get()).isEqualTo(result);
            var row = json.readTree(result);
            var update = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(expense());
            update.put("version", row.get("version").asLong()).put("title", "Dinner");
            String path = "/api/v1/expenses/" + row.get("id").asLong();
            mvc.perform(put(path).header("Authorization", bearer).contentType("application/json").content(update.toString()))
                    .andExpect(status().isOk()).andExpect(jsonPath("version").value(row.get("version").asInt() + 1));
            mvc.perform(put(path).header("Authorization", bearer).contentType("application/json").content(update.toString()))
                    .andExpect(status().isConflict());
        }
    }

    @Test void failedLoginsPersistAndBlockExistingAccessAndRefreshTokens() throws Exception {
        String email = email();
        JsonNode auth = register(email);
        for (int attempt = 0; attempt < 5; attempt++) {
            mvc.perform(post("/api/v1/auth/login").contentType("application/json")
                    .content(json.writeValueAsString(java.util.Map.of("email", email, "password", "wrong-password"))))
                    .andExpect(status().isUnauthorized());
        }
        User stored = users.findByEmail(email).orElseThrow();
        assertThat(stored.getFailedLoginAttempts()).isEqualTo(5);
        assertThat(stored.getAccountNonLocked()).isFalse();
        mvc.perform(get("/api/v1/users/profile").header("Authorization", "Bearer " + auth.path("token").asText()))
                .andExpect(status().isUnauthorized());
        mvc.perform(refresh(auth))
                .andExpect(status().isForbidden());
    }

    @Test void resetResponseDoesNotEnumerateAccountsAndTokenIsHashedSingleUse() throws Exception {
        String email = email();
        JsonNode auth = register(email);
        String known = mvc.perform(post("/api/v1/auth/forgot-password").contentType("application/json")
                .content(json.writeValueAsString(java.util.Map.of("email", email))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String unknown = mvc.perform(post("/api/v1/auth/forgot-password").contentType("application/json")
                .content(json.writeValueAsString(java.util.Map.of("email", email()))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(json.readTree(known).path("message")).isEqualTo(json.readTree(unknown).path("message"));
        PasswordResetRequestedEvent event = events.stream(PasswordResetRequestedEvent.class).findFirst().orElseThrow();
        String token = event.link().substring(event.link().indexOf("token=") + 6);
        assertThat(users.findByEmail(email).orElseThrow().getResetPasswordToken()).hasSize(64).isNotEqualTo(token);
        String reset = json.writeValueAsString(java.util.Map.of("token", token, "newPassword", "NewPassword123!"));
        mvc.perform(post("/api/v1/auth/reset-password").contentType("application/json").content(reset)).andExpect(status().isOk());
        mvc.perform(post("/api/v1/auth/reset-password").contentType("application/json").content(reset)).andExpect(status().isUnauthorized());
        mvc.perform(refresh(auth))
                .andExpect(status().isForbidden());
    }

    @Test void duplicateNormalizedRegistrationIsRejected() throws Exception {
        String email = email();
        register(email);
        mvc.perform(post("/api/v1/auth/register").contentType("application/json")
                .content(json.writeValueAsString(java.util.Map.of("name", "Test User", "email", email.toUpperCase(java.util.Locale.ROOT),
                        "password", "StrongPassword123!"))))
                .andExpect(status().isConflict());
    }

    @Test void expenseOwnershipAndIdempotencyReplayAreEnforced() throws Exception {
        JsonNode first = register(email());
        JsonNode other = register(email());
        String auth = "Bearer " + first.path("token").asText();
        String key = UUID.randomUUID().toString();
        String created = mvc.perform(post("/api/v1/expenses").header("Authorization", auth)
                .header("Idempotency-Key", key).contentType("application/json").content(expense()))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String replay = mvc.perform(post("/api/v1/expenses").header("Authorization", auth)
                .header("Idempotency-Key", key).contentType("application/json").content(expense()))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        assertThat(replay).isEqualTo(created);
        long id = json.readTree(created).path("id").asLong();
        mvc.perform(get("/api/v1/expenses/" + id).header("Authorization", "Bearer " + other.path("token").asText()))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/v1/expenses").header("Authorization", auth).header("Idempotency-Key", key)
                .contentType("application/json").content(expense().replace("Lunch", "Dinner")))
                .andExpect(status().isConflict());
    }

    @Test void notificationsAreOwnedAndReadStatePersists() throws Exception {
        JsonNode first = register(email());
        JsonNode second = register(email());
        Notification saved = notifications.save(Notification.builder().userId(first.path("user").path("id").asLong())
                .title("Budget alert").message("Budget exceeded").build());
        mvc.perform(patch("/api/v1/notifications/" + saved.getId() + "/read")
                .header("Authorization", "Bearer " + second.path("token").asText())).andExpect(status().isNotFound());
        mvc.perform(patch("/api/v1/notifications/" + saved.getId() + "/read")
                .header("Authorization", "Bearer " + first.path("token").asText())).andExpect(status().isNoContent());
        assertThat(notifications.findById(saved.getId()).orElseThrow().getIsRead()).isTrue();
        mvc.perform(get("/api/v1/notifications").header("Authorization", "Bearer " + first.path("token").asText()))
                .andExpect(status().isOk()).andExpect(jsonPath("content").isArray());
    }

    @Test void budgetUpdateUsesPathIdAndCannotEditOtherUsersBudget() throws Exception {
        JsonNode auth = register(email());
        String bearer = "Bearer " + auth.path("token").asText();
        String budget = "{\"category\":\"Food\",\"limitAmount\":500,\"month\":10,\"year\":2026}";
        String created = mvc.perform(post("/api/v1/budgets").header("Authorization", bearer)
                .contentType("application/json").content(budget)).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        long id = json.readTree(created).path("id").asLong();
        mvc.perform(put("/api/v1/budgets/" + id).header("Authorization", bearer).contentType("application/json")
                .content(budget.replace("Food", "Travel"))).andExpect(status().isOk()).andExpect(jsonPath("id").value(id));
        JsonNode second = register(email());
        mvc.perform(put("/api/v1/budgets/" + id).header("Authorization", "Bearer " + second.path("token").asText())
                .contentType("application/json").content(budget)).andExpect(status().isNotFound());
    }

    @Test void malformedRequestsAndUnsupportedSortingAreBadRequests() throws Exception {
        JsonNode auth = register(email());
        String bearer = "Bearer " + auth.path("token").asText();
        mvc.perform(get("/api/v1/expenses?sortBy=password").header("Authorization", bearer)).andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/expenses").header("Authorization", bearer).contentType("application/json").content("{invalid"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/analytics?months=1000").header("Authorization", bearer)).andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/admin/users").header("Authorization", bearer)).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/expenses")).andExpect(status().isUnauthorized());
    }

    @Test void rolledBackExpenseEventDoesNotCreateNotification() throws Exception {
        JsonNode auth = register(email());
        long userId = auth.path("user").path("id").asLong();
        TransactionTemplate transaction = new TransactionTemplate(transactions);
        transaction.executeWithoutResult(status -> {
            publisher.publishExpenseCreated(new ExpenseCreatedEvent(999L, userId, "Rolled back", "Food", new java.math.BigDecimal("6000.00"), "2026-10-10"));
            status.setRollbackOnly();
        });
        assertThat(notifications.findByUserIdOrderByCreatedAtDesc(userId, org.springframework.data.domain.PageRequest.of(0, 100))
                .getContent()).noneMatch(n -> n.getTitle().equals("Large Expense Recorded"));
    }

    @Test void profileEmailChangeDoesNotTransferAnExistingJwtToAnotherUser() throws Exception {
        String originalEmail = email();
        JsonNode auth = register(originalEmail);
        String bearer = "Bearer " + auth.path("token").asText();
        mvc.perform(put("/api/v1/users/profile").header("Authorization", bearer).contentType("application/json")
                .content(json.writeValueAsString(java.util.Map.of("name", "Changed User", "email", email()))))
                .andExpect(status().isOk());
        register(originalEmail);
        mvc.perform(get("/api/v1/users/profile").header("Authorization", bearer))
                .andExpect(status().isOk()).andExpect(jsonPath("data.id").value(auth.path("user").path("id").asLong()));
    }

    @Autowired com.smartexpensemanager.kafka.OutboxRepository outbox;
    @Autowired org.springframework.cache.CacheManager cacheManager;

    @Test void rollbackPreservesCacheAndDiscardsOutboxWhileCommitDoesBoth() {
        var cache = java.util.Objects.requireNonNull(cacheManager.getCache("dashboard"));
        long id = 84591L;
        cache.put(id, "initial");
        var producer = new KafkaProducerService(event -> {}, outbox, json, true);
        var event = new ExpenseCreatedEvent(1L, id, "Test", "Food",
                new java.math.BigDecimal("9999999999.99"), "2026-01-01");
        long before = outbox.count();
        var tx = new TransactionTemplate(transactions);
        tx.executeWithoutResult(status -> {
            producer.publishExpenseCreated(event);
            cache.evict(id);
            assertThat(cache.get(id)).isNotNull();
            status.setRollbackOnly();
        });
        assertThat(outbox.count()).isEqualTo(before);
        assertThat(cache.get(id)).isNotNull();
        tx.executeWithoutResult(status -> {
            producer.publishExpenseCreated(event);
            cache.evict(id);
        });
        assertThat(outbox.count()).isEqualTo(before + 1);
        assertThat(cache.get(id)).isNull();
    }

    @Test void relayRetainsFailedDeliveryAndReusesEventId() throws Exception {
        @SuppressWarnings("unchecked")
        org.springframework.kafka.core.KafkaTemplate<String, Object> broker =
                org.mockito.Mockito.mock(org.springframework.kafka.core.KafkaTemplate.class);
        var relay = new com.smartexpensemanager.kafka.OutboxRelay(outbox, broker, transactions, json);
        var producer = new KafkaProducerService(event -> {}, outbox, json, true);
        producer.publishExpenseCreated(new ExpenseCreatedEvent(2L, 9L, "Tea", "Food",
                new java.math.BigDecimal("1234567890.09"), "2026-01-01"));
        var ids = new java.util.ArrayList<String>();
        org.mockito.Mockito.when(broker.send(org.mockito.ArgumentMatchers
                .<org.apache.kafka.clients.producer.ProducerRecord<String, Object>>any())).thenAnswer(call -> {
            org.apache.kafka.clients.producer.ProducerRecord<String, Object> record = call.getArgument(0);
            ids.add(new String(record.headers().lastHeader("event-id").value(), java.nio.charset.StandardCharsets.UTF_8));
            if (ids.size() == 1) return java.util.concurrent.CompletableFuture.failedFuture(new IllegalStateException());
            return java.util.concurrent.CompletableFuture.completedFuture(null);
        });
        relay.drain();
        assertThat(outbox.count()).isPositive();
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(10)).untilAsserted(() -> {
            relay.drain();
            assertThat(outbox.count()).isZero();
        });
        assertThat(java.util.Collections.frequency(ids, ids.getFirst())).isEqualTo(2);
    }

    @Autowired org.springframework.jdbc.core.JdbcTemplate jdbc;
    @Autowired com.smartexpensemanager.service.DashboardService dashboards;

    @Test void dashboardGroupsOnlyOwnedRowsAndFillsMissingPeriods() throws Exception {
        long owner = register(email()).at("/user/id").asLong();
        long other = register(email()).at("/user/id").asLong();
        LocalDate today = LocalDate.now();
        LocalDate first = today.withDayOfMonth(1);
        String expenseSql = "INSERT INTO expenses (user_id, title, amount, category, expense_date, version, created_at) VALUES (?, 'Tea', ?, 'Food', ?, 0, CURRENT_TIMESTAMP)";
        String incomeSql = "INSERT INTO incomes (user_id, source, amount, income_date, version, created_at) VALUES (?, 'Salary', ?, ?, 0, CURRENT_TIMESTAMP)";
        jdbc.update(expenseSql, other, 9000, today);
        jdbc.update(incomeSql, other, 7000, today);
        jdbc.update(expenseSql, owner, 1000, first.minusMonths(5).minusDays(1));
        jdbc.update(expenseSql, owner, 12, first.minusMonths(5));
        jdbc.update(incomeSql, owner, 35, first.minusMonths(5));
        jdbc.update(expenseSql, owner, new java.math.BigDecimal("0.10"), today);
        jdbc.update(expenseSql, owner, new java.math.BigDecimal("0.20"), today);
        jdbc.update(incomeSql, owner, 55, first.plusMonths(1).minusDays(1));
        jdbc.update(incomeSql, owner, 90, first.plusMonths(1));
        var result = dashboards.getDashboardSummary(owner);
        assertThat(result.getTotalIncome()).isEqualByComparingTo("55");
        assertThat(result.getTotalExpenses()).isEqualByComparingTo("0.30");
        assertThat(result.getCurrentBalance()).isEqualByComparingTo("54.70");
        assertThat(result.getMonthlyTrend()).hasSize(6);
        assertThat(result.getMonthlyTrend().get(0).getExpenses()).isEqualByComparingTo("12");
        assertThat(result.getMonthlyTrend().get(0).getIncome()).isEqualByComparingTo("35");
        assertThat(result.getMonthlyTrend().get(5).getExpenses()).isEqualByComparingTo("0.30");
        for (int i = 1; i < 5; i++) {
            assertThat(result.getMonthlyTrend().get(i).getExpenses()).isEqualByComparingTo("0");
            assertThat(result.getMonthlyTrend().get(i).getIncome()).isEqualByComparingTo("0");
        }
        assertThat(result.getWeeklyTrend()).hasSize(7);
        assertThat(result.getWeeklyTrend().get(6).getAmount()).isEqualByComparingTo("0.30");
        assertThat(result.getWeeklyTrend().get(0).getAmount()).isEqualByComparingTo("0");
    }
    @Autowired com.smartexpensemanager.service.AnalyticsService analytics;
    @Autowired com.smartexpensemanager.service.BudgetService budgets;

    @Test void dailyCountsAndBudgetSumsAreScopedAndPreserveEmptyCategories() throws Exception {
        long owner = register(email()).at("/user/id").asLong();
        long other = register(email()).at("/user/id").asLong();
        LocalDate date = LocalDate.now();
        for (String category : java.util.List.of("Food", "Travel")) {
            jdbc.update("INSERT INTO budgets(user_id, category, limit_amount, month, year, version, created_at) VALUES (?, ?, 100, ?, ?, 0, CURRENT_TIMESTAMP)",
                    owner, category, date.getMonthValue(), date.getYear());
        }
        String sql = "INSERT INTO expenses(user_id, title, amount, category, expense_date, version, created_at) VALUES (?, 'Snack', ?, 'Food', ?, 0, CURRENT_TIMESTAMP)";
        jdbc.update(sql, other, 500, date);
        jdbc.update(sql, owner, 9, date);
        jdbc.update(sql, owner, 12, date);
        var analysis = analytics.getAnalytics(owner, 6);
        assertThat(analysis.getExpenseHeatmap()).containsEntry(date.toString(), 2);
        assertThat(analysis.getHighestSpendingDay().getAmount()).isEqualByComparingTo("21");
        var list = budgets.getBudgets(owner, date.getMonthValue(), date.getYear());
        assertThat(list).hasSize(2);
        for (var budget : list) {
            assertThat(budget.getSpentAmount()).isEqualByComparingTo(budget.getCategory().equals("Food") ? "21" : "0");
        }
    }
}
