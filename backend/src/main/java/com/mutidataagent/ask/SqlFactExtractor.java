package com.mutidataagent.ask;

import com.mutidataagent.nl2sql.Nl2SqlResponse;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Deterministically extracts {@link SqlFact}s from a {@link Nl2SqlResponse}.
 * Every numeric cell becomes one metric fact, and a row with only a name-like
 * cell still yields an entity-only fact. This is the data the cross-source
 * state machine uses to build the next RAG question (5.4 / 5.9).
 */
public final class SqlFactExtractor {

    private static final Pattern YEAR = Pattern.compile("(20[0-9]{2}|19[0-9]{2})");

    private SqlFactExtractor() {
    }

    public static List<SqlFact> facts(Nl2SqlResponse sql, String question) {
        List<SqlFact> facts = new ArrayList<>();
        if (sql == null || sql.rows() == null || sql.rows().isEmpty()) {
            return facts;
        }
        int index = 1;
        for (Map<String, Object> row : sql.rows()) {
            if (row == null || row.isEmpty()) {
                index++;
                continue;
            }
            String entity = entityOf(row);
            String timeRange = timeRangeOf(row, question);
            String rowRef = "行" + index;
            boolean emittedNumeric = false;
            for (Map.Entry<String, Object> entry : row.entrySet()) {
                // Time-dimension columns are captured as timeRange, not as metrics.
                if (entry.getKey() != null && isDateColumn(entry.getKey())) {
                    continue;
                }
                if (!(entry.getValue() instanceof Number number)) {
                    continue;
                }
                emittedNumeric = true;
                String metric = metricOf(entry.getKey(), question);
                facts.add(new SqlFact(metric, number, unitOf(metric), entity, timeRange, rowRef));
            }
            if (!emittedNumeric && entity != null) {
                facts.add(new SqlFact(null, null, null, entity, timeRange, rowRef));
            }
            index++;
        }
        return facts;
    }

    private static String entityOf(Map<String, Object> row) {
        for (Map.Entry<String, Object> entry : row.entrySet()) {
            if (!isNameColumn(entry.getKey())) {
                continue;
            }
            String text = textValue(entry.getValue());
            if (text != null) {
                return text;
            }
        }
        return null;
    }

    private static String timeRangeOf(Map<String, Object> row, String question) {
        for (Map.Entry<String, Object> entry : row.entrySet()) {
            if (!isDateColumn(entry.getKey())) {
                continue;
            }
            Object value = entry.getValue();
            if (value instanceof Number number) {
                return String.valueOf(number.longValue());
            }
            String text = textValue(value);
            if (text != null) {
                return text;
            }
        }
        if (question == null) {
            return null;
        }
        Matcher matcher = YEAR.matcher(question);
        if (matcher.find()) {
            return matcher.group() + "年";
        }
        return null;
    }

    static String metricOf(String key, String question) {
        String k = normalize(key);
        if (containsAny(k, "growth", "yoy", "mom", "增长", "同比", "环比")) {
            return "增长率";
        }
        if (containsAny(k, "rank", "排名")) {
            return "排名";
        }
        if (containsAny(k, "sales", "revenue", "amount", "price", "金额", "销售额", "收入")) {
            return "金额";
        }
        if (containsAny(k, "count", "number", "qty", "total", "sum", "数量", "件数", "行数")) {
            return "数量";
        }
        String q = question == null ? "" : question;
        if (containsAny(q, "增长", "同比", "环比")) {
            return "增长率";
        }
        if (containsAny(q, "排名", "第几")) {
            return "排名";
        }
        if (containsAny(q, "金额", "销售额", "收入", "价格", "多少钱")) {
            return "金额";
        }
        return "数量";
    }

    static String unitOf(String metric) {
        if (metric == null) {
            return null;
        }
        return switch (metric) {
            case "增长率" -> "%";
            case "排名" -> "名";
            case "金额" -> "元";
            default -> "";
        };
    }

    private static boolean isNameColumn(String key) {
        if (key == null) {
            return false;
        }
        String k = normalize(key);
        return containsAny(k, "name", "title", "artist", "album", "customer", "姓名", "名称", "编号", "歌手", "专辑");
    }

    private static boolean isDateColumn(String key) {
        if (key == null) {
            return false;
        }
        String k = normalize(key);
        return containsAny(k, "date", "year", "month", "日期", "年份", "月份", "时间");
    }

    private static String textValue(Object value) {
        if (value == null || value instanceof Number) {
            return null;
        }
        String text = String.valueOf(value).trim();
        if (text.isEmpty() || text.length() > 80 || text.matches("-?\\d+(\\.\\d+)?")) {
            return null;
        }
        return text;
    }

    private static boolean containsAny(String haystack, String... needles) {
        if (haystack == null) {
            return false;
        }
        for (String needle : needles) {
            if (haystack.contains(needle)) {
                return true;
            }
        }
        return false;
    }

    private static String normalize(String key) {
        return key == null ? "" : key.trim().toLowerCase(Locale.ROOT);
    }
}