package com.smartexpensemanager.service;

import com.smartexpensemanager.dto.request.AccountTransferRequest;
import com.smartexpensemanager.dto.request.GoalContributionRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class FinancialPlanningServiceTest {

    @Mock
    private JdbcTemplate jdbcTemplate;

    @Test
    void rejectsTransferWhenSourceAccountHasInsufficientFunds() {
        FinancialPlanningService service = new FinancialPlanningService(jdbcTemplate);
        AccountTransferRequest request = new AccountTransferRequest(
                10L, 20L, new BigDecimal("500.00"), LocalDate.now(), "test", "key-1");

        when(jdbcTemplate.queryForObject(
                contains("FROM account_transfers"), eq(Integer.class), eq(42L), eq("key-1")))
                .thenReturn(0);
        when(jdbcTemplate.queryForObject(
                contains("FROM accounts"), eq(BigDecimal.class), eq(10L), eq(42L)))
                .thenReturn(new BigDecimal("100.00"));
        when(jdbcTemplate.queryForObject(
                contains("FROM accounts"), eq(BigDecimal.class), eq(20L), eq(42L)))
                .thenReturn(new BigDecimal("200.00"));

        assertThrows(IllegalArgumentException.class, () -> service.transfer(42L, request));
    }

    @Test
    void recordsGoalContributionAndRecalculatesSavedAmount() {
        FinancialPlanningService service = new FinancialPlanningService(jdbcTemplate);
        when(jdbcTemplate.queryForObject(
                contains("financial_goals"), eq(Integer.class), eq(7L), eq(42L)))
                .thenReturn(1);

        service.contributeToGoal(42L, 7L,
                new GoalContributionRequest(new BigDecimal("250.50"), "Emergency fund"));

        verify(jdbcTemplate).update(contains("saved_amount = saved_amount +"), any(), eq(7L), eq(42L));
        verify(jdbcTemplate).update(contains("goal_contributions"), eq(7L), eq(42L),
                eq(new BigDecimal("250.50")), eq("Emergency fund"));
    }
}
