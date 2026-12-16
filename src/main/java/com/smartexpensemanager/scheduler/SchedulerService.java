package com.smartexpensemanager.scheduler;

import com.smartexpensemanager.repository.IdempotencyKeyRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.jdbc.core.JdbcTemplate;
import jakarta.annotation.PostConstruct;

import java.time.LocalDateTime;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

@Service
public class SchedulerService {

    private static final Logger log = LoggerFactory.getLogger(SchedulerService.class);
    private final IdempotencyKeyRepository idempotencyKeyRepository;
    private final JdbcTemplate jdbcTemplate;

    public SchedulerService(IdempotencyKeyRepository idempotencyKeyRepository, JdbcTemplate jdbcTemplate) {
        this.idempotencyKeyRepository = idempotencyKeyRepository;
        this.jdbcTemplate = jdbcTemplate;
    }

    @PostConstruct
    public void catchUpRecurringTransactionsOnStartup() {
        try {
            processRecurringTransactions();
        } catch (Exception e) {
            log.warn("Recurring catch-up skipped during startup: {}", e.getMessage());
        }
    }

    // Daily at 01:00 AM: Clean up expired idempotency keys
    @Scheduled(cron = "0 0 1 * * ?")
    @Transactional
    public void cleanupExpiredIdempotencyKeys() {
        log.info("Cron Job: Cleaning up expired idempotency keys...");
        try {
            idempotencyKeyRepository.deleteByExpiresAtBefore(LocalDateTime.now());
            log.info("Cron Job: Expired idempotency keys cleanup finished.");
        } catch (Exception e) {
            log.error("Cron Job Error during idempotency key cleanup: {}", e.getMessage());
        }
    }

    // Daily at 08:00 AM: Evaluate budget usage & send warning digests
    @Scheduled(cron = "0 0 8 * * ?")
    public void runDailyBudgetUsageCheck() {
        log.info("Cron Job: Executing daily budget usage check...");
    }

    // Weekly every Monday at 09:00 AM: Dispatch weekly report alerts
    @Scheduled(cron = "0 0 9 ? * MON")
    public void sendWeeklyReports() {
        log.info("Cron Job: Dispatching weekly summary reports...");
    }

    // Monthly on the 1st at 06:00 AM: Process monthly report & recurring expenses
    @Scheduled(cron = "0 0 6 1 * ?")
    public void processMonthlyReportsAndRecurringExpenses() {
        log.info("Cron Job: Processing monthly reports and recurring expense allocations...");
        processRecurringTransactions();
    }

    @Scheduled(cron = "0 15 1 * * ?")
    @Transactional
    public void processRecurringTransactions() {
        LocalDate today = LocalDate.now();
        List<Map<String, Object>> due = jdbcTemplate.queryForList(
                "SELECT id, user_id, name, type, amount, category, next_run_date, frequency FROM recurring_transactions WHERE active = TRUE AND next_run_date <= ? ORDER BY next_run_date LIMIT 500",
                today);
        for (Map<String, Object> row : due) {
            Long recurringId = ((Number) row.get("id")).longValue();
            Long userId = ((Number) row.get("user_id")).longValue();
            LocalDate dueDate = ((java.sql.Date) row.get("next_run_date")).toLocalDate();
            Integer executions = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM recurring_executions WHERE recurring_id = ? AND execution_date = ?",
                    Integer.class, recurringId, dueDate);
            if (executions != null && executions > 0) {
                continue;
            }
            try {
                String type = String.valueOf(row.get("type")).toUpperCase();
                String name = String.valueOf(row.get("name"));
                java.math.BigDecimal amount = (java.math.BigDecimal) row.get("amount");
                String category = String.valueOf(row.get("category"));
                if ("INCOME".equals(type)) {
                    jdbcTemplate.update(
                            "INSERT INTO incomes (source, amount, description, income_date, user_id) VALUES (?, ?, ?, ?, ?)",
                            name, amount, "Recurring transaction", dueDate, userId);
                } else {
                    jdbcTemplate.update(
                            "INSERT INTO expenses (title, amount, category, description, expense_date, user_id) VALUES (?, ?, ?, ?, ?, ?)",
                            name, amount, category, "Recurring transaction", dueDate, userId);
                }
                jdbcTemplate.update(
                        "INSERT INTO recurring_executions (recurring_id, user_id, execution_date, status) VALUES (?, ?, ?, 'SUCCESS')",
                        recurringId, userId, dueDate);
                LocalDate next = nextRecurringDate(dueDate, String.valueOf(row.get("frequency")));
                jdbcTemplate.update("UPDATE recurring_transactions SET next_run_date = ?, updated_at = CURRENT_TIMESTAMP WHERE id = ?", next, recurringId);
            } catch (Exception e) {
                jdbcTemplate.update(
                        "INSERT INTO recurring_executions (recurring_id, user_id, execution_date, status, error_message) VALUES (?, ?, ?, 'FAILED', ?)",
                        recurringId, userId, dueDate, e.getMessage());
                log.error("Recurring transaction {} failed for user {}: {}", recurringId, userId, e.getMessage());
            }
        }
    }

    private LocalDate nextRecurringDate(LocalDate date, String frequency) {
        return switch (frequency.toUpperCase()) {
            case "WEEKLY" -> date.plusWeeks(1);
            case "QUARTERLY" -> date.plusMonths(3);
            case "YEARLY" -> date.plusYears(1);
            default -> date.plusMonths(1);
        };
    }
}
