package com.mutidataagent.nl2sql.schema;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;

/**
 * Loads the AdventureWorks catalog from the database once the connection works.
 * A failed attempt keeps the checked-in schema and is retried on the next read,
 * so a database that was down at startup does not stay on the smaller file.
 */
@Component
public class AdventureWorksCatalog {

    private static final Logger log = LoggerFactory.getLogger(AdventureWorksCatalog.class);

    @FunctionalInterface
    interface OpenReader {
        OpenCatalogExporter.OpenCatalog read(Connection connection) throws SQLException;
    }

    public record Snapshot(
            boolean live,
            SchemaCatalog catalog,
            SchemaLinker linker,
            int tables,
            int columns,
            int relations) {
    }

    private final DataSource dataSource;
    private final OpenReader reader;
    private final SchemaCatalog handwritten;
    private final Object lock = new Object();
    private Snapshot snapshot;

    @Autowired
    public AdventureWorksCatalog(@Qualifier("adventureWorksDataSource") DataSource dataSource) {
        this(dataSource, connection -> OpenCatalogExporter.read(connection, OpenCatalogExporter.ADVENTURE_SCHEMAS));
    }

    AdventureWorksCatalog(DataSource dataSource, OpenReader reader) {
        this.dataSource = dataSource;
        this.reader = reader;
        this.handwritten = SchemaCatalog.fromClasspath("/schema/adventureworks-schema.json");
        this.snapshot = fallback();
        refresh();
    }

    public Snapshot state() {
        synchronized (lock) {
            if (!snapshot.live()) {
                refresh();
            }
            return snapshot;
        }
    }

    Snapshot latest() {
        synchronized (lock) {
            return snapshot;
        }
    }

    private void refresh() {
        if (dataSource == null || reader == null) {
            snapshot = fallback();
            return;
        }
        try (Connection connection = dataSource.getConnection()) {
            if (connection == null) {
                log.warn("adventureworks open catalog unavailable (no connection), using the checked-in schema");
                snapshot = fallback();
                return;
            }
            OpenCatalogExporter.OpenCatalog open = reader.read(connection);
            SchemaDocument merged = OpenCatalogMerger.merge(
                    new SchemaDocument(handwritten.tables(), handwritten.relations()), open);
            SchemaCatalog catalog = new SchemaCatalog(merged);
            if (!expanded(catalog)) {
                log.warn("adventureworks open catalog did not expand the checked-in schema");
                snapshot = fallback();
                return;
            }
            Snapshot live = snapshotOf(true, catalog);
            log.info(
                    "adventureworks open catalog tables={} columns={} relations={}",
                    live.tables(),
                    live.columns(),
                    live.relations());
            snapshot = live;
        } catch (Exception ex) {
            log.warn(
                    "adventureworks open catalog unavailable ({}), using the checked-in schema",
                    ex.getClass().getSimpleName());
            snapshot = fallback();
        }
    }

    private boolean expanded(SchemaCatalog catalog) {
        return catalog.tables().size() > handwritten.tables().size()
                || columns(catalog) > columns(handwritten);
    }

    private Snapshot fallback() {
        return snapshotOf(false, handwritten);
    }

    private static Snapshot snapshotOf(boolean live, SchemaCatalog catalog) {
        return new Snapshot(live, catalog, new SchemaLinker(catalog), catalog.tables().size(), columns(catalog), catalog.relations().size());
    }

    private static int columns(SchemaCatalog catalog) {
        return catalog.tables().stream().mapToInt(table -> table.columns() == null ? 0 : table.columns().size()).sum();
    }
}
