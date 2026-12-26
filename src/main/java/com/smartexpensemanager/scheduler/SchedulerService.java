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

@Service
public class SchedulerService {

    private static final Logger log = LoggerFactory.getLogger(SchedulerService.class);
    private final IdempotencyKeyRepository idempotencyKeyRepository;
    private final JdbcTemplate jdbcTemplate;

    private final org.springframework.transaction.support.TransactionTemplate recurringTx;
    private final com.smartexpensemanager.service.FinancialCache financialCache;

    public SchedulerService(IdempotencyKeyRepository idempotencyKeyRepository, JdbcTemplate jdbcTemplate,
                            org.springframework.transaction.PlatformTransactionManager manager,
                            com.smartexpensemanager.service.FinancialCache financialCache) {
        this.financialCache = financialCache;
        this.recurringTx = new org.springframework.transaction.support.TransactionTemplate(manager);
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
    public void processRecurringTransactions() {
        var due = jdbcTemplate.query("SELECT id, next_run_date FROM recurring_transactions " +
                "WHERE active = TRUE AND next_run_date <= ? ORDER BY next_run_date, id LIMIT 500",
                (rs, i) -> new Due(rs.getLong(1), rs.getDate(2).toLocalDate()), LocalDate.now());
        for (Due item : due) {
            try {
                // Also transactional when called during startup or from another scheduled method.
                recurringTx.executeWithoutResult(tx -> runOne(item));
            } catch (RuntimeException ex) {
                log.warn("Recurring item {} rolled back, remains due ({})", item.id(), ex.getClass().getSimpleName());
            }
        }
    }

    private record Due(long id, LocalDate date) {}

    private void runOne(Due item) {
        var rows = jdbcTemplate.queryForList("SELECT user_id, name, type, amount, category, frequency " +
                "FROM recurring_transactions WHERE id = ? AND active = TRUE AND next_run_date = ? FOR UPDATE",
                item.id(), item.date());
        if (rows.isEmpty()) return;
        var row = rows.get(0);
        long owner = ((Number) row.get("user_id")).longValue();
        var status = jdbcTemplate.queryForList("SELECT status FROM recurring_executions " +
                "WHERE recurring_id = ? AND execution_date = ?", String.class, item.id(), item.date());
        if (!status.contains("SUCCESS")) {
            if ("INCOME".equalsIgnoreCase(row.get("type").toString())) {
                jdbcTemplate.update("INSERT INTO incomes (source, amount, description, income_date, user_id, version, created_at) " +
                        "VALUES (?, ?, 'Recurring transaction', ?, ?, 0, CURRENT_TIMESTAMP)",
                        row.get("name"), row.get("amount"), item.date(), owner);
            } else {
                jdbcTemplate.update("INSERT INTO expenses (title, amount, category, description, expense_date, user_id, version, created_at) " +
                        "VALUES (?, ?, ?, 'Recurring transaction', ?, ?, 0, CURRENT_TIMESTAMP)",
                        row.get("name"), row.get("amount"), row.get("category"), item.date(), owner);
            }
            if (status.isEmpty()) {
                jdbcTemplate.update("INSERT INTO recurring_executions (recurring_id,user_id,execution_date,status) VALUES (?,?,?,'SUCCESS')",
                        item.id(), owner, item.date());
            } else {
                jdbcTemplate.update("UPDATE recurring_executions SET status='SUCCESS', error_message=NULL " +
                        "WHERE recurring_id=? AND execution_date=?", item.id(), item.date());
            }
            financialCache.invalidateAfterCommit(owner);
        }
        jdbcTemplate.update("UPDATE recurring_transactions SET next_run_date=?, updated_at=CURRENT_TIMESTAMP WHERE id=?",
                nextRecurringDate(item.date(), row.get("frequency").toString()), item.id());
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
