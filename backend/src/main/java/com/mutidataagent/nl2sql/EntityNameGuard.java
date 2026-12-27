package com.mutidataagent.nl2sql;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Guards the "identity" questions — 谁 / 哪位 / 哪一位 / 哪个 / which / who.
 * <p>
 * Those questions must come back with the entity's display name, not only an aggregate.
 * The failure this prevents: the model answers
 * {@code SELECT COUNT(DISTINCT ArtistId), MAX(cnt) …} → the row is 「275, 21」, so the
 * reply reads 「最多的一位拥有 21 张专辑」 without saying who, and the next turn
 * (「他是谁」) has no referent to bind to — the conversation looks like it lost history.
 */
final class EntityNameGuard {

    private static final Pattern ASKS_IDENTITY = Pattern.compile(
            "谁|哪(?:位|一位|一个|个|张|首|条)|(?:^|[^a-z])(?:who|which)(?:[^a-z]|$)",
            Pattern.CASE_INSENSITIVE);

    /** A display-name column anywhere in the select list (Chinook: Name / Title, AW: FirstName…). */
    private static final Pattern NAME_IN_SELECT = Pattern.compile(
            "\\b(?:name|title|firstname|lastname|fullname)\\b",
            Pattern.CASE_INSENSITIVE);

    /** A quoted literal means the entity is already pinned by WHERE, nothing to return. */
    private static final Pattern HAS_LITERAL = Pattern.compile("'[^']{1,80}'");

    private EntityNameGuard() {
    }

    /**
     * @return true when the question asks for an entity identity but the generated SQL
     *         selects no name column, so the answer can only be a bare number.
     */
    static boolean missingName(String question, String sql) {
        if (question == null || sql == null || sql.isBlank()) {
            return false;
        }
        if (!ASKS_IDENTITY.matcher(question).find()) {
            return false;
        }
        String flat = sql.replaceAll("\\s+", " ").trim();
        if (HAS_LITERAL.matcher(flat).find()) {
            // e.g. SELECT COUNT(*) ... WHERE Name = 'Iron Maiden' — entity already known.
            return false;
        }
        int from = flat.toLowerCase(Locale.ROOT).indexOf(" from ");
        String selectList = from > 0 ? flat.substring(0, from) : flat;
        return !NAME_IN_SELECT.matcher(selectList).find();
    }

    static String correction() {
        return """

                上一次生成的 SQL 只返回了聚合值，没有带回实体的名称。
                这个问题在问「谁 / 哪一位」，必须把实体的名称列一起 SELECT 出来
                （例如 Artist.Name、Album.Title、FirstName 与 LastName 拼接），
                需要时用 GROUP BY 名称列并 ORDER BY 聚合值 DESC LIMIT 1。
                禁止只返回 COUNT / SUM 这类纯数字。
                """;
    }
}
