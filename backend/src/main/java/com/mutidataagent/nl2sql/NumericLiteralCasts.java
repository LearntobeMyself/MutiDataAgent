package com.mutidataagent.nl2sql;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * This AdventureWorks PostgreSQL port stores price columns as numeric.
 * A literal cast such as {@code 1000::money} is rejected by the database.
 */
public final class NumericLiteralCasts {

    private static final Pattern MONEY = Pattern.compile("(?i)::\\s*money\\b");

    private NumericLiteralCasts() {
    }

    public static String dropMoney(String sql) {
        if (sql == null || sql.isEmpty()) {
            return sql;
        }
        Matcher matcher = MONEY.matcher(sql);
        StringBuilder out = new StringBuilder();
        int cursor = 0;
        boolean changed = false;
        while (matcher.find()) {
            if (insideString(sql, matcher.start())) {
                continue;
            }
            int numberEnd = endOfNumericLiteral(sql, matcher.start());
            if (numberEnd < 0) {
                continue;
            }
            out.append(sql, cursor, numberEnd);
            cursor = matcher.end();
            changed = true;
        }
        if (!changed) {
            return sql;
        }
        out.append(sql.substring(cursor));
        return out.toString();
    }

    private static int endOfNumericLiteral(String sql, int castStart) {
        int index = castStart - 1;
        while (index >= 0 && Character.isWhitespace(sql.charAt(index))) {
            index--;
        }
        int end = index + 1;
        boolean sawDigit = false;
        while (index >= 0 && Character.isDigit(sql.charAt(index))) {
            sawDigit = true;
            index--;
        }
        if (sawDigit && index >= 0 && sql.charAt(index) == '.') {
            int fraction = index - 1;
            boolean sawFraction = false;
            while (fraction >= 0 && Character.isDigit(sql.charAt(fraction))) {
                sawFraction = true;
                fraction--;
            }
            if (sawFraction) {
                index = fraction;
            }
        }
        if (!sawDigit || index >= 0 && (Character.isLetter(sql.charAt(index)) || sql.charAt(index) == '_')) {
            return -1;
        }
        return end;
    }

    private static boolean insideString(String sql, int index) {
        boolean inside = false;
        for (int i = 0; i < index; i++) {
            if (sql.charAt(i) != '\'') {
                continue;
            }
            if (inside && i + 1 < sql.length() && sql.charAt(i + 1) == '\'') {
                i++;
                continue;
            }
            inside = !inside;
        }
        return inside;
    }
}
