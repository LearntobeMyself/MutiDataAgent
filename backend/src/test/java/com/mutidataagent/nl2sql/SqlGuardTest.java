package com.mutidataagent.nl2sql;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class SqlGuardTest {

    private final SqlGuard sqlGuard = new SqlGuard(100);

    @Test
    void acceptsSelectOnArtist() {
        SqlGuardResult result = sqlGuard.inspect("SELECT COUNT(*) AS total FROM Artist");
        assertThat(result.accepted()).isTrue();
        // 标量聚合结果恒为一行，守卫不再追加 LIMIT；普通行查询仍受上限约束，见下方用例
        assertThat(result.sql()).doesNotContainIgnoringCase("LIMIT 100");
    }

    @Test
    void acceptsLikeQueryOnArtist() {
        SqlGuardResult result = sqlGuard.inspect("SELECT ArtistId, Name FROM Artist WHERE Name LIKE '%Iron%'");
        assertThat(result.accepted()).isTrue();
        assertThat(result.sql()).contains("LIKE '%Iron%'");
        assertThat(result.sql()).doesNotContain("LIKE ''");
        assertThat(result.sql()).containsIgnoringCase("LIMIT");
    }

    @Test
    void rejectsDelete() {
        SqlGuardResult result = sqlGuard.inspect("DELETE FROM Artist");
        assertThat(result.accepted()).isFalse();
        assertThat(result.code()).isIn("ONLY_SELECT_OR_WITH", "FORBIDDEN_KEYWORD");
        assertThat(result.message()).containsAnyOf("DELETE", "SELECT");
    }

    @Test
    void rejectsUpdate() {
        SqlGuardResult result = sqlGuard.inspect("UPDATE Artist SET Name = 'x'");
        assertThat(result.accepted()).isFalse();
        assertThat(result.message()).containsAnyOf("UPDATE", "SELECT");
    }

    @Test
    void rejectsDrop() {
        SqlGuardResult result = sqlGuard.inspect("DROP TABLE Artist");
        assertThat(result.accepted()).isFalse();
    }

    @Test
    void rejectsAlter() {
        SqlGuardResult result = sqlGuard.inspect("ALTER TABLE Artist ADD COLUMN x INT");
        assertThat(result.accepted()).isFalse();
    }

    @Test
    void rejectsTruncate() {
        SqlGuardResult result = sqlGuard.inspect("TRUNCATE TABLE Artist");
        assertThat(result.accepted()).isFalse();
    }

    @Test
    void rejectsInsert() {
        SqlGuardResult result = sqlGuard.inspect("INSERT INTO Artist (Name) VALUES ('x')");
        assertThat(result.accepted()).isFalse();
    }

    @Test
    void acceptsASecondCteAfterAJoinedCount() {
        SqlGuard guard = new SqlGuard(100, 1000);
        String sql = """
                WITH SupportCounts AS (
                  SELECT e.EmployeeId, COUNT(c.CustomerId) AS CustomerCount
                  FROM Employee e
                  JOIN Customer c ON c.SupportRepId = e.EmployeeId
                  GROUP BY e.EmployeeId
                ),
                Ranked AS (
                  SELECT EmployeeId, CustomerCount,
                         RANK() OVER (ORDER BY CustomerCount DESC) AS rnk
                  FROM SupportCounts
                )
                SELECT EmployeeId, CustomerCount
                FROM Ranked
                WHERE rnk = 1
                """;
        SqlGuardResult result = guard.inspect(sql, Set.of("Employee", "Customer"));
        assertThat(result.accepted()).isTrue();
    }

    void acceptsRankOverALinkedTable() {
        SqlGuardResult result = sqlGuard.inspect(
                "SELECT RANK() OVER (ORDER BY Total DESC) AS place FROM Invoice",
                Set.of("Invoice"));
        assertThat(result.accepted()).isTrue();
        assertThat(result.sql()).containsIgnoringCase("OVER");
    }

    @Test
    void acceptsCteNameThatIsNotABaseTable() {
        SqlGuard guard = new SqlGuard(100, 1000);
        String sql = """
                WITH ArtistAlbumCounts AS (
                  SELECT Artist.ArtistId, COUNT(Album.AlbumId) AS AlbumCount
                  FROM Artist
                  LEFT JOIN Album ON Artist.ArtistId = Album.ArtistId
                  GROUP BY Artist.ArtistId
                )
                SELECT COUNT(*) FROM ArtistAlbumCounts
                """;
        SqlGuardResult result = guard.inspect(sql, Set.of("Artist", "Album"));
        assertThat(result.accepted()).isTrue();
    }

    @Test
    void acceptsSecondCteNameThatIsNotABaseTable() {
        SqlGuard guard = new SqlGuard(100, 1000);
        String sql = """
                WITH ArtistAlbumCounts AS (
                  SELECT Artist.ArtistId, COUNT(Album.AlbumId) AS AlbumCount
                  FROM Artist
                  LEFT JOIN Album ON Artist.ArtistId = Album.ArtistId
                  GROUP BY Artist.ArtistId
                ),
                AverageAlbumCount AS (
                  SELECT AVG(AlbumCount) AS AvgAlbumCount
                  FROM ArtistAlbumCounts
                )
                SELECT COUNT(*) AS ArtistCount
                FROM ArtistAlbumCounts
                WHERE AlbumCount > (SELECT AvgAlbumCount FROM AverageAlbumCount)
                """;
        SqlGuardResult result = guard.inspect(sql, Set.of("Artist", "Album"));
        assertThat(result.accepted()).isTrue();
    }

    @Test
    void aggregateQueryUsesHigherLimit() {
        SqlGuard guard = new SqlGuard(100, 1000);
        SqlGuardResult result = guard.inspect(
                "SELECT Artist.Name, COUNT(Album.AlbumId) FROM Artist LEFT JOIN Album ON Artist.ArtistId = Album.ArtistId GROUP BY Artist.Name",
                Set.of("Artist", "Album"));
        assertThat(result.accepted()).isTrue();
        assertThat(result.sql()).contains("LIMIT 1000");
        assertThat(result.sql()).doesNotContainPattern("LIMIT 100(?!\\d)");
    }

    @Test
    void keepsSmallerLimitOnGroupedQuery() {
        SqlGuard guard = new SqlGuard(100, 1000);
        SqlGuardResult result = guard.inspect(
                "SELECT Genre.Name, COUNT(*) FROM Genre JOIN Track ON Track.GenreId = Genre.GenreId GROUP BY Genre.Name LIMIT 10",
                Set.of("Genre", "Track"));
        assertThat(result.accepted()).isTrue();
        assertThat(result.sql()).contains("LIMIT 10");
        assertThat(result.sql()).doesNotContain("LIMIT 1000");
    }

    @Test
    void rejectsOtherTables() {
        SqlGuardResult result = sqlGuard.inspect("SELECT * FROM Album");
        assertThat(result.accepted()).isFalse();
        assertThat(result.code()).isEqualTo("TABLE_NOT_ALLOWED");
    }

    @Test
    void acceptsJoinWhenBothTablesAreLinked() {
        SqlGuardResult result = sqlGuard.inspect(
                "SELECT Genre.Name, COUNT(*) FROM Genre JOIN Track ON Track.GenreId = Genre.GenreId GROUP BY Genre.Name",
                Set.of("Genre", "Track"));
        assertThat(result.accepted()).isTrue();
        assertThat(result.sql()).contains("JOIN Track");
    }

    @Test
    void acceptsSchemaQualifiedTableWhenItIsLinked() {
        SqlGuardResult result = sqlGuard.inspect(
                "SELECT COUNT(*) FROM Sales.Customer",
                Set.of("Sales.Customer"));
        assertThat(result.accepted()).isTrue();
        assertThat(SchemaTableQuoter.quote(result.sql(), Set.of("Sales.Customer")))
                .contains("\"Sales\".\"Customer\"");
    }

    @Test
    void quotesAdventureWorksJoinBeforeTheGuard() {
        String raw = """
                SELECT COUNT(*) FROM Sales.Customer c
                JOIN Sales.SalesOrderHeader h ON c.CustomerID = h.CustomerID""";
        String quoted = SchemaTableQuoter.quote(raw, Set.of("Sales.Customer", "Sales.SalesOrderHeader"));
        SqlGuardResult result = new SqlGuard(100).inspect(
                quoted, Set.of("Sales.Customer", "Sales.SalesOrderHeader"));
        assertThat(result.accepted()).isTrue();
        assertThat(result.sql()).contains("\"Sales\".\"SalesOrderHeader\"");
        assertThat(result.sql()).contains("\"Sales\".\"Customer\"");
    }

    @Test
    void acceptsQuotedSchemaTableWhenItIsLinked() {
        SqlGuardResult result = sqlGuard.inspect(
                "SELECT COUNT(*) FROM \"Sales\".\"Customer\"",
                Set.of("Sales.Customer"));
        assertThat(result.accepted()).isTrue();
    }

    @Test
    void rejectsTableOutsideTheLinkedSchema() {
        SqlGuardResult result = sqlGuard.inspect(
                "SELECT * FROM Customer",
                Set.of("Genre", "Track"));
        assertThat(result.accepted()).isFalse();
        assertThat(result.code()).isEqualTo("TABLE_NOT_ALLOWED");
    }
}
