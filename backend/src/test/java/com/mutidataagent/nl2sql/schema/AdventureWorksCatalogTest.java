package com.mutidataagent.nl2sql.schema;

import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AdventureWorksCatalogTest {

    @Test
    void checkedInSchemaIsRetriedAfterTheDatabaseReturns() throws Exception {
        DataSource dataSource = mock(DataSource.class);
        Connection connection = mock(Connection.class);
        when(dataSource.getConnection()).thenThrow(new SQLException("down")).thenReturn(connection);
        OpenCatalogExporter.OpenCatalog open = new OpenCatalogExporter.OpenCatalog(
                List.of(new OpenCatalogExporter.OpenColumn(
                        "Person", "Password", "PasswordHash", "character varying", true)),
                List.of());
        AdventureWorksCatalog catalog = new AdventureWorksCatalog(dataSource, ignored -> open);

        AdventureWorksCatalog.Snapshot closed = catalog.latest();
        assertThat(closed.live()).isFalse();
        assertThat(closed.linker().link("Person.Password 一共有多少行？").tables()).isEmpty();

        AdventureWorksCatalog.Snapshot opened = catalog.state();
        assertThat(opened.live()).isTrue();
        assertThat(opened.tables()).isGreaterThan(closed.tables());
        assertThat(opened.linker().link("Person.Password 一共有多少行？").tables()).contains("Person.Password");
    }

    @Test
    void emptyExportStaysOnTheCheckedInSchema() throws Exception {
        DataSource dataSource = mock(DataSource.class);
        when(dataSource.getConnection()).thenReturn(mock(Connection.class));
        AdventureWorksCatalog catalog = new AdventureWorksCatalog(
                dataSource,
                ignored -> new OpenCatalogExporter.OpenCatalog(List.of(), List.of()));

        AdventureWorksCatalog.Snapshot snapshot = catalog.state();

        assertThat(snapshot.live()).isFalse();
        assertThat(snapshot.tables()).isEqualTo(catalog.latest().tables());
        assertThat(snapshot.linker().link("Person.Password 一共有多少行？").tables()).isEmpty();
    }
}
