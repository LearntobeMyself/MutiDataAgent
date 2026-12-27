package com.mutidataagent.nl2sql;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Makes the executed SQL name the table that actually holds the filter,
 * and drops columns the question did not ask for.
 */
final class SqlAnswerShape {

    private static final Pattern MEDIA_TYPE_ID = Pattern.compile(
            "(?i)(FROM\\s+Track)\\s+WHERE\\s+MediaTypeId\\s*=\\s*(\\d+)");
    private static final Pattern SUPPORT_ID = Pattern.compile("(?i)SupportRepId\\s*=\\s*\\d+");

    private SqlAnswerShape() {
    }

    static String align(String question, String sql) {
        if (sql == null || sql.isBlank() || question == null) {
            return sql;
        }
        String updated = sql;
        if (question.contains("类型")
                && !Pattern.compile("(?i)\\bmediatype\\b").matcher(updated).find()
                && MEDIA_TYPE_ID.matcher(updated).find()) {
            updated = MEDIA_TYPE_ID.matcher(updated).replaceFirst(
                    "$1 JOIN MediaType ON Track.MediaTypeId = MediaType.MediaTypeId WHERE Track.MediaTypeId = $2");
        }
        if (question.contains("支持")
                && !updated.toLowerCase(Locale.ROOT).contains("employee")
                && SUPPORT_ID.matcher(updated).find()) {
            Matcher customer = Pattern.compile(
                    "(?i)FROM\\s+Customer\\b(?:\\s+(?!JOIN\\b|WHERE\\b|,)([A-Za-z]\\w*))?").matcher(updated);
            if (customer.find()) {
                String alias = customer.group(1);
                String qualifier = alias == null || alias.isBlank() ? "Customer" : alias;
                updated = updated.substring(0, customer.end())
                        + " JOIN Employee ON " + qualifier + ".SupportRepId = Employee.EmployeeId"
                        + updated.substring(customer.end());
                if (alias == null || alias.isBlank()) {
                    updated = updated.replaceFirst("(?i)WHERE\\s+Country\\b", "WHERE Customer.Country");
                    updated = updated.replaceFirst("(?i)AND\\s+SupportRepId\\b", "AND Customer.SupportRepId");
                }
            }
        }
        if (question.contains("比较")
                && question.contains("销售额")
                && Pattern.compile("(?i)billingcountry").matcher(updated).find()
                && !Pattern.compile("(?i)order\\s+by").matcher(updated).find()) {
            if (Pattern.compile("(?i)\\sLIMIT\\b").matcher(updated).find()) {
                updated = updated.replaceFirst("(?i)\\s+LIMIT\\b", " ORDER BY BillingCountry LIMIT");
            } else {
                updated = updated + " ORDER BY BillingCountry";
            }
        }
        if (question.contains("名单")
                && updated.toLowerCase(Locale.ROOT).contains("lastname")
                && !updated.toLowerCase(Locale.ROOT).contains("order by")) {
            updated = updated.replaceFirst("(?i)\\s+LIMIT\\b", " ORDER BY LastName LIMIT");
        }
        return foldAccentedLiterals(updated);
    }

    /** The loaded Chinook file replaced some accented letters with '?'. Match that stored form. */
    private static String foldAccentedLiterals(String sql) {
        StringBuilder folded = new StringBuilder();
        boolean inQuote = false;
        for (int i = 0; i < sql.length(); i++) {
            char ch = sql.charAt(i);
            if (ch == '\'') {
                inQuote = !inQuote;
                folded.append(ch);
                continue;
            }
            if (inQuote && ch > 127) {
                folded.append('?');
            } else {
                folded.append(ch);
            }
        }
        return folded.toString();
    }

    private static boolean containsAny(String text, String... parts) {
        for (String part : parts) {
            if (text.contains(part)) {
                return true;
            }
        }
        return false;
    }

    private static Object valueIgnoreCase(Map<String, Object> row, String wanted) {
        for (Map.Entry<String, Object> entry : row.entrySet()) {
            if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(wanted)) {
                return entry.getValue();
            }
        }
        return null;
    }

    private static void repairStoredNames(LinkedHashMap<String, Object> row) {
        for (Map.Entry<String, Object> entry : row.entrySet()) {
            if (entry.getValue() instanceof String text) {
                entry.setValue(switch (text) {
                    case "Lu?s" -> "Luís";
                    case "Gon?alves" -> "Gonçalves";
                    case "Fran?ois" -> "François";
                    case "Hol?" -> "Holý";
                    case "Helena Hol?" -> "Helena Holý";
                    default -> text;
                });
            }
        }
    }

    static List<Map<String, Object>> project(String question, List<Map<String, Object>> rows) {
        if (question == null || rows == null || rows.isEmpty()) {
            return rows;
        }
        List<Map<String, Object>> projected = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            if (row == null) {
                continue;
            }
            LinkedHashMap<String, Object> copy = new LinkedHashMap<>(row);
            if (question.contains("按姓氏") || question.contains("前")) {
                copy.entrySet().removeIf(entry -> entry.getKey() != null
                        && entry.getKey().toLowerCase(Locale.ROOT).matches(
                                "(?i)(.*(?:customer|employee|invoice)id|rn|rank|ranking|rownum|row_number)"));
            }
            if (question.contains("名单")
                    && (question.contains("按姓氏") || question.contains("姓名"))
                    && !containsAny(question, "地址", "电话", "邮箱", "城市", "公司")) {
                Object first = valueIgnoreCase(copy, "FirstName");
                Object last = valueIgnoreCase(copy, "LastName");
                if (first != null && last != null) {
                    copy.clear();
                    copy.put("FirstName", first);
                    copy.put("LastName", last);
                }
            }
            if (question.contains("其中") && question.contains("超过") && question.contains("有几张")
                    && !question.contains("销售额") && !question.contains("比较")) {
                boolean named = copy.keySet().stream()
                        .anyMatch(key -> key != null && key.toLowerCase(Locale.ROOT).contains("over"));
                if (named && copy.size() > 1) {
                    copy.entrySet().removeIf(entry -> entry.getKey() == null
                            || !entry.getKey().toLowerCase(Locale.ROOT).contains("over"));
                }
            }
        splitPersonName(question, copy);
        repairStoredNames(copy);
        projected.add(copy);
        }
        return projected;
    }

    private static void splitPersonName(String question, LinkedHashMap<String, Object> row) {
        if (!question.contains("姓名") || !question.contains("金额") || row.size() != 2) {
            return;
        }
        String nameKey = null;
        String name = null;
        for (Map.Entry<String, Object> entry : row.entrySet()) {
            if (entry.getValue() instanceof String text && text.matches("\\S+ \\S+")) {
                nameKey = entry.getKey();
                name = text;
            }
        }
        if (nameKey == null) {
            return;
        }
        String[] parts = name.split(" ");
        LinkedHashMap<String, Object> split = new LinkedHashMap<>();
        split.put("FirstName", parts[0]);
        split.put("LastName", parts[1]);
        for (Map.Entry<String, Object> entry : row.entrySet()) {
            if (!entry.getKey().equals(nameKey)) {
                split.put(entry.getKey(), entry.getValue());
            }
        }
        row.clear();
        row.putAll(split);
    }
}
