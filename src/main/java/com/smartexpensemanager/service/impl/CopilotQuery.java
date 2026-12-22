package com.smartexpensemanager.service.impl;

import java.time.LocalDate;
import java.time.Month;
import java.time.YearMonth;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Deterministic, bounded interpretation of expense-workspace questions. */
public final class CopilotQuery {
    public enum Intent { FORECAST, BUDGET, COMPARE, LARGEST_CATEGORY, LARGEST_EXPENSE, CASHFLOW, INCOME, OVERVIEW, SUMMARY, HELP, UNSUPPORTED }
    public record Parsed(Intent intent, YearMonth month, String text, boolean unsupportedPeriod,
                         LocalDate start, LocalDate end, YearMonth comparison, boolean daily) {}
    private static final String MONTHS = "january|february|march|april|may|june|july|august|september|october|november|december";
    private static final Pattern MONTH = Pattern.compile("\\b(" + MONTHS + ")\\b");
    private static final Pattern DATE = Pattern.compile("\\b([0-9]{1,2}) (" + MONTHS + ")(?: [0-9]{4})?\\b");
    private static final Pattern DAYS = Pattern.compile("\\b(?:past|last) (\\d{1,3}) days?\\b");
    private static final Pattern SUBJECT = Pattern.compile(
            "\\b(at|on|from) (.+?)(?= (?:in|for|during|over|this|last|past|today|yesterday|vs|versus|compared|with|to|" + MONTHS + ")\\b|$)");
    private static final Map<String, Set<String>> ALIASES = Map.of(
            "food", Set.of("food", "dining"),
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

    static boolean any(String text, String... terms) {
        return Arrays.stream(terms).anyMatch(term -> contains(text, term));
    }

    public static Parsed parse(String input, LocalDate today) {
        String text = normalize(input);
        YearMonth current = YearMonth.from(today);
        boolean prior = any(text, "last month", "previous month");
        YearMonth month = prior ? current.minusMonths(1) : current;
        Matcher year = Pattern.compile("\\b(19\\d{2}|20\\d{2}|2100)\\b").matcher(text);
        Integer explicitYear = year.find() ? Integer.valueOf(year.group()) : null;
        boolean unsupported = explicitYear != null && year.find();
        List<YearMonth> named = new ArrayList<>();
        Matcher months = MONTH.matcher(text);
        while (months.find()) {
            Month candidate = Month.valueOf(months.group().toUpperCase(Locale.ROOT));
            int target = explicitYear != null ? explicitYear : current.getYear() - (candidate.getValue() > current.getMonthValue() ? 1 : 0);
            named.add(YearMonth.of(target, candidate));
        }
        if (!named.isEmpty()) month = named.getFirst();
        if (named.size() > 2 || explicitYear != null && named.isEmpty()) unsupported = true;

        Intent intent;
        if (any(text, "forecast", "predict", "projection") || (contains(text, "next month") && any(text, "spending", "expenses", "expense", "spend"))) intent = Intent.FORECAST;
        else if (any(text, "compare", "versus", "vs", "trend", "change", "changed", "more than")) intent = Intent.COMPARE;
        else if (any(text, "explain statistics", "overview", "financial summary", "explain my statistics")) intent = Intent.OVERVIEW;
        else if (any(text, "budget", "budgets", "reduce", "cut", "optimization", "optimize")) intent = Intent.BUDGET;
        else if (any(text, "largest", "biggest", "highest", "top") && any(text, "category", "categories")) intent = Intent.LARGEST_CATEGORY;
        else if (any(text, "largest", "biggest", "highest")) intent = Intent.LARGEST_EXPENSE;
        else if (any(text, "savings", "saved", "save", "cash flow", "cashflow", "net income", "balance")) intent = Intent.CASHFLOW;
        else if (any(text, "income", "earn", "earned", "salary")) intent = Intent.INCOME;
        else if (any(text, "spend", "spent", "spending", "expense", "expenses", "summary", "summarize", "transactions")) intent = Intent.SUMMARY;
        else if (any(text, "help", "hello", "hi", "what can you do")) intent = Intent.HELP;
        else intent = Intent.UNSUPPORTED;
        if (any(text, "balance", "balances", "account number", "send money", "transfer", "delete", "remove", "pay", "invest", "what if"))
            intent = Intent.UNSUPPORTED;
        if (intent == Intent.COMPARE && named.isEmpty() && prior &&
                any(text, "to last month", "with last month", "vs last month", "versus last month", "this month", "with previous month"))
            month = current;
        YearMonth comparison = month.minusMonths(1);
        if (named.size() == 2) {
            if (intent != Intent.COMPARE || named.get(0).equals(named.get(1))) unsupported = true;
            month = Collections.max(named);
            comparison = Collections.min(named);
        }
        LocalDate start = month.atDay(1);
        LocalDate end = month.equals(current) ? today : month.atEndOfMonth();
        Matcher date = DATE.matcher(text);
        Matcher days = DAYS.matcher(text);
        boolean daily = false;
        if (date.find()) {
            int day = Integer.parseInt(date.group(1));
            if (day < 1 || day > month.lengthOfMonth() || date.find()) unsupported = true;
            else start = end = month.atDay(day);
            daily = true;
        } else if (days.find()) {
            int count = Integer.parseInt(days.group(1));
            if (count < 1 || count > 366 || days.find()) unsupported = true;
            else start = today.minusDays(count - 1L);
            daily = true;
        } else if (any(text, "yesterday", "today")) {
            start = end = contains(text, "yesterday") ? today.minusDays(1) : today;
            daily = true;
        }
        String residue = DAYS.matcher(DATE.matcher(text).replaceAll(" ")).replaceAll(" ");
        if (any(residue, "week", "weeks", "quarter", "year", "years", "weekend", "weekends", "months", "days", "ytd", "since", "between")
                || residue.replaceAll("\\b(?:19\\d{2}|20\\d{2}|2100)\\b"," ").matches(".*\\b[0-9]+\\b.*")
                || (daily && (prior || contains(text,"this month") || (named.size()>0 && !DATE.matcher(text).find())
                    || any(text, "today", "yesterday") && (DAYS.matcher(text).find() || DATE.matcher(text).find())
                    || any(text, "today") && any(text, "yesterday")
                    || intent == Intent.COMPARE || intent == Intent.BUDGET || intent == Intent.FORECAST))
                || end.isAfter(today) || (intent != Intent.FORECAST && contains(text,"next month"))
                || (intent == Intent.FORECAST && (!named.isEmpty() || prior || contains(text, "this month"))))
            unsupported = true;
        return new Parsed(intent, month, text, unsupported, start, end, comparison, daily);
    }

    public record Subject(String name, boolean title) {}

    public static Subject subject(String text) {
        Matcher m = SUBJECT.matcher(text);
        if (!m.find()) return null;
        String term = m.group(2);
        if (term.matches("(?:today|yesterday|this month|last month|[0-9].*|" + MONTHS + ")(?: [0-9]{4})?")) return null;
        return new Subject(term, !m.group(1).equals("on"));
    }

    public static boolean totalForecast(String text) {
        return text.matches("(?:please |can you |could you )?(?:predict|forecast|estimate|project|what will|what is|how much will) " +
                "(?:(?:the|for|my|i|total|projected|expected|s|next|month|expenses|expense|spending|spend|be|in|forecast|of) ?)+")
                && any(text, "expenses", "expense", "spending", "spend");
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
