package com.mutidataagent.nl2sql.guard;

/**
 * Applies the row cap to the outermost query only. An inner LIMIT (inside a
 * subquery or CTE body) must not satisfy the outer cap, because a caller could
 * otherwise page through all rows by repeating the outer query.
 */
public final class SqlLimitRewriter {

    private SqlLimitRewriter() {
    }

    /**
     * Appends or caps the outer row limit. {@code outerOffset} is non-null only
     * for MySQL {@code LIMIT offset, count}; in that case the row count to cap
     * is the second number.
     */
    public static String apply(String sql, Integer outerLimit, Integer outerOffset, int rowCap) {
        if (outerLimit == null) {
            return sql + " LIMIT " + rowCap;
        }
        if (outerLimit > rowCap) {
            return capOuterLimit(sql, outerOffset, rowCap);
        }
        return sql;
    }

    private static String capOuterLimit(String sql, Integer outerOffset, int rowCap) {
        int limitPos = findOuterLimit(sql);
        if (limitPos < 0) {
            return sql;
        }
        int cursor = skipWhitespace(sql, limitPos + "LIMIT".length());
        int firstStart = cursor;
        while (cursor < sql.length() && Character.isDigit(sql.charAt(cursor))) {
            cursor++;
        }
        if (cursor == firstStart) {
            return sql;
        }
        if (outerOffset == null) {
            return sql.substring(0, firstStart) + rowCap + sql.substring(cursor);
        }
        // MySQL LIMIT offset, count — row count follows the comma.
        cursor = skipWhitespace(sql, cursor);
        if (cursor >= sql.length() || sql.charAt(cursor) != ',') {
            return sql;
        }
        cursor = skipWhitespace(sql, cursor + 1);
        int secondStart = cursor;
        while (cursor < sql.length() && Character.isDigit(sql.charAt(cursor))) {
            cursor++;
        }
        if (cursor == secondStart) {
            return sql;
        }
        return sql.substring(0, secondStart) + rowCap + sql.substring(cursor);
    }

    private static int findOuterLimit(String sql) {
        int depth = 0;
        boolean inString = false;
        int lastLimitPos = -1;
        for (int i = 0; i < sql.length(); i++) {
            char c = sql.charAt(i);
            if (inString) {
                if (c == '\'') {
                    if (i + 1 < sql.length() && sql.charAt(i + 1) == '\'') {
                        i++;
                    } else {
                        inString = false;
                    }
                }
                continue;
            }
            if (c == '\'') {
                inString = true;
            } else if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
            } else if (depth == 0 && (c == 'L' || c == 'l') && matchesLimit(sql, i)) {
                lastLimitPos = i;
            }
        }
        return lastLimitPos;
    }

    private static boolean matchesLimit(String sql, int i) {
        String keyword = "LIMIT";
        if (i + keyword.length() > sql.length()) {
            return false;
        }
        if (!sql.regionMatches(true, i, keyword, 0, keyword.length())) {
            return false;
        }
        boolean leftBoundary = i == 0 || !isIdentifierChar(sql.charAt(i - 1));
        int after = i + keyword.length();
        boolean rightBoundary = after >= sql.length() || !isIdentifierChar(sql.charAt(after));
        return leftBoundary && rightBoundary;
    }

    private static boolean isIdentifierChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_';
    }

    private static int skipWhitespace(String sql, int from) {
        int cursor = from;
        while (cursor < sql.length() && Character.isWhitespace(sql.charAt(cursor))) {
            cursor++;
        }
        return cursor;
    }
}