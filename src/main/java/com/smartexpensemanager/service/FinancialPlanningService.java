package com.smartexpensemanager.service;

import com.smartexpensemanager.dto.request.*;
import org.springframework.jdbc.core.JdbcTemplate;
import com.smartexpensemanager.exception.IdempotencyException;
import com.smartexpensemanager.exception.ResourceNotFoundException;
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

    private BigDecimal lockAccount(Long userId, Long accountId) {
        var balances = jdbcTemplate.queryForList(
                "SELECT current_balance FROM accounts WHERE id = ? AND user_id = ? AND is_active = TRUE FOR UPDATE",
                BigDecimal.class, accountId, userId);
        if (balances.isEmpty()) throw new ResourceNotFoundException("Account not found");
        return balances.get(0);
    }

    @Transactional
    public void transfer(Long userId, AccountTransferRequest request) {
        if (request.fromAccountId().equals(request.toAccountId())) {
            throw new IllegalArgumentException("Source and destination accounts must be different");
        }
        BigDecimal amount = request.amount().setScale(2, java.math.RoundingMode.HALF_UP);
        if (amount.signum() <= 0) throw new IllegalArgumentException("Invalid transfer amount");
        // Both directions take the same locks in the same order, including headerless transfers.
        long low = Math.min(request.fromAccountId(), request.toAccountId());
        long high = Math.max(request.fromAccountId(), request.toAccountId());
        BigDecimal first = lockAccount(userId, low);
        BigDecimal second = lockAccount(userId, high);
        if (request.idempotencyKey() != null) {
            if (request.idempotencyKey().isBlank()) throw new IllegalArgumentException("Empty transfer key");
            var matches = jdbcTemplate.query(
                    "SELECT from_account_id, to_account_id, amount, transfer_date, note FROM account_transfers " +
                    "WHERE user_id = ? AND idempotency_key = ? FOR UPDATE",
                    (rs, i) -> rs.getLong(1) == request.fromAccountId() && rs.getLong(2) == request.toAccountId()
                            && amount.compareTo(rs.getBigDecimal(3)) == 0
                            && (request.transferDate() == null || request.transferDate().equals(rs.getDate(4).toLocalDate()))
                            && java.util.Objects.equals(request.note(), rs.getString(5)),
                    userId, request.idempotencyKey());
            if (!matches.isEmpty()) {
                if (!matches.get(0)) throw new IdempotencyException("Transfer key already used with different details");
                return;
            }
        }
        BigDecimal source = request.fromAccountId() == low ? first : second;
        if (source.compareTo(amount) < 0) throw new IllegalArgumentException("Insufficient account balance");
        int debited = jdbcTemplate.update("UPDATE accounts SET current_balance = current_balance - ?, version = version + 1 " +
                "WHERE id = ? AND user_id = ? AND current_balance >= ?", amount, request.fromAccountId(), userId, amount);
        if (debited != 1) throw new IllegalArgumentException("Insufficient account balance");
        int credited = jdbcTemplate.update("UPDATE accounts SET current_balance = current_balance + ?, version = version + 1 " +
                "WHERE id = ? AND user_id = ?", amount, request.toAccountId(), userId);
        if (credited != 1) throw new ResourceNotFoundException("Account not found");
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

    @Transactional
    public void createRecurring(Long userId, RecurringRequest request) {
        if (request.accountId() != null) lockAccount(userId, request.accountId());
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
