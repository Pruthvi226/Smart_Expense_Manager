package com.smartexpensemanager.service;

import com.smartexpensemanager.entity.*;
import com.smartexpensemanager.repository.*;
import com.smartexpensemanager.service.impl.AiServiceImpl;
import com.smartexpensemanager.service.impl.CopilotQuery;
import java.math.BigDecimal;
import java.time.*;
import java.time.format.TextStyle;
import java.util.*;
import java.util.stream.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CopilotRegressionTest {
    record Example(YearMonth month, String question, String expected) {}

    // Ten distinct task templates across fifteen fixed calendar periods, including leap February.
    static Stream<Example> examples() {
        return IntStream.range(0, 15).boxed().flatMap(offset -> {
            YearMonth month = YearMonth.of(2023, 12).plusMonths(offset);
            String when = " in " + month.getMonth().getDisplayName(TextStyle.FULL, Locale.ENGLISH) + " " + month.getYear();
            return Stream.of(
                new Example(month, "How much did I spend", (1800 + offset) + ".00"),
                new Example(month, "What was my largest expense", "Rent"),
                new Example(month, "What was my highest spending category", "Housing & Utilities"),
                new Example(month, "How much did I spend on groceries", "350.00"),
                new Example(month, "How much did I spend on Food", "500.00"),
                new Example(month, "How much did I spend at Zomato", "No matching purchases"),
                new Example(month, "How much did I spend on Food and Transport", "600.00"),
                new Example(month, "How much did I spend at Metro", "100.00"),
                new Example(month, "What was my net cash flow", (700 - offset) + ".00"),
                new Example(month, "Explain statistics", "Net cash flow was " + (700 - offset) + ".00")
            ).map(e -> new Example(month, e.question() + when + "?", e.expected()));
        });
    }

    private final User user = new User();
    private final ExpenseRepository expenses = mock(ExpenseRepository.class);
    private final IncomeRepository income = mock(IncomeRepository.class);
    private final AiServiceImpl service;

    CopilotRegressionTest() {
        user.setId(7L);
        UserRepository users = mock(UserRepository.class);
        when(users.findById(7L)).thenReturn(Optional.of(user));
        service = new AiServiceImpl(users, expenses, income, mock(BudgetRepository.class), mock(CategoryRepository.class));
    }

    private Expense row(String title, String category, int amount, LocalDate date) {
        Expense e = new Expense();
        e.setTitle(title);
        e.setCategory(category);
        e.setAmount(BigDecimal.valueOf(amount));
        e.setExpenseDate(date);
        e.setUser(user);
        return e;
    }

    @ParameterizedTest(name="{index} {0}")
    @MethodSource("examples")
    void verifiesLocalFinancialAnswers(Example example) {
        YearMonth month = example.month();
        int offset = (int) java.time.temporal.ChronoUnit.MONTHS.between(YearMonth.of(2023, 12), month);
        LocalDate day = month.atDay(1);
        when(expenses.findByUserAndExpenseDateBetween(user, day, month.atEndOfMonth())).thenReturn(List.of(
            row("Rent", "Housing & Utilities", 1200 + offset, day),
            row("Groceries", "Food & Dining", 350, day),
            row("Restaurant", "Food & Dining", 150, day),
            row("Metro ticket", "Transportation", 100, day)));
        when(income.sumTotalByUserAndIncomeDateBetween(user, day, month.atEndOfMonth())).thenReturn(BigDecimal.valueOf(2500));
        var response = service.processNaturalLanguageQuery(7L, example.question());
        assertTrue(response.getAnswer().contains(example.expected()), response::getAnswer);
        assertEquals("RULE_BASED", response.getMode());
        verify(expenses).findByUserAndExpenseDateBetween(user, day, month.atEndOfMonth());
    }

    @Test
    void neverSubstitutesExpensesForIncomeInComparisons() {
        when(income.sumTotalByUserAndIncomeDateBetween(user, LocalDate.of(2025,11,1), LocalDate.of(2025,11,30)))
                .thenReturn(BigDecimal.valueOf(2500));
        when(income.sumTotalByUserAndIncomeDateBetween(user, LocalDate.of(2025,9,1), LocalDate.of(2025,9,30)))
                .thenReturn(BigDecimal.valueOf(2000));
        var result = service.processNaturalLanguageQuery(7L,"Compare my income in November and September 2025");
        assertTrue(result.getAnswer().contains("2500.00, versus 2000.00"));
        assertTrue(result.getInsights().contains("Percent change: 25.00%"));
        verifyNoInteractions(expenses);
    }

    @Test
    void dateRangesAreInclusiveAcrossYearAndLeapBoundaries() {
        var now = LocalDate.of(2026,1,3);
        var week = CopilotQuery.parse("How much did I spend in the last 7 days?", now);
        assertFalse(week.unsupportedPeriod());
        assertEquals(LocalDate.of(2025,12,28), week.start());
        assertEquals(now, week.end());
        assertEquals(now.minusDays(1), CopilotQuery.parse("income yesterday", now).end());
        var leap = CopilotQuery.parse("Expenses on 29 February 2024", now);
        assertFalse(leap.unsupportedPeriod());
        assertEquals(LocalDate.of(2024,2,29), leap.start());
        assertEquals(leap.start(), leap.end());
        for (String bad : List.of("Expenses on 31 April 2025", "expenses last 900 days",
                "expenses last 5 months", "budget today", "expenses last week", "expenses next year"))
            assertTrue(CopilotQuery.parse(bad, now).unsupportedPeriod(), bad);
    }

    @Test
    void rejectsUnsupportedScopeBeforeReportingTotals() {
        for (String q : List.of("Predict my food expenses next month", "What is my bank balance?",
                "Compare savings with last month", "Predict next month income", "Transfer money today")) {
            var result = service.processNaturalLanguageQuery(7L, q);
            assertNull(result.getPredictedNextMonthExpense());
            assertFalse(result.getAnswer().contains("All expenses"));
        }
        verifyNoInteractions(expenses, income);
    }
}
