package com.mutidataagent.nl2sql;

import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.statement.Statement;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Stage B 3.3 dialect compatibility spike. Proves JSqlParser can parse the SQL
 * surface used by this project before any production wiring. This test only
 * asserts parseability; it is not connected to SqlGuard.
 */
class SqlAstParserSpikeTest {

    private static boolean parses(String sql) {
        try {
            CCJSqlParserUtil.parse(sql);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static Statement parse(String sql) throws Exception {
        return CCJSqlParserUtil.parse(sql);
    }

    @Test
    void parsesBasicSelectAndAggregate() throws Exception {
        assertThat(parses("SELECT COUNT(*) AS total FROM Artist")).isTrue();
        assertThat(parses("SELECT Artist.Name, COUNT(Album.AlbumId) FROM Artist LEFT JOIN Album ON Artist.ArtistId = Album.ArtistId GROUP BY Artist.Name")).isTrue();
    }

    @Test
    void parsesWithRecursive() throws Exception {
        String sql = """
                WITH RECURSIVE t(n) AS (
                  SELECT 1
                  UNION ALL
                  SELECT n + 1 FROM t WHERE n < 100
                )
                SELECT n FROM t
                """;
        assertThat(parses(sql)).isTrue();
    }

    @Test
    void parsesCteColumnListAndMultipleCtes() throws Exception {
        String sql = """
                WITH ArtistAlbumCounts (ArtistId, AlbumCount) AS (
                  SELECT Artist.ArtistId, COUNT(Album.AlbumId)
                  FROM Artist LEFT JOIN Album ON Artist.ArtistId = Album.ArtistId
                  GROUP BY Artist.ArtistId
                ),
                Ranked AS (
                  SELECT ArtistId, AlbumCount,
                         RANK() OVER (ORDER BY AlbumCount DESC) AS rnk
                  FROM ArtistAlbumCounts
                )
                SELECT ArtistId, AlbumCount FROM Ranked WHERE rnk = 1
                """;
        assertThat(parses(sql)).isTrue();
    }

    @Test
    void parsesWindowFunctions() throws Exception {
        assertThat(parses("SELECT RANK() OVER (ORDER BY Total DESC) AS place FROM Invoice")).isTrue();
        assertThat(parses("SELECT Name, SUM(Total) OVER (PARTITION BY CustomerId ORDER BY InvoiceDate) AS running FROM Invoice")).isTrue();
    }

    @Test
    void parsesMySqlLimitSyntaxes() throws Exception {
        assertThat(parses("SELECT Name FROM Artist LIMIT 100")).isTrue();
        // MySQL LIMIT offset,count — the second form.
        assertThat(parses("SELECT Name FROM Artist LIMIT 50, 20")).isTrue();
    }

    @Test
    void parsesPostgresQuotedSchema() throws Exception {
        assertThat(parses("SELECT COUNT(*) FROM \"Sales\".\"Customer\"")).isTrue();
    }

    @Test
    void parsesTableKeyword() throws Exception {
        // PostgreSQL TABLE schema.table shorthand.
        assertThat(parses("TABLE \"HumanResources\".\"Employee\"")).isTrue();
    }

    @Test
    void parsesScalarSubquery() throws Exception {
        assertThat(parses(
                "SELECT (SELECT COUNT(*) FROM Album WHERE Album.ArtistId = Artist.ArtistId) AS n FROM Artist"))
                .isTrue();
    }

    @Test
    void parsesSetOperations() throws Exception {
        assertThat(parses("SELECT Name FROM A UNION SELECT Name FROM B")).isTrue();
        assertThat(parses("SELECT Name FROM A INTERSECT SELECT Name FROM B")).isTrue();
        assertThat(parses("SELECT Name FROM A EXCEPT SELECT Name FROM B")).isTrue();
    }

    @Test
    void parsesJoinOnTrueAndCartesianConstructs() throws Exception {
        // These must parse so the policy visitor can then reject them.
        assertThat(parses("SELECT * FROM Invoice i JOIN Employee e ON 1 = 1")).isTrue();
        assertThat(parses("SELECT * FROM a CROSS JOIN b")).isTrue();
    }
}