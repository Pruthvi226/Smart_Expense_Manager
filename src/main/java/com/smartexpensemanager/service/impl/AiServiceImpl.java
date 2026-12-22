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
            return answer(queryText, "Choose one recorded month, a date like 10 November 2025, or the last 7 days. Use calendar months for budgets and comparisons.",
                    null, BigDecimal.ZERO, List.of(), List.of(), null);
        }
        if (parsed.intent() == CopilotQuery.Intent.HELP || parsed.intent() == CopilotQuery.Intent.UNSUPPORTED) {
            return answer(queryText, "I can analyze your recorded expenses, income, net savings, category totals, budgets, month-to-month changes and estimate total next-month spending. Ask one of those questions; general-purpose chat is not available.",
                    null, BigDecimal.ZERO, List.of(), List.of("Local financial analytics; no external AI model."), null);
        }
        if (parsed.intent() == CopilotQuery.Intent.FORECAST) {
            if (!CopilotQuery.totalForecast(parsed.text())) {
                return clarify(queryText, "I can forecast total expenses only. Ask for next month's total expenses or a historical category total.");
            }
            return forecast(user, queryText, today);
        }

        String text = parsed.text();
        String period = parsed.daily() ? parsed.start() + " through " + parsed.end() : month.toString();
        var subject = CopilotQuery.subject(text);
        boolean compare = parsed.intent() == CopilotQuery.Intent.COMPARE;
        boolean compareIncome = compare && CopilotQuery.any(text, "income", "earnings", "salary", "earned");
        if (compare && (CopilotQuery.any(text, "cash flow", "savings", "budget", "budgets") ||
                compareIncome && CopilotQuery.any(text, "expenses", "spending", "spent"))) {
            return clarify(queryText, "Compare either income or expenses across two months.");
        }
        if (compareIncome) {
            if (subject != null) return clarify(queryText, "Only total recorded income can be compared.");
            return comparison(queryText, parsed, today, "Income",
                    orZero(incomeRepository.sumTotalByUserAndIncomeDateBetween(user, parsed.start(), parsed.end())),
                    orZero(incomeRepository.sumTotalByUserAndIncomeDateBetween(user, parsed.comparison().atDay(1), comparisonEnd(parsed, today))),
                    List.of(), true);
        }
        List<Expense> expenses = expenseRepository.findByUserAndExpenseDateBetween(user, parsed.start(), parsed.end());
        List<Expense> prior = compare ? expenseRepository.findByUserAndExpenseDateBetween(user,
                parsed.comparison().atDay(1), comparisonEnd(parsed, today)) : List.of();
        Set<String> observed = new TreeSet<>();
        for (var rows : List.of(expenses, prior))
            rows.stream().map(Expense::getCategory).filter(Objects::nonNull).forEach(observed::add);
        Set<String> known = new TreeSet<>(observed);
        categoryRepository.findByIsDefaultTrueOrUserId(userId).stream()
                .filter(c -> "EXPENSE".equalsIgnoreCase(c.getType()))
                .map(Category::getName).filter(Objects::nonNull).forEach(known::add);

        String filter = subject == null ? text : subject.name();
        List<String> categories = resolveCategories(filter, observed, known);
        boolean title = subject != null && (subject.title() || categories.isEmpty());
        if (title && !subject.title() && List.of(expenses, prior).stream().flatMap(Collection::stream)
                .noneMatch(e -> matchesTitle(e, filter))) {
            return answer(queryText, "I could not identify that expense category or purchase title. Try an exact category or ask about spending at a merchant.",
                    null, BigDecimal.ZERO, List.of(), known.stream().limit(10).toList(), null);
        }
        if (title && parsed.intent() == CopilotQuery.Intent.BUDGET)
            return clarify(queryText, "Choose a budget category rather than a purchase title.");
        boolean scoped = title || !categories.isEmpty();
        if (scoped && (parsed.intent() == CopilotQuery.Intent.INCOME || parsed.intent() == CopilotQuery.Intent.CASHFLOW
                || parsed.intent() == CopilotQuery.Intent.OVERVIEW))
            return clarify(queryText, "Income and net cash flow are available for the whole period only.");
        if (!scoped && CopilotQuery.any(text, "at", "from", "for") && !text.matches(".* for (?:this month|last month|today|yesterday|(?:the )?(?:last|past) [0-9]+ days)"))
            return clarify(queryText, "Which expense category or purchase title should I use?");
        java.util.function.Predicate<Expense> matches = e -> title ? matchesTitle(e, filter)
                : !scoped || categories.stream().anyMatch(c -> sameName(c, e.getCategory()));
        List<Expense> selected = expenses.stream().filter(matches).toList();
        BigDecimal total = sum(selected);
        String label = title ? "Purchases matching “" + filter + "”" : scoped ? String.join(", ", categories) : "All expenses";
        List<String> facts = new ArrayList<>(List.of("Period: " + period + " (" + selected.size() + " recorded transactions)",
                "Amounts are in the workspace's recorded currency units."));
        if (month.equals(YearMonth.from(today)) && !parsed.daily()) facts.add("Current month is partial through " + today + ".");
        if (compare) return comparison(queryText, parsed, today, label, total,
                sum(prior.stream().filter(matches).toList()), selected, false);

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
            case INCOME, CASHFLOW, OVERVIEW -> {
                BigDecimal income = orZero(incomeRepository.sumTotalByUserAndIncomeDateBetween(user, parsed.start(), parsed.end()));
                BigDecimal allExpenses = sum(expenses);
                BigDecimal net = income.subtract(allExpenses);
                facts.add("Recorded income: " + money(income));
                facts.add("Recorded expenses: " + money(allExpenses));
                facts.add("Net cash flow: " + money(net));
                if (parsed.intent() == CopilotQuery.Intent.OVERVIEW) {
                    if (income.signum() > 0)
                        facts.add("Savings rate: " + money(net.multiply(BigDecimal.valueOf(100)).divide(income, 2, RoundingMode.HALF_UP)) + "%");
                    categoryTotals(expenses).entrySet().stream().limit(5).forEach(e -> facts.add(e.getKey() + ": " + money(e.getValue())));
                    return answer(queryText, "In " + period + " you recorded " + money(income) + " in income and "
                            + money(total) + " in expenses. Net cash flow was " + money(net) + ".", "All", total, expenses, facts, null);
                }
                return answer(queryText, parsed.intent() == CopilotQuery.Intent.INCOME
                                ? "Your recorded income for " + period + " is " + money(income) + "."
                                : "Your recorded net cash flow for " + period + " is " + money(net) + " (income minus expenses; not a bank-account balance).",
                        "All", allExpenses, List.of(), facts, null);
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
                if (title && selected.isEmpty())
                    return answer(queryText, "No matching purchases for “" + filter + "” in " + period + ".", label, total, selected, facts, null);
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

    private AiQueryResponse clarify(String query, String message) {
        return answer(query, message, null, BigDecimal.ZERO, List.of(), List.of(), null);
    }

    private static boolean sameName(String a, String b) {
        return CopilotQuery.normalize(a).equals(CopilotQuery.normalize(b));
    }

    private static boolean matchesTitle(Expense e, String term) {
        return CopilotQuery.contains(CopilotQuery.normalize(e.getTitle()), term);
    }

    private static List<String> resolveCategories(String filter, Set<String> observed, Set<String> known) {
        // Resolve each requested category independently, including months without transactions.
        List<String> exact = known.stream().filter(c -> sameName(c, filter)).toList();
        if (!exact.isEmpty()) return exact;
        Set<String> resolved = new TreeSet<>();
        for (String part : filter.split(" and ")) {
            List<String> names = CopilotQuery.categories(part, observed);
            if (names.isEmpty()) names = CopilotQuery.categories(part, known);
            if (names.isEmpty()) return List.of();
            resolved.addAll(names);
        }
        return List.copyOf(resolved);
    }

    private static LocalDate comparisonEnd(CopilotQuery.Parsed parsed, LocalDate today) {
        YearMonth prior = parsed.comparison();
        return parsed.month().equals(YearMonth.from(today))
                ? prior.atDay(Math.min(today.getDayOfMonth(), prior.lengthOfMonth())) : prior.atEndOfMonth();
    }

    private AiQueryResponse comparison(String query, CopilotQuery.Parsed parsed, LocalDate today, String label,
                                       BigDecimal total, BigDecimal previous, List<Expense> selected, boolean income) {
        BigDecimal delta = total.subtract(previous);
        List<String> facts = new ArrayList<>();
        facts.add("Period: " + parsed.start() + " to " + parsed.end());
        facts.add("Previous period: " + parsed.comparison().atDay(1) + " to " + comparisonEnd(parsed, today));
        facts.add("Change: " + money(delta));
        facts.add(previous.signum() > 0
                ? "Percent change: " + money(delta.multiply(BigDecimal.valueOf(100)).divide(previous, 2, RoundingMode.HALF_UP)) + "%"
                : "Percent change is unavailable because the previous recorded total is zero.");
        return answer(query, label + " in " + parsed.month() + ": " + money(total) + ", versus " + money(previous)
                + " in " + parsed.comparison() + ".", label, income ? null : total, selected, facts, null);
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
        AiQueryResponse response = new AiQueryResponse(query, message, category, total == null ? null : total.doubleValue(),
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
        LocalDate currEnd = now;

        LocalDate prevStart = currStart.minusMonths(1);
        LocalDate prevEnd = prevStart.withDayOfMonth(Math.min(now.getDayOfMonth(), prevStart.lengthOfMonth()));

        BigDecimal currTotal = expenseRepository.sumTotalByUserAndExpenseDateBetween(user, currStart, currEnd);
        if (currTotal == null) currTotal = BigDecimal.ZERO;

        BigDecimal prevTotal = expenseRepository.sumTotalByUserAndExpenseDateBetween(user, prevStart, prevEnd);
        if (prevTotal == null) prevTotal = BigDecimal.ZERO;

        double overallGrowth = 0.0;
        if (prevTotal.compareTo(BigDecimal.ZERO) > 0) {
            overallGrowth = currTotal.subtract(prevTotal).divide(prevTotal, 4, RoundingMode.HALF_UP).multiply(BigDecimal.valueOf(100)).doubleValue();
        }

        String execSummary = "Your recorded spending this month is " + money(currTotal) + ". " +
                (prevTotal.signum() > 0 ? String.format(Locale.ROOT, "Change against the comparable prior period is %.1f%%.", overallGrowth)
                        : "Percent change unavailable for a zero prior total.");

        List<String> keyInsights = new ArrayList<>();
        keyInsights.add(String.format("Current month total: %.2f", currTotal));
        keyInsights.add(String.format("Previous month total: %.2f", prevTotal));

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
                    budgetAlerts.add(String.format("You spent %.1f%% more on %s compared to last month (%.2f vs %.2f).", pct, cat, currVal, prevVal));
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
        LocalDate currEnd = now;

        List<Object[]> catSummary = expenseRepository.findCategoryExpensesSummary(user, currStart, currEnd);
        List<AiBudgetSuggestionResponse.SuggestionItem> suggestions = new ArrayList<>();
        BigDecimal totalPotentialSavings = BigDecimal.ZERO;

        for (Object[] row : catSummary) {
            String cat = (String) row[0];
            BigDecimal currentSpending = (BigDecimal) row[1];

            // Recommend a 15% reduction on high-spending categories (Food, Entertainment, Shopping)
            if (Set.of("food", "food dining", "entertainment", "shopping").contains(CopilotQuery.normalize(cat))) {
                BigDecimal suggestedLimit = currentSpending.multiply(BigDecimal.valueOf(0.85)).setScale(2, RoundingMode.HALF_UP);
                BigDecimal potentialSavings = currentSpending.subtract(suggestedLimit);
                totalPotentialSavings = totalPotentialSavings.add(potentialSavings);

                suggestions.add(new AiBudgetSuggestionResponse.SuggestionItem(
                        cat,
                        currentSpending,
                        suggestedLimit,
                        potentialSavings,
                        String.format("Reduce %s spending by %.2f in an illustrative 15%% reduction scenario.", cat, potentialSavings)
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
