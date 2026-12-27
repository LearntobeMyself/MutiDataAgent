package com.mutidataagent.nl2sql.schema;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * When generated SQL names a column the linked tables do not have, return the
 * direct foreign-key neighbors that do have it. The caller regenerates once.
 */
public final class ColumnRecall {

    private ColumnRecall() {
    }

    public static List<String> neighborTables(String sql, Set<String> linked, SchemaCatalog catalog) {
        if (sql == null || sql.isBlank() || linked == null || linked.isEmpty() || catalog == null) {
            return List.of();
        }
        Set<String> linkedLower = lower(linked);
        Set<String> neighbors = directNeighbors(catalog, linkedLower);
        if (neighbors.isEmpty()) {
            return List.of();
        }
        Set<String> knownColumns = columnsOf(catalog, linkedLower);
        String masked = maskStringLiterals(sql);
        List<String> added = new ArrayList<>();
        for (TableDef table : catalog.tables()) {
            if (table.columns() == null || !neighbors.contains(table.name().toLowerCase(Locale.ROOT))) {
                continue;
            }
            for (ColumnDef column : table.columns()) {
                if (column.name() == null || column.name().isBlank()) {
                    continue;
                }
                if (knownColumns.contains(column.name().toLowerCase(Locale.ROOT))) {
                    continue;
                }
                if (mentions(masked, column.name())) {
                    added.add(table.name());
                    break;
                }
            }
        }
        return List.copyOf(added);
    }

    private static boolean mentions(String sql, String column) {
        Pattern pattern = Pattern.compile(
                "(?i)(?<![\\w\"])\"?" + Pattern.quote(column) + "\"?(?![\\w\"])");
        return pattern.matcher(sql).find();
    }

    private static Set<String> columnsOf(SchemaCatalog catalog, Set<String> linkedLower) {
        Set<String> columns = new LinkedHashSet<>();
        for (TableDef table : catalog.tables()) {
            if (!linkedLower.contains(table.name().toLowerCase(Locale.ROOT)) || table.columns() == null) {
                continue;
            }
            for (ColumnDef column : table.columns()) {
                if (column.name() != null && !column.name().isBlank()) {
                    columns.add(column.name().toLowerCase(Locale.ROOT));
                }
            }
        }
        for (RelationDef relation : catalog.relations()) {
            if (linkedLower.contains(relation.fromTable().toLowerCase(Locale.ROOT)) && relation.fromColumn() != null) {
                columns.add(relation.fromColumn().toLowerCase(Locale.ROOT));
            }
            if (linkedLower.contains(relation.toTable().toLowerCase(Locale.ROOT)) && relation.toColumn() != null) {
                columns.add(relation.toColumn().toLowerCase(Locale.ROOT));
            }
        }
        return columns;
    }

    private static Set<String> directNeighbors(SchemaCatalog catalog, Set<String> linkedLower) {
        Set<String> neighbors = new LinkedHashSet<>();
        for (RelationDef relation : catalog.relations()) {
            String from = relation.fromTable().toLowerCase(Locale.ROOT);
            String to = relation.toTable().toLowerCase(Locale.ROOT);
            if (linkedLower.contains(from) && !linkedLower.contains(to)) {
                neighbors.add(to);
            }
            if (linkedLower.contains(to) && !linkedLower.contains(from)) {
                neighbors.add(from);
            }
        }
        return neighbors;
    }

    private static Set<String> lower(Set<String> names) {
        Set<String> lower = new LinkedHashSet<>();
        for (String name : names) {
            if (name != null) {
                lower.add(name.toLowerCase(Locale.ROOT));
            }
        }
        return lower;
    }

    static String maskStringLiterals(String sql) {
        StringBuilder out = new StringBuilder(sql.length());
        for (int i = 0; i < sql.length(); i++) {
            char current = sql.charAt(i);
            if (current != '\'') {
                out.append(current);
                continue;
            }
            out.append(' ');
            i++;
            while (i < sql.length()) {
                if (sql.charAt(i) == '\'' && i + 1 < sql.length() && sql.charAt(i + 1) == '\'') {
                    out.append(' ').append(' ');
                    i += 2;
                    continue;
                }
                out.append(' ');
                if (sql.charAt(i) == '\'') {
                    break;
                }
                i++;
            }
        }
        return out.toString();
    }
}
