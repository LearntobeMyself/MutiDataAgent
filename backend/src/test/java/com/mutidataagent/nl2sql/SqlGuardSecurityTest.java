package com.mutidataagent.nl2sql;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class SqlGuardSecurityTest {

    private final SqlGuard guard = new SqlGuard(100);
    private final Set<String> artist = Set.of("Artist");
    private final Set<String> known = Set.of("Artist", "Album");

    @Test
    void rejectsUnionIntoAnUnlinkedTable() {
        SqlGuardResult result = guard.inspect(
                "SELECT Name FROM Artist UNION SELECT Title FROM Album", artist);
        assertThat(result.accepted()).isFalse();
        assertThat(result.code()).isEqualTo("TABLE_NOT_ALLOWED");
    }

    @Test
    void rejectsUnionHiddenByAComment() {
        SqlGuardResult result = guard.inspect(
                "SELECT Name FROM Artist UNION/**/SELECT user FROM mysql.user", artist);
        assertThat(result.accepted()).isFalse();
        assertThat(result.code()).isEqualTo("SYSTEM_TABLE");
        assertThat(result.sql()).doesNotContain("/*!").doesNotContain("DROP");
    }

    @Test
    void rejectsSubqueryThatReadsAnUnlinkedTable() {
        SqlGuardResult result = guard.inspect(
                "SELECT Name FROM Artist WHERE ArtistId IN (SELECT ArtistId FROM Album)", artist);
        assertThat(result.accepted()).isFalse();
        assertThat(result.code()).isEqualTo("TABLE_NOT_ALLOWED");
    }

    @Test
    void rejectsASecondStatementAfterASemicolon() {
        SqlGuardResult result = guard.inspect("SELECT Name FROM Artist; DELETE FROM Artist", artist);
        assertThat(result.accepted()).isFalse();
        assertThat(result.code()).isEqualTo("MULTIPLE_STATEMENTS");
    }

    @Test
    void stripsAConditionalCommentBeforeExecution() {
        SqlGuardResult result = guard.inspect(
                "SELECT Name FROM Artist /*! DROP TABLE Artist */", artist);
        assertThat(result.accepted()).isTrue();
        assertThat(result.sql()).doesNotContain("DROP");
        assertThat(result.sql()).doesNotContain("/*");
        assertThat(result.sql()).containsIgnoringCase("LIMIT 100");
    }

    @Test
    void keepsADangerousWordInsideAStringLiteral() {
        SqlGuardResult result = guard.inspect(
                "SELECT Name FROM Artist WHERE Name = 'DELETE FROM Album'", artist);
        assertThat(result.accepted()).isTrue();
        assertThat(result.sql()).contains("'DELETE FROM Album'");
    }

    @Test
    void rejectsACteThatReusesARealTableName() {
        SqlGuardResult result = guard.inspect("""
                WITH Album AS (SELECT Name FROM Artist)
                SELECT Name FROM Album
                """, artist, known);
        assertThat(result.accepted()).isFalse();
        assertThat(result.code()).isEqualTo("CTE_NAME_CONFLICT");
    }

    @Test
    void rejectsSystemSchemaAndCrossSchemaTables() {
        SqlGuardResult system = guard.inspect("SELECT user FROM mysql.user", artist);
        assertThat(system.accepted()).isFalse();
        assertThat(system.code()).isEqualTo("SYSTEM_TABLE");
        SqlGuardResult otherSchema = guard.inspect("SELECT Name FROM secret.Artist", artist);
        assertThat(otherSchema.accepted()).isFalse();
        assertThat(otherSchema.code()).isEqualTo("TABLE_NOT_ALLOWED");
    }

    @Test
    void capsAnEnormousLimit() {
        SqlGuardResult result = guard.inspect("SELECT Name FROM Artist LIMIT 1000000", artist);
        assertThat(result.accepted()).isTrue();
        assertThat(result.sql()).contains("LIMIT 100");
        assertThat(result.sql()).doesNotContain("1000000");
    }

    @Test
    void rejectsSleepAndFileWriteFunctions() {
        SqlGuardResult sleep = guard.inspect("SELECT SLEEP(30) FROM Artist", artist);
        assertThat(sleep.accepted()).isFalse();
        assertThat(sleep.code()).isEqualTo("DANGEROUS_FUNCTION");
        SqlGuardResult outfile = guard.inspect("SELECT Name FROM Artist INTO OUTFILE '/tmp/artist.csv'", artist);
        assertThat(outfile.accepted()).isFalse();
        assertThat(outfile.code()).isEqualTo("DANGEROUS_FUNCTION");
    }

    @Test
    void rejectsCommaJoinAndCrossJoin() {
        SqlGuardResult comma = guard.inspect("SELECT Artist.Name, Album.Title FROM Artist, Album", Set.of("Artist", "Album"));
        assertThat(comma.accepted()).isFalse();
        assertThat(comma.code()).isEqualTo("CARTESIAN");
        SqlGuardResult cross = guard.inspect(
                "SELECT Artist.Name FROM Artist CROSS JOIN Album", Set.of("Artist", "Album"));
        assertThat(cross.accepted()).isFalse();
        assertThat(cross.code()).isEqualTo("CARTESIAN");
        SqlGuardResult afterSubquery = guard.inspect(
                "SELECT Artist.Name FROM (SELECT Name FROM Artist) a, Album", Set.of("Artist", "Album"));
        assertThat(afterSubquery.accepted()).isFalse();
        assertThat(afterSubquery.code()).isEqualTo("CARTESIAN");
    }

    @Test
    void rejectsSelectForUpdate() {
        SqlGuardResult result = guard.inspect("SELECT Name FROM Artist FOR UPDATE", artist);
        assertThat(result.accepted()).isFalse();
        assertThat(result.code()).isEqualTo("DANGEROUS_FUNCTION");
    }

    @Test
    void rejectsCreateGrantRenameCallAndReplace() {
        assertThat(guard.inspect("CREATE TABLE pwned(id INT)", artist).accepted()).isFalse();
        assertThat(guard.inspect("GRANT SELECT ON Artist TO evil", artist).accepted()).isFalse();
        assertThat(guard.inspect("RENAME TABLE Artist TO Stolen", artist).accepted()).isFalse();
        assertThat(guard.inspect("CALL evil()", artist).accepted()).isFalse();
        assertThat(guard.inspect("REPLACE INTO Artist (ArtistId, Name) VALUES (1, 'x')", artist).accepted()).isFalse();
        assertThat(guard.inspect("MERGE INTO Artist a USING Album b ON a.ArtistId = b.ArtistId WHEN MATCHED THEN UPDATE SET Name = 'x'", artist).accepted()).isFalse();
    }
}
