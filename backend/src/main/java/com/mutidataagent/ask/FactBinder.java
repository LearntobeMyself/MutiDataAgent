package com.mutidataagent.ask;

import com.mutidataagent.nl2sql.Nl2SqlResponse;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Deterministic fact reconciliation：把最终回答里的数字（含日期年份）与实体逐项绑定
 * 到 SQL 行或 RAG 文本。任何核心事实绑定不到来源即视为未支撑，不可标 SUCCESS
 * （整改方案 §5.6）。
 */
public final class FactBinder {

    private static final Pattern NUMBER = Pattern.compile("\\d+(?:\\.\\d+)?");

    private FactBinder() {
    }

    public static List<FactBinding> bindings(String answer, Nl2SqlResponse sql, String ragText) {
        List<FactBinding> result = new ArrayList<>();
        if (answer == null || answer.isBlank()) {
            return result;
        }
        Map<String, String> numberRefs = new LinkedHashMap<>();
        Map<String, String> entityRefs = new LinkedHashMap<>();
        indexRows(sql, numberRefs, entityRefs);
        String rag = ragText == null ? "" : ragText;

        Matcher matcher = NUMBER.matcher(answer);
        while (matcher.find()) {
            String span = norm(matcher.group());
            String row = numberRefs.get(span);
            if (row != null) {
                result.add(new FactBinding(span, "SQL", row, true));
            } else if (rag.contains(matcher.group())) {
                result.add(new FactBinding(span, "RAG", "", true));
            } else {
                result.add(new FactBinding(span, null, null, false));
            }
        }

        for (Map.Entry<String, String> entry : entityRefs.entrySet()) {
            if (answer.contains(entry.getKey())) {
                result.add(new FactBinding(entry.getKey(), "SQL", entry.getValue(), true));
            }
        }

        return List.copyOf(result);
    }

    public static boolean fullySupported(List<FactBinding> bindings) {
        return bindings.stream().allMatch(FactBinding::supported);
    }

    /** 最终回答能否标 SUCCESS：所有数字与实体事实都能绑定到 SQL 或 RAG。 */
    public static boolean supportsSuccess(String answer, Nl2SqlResponse sql, String ragText) {
        return fullySupported(bindings(answer, sql, ragText));
    }

    private static void indexRows(
            Nl2SqlResponse sql, Map<String, String> numberRefs, Map<String, String> entityRefs) {
        if (sql == null || sql.rows() == null) {
            return;
        }
        int index = 1;
        for (Map<String, Object> row : sql.rows()) {
            if (row == null) {
                index++;
                continue;
            }
            String rowRef = "行" + index;
            for (Map.Entry<String, Object> entry : row.entrySet()) {
                if (entry.getValue() instanceof Number value) {
                    numberRefs.putIfAbsent(plainNumber(value), rowRef);
                } else if (isNameColumn(entry.getKey())) {
                    String text = textValue(entry.getValue());
                    if (text != null) {
                        entityRefs.putIfAbsent(text, rowRef);
                    }
                }
            }
            index++;
        }
    }

    private static boolean isNameColumn(String key) {
        if (key == null) {
            return false;
        }
        String normalized = key.toLowerCase(Locale.ROOT);
        if (normalized.contains("file")) {
            return false;
        }
        return normalized.equals("name")
                || normalized.equals("title")
                || normalized.equals("artist")
                || normalized.endsWith("name")
                || normalized.endsWith("title")
                || normalized.endsWith("artist");
    }

    private static String textValue(Object value) {
        if (value == null || value instanceof Number) {
            return null;
        }
        String text = String.valueOf(value).trim();
        if (text.isEmpty() || text.length() > 80 || text.chars().allMatch(Character::isDigit)) {
            return null;
        }
        return text;
    }

    private static String plainNumber(Number value) {
        double raw = value.doubleValue();
        if (raw == Math.rint(raw) && !Double.isInfinite(raw) && !Double.isNaN(raw)) {
            return String.valueOf(value.longValue());
        }
        return BigDecimal.valueOf(raw).toPlainString();
    }

    private static String norm(String span) {
        if (span.contains(".")) {
            span = span.replaceAll("0+$", "");
            span = span.replaceAll("\\.$", "");
        }
        return span;
    }
}