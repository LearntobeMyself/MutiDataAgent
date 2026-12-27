package com.mutidataagent.nl2sql.schema;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Adds catalog tables that a rejected SQL already names, walking foreign keys one hop at a time.
 * A table that is not on that path stays closed.
 */
public final class DirectRelationExpander {

    private DirectRelationExpander() {
    }

    public static List<String> expandableTables(SchemaCatalog catalog, Set<String> linked, List<String> referenced) {
        if (catalog == null || linked == null || linked.isEmpty() || referenced == null || referenced.isEmpty()) {
            return List.of();
        }
        Set<String> current = lower(linked);
        List<String> extras = new ArrayList<>();
        boolean grew = true;
        for (int hop = 0; hop < 4 && grew; hop++) {
            grew = false;
            Set<String> neighbors = directNeighbors(catalog, current);
            for (String table : referenced) {
                if (table == null || current.contains(table.toLowerCase(Locale.ROOT))) {
                    continue;
                }
                String canonical = canonical(catalog, table);
                if (canonical == null) {
                    return List.of();
                }
                if (!neighbors.contains(canonical.toLowerCase(Locale.ROOT))) {
                    continue;
                }
                if (!extras.contains(canonical)) {
                    extras.add(canonical);
                }
                current.add(canonical.toLowerCase(Locale.ROOT));
                grew = true;
            }
        }
        for (String table : referenced) {
            if (table != null && !current.contains(table.toLowerCase(Locale.ROOT))) {
                return List.of();
            }
        }
        return List.copyOf(extras);
    }

    public static String outsideCatalogTable(SchemaCatalog catalog, Set<String> linked, List<String> referenced) {
        if (catalog == null || referenced == null) {
            return null;
        }
        Set<String> linkedLower = lower(linked);
        for (String table : referenced) {
            if (table == null || linkedLower.contains(table.toLowerCase(Locale.ROOT))) {
                continue;
            }
            if (canonical(catalog, table) == null) {
                return table;
            }
        }
        return null;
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

    private static String canonical(SchemaCatalog catalog, String table) {
        for (String name : catalog.tableNames()) {
            if (name.equalsIgnoreCase(table)) {
                return name;
            }
        }
        return null;
    }

    private static Set<String> lower(Set<String> names) {
        Set<String> lower = new LinkedHashSet<>();
        if (names == null) {
            return lower;
        }
        for (String name : names) {
            if (name != null) {
                lower.add(name.toLowerCase(Locale.ROOT));
            }
        }
        return lower;
    }
}
