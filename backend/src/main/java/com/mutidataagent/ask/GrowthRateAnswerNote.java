package com.mutidataagent.ask;

import com.mutidataagent.nl2sql.Nl2SqlResponse;
import com.mutidataagent.tool.ToolResult;

import java.util.Locale;
import java.util.Map;

/**
 * Appends a short Chinese caveat when SQL growth-rate rows show extreme YoY
 * percentages or a zero/tiny prior-year base. Artist "sales" are invoice-line
 * rollups, not a column on Artist and not real industry revenue.
 */
public final class GrowthRateAnswerNote {

    public static final String NOTE = "说明：销售额为曲目开票联表汇总（艺术家→专辑→曲目→发票明细），"
            + "不是 Artist 表字段，也不代表真实行业营收。"
            + "基期（对比年）金额很小时，同比百分比会被放大；"
            + "基期为 0 时增长率为空，无法计算。";

    private GrowthRateAnswerNote() {
    }

    public static String appendIfNeeded(String answer, AskResponse response) {
        if (answer == null || answer.isBlank()) {
            return answer;
        }
        if (!needsNote(response)) {
            return answer;
        }
        if (alreadyExplained(answer)) {
            return answer;
        }
        return answer.trim() + "\n\n" + NOTE;
    }

    public static boolean needsNote(AskResponse response) {
        if (response == null) {
            return false;
        }
        if (needsNote(response.result())) {
            return true;
        }
        if (response.toolResults() == null) {
            return false;
        }
        for (ToolResult result : response.toolResults()) {
            if (result != null && needsNote(result.data())) {
                return true;
            }
        }
        return false;
    }

    public static boolean needsNote(Object data) {
        if (!(data instanceof Nl2SqlResponse sql)) {
            return false;
        }
        return needsNote(sql);
    }

    public static boolean needsNote(Nl2SqlResponse sql) {
        if (sql == null || sql.rows() == null || sql.rows().isEmpty()) {
            return false;
        }
        boolean sawGrowthColumn = false;
        boolean extremeOrNull = false;
        boolean tinyPrior = false;
        for (Map<String, Object> row : sql.rows()) {
            if (row == null || row.isEmpty()) {
                continue;
            }
            for (Map.Entry<String, Object> entry : row.entrySet()) {
                String key = entry.getKey() == null ? "" : entry.getKey();
                Object value = entry.getValue();
                if (isGrowthColumn(key)) {
                    sawGrowthColumn = true;
                    if (value == null) {
                        extremeOrNull = true;
                    } else if (value instanceof Number number) {
                        double raw = number.doubleValue();
                        if (Double.isNaN(raw) || Double.isInfinite(raw) || isExtremeGrowth(raw)) {
                            extremeOrNull = true;
                        }
                    } else if (isExtremeGrowthText(String.valueOf(value))) {
                        extremeOrNull = true;
                    }
                }
                if (isPriorBaseColumn(key) && isTinyPositive(value)) {
                    tinyPrior = true;
                }
            }
        }
        return sawGrowthColumn && (extremeOrNull || tinyPrior);
    }

    public static String toolHint(Nl2SqlResponse sql) {
        if (!needsNote(sql)) {
            return "";
        }
        return "\nnote=" + NOTE;
    }

    private static boolean alreadyExplained(String answer) {
        String text = answer.toLowerCase(Locale.ROOT);
        return answer.contains("基期")
                || answer.contains("开票")
                || answer.contains("曲目开票")
                || text.contains("invoice");
    }

    private static boolean isGrowthColumn(String key) {
        String normalized = normalize(key);
        return normalized.contains("growth")
                || normalized.contains("yoy")
                || normalized.contains("mom")
                || normalized.contains("增长")
                || normalized.contains("同比")
                || normalized.contains("环比");
    }

    private static boolean isPriorBaseColumn(String key) {
        String normalized = normalize(key);
        return normalized.contains("prev")
                || normalized.contains("prior")
                || normalized.contains("base")
                || normalized.contains("last_year")
                || normalized.contains("ly_")
                || normalized.contains("上年")
                || normalized.contains("去年")
                || normalized.contains("基期")
                || normalized.matches(".*sales?_?20(2[0-3]|19).*")
                || normalized.contains("2023");
    }

    private static String normalize(String key) {
        return key == null ? "" : key.trim().toLowerCase(Locale.ROOT);
    }

    /**
     * Chinook demos often return percent points (3300) or ratios (33.0).
     * Treat |x| >= 100 as extreme percent, |x| >= 2 as extreme ratio (>=200%).
     */
    static boolean isExtremeGrowth(double raw) {
        double abs = Math.abs(raw);
        return abs >= 100.0 || abs >= 2.0;
    }

    private static boolean isExtremeGrowthText(String raw) {
        if (raw == null || raw.isBlank() || "null".equalsIgnoreCase(raw.trim())) {
            return true;
        }
        String cleaned = raw.trim().replace("%", "").replace(",", "");
        try {
            return isExtremeGrowth(Double.parseDouble(cleaned));
        } catch (NumberFormatException ex) {
            return false;
        }
    }

    private static boolean isTinyPositive(Object value) {
        if (!(value instanceof Number number)) {
            return false;
        }
        double raw = number.doubleValue();
        return !Double.isNaN(raw) && !Double.isInfinite(raw) && raw > 0.0 && raw < 10.0;
    }
}