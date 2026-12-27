package com.mutidataagent.nl2sql.schema;

import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Reads base-table columns, types, primary keys and foreign keys from PostgreSQL.
 * Column types come from information_schema. Keys come from pg_catalog, because
 * the read-only role can see those catalogs and cannot see constraint rows in
 * information_schema. Schema names are bound as parameters.
 */
public final class OpenCatalogExporter {

    public static final List<String> ADVENTURE_SCHEMAS = List.of(
            "HumanResources", "Person", "Production", "Purchasing", "Sales");

    private static final String COLUMNS = """
            SELECT c.table_schema, c.table_name, c.column_name, c.data_type
            FROM information_schema.columns c
            JOIN information_schema.tables t
              ON t.table_schema = c.table_schema
             AND t.table_name = c.table_name
            WHERE t.table_type = 'BASE TABLE'
              AND c.table_schema = ANY (?)
            ORDER BY c.table_schema, c.table_name, c.ordinal_position
            """;

    private static final String PRIMARY_KEYS = """
            SELECT n.nspname, c.relname, a.attname
            FROM pg_constraint con
            JOIN pg_class c ON c.oid = con.conrelid
            JOIN pg_namespace n ON n.oid = c.relnamespace
            JOIN LATERAL unnest(con.conkey) AS u(attnum) ON true
            JOIN pg_attribute a ON a.attrelid = c.oid AND a.attnum = u.attnum
            WHERE con.contype = 'p'
              AND n.nspname = ANY (?)
            """;

    private static final String FOREIGN_KEYS = """
            SELECT n.nspname, c.relname, a.attname, fn.nspname, fc.relname, fa.attname
            FROM pg_constraint con
            JOIN pg_class c ON c.oid = con.conrelid
            JOIN pg_namespace n ON n.oid = c.relnamespace
            JOIN pg_class fc ON fc.oid = con.confrelid
            JOIN pg_namespace fn ON fn.oid = fc.relnamespace
            JOIN LATERAL unnest(con.conkey, con.confkey) WITH ORDINALITY AS u(src, dst, ord) ON true
            JOIN pg_attribute a ON a.attrelid = c.oid AND a.attnum = u.src
            JOIN pg_attribute fa ON fa.attrelid = fc.oid AND fa.attnum = u.dst
            WHERE con.contype = 'f'
              AND n.nspname = ANY (?)
            ORDER BY n.nspname, c.relname, con.conname, u.ord
            """;

    private OpenCatalogExporter() {
    }

    public static OpenCatalog read(Connection connection, List<String> schemas) throws SQLException {
        List<String> names = requireSchemas(schemas);
        Set<String> primaryKeys = primaryKeys(connection, names);
        List<OpenColumn> columns = columns(connection, names, primaryKeys);
        List<OpenForeignKey> foreignKeys = foreignKeys(connection, names);
        return new OpenCatalog(List.copyOf(columns), List.copyOf(foreignKeys));
    }

    static List<String> requireSchemas(List<String> schemas) {
        if (schemas == null || schemas.isEmpty()) {
            throw new IllegalArgumentException("schema list is empty");
        }
        List<String> names = new ArrayList<>();
        for (String schema : schemas) {
            if (schema == null || !schema.matches("[A-Za-z_][A-Za-z0-9_]*")) {
                throw new IllegalArgumentException("schema name is not an identifier");
            }
            names.add(schema);
        }
        return List.copyOf(names);
    }

    private static List<OpenColumn> columns(Connection connection, List<String> schemas, Set<String> primaryKeys)
            throws SQLException {
        List<OpenColumn> columns = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(COLUMNS)) {
            statement.setArray(1, textArray(connection, schemas));
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    String schema = rows.getString(1);
                    String table = rows.getString(2);
                    String name = rows.getString(3);
                    columns.add(new OpenColumn(
                            schema,
                            table,
                            name,
                            rows.getString(4),
                            primaryKeys.contains(key(schema, table, name))));
                }
            }
        }
        return columns;
    }

    private static Set<String> primaryKeys(Connection connection, List<String> schemas) throws SQLException {
        Set<String> keys = new HashSet<>();
        try (PreparedStatement statement = connection.prepareStatement(PRIMARY_KEYS)) {
            statement.setArray(1, textArray(connection, schemas));
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    keys.add(key(rows.getString(1), rows.getString(2), rows.getString(3)));
                }
            }
        }
        return keys;
    }

    private static List<OpenForeignKey> foreignKeys(Connection connection, List<String> schemas) throws SQLException {
        List<OpenForeignKey> keys = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(FOREIGN_KEYS)) {
            statement.setArray(1, textArray(connection, schemas));
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    keys.add(new OpenForeignKey(
                            rows.getString(1),
                            rows.getString(2),
                            rows.getString(3),
                            rows.getString(4),
                            rows.getString(5),
                            rows.getString(6)));
                }
            }
        }
        return keys;
    }

    private static Array textArray(Connection connection, List<String> schemas) throws SQLException {
        return connection.createArrayOf("text", schemas.toArray(String[]::new));
    }

    private static String key(String schema, String table, String column) {
        return schema.toLowerCase(Locale.ROOT) + "\0"
                + table.toLowerCase(Locale.ROOT) + "\0"
                + column.toLowerCase(Locale.ROOT);
    }

    public record OpenColumn(String schema, String table, String name, String dataType, boolean primaryKey) {

        public String qualifiedTable() {
            return schema + "." + table;
        }
    }

    public record OpenForeignKey(
            String fromSchema,
            String fromTable,
            String fromColumn,
            String toSchema,
            String toTable,
            String toColumn) {

        public String fromQualifiedTable() {
            return fromSchema + "." + fromTable;
        }

        public String toQualifiedTable() {
            return toSchema + "." + toTable;
        }
    }

    public record OpenCatalog(List<OpenColumn> columns, List<OpenForeignKey> foreignKeys) {

        public int tableCount() {
            return (int) columns.stream().map(OpenColumn::qualifiedTable).distinct().count();
        }

        public int primaryKeyCount() {
            return (int) columns.stream().filter(OpenColumn::primaryKey).count();
        }

        public boolean hasColumn(String schema, String table, String column) {
            return columns.stream().anyMatch(item -> same(item.schema, schema)
                    && same(item.table, table)
                    && same(item.name, column));
        }

        public boolean hasForeignKey(
                String fromSchema,
                String fromTable,
                String fromColumn,
                String toSchema,
                String toTable,
                String toColumn) {
            return foreignKeys.stream().anyMatch(item -> same(item.fromSchema, fromSchema)
                    && same(item.fromTable, fromTable)
                    && same(item.fromColumn, fromColumn)
                    && same(item.toSchema, toSchema)
                    && same(item.toTable, toTable)
                    && same(item.toColumn, toColumn));
        }

        private static boolean same(String left, String right) {
            return left != null && left.equalsIgnoreCase(right);
        }
    }
}
