package com.smartexpensemanager.service;

import com.smartexpensemanager.dto.request.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

@Service
public class FinancialPlanningService {
    private final JdbcTemplate jdbcTemplate;

    public FinancialPlanningService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public List<Map<String, Object>> accounts(Long userId) {
        return jdbcTemplate.queryForList(
                "SELECT id, name, type, opening_balance, current_balance, institution, is_active FROM accounts WHERE user_id = ? ORDER BY name",
                userId);
    }

    public Number createAccount(Long userId, AccountRequest request) {
        BigDecimal opening = request.openingBalance().setScale(2, java.math.RoundingMode.HALF_UP);
        return jdbcTemplate.update(
                "INSERT INTO accounts (user_id, name, type, opening_balance, current_balance, institution) VALUES (?, ?, ?, ?, ?, ?)",
                userId, request.name(), request.type().toUpperCase(), opening, opening, request.institution());
    }

    @Transactional
    public void transfer(Long userId, AccountTransferRequest request) {
        if (request.fromAccountId().equals(request.toAccountId())) {
            throw new IllegalArgumentException("Source and destination accounts must be different");
        }
        if (request.idempotencyKey() != null) {
            Integer count = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM account_transfers WHERE user_id = ? AND idempotency_key = ?",
                    Integer.class, userId, request.idempotencyKey());
            if (count != null && count > 0) {
                return;
            }
        }
        BigDecimal amount = request.amount().setScale(2, java.math.RoundingMode.HALF_UP);
        BigDecimal fromBalance = jdbcTemplate.queryForObject(
                "SELECT current_balance FROM accounts WHERE id = ? AND user_id = ?", BigDecimal.class,
                request.fromAccountId(), userId);
        jdbcTemplate.queryForObject("SELECT current_balance FROM accounts WHERE id = ? AND user_id = ?", BigDecimal.class,
                request.toAccountId(), userId);
        if (fromBalance.compareTo(amount) < 0) {
            throw new IllegalArgumentException("Insufficient account balance");
        }
        jdbcTemplate.update("UPDATE accounts SET current_balance = current_balance - ? WHERE id = ? AND user_id = ?",
                amount, request.fromAccountId(), userId);
        jdbcTemplate.update("UPDATE accounts SET current_balance = current_balance + ? WHERE id = ? AND user_id = ?",
                amount, request.toAccountId(), userId);
        jdbcTemplate.update(
                "INSERT INTO account_transfers (user_id, from_account_id, to_account_id, amount, transfer_date, note, idempotency_key) VALUES (?, ?, ?, ?, ?, ?, ?)",
                userId, request.fromAccountId(), request.toAccountId(), amount,
                request.transferDate() != null ? request.transferDate() : LocalDate.now(),
                request.note(), request.idempotencyKey());
    }

    public List<Map<String, Object>> goals(Long userId) {
        return jdbcTemplate.queryForList(
                "SELECT id, name, goal_type, target_amount, saved_amount, deadline, status FROM financial_goals WHERE user_id = ? ORDER BY created_at DESC",
                userId);
    }

    public void createGoal(Long userId, GoalRequest request) {
        jdbcTemplate.update(
                "INSERT INTO financial_goals (user_id, name, goal_type, target_amount, deadline) VALUES (?, ?, ?, ?, ?)",
                userId, request.name(), request.goalType().toUpperCase(),
                request.targetAmount().setScale(2, java.math.RoundingMode.HALF_UP), request.deadline());
    }

    @Transactional
    public void contributeToGoal(Long userId, Long goalId, GoalContributionRequest request) {
        Integer owned = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM financial_goals WHERE id = ? AND user_id = ?", Integer.class, goalId, userId);
        if (owned == null || owned == 0) {
            throw new IllegalArgumentException("Financial goal not found");
        }
        BigDecimal amount = request.amount().setScale(2, java.math.RoundingMode.HALF_UP);
        jdbcTemplate.update("UPDATE financial_goals SET saved_amount = saved_amount + ? WHERE id = ? AND user_id = ?",
                amount, goalId, userId);
        jdbcTemplate.update(
                "INSERT INTO goal_contributions (goal_id, user_id, amount, note) VALUES (?, ?, ?, ?)",
                goalId, userId, amount, request.note());
        jdbcTemplate.update(
                "UPDATE financial_goals SET status = 'COMPLETED' WHERE id = ? AND user_id = ? AND saved_amount >= target_amount",
                goalId, userId);
    }

    public List<Map<String, Object>> recurring(Long userId) {
        return jdbcTemplate.queryForList(
                "SELECT id, name, type, amount, category, frequency, next_run_date, account_id, active FROM recurring_transactions WHERE user_id = ? ORDER BY next_run_date",
                userId);
    }

    public void createRecurring(Long userId, RecurringRequest request) {
        jdbcTemplate.update(
                "INSERT INTO recurring_transactions (user_id, name, type, amount, category, frequency, next_run_date, account_id) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                userId, request.name(), request.type().toUpperCase(),
                request.amount().setScale(2, java.math.RoundingMode.HALF_UP),
                request.category(), request.frequency().toUpperCase(), request.nextRunDate(), request.accountId());
    }

    public void setRecurringActive(Long userId, Long recurringId, boolean active) {
        jdbcTemplate.update("UPDATE recurring_transactions SET active = ? WHERE id = ? AND user_id = ?", active, recurringId, userId);
    }

    public List<Map<String, Object>> transferHistory(Long userId) {
        return jdbcTemplate.queryForList(
                "SELECT id, from_account_id, to_account_id, amount, transfer_date, note FROM account_transfers WHERE user_id = ? ORDER BY transfer_date DESC, id DESC",
                userId);
    }
}
