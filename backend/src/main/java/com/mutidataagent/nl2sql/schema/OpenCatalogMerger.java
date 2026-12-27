package com.mutidataagent.nl2sql.schema;

import com.mutidataagent.nl2sql.schema.OpenCatalogExporter.OpenCatalog;
import com.mutidataagent.nl2sql.schema.OpenCatalogExporter.OpenColumn;
import com.mutidataagent.nl2sql.schema.OpenCatalogExporter.OpenForeignKey;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Adds database columns and foreign keys to a hand-written catalog.
 * Existing descriptions and aliases stay. New columns get the database type
 * and no extra business words.
 */
public final class OpenCatalogMerger {

    private OpenCatalogMerger() {
    }

    public static SchemaDocument merge(SchemaDocument hand, OpenCatalog open) {
        if (hand == null || open == null) {
            throw new IllegalArgumentException("catalog merge is incomplete");
        }
        Map<String, TableDef> handTables = new LinkedHashMap<>();
        for (TableDef table : safe(hand.tables())) {
            handTables.put(key(table.name()), table);
        }
        Map<String, List<OpenColumn>> exported = new LinkedHashMap<>();
        for (OpenColumn column : open.columns()) {
            exported.computeIfAbsent(key(column.qualifiedTable()), ignored -> new ArrayList<>()).add(column);
        }

        List<TableDef> tables = new ArrayList<>();
        for (Map.Entry<String, List<OpenColumn>> entry : exported.entrySet()) {
            TableDef existing = handTables.remove(entry.getKey());
            tables.add(mergeTable(existing, entry.getValue()));
        }
        tables.addAll(handTables.values());

        List<RelationDef> relations = new ArrayList<>(safe(hand.relations()));
        Map<String, RelationDef> seen = new LinkedHashMap<>();
        for (RelationDef relation : relations) {
            seen.put(relationKey(relation), relation);
        }
        for (OpenForeignKey foreignKey : open.foreignKeys()) {
            RelationDef relation = new RelationDef(
                    foreignKey.fromQualifiedTable(),
                    foreignKey.fromColumn(),
                    foreignKey.toQualifiedTable(),
                    foreignKey.toColumn());
            seen.putIfAbsent(relationKey(relation), relation);
        }
        return new SchemaDocument(List.copyOf(tables), List.copyOf(seen.values()));
    }

    private static TableDef mergeTable(TableDef existing, List<OpenColumn> columns) {
        Map<String, ColumnDef> handColumns = new LinkedHashMap<>();
        if (existing != null && existing.columns() != null) {
            for (ColumnDef column : existing.columns()) {
                handColumns.put(key(column.name()), column);
            }
        }
        List<ColumnDef> merged = new ArrayList<>();
        for (OpenColumn column : columns) {
            ColumnDef kept = handColumns.get(key(column.name()));
            if (kept != null) {
                merged.add(kept);
            } else {
                merged.add(new ColumnDef(column.name(), column.dataType(), column.name(), List.of()));
            }
        }
        if (existing != null) {
            return new TableDef(existing.name(), existing.description(), existing.aliases(), List.copyOf(merged));
        }
        OpenColumn first = columns.get(0);
        String name = first.qualifiedTable();
        return new TableDef(name, name, List.of(), List.copyOf(merged));
    }

    private static <T> List<T> safe(List<T> values) {
        return values == null ? List.of() : values;
    }

    private static String key(String name) {
        return name == null ? "" : name.toLowerCase(Locale.ROOT);
    }

    private static String relationKey(RelationDef relation) {
        return key(relation.fromTable()) + "." + key(relation.fromColumn())
                + "=" + key(relation.toTable()) + "." + key(relation.toColumn());
    }
}
