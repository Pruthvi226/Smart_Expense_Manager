package com.smartexpensemanager.service.impl;

import java.time.LocalDate;
import java.time.Month;
import java.time.YearMonth;
import java.time.format.TextStyle;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Deterministic, bounded interpretation of expense-workspace questions. */
public final class CopilotQuery {
    public enum Intent { FORECAST, BUDGET, COMPARE, LARGEST_CATEGORY, LARGEST_EXPENSE, CASHFLOW, INCOME, SUMMARY, HELP, UNSUPPORTED }
    public record Parsed(Intent intent, YearMonth month, String text, boolean unsupportedPeriod) {}
    private static final Map<String, Set<String>> ALIASES = Map.of(
            "food", Set.of("food", "dining", "groceries", "grocery", "restaurants", "restaurant"),
            "transport", Set.of("transport", "transportation", "travel", "commute", "fuel"),
            "health", Set.of("health", "healthcare", "medical", "wellness"),
            "housing", Set.of("housing", "rent"),
            "entertainment", Set.of("entertainment", "subscriptions", "subscription"),
            "shopping", Set.of("shopping", "electronics")
    );

    private CopilotQuery() {}

    public static String normalize(String text) {
        if (text == null) return "";
        return text.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
    }

    public static boolean contains(String text, String term) {
        return (" " + text + " ").contains(" " + term + " ");
    }

    private static boolean any(String text, String... terms) {
        return Arrays.stream(terms).anyMatch(term -> contains(text, term));
    }

    public static Parsed parse(String input, LocalDate today) {
        String text = normalize(input);
        YearMonth current = YearMonth.from(today);
        YearMonth month = current;
        boolean unsupported = any(text, "this year", "last year", "last week", "this week", "yesterday", "today", "last 3 months", "last three months", "last 6 months");
        if (any(text, "last month", "previous month")) month = current.minusMonths(1);
        Matcher year = Pattern.compile("\\b(19\\d{2}|20\\d{2}|2100)\\b").matcher(text);
        Integer explicitYear = year.find() ? Integer.valueOf(year.group()) : null;
        int namedMonths = 0;
        for (Month candidate : Month.values()) {
            String name = candidate.getDisplayName(TextStyle.FULL, Locale.ENGLISH).toLowerCase(Locale.ROOT);
            if (contains(text, name)) {
                namedMonths++;
                int targetYear = explicitYear != null ? explicitYear : current.getYear();
                if (explicitYear == null && candidate.getValue() > current.getMonthValue()) targetYear--;
                month = YearMonth.of(targetYear, candidate);
            }
        }
        if (namedMonths > 1 || explicitYear != null && namedMonths == 0) unsupported = true;

        Intent intent;
        if (any(text, "forecast", "predict", "projection") || (contains(text, "next month") && any(text, "spending", "expenses", "expense", "spend"))) intent = Intent.FORECAST;
        else if (any(text, "compare", "versus", "vs", "trend", "change", "changed", "more than")) intent = Intent.COMPARE;
        else if (any(text, "budget", "budgets", "reduce", "cut", "optimization", "optimize")) intent = Intent.BUDGET;
        else if (any(text, "largest", "biggest", "highest", "top") && any(text, "category", "categories")) intent = Intent.LARGEST_CATEGORY;
        else if (any(text, "largest", "biggest", "highest")) intent = Intent.LARGEST_EXPENSE;
        else if (any(text, "savings", "saved", "save", "cash flow", "cashflow", "net income", "balance")) intent = Intent.CASHFLOW;
        else if (any(text, "income", "earn", "earned", "salary")) intent = Intent.INCOME;
        else if (any(text, "spend", "spent", "spending", "expense", "expenses", "summary", "summarize", "transactions")) intent = Intent.SUMMARY;
        else if (any(text, "help", "hello", "hi", "what can you do")) intent = Intent.HELP;
        else intent = Intent.UNSUPPORTED;
        if (intent == Intent.COMPARE && namedMonths == 0 && any(text, "to last month", "with last month", "vs last month", "this month and last month")) month = current;
        if (intent == Intent.FORECAST && (namedMonths > 0 || explicitYear != null || any(text, "this month", "last month"))) unsupported = true;
        return new Parsed(intent, month, text, unsupported);
    }

    /** Match real category names first, then common aliases. Never use substring matches. */
    public static List<String> categories(String normalizedQuery, Collection<String> known) {
        List<String> exact = known.stream().filter(Objects::nonNull)
                .filter(category -> !normalize(category).isBlank() && contains(normalizedQuery, normalize(category)))
                .sorted(Comparator.comparingInt((String c) -> normalize(c).length()).reversed().thenComparing(Comparator.naturalOrder()))
                .toList();
        if (!exact.isEmpty()) {
            return exact.stream().filter(c -> exact.stream().noneMatch(other ->
                    normalize(other).length() > normalize(c).length() && contains(normalize(other), normalize(c)))).toList();
        }
        Set<String> matched = new TreeSet<>();
        for (var group : new TreeMap<>(ALIASES).entrySet()) {
            if (group.getValue().stream().anyMatch(term -> contains(normalizedQuery, term))) {
                known.stream().filter(Objects::nonNull)
                        .filter(c -> group.getValue().stream().anyMatch(term -> contains(normalize(c), term)))
                        .forEach(matched::add);
            }
        }
        return List.copyOf(matched);
    }

    public static boolean asksForCategory(String text) {
        return any(text, "spend on", "spent on", "spending on", "expenses on");
    }
}
