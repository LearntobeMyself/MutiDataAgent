package com.mutidataagent.nl2sql;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Detects generated SQL that is syntactically valid but drops a dimension or
 * aggregation explicitly requested by the question — or returns a per-entity
 * breakdown when the question asked for a single global total.
 */
final class SqlIntentQuality {

    private static final Pattern SONG = Pattern.compile("(?i)(歌曲|曲目|曲子|\\btracks?\\b)");
    private static final Pattern PURCHASE_QUANTITY =
            Pattern.compile("(?i)(购买数量|购买量|销量|售出数量|quantity\\s+(?:purchased|sold)|purchased\\s+quantity)");
    private static final Pattern AGGREGATE = Pattern.compile("(?i)\\b(SUM|COUNT|AVG)\\s*\\(");
    private static final Pattern TRACK_TABLE = Pattern.compile("(?i)\\bTrack\\b");
    private static final Pattern TRACK_NAME =
            Pattern.compile("(?i)(?:\\bTrack\\s*\\.\\s*Name\\b|\\b\\w+\\s*\\.\\s*Name\\b)");

    /** Global-total cues: one number for the whole set, not a breakdown. */
    private static final Pattern GLOBAL_TOTAL = Pattern.compile(
            "(?i)(总数|总共|合计|一共|总计|共计|"
                    + "grand\\s*total|\\bin\\s+total\\b|altogether|"
                    + "total\\s+(?:number|count|amount|of)|"
                    + "how\\s+many\\b.+(?:\\bin\\s+total\\b|altogether|总共|一共))");

    /** Explicit per-entity / breakdown cues — these SHOULD use GROUP BY. */
    private static final Pattern PER_ENTITY = Pattern.compile(
            "(?i)(各位|各个|各\\s*|每个|每一|分别|按.+分组|分组统计|"
                    + "\\bper\\s+(?:each\\s+)?|\\bby\\s+each\\b|breakdown|"
                    + "for\\s+each\\b)");

    private static final Pattern GROUP_BY = Pattern.compile("(?i)\\bgroup\\s+by\\b");

    private SqlIntentQuality() {
    }

    static boolean isLazy(String question, String sql) {
        return isLazySongQuantity(question, sql) || isGlobalTotalBrokenDown(question, sql);
    }

    static boolean isLazySongQuantity(String question, String sql) {
        if (question == null || sql == null) {
            return false;
        }
        if (!SONG.matcher(question).find() || !PURCHASE_QUANTITY.matcher(question).find()) {
            return false;
        }
        String normalized = sql.trim().toLowerCase(Locale.ROOT);
        return normalized.isEmpty()
                || !TRACK_TABLE.matcher(sql).find()
                || !TRACK_NAME.matcher(sql).find()
                || !AGGREGATE.matcher(sql).find()
                || !normalized.contains("group by");
    }

    /**
     * Question wants one global total, but SQL groups by another dimension
     * (e.g. per-artist AlbumCount when asked for 专辑总数).
     */
    static boolean isGlobalTotalBrokenDown(String question, String sql) {
        if (question == null || sql == null || sql.isBlank()) {
            return false;
        }
        if (!asksGlobalTotal(question) || asksPerEntityBreakdown(question)) {
            return false;
        }
        return GROUP_BY.matcher(sql).find();
    }

    static boolean asksGlobalTotal(String question) {
        return question != null && GLOBAL_TOTAL.matcher(question).find();
    }

    static boolean asksPerEntityBreakdown(String question) {
        if (question == null || question.isBlank()) {
            return false;
        }
        // "各" alone is common; require it not only as part of 总共/合计 etc.
        if (PER_ENTITY.matcher(question).find()) {
            return true;
        }
        // bare 各… (各艺术家) without 总共/合计 on the same ask for breakdown
        return Pattern.compile("各[\\u4e00-\\u9fff]{1,6}").matcher(question).find()
                && !asksGlobalTotal(question);
    }

    static String correction() {
        return correction(null, null);
    }

    static String correction(String question, String sql) {
        if (isGlobalTotalBrokenDown(question, sql)) {
            return """

                    上一句 SQL 把「总数/总共/合计」做成了按实体分行的 GROUP BY，这是错的。
                    问题要的是全局一个数字：用 COUNT 或 SUM，不要 GROUP BY 艺术家/客户等维度。
                    例如「所有艺术家的专辑总数」应类似 SELECT COUNT(*) FROM Album，而不是按 Artist 分组。
                    「客户总数」「曲目一共多少」同理，直接 COUNT 目标表。请重新只输出一条 SQL。
                    """;
        }
        return """

                上一句 SQL 丢掉了问题明确要求的实体维度，不能用原始列加 LIMIT 抽样冒充统计。
                问题询问歌曲的购买数量且没有指定某一首歌时，必须连接歌曲表，返回歌曲名称，
                对明细数量做 SUM，并按歌曲主键和名称分组。请重新只输出 SQL。
                """;
    }
}
