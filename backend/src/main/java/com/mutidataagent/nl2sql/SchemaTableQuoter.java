package com.mutidataagent.nl2sql;

import com.mutidataagent.nl2sql.schema.ColumnDef;
import com.mutidataagent.nl2sql.schema.RelationDef;
import com.mutidataagent.nl2sql.schema.SchemaCatalog;
import com.mutidataagent.nl2sql.schema.TableDef;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * PostgreSQL folds unquoted names to lowercase. AdventureWorks stores mixed-case
 * schema and table names, so linked names are quoted before execution.
 */
public final class SchemaTableQuoter {

    private SchemaTableQuoter() {
    }

    public static String quote(String sql, Set<String> tables) {
        if (sql == null || tables == null || tables.isEmpty()) {
            return sql;
        }
        List<String> names = new ArrayList<>();
        for (String table : tables) {
            if (table != null && table.indexOf('.') > 0 && table.indexOf('.') < table.length() - 1) {
                names.add(table);
            }
        }
        names.sort(Comparator.comparingInt(String::length).reversed());
        String quoted = sql;
        for (String table : names) {
            int dot = table.indexOf('.');
            String schema = table.substring(0, dot);
            String name = table.substring(dot + 1);
            String replacement = "\"" + schema + "\".\"" + name + "\"";
            Pattern pattern = Pattern.compile(
                    "(?i)(?<![\\w\"])" + Pattern.quote(schema) + "\\s*\\.\\s*" + Pattern.quote(name) + "(?![\\w\"])");
            quoted = pattern.matcher(quoted).replaceAll(Matcher.quoteReplacement(replacement));
        }
        return quoted;
    }

    /**
     * Quotes mixed-case columns after tables. Unquoted PostgreSQL names fold to
     * lowercase, and AdventureWorks columns are mixed case.
     */
    public static String quote(String sql, Set<String> tables, SchemaCatalog catalog) {
        String quoted = quote(sql, tables);
        if (catalog == null || quoted == null) {
            return quoted;
        }
        List<String> columns = new ArrayList<>(columnNames(tables, catalog));
        columns.sort(Comparator.comparingInt(String::length).reversed());
        for (String column : columns) {
            quoted = quoteOutsideLiterals(quoted, column);
        }
        if (mixedCaseCatalog(catalog)) {
            quoted = quoteRemainingCamelCase(quoted);
        }
        return quoted;
    }

    /**
     * AdventureWorks keeps mixed-case identifiers. Any camel-case name the model
     * writes, including a join column that is not listed on the linked table, is
     * quoted so PostgreSQL does not fold it to lowercase.
     */
    private static String quoteRemainingCamelCase(String sql) {
        StringBuilder out = new StringBuilder(sql.length() + 16);
        int index = 0;
        while (index < sql.length()) {
            char current = sql.charAt(index);
            if (current == '\'') {
                int end = endOfLiteral(sql, index, '\'');
                out.append(sql, index, end);
                index = end;
                continue;
            }
            if (current == '"') {
                int end = endOfLiteral(sql, index, '"');
                out.append(sql, index, end);
                index = end;
                continue;
            }
            if (Character.isLetter(current) || current == '_') {
                int end = index + 1;
                while (end < sql.length()) {
                    char next = sql.charAt(end);
                    if (Character.isLetterOrDigit(next) || next == '_') {
                        end++;
                    } else {
                        break;
                    }
                }
                String token = sql.substring(index, end);
                if (camelCase(token) && !SQL_WORDS.contains(token.toLowerCase(Locale.ROOT))) {
                    out.append('"').append(token).append('"');
                } else {
                    out.append(token);
                }
                index = end;
                continue;
            }
            out.append(current);
            index++;
        }
        return out.toString();
    }

    private static String quoteOutsideLiterals(String sql, String column) {
        if (column == null || column.isBlank() || sql == null) {
            return sql;
        }
        Pattern pattern = Pattern.compile("(?<![\\w\"])" + Pattern.quote(column) + "(?![\\w\"])");
        Matcher matcher = pattern.matcher(sql);
        StringBuilder out = new StringBuilder();
        int cursor = 0;
        while (matcher.find()) {
            if (insideLiteral(sql, matcher.start())) {
                continue;
            }
            out.append(sql, cursor, matcher.start());
            out.append('"').append(column).append('"');
            cursor = matcher.end();
        }
        if (cursor == 0) {
            return sql;
        }
        out.append(sql.substring(cursor));
        return out.toString();
    }

