package com.smartexpensemanager.service;

import com.smartexpensemanager.dto.response.AiCategorizationResponse;
import com.smartexpensemanager.entity.Budget;
import com.smartexpensemanager.entity.Expense;
import com.smartexpensemanager.entity.User;
import com.smartexpensemanager.repository.*;
import com.smartexpensemanager.service.impl.CopilotQuery;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Optional;
import static org.mockito.Mockito.*;
import com.smartexpensemanager.service.impl.AiServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class AiServiceTest {

    private AiServiceImpl aiService;
    private UserRepository users;
    private ExpenseRepository expenses;
    private IncomeRepository income;
    private BudgetRepository budgets;
    private CategoryRepository categories;
    private User user;

    @BeforeEach
    void setUp() {
        users = mock(UserRepository.class);
        expenses = mock(ExpenseRepository.class);
        income = mock(IncomeRepository.class);
        budgets = mock(BudgetRepository.class);
        categories = mock(CategoryRepository.class);
        user = new User();
        user.setId(7L);
        when(users.findById(7L)).thenReturn(Optional.of(user));
        when(categories.findByIsDefaultTrueOrUserId(7L)).thenReturn(List.of());
        aiService = new AiServiceImpl(users, expenses, income, budgets, categories);
    }

    @Test
    @DisplayName("Should categorize Swiggy as Food")
    void testCategorize_Swiggy() {
        AiCategorizationResponse result = aiService.categorizeExpense("Swiggy Order #1234");
        assertNotNull(result);
        assertEquals("Food", result.getSuggestedCategory());
        assertTrue(result.getConfidenceScore() >= 0.90);
    }

    @Test
    @DisplayName("Should categorize Uber as Transport")
    void testCategorize_Uber() {
        AiCategorizationResponse result = aiService.categorizeExpense("Uber Ride Airport");
        assertNotNull(result);
        assertEquals("Transport", result.getSuggestedCategory());
        assertTrue(result.getConfidenceScore() >= 0.90);
    }

    @Test
    @DisplayName("Should categorize Netflix as Entertainment")
    void testCategorize_Netflix() {
        AiCategorizationResponse result = aiService.categorizeExpense("Netflix Monthly Subscription");
        assertNotNull(result);
        assertEquals("Entertainment", result.getSuggestedCategory());
    }

    @Test
    void largestCategoryIsNotLargestIndividualTransaction() {
        LocalDate day = LocalDate.of(2025, 11, 10);
        when(expenses.findByUserAndExpenseDateBetween(user, day.withDayOfMonth(1), day.withDayOfMonth(30)))
                .thenReturn(List.of(expense("Groceries", "Food & Dining", "60.00", day),
                        expense("Dinner", "Food & Dining", "55.00", day),
                        expense("Laptop", "Tech", "100.00", day)));
        var result = aiService.processNaturalLanguageQuery(7L, "What was my largest category in November 2025?");
        assertEquals("Food & Dining", result.getCategory());
        assertEquals(115.0, result.getTotalSpent());
        assertTrue(result.getAnswer().contains("115.00"));
        assertEquals("RULE_BASED", result.getMode());
        assertFalse(result.getInsights().isEmpty());
        assertEquals(2, result.getMatchingExpenses().size());
    }

    @Test
    void categoryAliasUsesRealDataAndUnknownCategoryDoesNotReturnOverallTotal() {
        LocalDate day = LocalDate.of(2025, 11, 10);
        when(expenses.findByUserAndExpenseDateBetween(user, day.withDayOfMonth(1), day.withDayOfMonth(30)))
                .thenReturn(List.of(expense("Dinner", "Food & Dining", "45.50", day),
                        expense("Books", "Education", "75.00", day)));
        var food = aiService.processNaturalLanguageQuery(7L, "How much did I spend on food in November 2025?");
        assertEquals(45.5, food.getTotalSpent());
        var education = aiService.processNaturalLanguageQuery(7L, "How much did I spend on Education in November 2025?");
        assertEquals(75.0, education.getTotalSpent());
        var unknown = aiService.processNaturalLanguageQuery(7L, "How much did I spend on gardening in November 2025?");
        assertTrue(unknown.getAnswer().contains("could not identify"));
        assertEquals(0.0, unknown.getTotalSpent());
    }

    @Test
    void budgetUsesRecordedLimitAndSpending() {
        LocalDate day = LocalDate.of(2025, 11, 10);
        when(expenses.findByUserAndExpenseDateBetween(user, day.withDayOfMonth(1), day.withDayOfMonth(30)))
                .thenReturn(List.of(expense("Groceries", "Food", "120.00", day)));
        Budget budget = new Budget();
        budget.setCategory("Food");
        budget.setLimitAmount(new BigDecimal("100.00"));
        when(budgets.findByUserAndMonthAndYear(user, 11, 2025)).thenReturn(List.of(budget));
        var result = aiService.processNaturalLanguageQuery(7L, "Which budgets were over limit in November 2025?");
        assertTrue(result.getAnswer().contains("1 of 1"));
        assertTrue(result.getInsights().stream().anyMatch(value -> value.contains("20.00 over limit")));
    }

    @Test
    void cashFlowUsesActualIncomeAndExpenses() {
        LocalDate day = LocalDate.of(2025, 11, 10);
        when(expenses.findByUserAndExpenseDateBetween(user, day.withDayOfMonth(1), day.withDayOfMonth(30)))
                .thenReturn(List.of(expense("Books", "Education", "75.00", day)));
        when(income.sumTotalByUserAndIncomeDateBetween(user, day.withDayOfMonth(1), day.withDayOfMonth(30)))
                .thenReturn(new BigDecimal("500.00"));
        assertTrue(aiService.processNaturalLanguageQuery(7L, "net cash flow November 2025").getAnswer().contains("425.00"));
    }

    @Test
    void forecastsRequireThreeCompletedMonthsAndAreExplicitlyEstimates() {
        YearMonth current = YearMonth.from(LocalDate.now());
        for (int lag = 1; lag <= 3; lag++) {
            YearMonth previous = current.minusMonths(lag);
            when(expenses.sumTotalByUserAndExpenseDateBetween(user, previous.atDay(1), previous.atEndOfMonth()))
                    .thenReturn(BigDecimal.valueOf(100L * lag));
        }
        var forecast = aiService.processNaturalLanguageQuery(7L, "Predict next month expenses");
        assertEquals(200.0, forecast.getPredictedNextMonthExpense());
        assertTrue(forecast.getAnswer().contains("Estimated"));
        YearMonth missing = current.minusMonths(2);
        when(expenses.sumTotalByUserAndExpenseDateBetween(user, missing.atDay(1), missing.atEndOfMonth())).thenReturn(null);
        var insufficient = aiService.processNaturalLanguageQuery(7L, "Predict next month expenses");
        assertNull(insufficient.getPredictedNextMonthExpense());
        assertTrue(insufficient.getAnswer().contains("Not enough"));
    }

    @Test
    void unsupportedQuestionsDoNotInventAnswers() {
        var result = aiService.processNaturalLanguageQuery(7L, "Who won the cricket match?");
        assertTrue(result.getAnswer().contains("general-purpose chat is not available"));
        verifyNoInteractions(expenses);
    }

    @Test
    void parserHandlesNewYearAndExactWords() {
        var today = LocalDate.of(2026, 1, 10);
        assertEquals(YearMonth.of(2025, 12), CopilotQuery.parse("expenses last month", today).month());
        assertEquals(YearMonth.of(2025, 12), CopilotQuery.parse("expenses December", today).month());
        assertEquals(YearMonth.of(2024, 12), CopilotQuery.parse("expenses December 2024", today).month());
        assertEquals(CopilotQuery.Intent.LARGEST_CATEGORY, CopilotQuery.parse("biggest expense category", today).intent());
        assertTrue(CopilotQuery.categories("compare seafood", List.of("Food")).isEmpty());
    }

    @Test
    void merchantCategorizationPrefersMoreSpecificMatch() {
        assertEquals("Entertainment", aiService.categorizeExpense("Amazon Prime").getSuggestedCategory());
    }

    private Expense expense(String title, String category, String amount, LocalDate date) {
        Expense expense = new Expense();
        expense.setTitle(title);
        expense.setCategory(category);
        expense.setAmount(new BigDecimal(amount));
        expense.setExpenseDate(date);
        expense.setUser(user);
        return expense;
    }
}
