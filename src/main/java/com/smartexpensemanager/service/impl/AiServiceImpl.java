package com.smartexpensemanager.service.impl;

import com.smartexpensemanager.dto.response.*;
import com.smartexpensemanager.entity.Expense;
import com.smartexpensemanager.entity.User;
import com.smartexpensemanager.exception.ResourceNotFoundException;
import com.smartexpensemanager.repository.ExpenseRepository;
import com.smartexpensemanager.repository.IncomeRepository;
import com.smartexpensemanager.repository.BudgetRepository;
import com.smartexpensemanager.repository.CategoryRepository;
import com.smartexpensemanager.entity.Category;
import com.smartexpensemanager.repository.UserRepository;
import com.smartexpensemanager.service.AiService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class AiServiceImpl implements AiService {

    public AiServiceImpl(UserRepository userRepository, ExpenseRepository expenseRepository,
                         IncomeRepository incomeRepository, BudgetRepository budgetRepository,
                         CategoryRepository categoryRepository) {
        this.userRepository = userRepository;
        this.expenseRepository = expenseRepository;
        this.incomeRepository = incomeRepository;
        this.budgetRepository = budgetRepository;
        this.categoryRepository = categoryRepository;
    }

    private final UserRepository userRepository;
    private final ExpenseRepository expenseRepository;

    private final IncomeRepository incomeRepository;
    private final BudgetRepository budgetRepository;
    private final CategoryRepository categoryRepository;

    private static final Map<String, String> MERCHANT_CATEGORY_MAP = Map.ofEntries(
            Map.entry("swiggy", "Food"),
            Map.entry("zomato", "Food"),
            Map.entry("starbucks", "Food"),
            Map.entry("mcdonalds", "Food"),
            Map.entry("uber", "Transport"),
            Map.entry("ola", "Transport"),
            Map.entry("rapido", "Transport"),
            Map.entry("shell", "Transport"),
            Map.entry("petrol", "Transport"),
            Map.entry("netflix", "Entertainment"),
            Map.entry("spotify", "Entertainment"),
            Map.entry("amazon prime", "Entertainment"),
            Map.entry("cinema", "Entertainment"),
            Map.entry("pvr", "Entertainment"),
            Map.entry("amazon", "Shopping"),
            Map.entry("flipkart", "Shopping"),
            Map.entry("myntra", "Shopping"),
            Map.entry("zara", "Shopping"),
            Map.entry("electricity", "Utilities"),
            Map.entry("broadband", "Utilities"),
            Map.entry("water bill", "Utilities"),
            Map.entry("rent", "Housing"),
            Map.entry("pharmacy", "Healthcare"),
            Map.entry("hospital", "Healthcare"),
            Map.entry("doctor", "Healthcare")
    );

    @Override
    public AiCategorizationResponse categorizeExpense(String merchantOrTitle) {
        if (merchantOrTitle == null || merchantOrTitle.isBlank()) {
            return new AiCategorizationResponse(merchantOrTitle, "General", 0.5);
        }

        String cleaned = merchantOrTitle.trim().toLowerCase(Locale.ROOT);
        for (Map.Entry<String, String> entry : MERCHANT_CATEGORY_MAP.entrySet().stream()
                .sorted(Comparator.comparingInt((Map.Entry<String, String> e) -> e.getKey().length()).reversed().thenComparing(Map.Entry::getKey)).toList()) {
            if (cleaned.contains(entry.getKey())) {
                return new AiCategorizationResponse(merchantOrTitle, entry.getValue(), 0.95);
            }
        }

        return new AiCategorizationResponse(merchantOrTitle, "Other", 0.60);
    }

    @Override
    @Transactional(readOnly = true)
    public AiQueryResponse processNaturalLanguageQuery(Long userId, String queryText) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User", "id", userId));
        LocalDate today = LocalDate.now();
        CopilotQuery.Parsed parsed = CopilotQuery.parse(queryText, today);
        YearMonth month = parsed.month();

        if (parsed.unsupportedPeriod() || (month.isAfter(YearMonth.from(today)) && parsed.intent() != CopilotQuery.Intent.FORECAST)) {
            return answer(queryText, "Please choose one recorded calendar month, such as this month, last month or November 2026.",
                    null, BigDecimal.ZERO, List.of(), List.of(), null);
        }
        if (parsed.intent() == CopilotQuery.Intent.HELP || parsed.intent() == CopilotQuery.Intent.UNSUPPORTED) {
            return answer(queryText, "I can analyze your recorded expenses, income, net savings, category totals, budgets, month-to-month changes and estimate total next-month spending. Ask one of those questions; general-purpose chat is not available.",
                    null, BigDecimal.ZERO, List.of(), List.of("Local financial analytics; no external AI model."), null);
        }
        if (parsed.intent() == CopilotQuery.Intent.FORECAST) {
            return forecast(user, queryText, today);
        }

        List<Expense> expenses = expensesFor(user, month, today);
        Set<String> knownCategories = new TreeSet<>();
        expenses.stream().map(Expense::getCategory).filter(Objects::nonNull).forEach(knownCategories::add);
        List<String> observedMatches = CopilotQuery.categories(parsed.text(), knownCategories);
        categoryRepository.findByIsDefaultTrueOrUserId(userId).stream()
                .filter(c -> "EXPENSE".equalsIgnoreCase(c.getType()))
                .map(Category::getName).filter(Objects::nonNull).forEach(knownCategories::add);
        List<String> categories = observedMatches.isEmpty() ? CopilotQuery.categories(parsed.text(), knownCategories) : observedMatches;
        boolean scoped = !categories.isEmpty();
        if (!scoped && CopilotQuery.asksForCategory(parsed.text()) && parsed.intent() == CopilotQuery.Intent.SUMMARY) {
            return answer(queryText, "I could not identify that expense category. Use an exact category name from your workspace.",
                    null, BigDecimal.ZERO, List.of(), knownCategories.stream().limit(10).toList(), null);
        }
        List<Expense> selected = scoped ? expenses.stream().filter(e -> categories.stream()
                .anyMatch(c -> CopilotQuery.normalize(c).equals(CopilotQuery.normalize(e.getCategory())))).toList() : expenses;
        BigDecimal total = sum(selected);
        String label = scoped ? String.join(", ", categories) : "All expenses";
        String period = month.toString();
        List<String> facts = new ArrayList<>(List.of("Period: " + period + " (" + selected.size() + " recorded transactions)",
                "Amounts are in the workspace's recorded currency units."));
        if (month.equals(YearMonth.from(today))) facts.add("Current month is partial; records through " + today + ".");

        switch (parsed.intent()) {
            case LARGEST_CATEGORY -> {
                var totals = categoryTotals(selected);
                if (totals.isEmpty()) return answer(queryText, "No matching expenses in " + period + ".", label, total, selected, facts, null);
                var largest = totals.entrySet().iterator().next();
                totals.entrySet().stream().limit(5).forEach(e -> facts.add(e.getKey() + ": " + money(e.getValue())));
                return answer(queryText, "Your highest-spending category in " + period + " is " + largest.getKey() + " (" + money(largest.getValue()) + ").",
                        largest.getKey(), largest.getValue(), selected.stream().filter(e -> Objects.equals(e.getCategory(), largest.getKey())).toList(), facts, null);
            }
            case LARGEST_EXPENSE -> {
                var max = selected.stream().max(Comparator.comparing(Expense::getAmount));
                if (max.isEmpty()) return answer(queryText, "No matching expenses in " + period + ".", label, total, List.of(), facts, null);
                Expense expense = max.get();
                return answer(queryText, "Your largest individual expense in " + period + " was " + expense.getTitle() + " (" + money(expense.getAmount()) + ") on " + expense.getExpenseDate() + ".",
                        expense.getCategory(), expense.getAmount(), List.of(expense), facts, null);
            }
            case INCOME, CASHFLOW -> {
                BigDecimal income = orZero(incomeRepository.sumTotalByUserAndIncomeDateBetween(user, month.atDay(1), periodEnd(month, today)));
                BigDecimal allExpenses = sum(expenses);
                BigDecimal net = income.subtract(allExpenses);
                facts.add("Recorded income: " + money(income));
                facts.add("Recorded expenses: " + money(allExpenses));
                facts.add("Net cash flow: " + money(net));
                return answer(queryText, parsed.intent() == CopilotQuery.Intent.INCOME
                                ? "Your recorded income for " + period + " is " + money(income) + "."
                                : "Your recorded net cash flow for " + period + " is " + money(net) + " (income minus expenses; not a bank-account balance).",
                        "All", allExpenses, List.of(), facts, null);
            }
            case COMPARE -> {
                YearMonth previous = month.minusMonths(1);
                // Equal elapsed days for the active month; historical months use complete months.
                LocalDate priorEnd = month.equals(YearMonth.from(today))
                        ? previous.atDay(Math.min(today.getDayOfMonth(), previous.lengthOfMonth())) : previous.atEndOfMonth();
                List<Expense> prior = expenseRepository.findByUserAndExpenseDateBetween(user, previous.atDay(1), priorEnd);
                if (scoped) prior = prior.stream().filter(e -> categories.stream()
                        .anyMatch(c -> CopilotQuery.normalize(c).equals(CopilotQuery.normalize(e.getCategory())))).toList();
                BigDecimal priorTotal = sum(prior);
                BigDecimal change = total.subtract(priorTotal);
                facts.add("Previous period (" + previous.atDay(1) + " to " + priorEnd + "): " + money(priorTotal));
                facts.add("Absolute change: " + money(change));
                if (priorTotal.signum() > 0) facts.add("Percent change: " + money(change.multiply(BigDecimal.valueOf(100)).divide(priorTotal, 2, RoundingMode.HALF_UP)) + "%");
                else facts.add("Percent change is unavailable because the previous recorded total is zero.");
                return answer(queryText, label + " in " + period + ": " + money(total) + ", versus " + money(priorTotal) + " in the comparable prior period.",
                        label, total, selected, facts, null);
            }
            case BUDGET -> {
                var totals = categoryTotals(expenses);
                var budgets = budgetRepository.findByUserAndMonthAndYear(user, month.getMonthValue(), month.getYear());
                if (scoped) budgets = budgets.stream().filter(b -> categories.stream().anyMatch(c -> CopilotQuery.normalize(c).equals(CopilotQuery.normalize(b.getCategory())))).toList();
                if (budgets.isEmpty()) return answer(queryText, "No matching category budgets have been set for " + period + ". Create a budget before assessing spending against its limit.", label, total, selected, facts, "Open Budgets to create a monthly category limit.");
                long exceeded = 0;
                for (var budget : budgets) {
                    BigDecimal spent = totals.entrySet().stream().filter(e -> CopilotQuery.normalize(e.getKey()).equals(CopilotQuery.normalize(budget.getCategory())))
                            .map(Map.Entry::getValue).reduce(BigDecimal.ZERO, BigDecimal::add);
                    BigDecimal remaining = budget.getLimitAmount().subtract(spent);
                    if (remaining.signum() < 0) exceeded++;
                    facts.add(budget.getCategory() + ": " + money(spent) + " of " + money(budget.getLimitAmount()) + "; " + (remaining.signum() < 0 ? money(remaining.abs()) + " over limit" : money(remaining) + " remaining"));
                }
                return answer(queryText, exceeded + " of " + budgets.size() + " matching budgets exceeded their recorded limits in " + period + ".",
                        label, total, selected, facts.stream().limit(20).toList(), exceeded > 0 ? "Review categories that exceeded their recorded budgets." : null);
            }
            case SUMMARY -> {
                categoryTotals(selected).entrySet().stream().limit(5).forEach(e -> facts.add(e.getKey() + ": " + money(e.getValue())));
                return answer(queryText, label + " in " + period + " total " + money(total) + " across " + selected.size() + " recorded transactions.",
                        label, total, selected, facts, null);
            }
            default -> {
                return answer(queryText, "Please ask about a supported recorded spending measure.", label, total, selected, facts, null);
            }
        }
    }

    private AiQueryResponse forecast(User user, String query, LocalDate today) {
        YearMonth current = YearMonth.from(today);
        List<BigDecimal> history = new ArrayList<>();
        List<String> facts = new ArrayList<>();
        for (int lag = 3; lag >= 1; lag--) {
            YearMonth m = current.minusMonths(lag);
            BigDecimal monthly = expenseRepository.sumTotalByUserAndExpenseDateBetween(user, m.atDay(1), m.atEndOfMonth());
            if (monthly == null) return answer(query, "Not enough recorded history for a next-month estimate. I need transactions in each of the last three completed calendar months.", null, BigDecimal.ZERO, List.of(),
                    List.of("No model was run; missing months are not treated as zero spending."), null);
            history.add(monthly);
            facts.add(m + ": " + money(monthly));
        }
        BigDecimal mean = history.stream().reduce(BigDecimal.ZERO, BigDecimal::add).divide(BigDecimal.valueOf(3), 2, RoundingMode.HALF_UP);
        facts.add("Method: arithmetic mean of the previous three completed months; no seasonal model or uncertainty guarantee.");
        AiQueryResponse response = answer(query, "Estimated total spending for " + current.plusMonths(1) + ": " + money(mean) + " in recorded currency units, if past spending is representative.", "All", BigDecimal.ZERO, List.of(), facts, null);
        response.setPredictedNextMonthExpense(mean.doubleValue());
        return response;
    }

    private List<Expense> expensesFor(User user, YearMonth month, LocalDate today) {
        return expenseRepository.findByUserAndExpenseDateBetween(user, month.atDay(1), periodEnd(month, today));
    }

    private static LocalDate periodEnd(YearMonth month, LocalDate today) {
        return month.equals(YearMonth.from(today)) ? today : month.atEndOfMonth();
    }

    private static BigDecimal orZero(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }

    private static BigDecimal sum(List<Expense> expenses) {
        return expenses.stream().map(Expense::getAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static String money(BigDecimal amount) {
        return amount.setScale(2, RoundingMode.HALF_UP).toPlainString();
    }

    private static Map<String, BigDecimal> categoryTotals(List<Expense> expenses) {
        Map<String, BigDecimal> sums = new HashMap<>();
        expenses.forEach(e -> sums.merge(e.getCategory(), e.getAmount(), BigDecimal::add));
        Map<String, BigDecimal> sorted = new LinkedHashMap<>();
        sums.entrySet().stream().sorted(Map.Entry.<String, BigDecimal>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey(Comparator.nullsLast(Comparator.naturalOrder()))))
                .forEach(e -> sorted.put(e.getKey(), e.getValue()));
        return sorted;
    }

    private AiQueryResponse answer(String query, String message, String category, BigDecimal total, List<Expense> expenses, List<String> insights, String action) {
        AiQueryResponse response = new AiQueryResponse(query, message, category, total.doubleValue(),
                expenses.stream().sorted(Comparator.comparing(Expense::getExpenseDate).reversed()).limit(10).map(this::mapToResponse).toList());
        response.setInsights(insights);
        response.setSuggestedAction(action);
        return response;
    }

    @Override
    @Transactional(readOnly = true)
    public AiSummaryResponse generateSpendingSummary(Long userId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User", "id", userId));

        LocalDate now = LocalDate.now();
        LocalDate currStart = now.withDayOfMonth(1);
        LocalDate currEnd = now.withDayOfMonth(now.lengthOfMonth());

        LocalDate prevStart = currStart.minusMonths(1);
        LocalDate prevEnd = currStart.minusDays(1);

        BigDecimal currTotal = expenseRepository.sumTotalByUserAndExpenseDateBetween(user, currStart, currEnd);
        if (currTotal == null) currTotal = BigDecimal.ZERO;

        BigDecimal prevTotal = expenseRepository.sumTotalByUserAndExpenseDateBetween(user, prevStart, prevEnd);
        if (prevTotal == null) prevTotal = BigDecimal.ZERO;

        double overallGrowth = 0.0;
        if (prevTotal.compareTo(BigDecimal.ZERO) > 0) {
            overallGrowth = currTotal.subtract(prevTotal).divide(prevTotal, 4, RoundingMode.HALF_UP).multiply(BigDecimal.valueOf(100)).doubleValue();
        }

        String execSummary = String.format("Your total spending for this month is ₹%.2f. Overall expenses changed by %.1f%% compared to last month.", currTotal, overallGrowth);

        List<String> keyInsights = new ArrayList<>();
        keyInsights.add(String.format("Current month total: ₹%.2f", currTotal));
        keyInsights.add(String.format("Previous month total: ₹%.2f", prevTotal));

        // Category breakdown comparisons
        List<Object[]> currCatSummary = expenseRepository.findCategoryExpensesSummary(user, currStart, currEnd);
        List<Object[]> prevCatSummary = expenseRepository.findCategoryExpensesSummary(user, prevStart, prevEnd);

        Map<String, BigDecimal> currMap = new HashMap<>();
        for (Object[] row : currCatSummary) currMap.put((String) row[0], (BigDecimal) row[1]);

        Map<String, BigDecimal> prevMap = new HashMap<>();
        for (Object[] row : prevCatSummary) prevMap.put((String) row[0], (BigDecimal) row[1]);

        List<String> budgetAlerts = new ArrayList<>();
        List<String> recommendations = new ArrayList<>();

        for (Map.Entry<String, BigDecimal> entry : currMap.entrySet()) {
            String cat = entry.getKey();
            BigDecimal currVal = entry.getValue();
            BigDecimal prevVal = prevMap.getOrDefault(cat, BigDecimal.ZERO);

            if (prevVal.compareTo(BigDecimal.ZERO) > 0) {
                double pct = currVal.subtract(prevVal).divide(prevVal, 4, RoundingMode.HALF_UP).multiply(BigDecimal.valueOf(100)).doubleValue();
                if (pct > 20.0) {
                    budgetAlerts.add(String.format("You spent %.1f%% more on %s compared to last month (₹%.2f vs ₹%.2f).", pct, cat, currVal, prevVal));
                    recommendations.add(String.format("Consider reviewing discretionary purchases in %s.", cat));
                } else if (pct < -10.0) {
                    keyInsights.add(String.format("%s spending decreased by %.1f%%.", cat, Math.abs(pct)));
                }
            }
        }

        if (budgetAlerts.isEmpty()) {
            budgetAlerts.add("All category spending levels are currently within typical thresholds.");
        }
        if (recommendations.isEmpty()) {
            recommendations.add("Keep up your current spending discipline to meet your financial goals.");
        }

        return AiSummaryResponse.builder()
                .executiveSummary(execSummary)
                .keyInsights(keyInsights)
                .budgetAlerts(budgetAlerts)
                .recommendations(recommendations)
                .build();
    }

    @Override
    @Transactional(readOnly = true)
    public AiBudgetSuggestionResponse generateBudgetSuggestions(Long userId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User", "id", userId));

        LocalDate now = LocalDate.now();
        LocalDate currStart = now.withDayOfMonth(1);
        LocalDate currEnd = now.withDayOfMonth(now.lengthOfMonth());

        List<Object[]> catSummary = expenseRepository.findCategoryExpensesSummary(user, currStart, currEnd);
        List<AiBudgetSuggestionResponse.SuggestionItem> suggestions = new ArrayList<>();
        BigDecimal totalPotentialSavings = BigDecimal.ZERO;

        for (Object[] row : catSummary) {
            String cat = (String) row[0];
            BigDecimal currentSpending = (BigDecimal) row[1];

            // Recommend a 15% reduction on high-spending categories (Food, Entertainment, Shopping)
            if (Set.of("Food", "Entertainment", "Shopping").contains(cat)) {
                BigDecimal suggestedLimit = currentSpending.multiply(BigDecimal.valueOf(0.85)).setScale(2, RoundingMode.HALF_UP);
                BigDecimal potentialSavings = currentSpending.subtract(suggestedLimit);
                totalPotentialSavings = totalPotentialSavings.add(potentialSavings);

                suggestions.add(new AiBudgetSuggestionResponse.SuggestionItem(
                        cat,
                        currentSpending,
                        suggestedLimit,
                        potentialSavings,
                        String.format("Reduce %s spending by ₹%.2f to achieve your monthly savings target.", cat, potentialSavings)
                ));
            }
        }

        return AiBudgetSuggestionResponse.builder()
                .targetMonthlySavings(totalPotentialSavings)
                .suggestions(suggestions)
                .build();
    }

    private ExpenseResponse mapToResponse(Expense expense) {
        return ExpenseResponse.builder()
                .id(expense.getId())
                .title(expense.getTitle())
                .amount(expense.getAmount())
                .category(expense.getCategory())
                .description(expense.getDescription())
                .expenseDate(expense.getExpenseDate())
                .userId(expense.getUser().getId())
                .version(expense.getVersion())
                .createdAt(expense.getCreatedAt())
                .build();
    }
}