    private static boolean mixedCaseCatalog(SchemaCatalog catalog) {
        for (TableDef table : catalog.tables()) {
            if (table.name() != null && table.name().indexOf('.') > 0) {
                return true;
            }
        }
        return false;
    }

    private static boolean camelCase(String token) {
        boolean upper = false;
        boolean lower = false;
        for (int index = 0; index < token.length(); index++) {
            char current = token.charAt(index);
            if (Character.isUpperCase(current)) {
                upper = true;
            } else if (Character.isLowerCase(current)) {
                lower = true;
            }
        }
        return upper && lower;
    }

    private static int endOfLiteral(String sql, int start, char quote) {
        int index = start + 1;
        while (index < sql.length()) {
            if (sql.charAt(index) == quote) {
                if (index + 1 < sql.length() && sql.charAt(index + 1) == quote) {
                    index += 2;
                    continue;
                }
                return index + 1;
            }
            index++;
        }
        return sql.length();
    }

    private static boolean insideLiteral(String sql, int index) {
        boolean inSingle = false;
        boolean inDouble = false;
        for (int cursor = 0; cursor < index; cursor++) {
            char current = sql.charAt(cursor);
            if (current == '\'' && !inDouble) {
                if (inSingle && cursor + 1 < index && sql.charAt(cursor + 1) == '\'') {
                    cursor++;
                    continue;
                }
                inSingle = !inSingle;
            } else if (current == '"' && !inSingle) {
                if (inDouble && cursor + 1 < index && sql.charAt(cursor + 1) == '"') {
                    cursor++;
                    continue;
                }
                inDouble = !inDouble;
            }
        }
        return inSingle || inDouble;
    }

    private static final Set<String> SQL_WORDS = Set.of(
            "select", "from", "where", "join", "inner", "left", "right", "full", "outer", "cross",
            "on", "and", "or", "not", "in", "is", "null", "as", "by", "group", "order", "having",
            "limit", "offset", "distinct", "union", "all", "case", "when", "then", "else", "end",
            "with", "exists", "between", "like", "ilike", "asc", "desc", "true", "false", "using",
            "natural", "filter", "over", "partition", "lateral", "only", "fetch", "next", "rows",
            "row", "count", "sum", "avg", "min", "max", "cast", "coalesce", "nullif", "round",
            "lower", "upper", "trim", "extract", "interval", "year", "month", "day", "date",
            "timestamp", "now", "integer", "int", "bigint", "numeric", "decimal", "varchar",
            "text", "boolean", "float", "double", "precision", "money", "substring", "position",
            "greatest", "least", "abs", "ceil", "floor", "current_date", "current_timestamp");

    private static Set<String> columnNames(Set<String> tables, SchemaCatalog catalog) {
        Set<String> allowed = new LinkedHashSet<>();
        if (tables != null) {
            for (String table : tables) {
                if (table != null) {
                    allowed.add(table.toLowerCase(Locale.ROOT));
                }
            }
        }
        Set<String> columns = new LinkedHashSet<>();
        for (TableDef table : catalog.tables()) {
            if (!allowed.contains(table.name().toLowerCase(Locale.ROOT)) || table.columns() == null) {
                continue;
            }
            for (ColumnDef column : table.columns()) {
                if (column.name() != null && !column.name().isBlank()) {
                    columns.add(column.name());
                }
            }
        }
        for (RelationDef relation : catalog.relations()) {
            if (allowed.contains(relation.fromTable().toLowerCase(Locale.ROOT))) {
                columns.add(relation.fromColumn());
            }
            if (allowed.contains(relation.toTable().toLowerCase(Locale.ROOT))) {
                columns.add(relation.toColumn());
            }
        }
        columns.removeIf(name -> name == null || name.isBlank());
        return columns;
    }
}
