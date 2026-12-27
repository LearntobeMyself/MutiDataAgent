package com.mutidataagent.nl2sql.guard;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 标量聚合识别：判断外层 SELECT 是否只由聚合函数组成（COUNT/SUM/AVG/MIN/MAX），
 * 且没有 GROUP BY。这类查询结果恒为一行，再加行数上限没有意义，
 * 演示时还会让人误以为"计数也要分页"。
 *
 * 只处理最外层投影，不做完整 SQL 解析：保守判定，认不出就当作非标量聚合，
 * 继续走原来的 LIMIT 收紧逻辑，保证安全性不下降。
 */
public final class ScalarAggregate {

    private static final Pattern AGGREGATE_CALL = Pattern.compile(
            "\\b(COUNT|SUM|AVG|MIN|MAX)\\s*\\((?:[^()]|\\([^()]*\\))*\\)",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern TRAILING_LIMIT = Pattern.compile(
            "\\s+LIMIT\\s+\\d+(?:\\s*,\\s*\\d+|\\s+OFFSET\\s+\\d+)?\\s*$",
            Pattern.CASE_INSENSITIVE);

    private ScalarAggregate() {
    }

    /** 外层投影是否只含聚合函数（允许别名、逗号、括号与空白）。 */
    public static boolean isScalarAggregate(String sql) {
        if (sql == null || sql.isBlank()) {
            return false;
        }
        String upper = sql.toUpperCase(Locale.ROOT);
        if (upper.contains("GROUP BY")) {
            return false;
        }
        int selectAt = upper.indexOf("SELECT");
        int fromAt = topLevelFrom(upper, selectAt);
        if (selectAt < 0 || fromAt < 0) {
            return false;
        }
        String projection = sql.substring(selectAt + "SELECT".length(), fromAt);
        if (!AGGREGATE_CALL.matcher(projection).find()) {
            return false;
        }
        // 去掉聚合调用、别名、标点后应当为空，否则说明投影里还夹着普通列。
        String rest = AGGREGATE_CALL.matcher(projection).replaceAll(" ");
        rest = rest.replaceAll("(?i)\\bAS\\s+[A-Za-z_][A-Za-z0-9_]*", " ");
        rest = rest.replaceAll("[A-Za-z_][A-Za-z0-9_]*", " ");   // 残留别名
        rest = rest.replaceAll("[,()\\s\"'`]", "");
        return rest.isEmpty();
    }

    /** 去掉结尾的 LIMIT 子句；仅用于标量聚合，语义不受影响。 */
    public static String stripTrailingLimit(String sql) {
        if (sql == null) {
            return null;
        }
        Matcher m = TRAILING_LIMIT.matcher(sql);
        return m.find() ? sql.substring(0, m.start()).trim() : sql;
    }

    /** 找到与外层 SELECT 配对的 FROM 位置（跳过括号内的子查询）。 */
    private static int topLevelFrom(String upperSql, int selectAt) {
        if (selectAt < 0) {
            return -1;
        }
        int depth = 0;
        for (int i = selectAt + "SELECT".length(); i < upperSql.length(); i++) {
            char c = upperSql.charAt(i);
            if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth = Math.max(0, depth - 1);
            } else if (depth == 0 && c == 'F' && upperSql.startsWith("FROM", i)) {
                boolean leftOk = i == 0 || !Character.isLetterOrDigit(upperSql.charAt(i - 1));
                int after = i + 4;
                boolean rightOk = after >= upperSql.length() || !Character.isLetterOrDigit(upperSql.charAt(after));
                if (leftOk && rightOk) {
                    return i;
                }
            }
        }
        return -1;
    }
}
