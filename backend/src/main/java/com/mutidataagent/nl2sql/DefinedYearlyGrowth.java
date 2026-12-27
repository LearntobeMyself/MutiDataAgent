package com.mutidataagent.nl2sql;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * When the question defines a yearly growth rate and SQL returns the two totals,
 * append that rate. The inputs stay in the result.
 */
public final class DefinedYearlyGrowth {

    private static final Pattern BASE_YEAR = Pattern.compile("除以\\s*((?:19|20)\\d{2})");

    private DefinedYearlyGrowth() {
    }

    /**
     * The first SQL call must keep a user-written growth formula.
     * A paraphrase that only asks for the two yearly totals drops it.
     */
    public static String questionForSql(String userQuestion, String toolQuestion) {
        if (userQuestion == null || userQuestion.isBlank()) {
            return toolQuestion;
        }
        if (definesRate(userQuestion) && !definesRate(toolQuestion)) {
            return userQuestion;
        }
        if (toolQuestion == null || toolQuestion.isBlank()) {
            return userQuestion;
        }
        return toolQuestion;
    }

    public static List<Map<String, Object>> append(String question, List<Map<String, Object>> rows) {
        if (question == null || rows == null || rows.size() != 2 || !definesRate(question) || hasRate(rows)) {
            return rows;
        }
        YearAmount first = read(rows.get(0));
        YearAmount second = read(rows.get(1));
        if (first == null || second == null || first.year == second.year) {
            return rows;
        }
        if (!question.contains(Integer.toString(first.year)) || !question.contains(Integer.toString(second.year))) {
            return rows;
        }
        int baseYear = baseYear(question, first.year, second.year);
        YearAmount base = first.year == baseYear ? first : second.year == baseYear ? second : null;
        if (base == null) {
            return rows;
        }
        YearAmount later = base == first ? second : first;
        if (base.amount == 0.0) {
            return rows;
        }
        double rate = (later.amount - base.amount) / base.amount * 100.0;
        List<Map<String, Object>> copy = new ArrayList<>(rows);
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("GrowthRate", rate);
        copy.add(extra);
        return List.copyOf(copy);
    }

    private static boolean definesRate(String question) {
        if (question == null || question.isBlank()) {
            return false;
        }
        boolean rate = question.contains("增长率") || question.contains("同比") || question.contains("环比");
        return rate && (question.contains("除以") || question.contains("之差"));
    }

    private static boolean hasRate(List<Map<String, Object>> rows) {
        for (Map<String, Object> row : rows) {
            if (row == null) {
                continue;
            }
            for (String key : row.keySet()) {
                String normalized = key == null ? "" : key.toLowerCase(Locale.ROOT);
                if (normalized.contains("growth") || normalized.contains("yoy") || normalized.contains("增长")) {
                    return true;
                }
            }
        }
        return false;
    }

    private static int baseYear(String question, int left, int right) {
        Matcher matcher = BASE_YEAR.matcher(question);
        if (matcher.find()) {
            return Integer.parseInt(matcher.group(1));
        }
        return Math.min(left, right);
    }

    private static YearAmount read(Map<String, Object> row) {
        if (row == null) {
            return null;
        }
        Integer year = null;
        Double amount = null;
        for (Map.Entry<String, Object> entry : row.entrySet()) {
            if (!(entry.getValue() instanceof Number number)) {
                continue;
            }
            if (isYearKey(entry.getKey())) {
                Integer parsed = asYear(number);
                if (parsed != null) {
                    year = parsed;
                }
                continue;
            }
            amount = number.doubleValue();
        }
        if (year == null || amount == null) {
            return null;
        }
        return new YearAmount(year, amount);
    }

    private static boolean isYearKey(String key) {
        String normalized = key == null ? "" : key.toLowerCase(Locale.ROOT);
        return normalized.equals("year") || normalized.equals("yr") || normalized.contains("年");
    }

    private static Integer asYear(Number number) {
        double raw = number.doubleValue();
        if (raw < 1900 || raw > 2100 || raw != Math.rint(raw)) {
            return null;
        }
        return (int) raw;
    }

    private record YearAmount(int year, double amount) {
    }
}
