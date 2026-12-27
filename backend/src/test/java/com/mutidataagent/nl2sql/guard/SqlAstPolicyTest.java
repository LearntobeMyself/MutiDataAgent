package com.mutidataagent.nl2sql.guard;

import net.sf.jsqlparser.statement.Statement;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SqlAstPolicyTest {

    private static SqlPolicyReport analyze(String sql) throws Exception {
        Statement statement = SqlAstParser.parse(sql);
        return new SqlPolicyVisitor().analyze(statement);
    }

    @Test
    void collectsPhysicalTablesAcrossCteAndSetOperation() throws Exception {
        SqlPolicyReport report = analyze("""
                WITH e AS (SELECT * FROM HumanResources.Employee)
                SELECT Name FROM A UNION SELECT Name FROM B
                """);
        assertThat(report.baseTables())
                .contains("humanresources.employee", "a", "b");
        assertThat(report.cteNames()).contains("e");
        assertThat(report.baseTables()).doesNotContain("e");
    }

    @Test
    void collectsTablesInsideDerivedTableAndJoins() throws Exception {
        SqlPolicyReport report = analyze(
                "SELECT * FROM (SELECT a FROM t1) x JOIN t2 ON t2.a = x.a");
        assertThat(report.baseTables()).containsExactlyInAnyOrder("t1", "t2");
        assertThat(report.baseTables()).doesNotContain("x");
    }

    @Test
    void collectsTableStatement() throws Exception {
        SqlPolicyReport report = analyze("TABLE \"HumanResources\".\"Employee\"");
        assertThat(report.statementType()).isEqualTo("TABLE");
        assertThat(report.baseTables()).contains("humanresources.employee");
    }

    @Test
    void normalizesQuotedAndBacktickIdentifiers() throws Exception {
        SqlPolicyReport report = analyze(
                "SELECT COUNT(*) FROM \"Sales\".\"Customer\" c JOIN `MusicDb`.`Artist` a ON 1=1");
        assertThat(report.baseTables()).contains("sales.customer", "musicdb.artist");
    }

    @Test
    void flagsConstantJoinPredicatesAsCartesian() throws Exception {
        assertThat(analyze("SELECT * FROM Invoice i JOIN Employee e ON 1 = 1").joins())
                .extracting(SqlPolicyReport.JoinDecision::constantPredicate)
                .contains(true);
        assertThat(analyze("SELECT * FROM a JOIN b ON TRUE").joins())
                .extracting(SqlPolicyReport.JoinDecision::cartesian)
                .contains(true);
    }

    @Test
    void flagsCrossAndCommaAndBareJoinsAsCartesian() throws Exception {
        assertThat(analyze("SELECT * FROM a CROSS JOIN b").joins())
                .extracting(SqlPolicyReport.JoinDecision::cartesian)
                .contains(true);
        assertThat(analyze("SELECT * FROM a, b").joins())
                .extracting(SqlPolicyReport.JoinDecision::cartesian)
                .contains(true);
        assertThat(analyze("SELECT * FROM a JOIN b").joins())
                .extracting(SqlPolicyReport.JoinDecision::cartesian)
                .contains(true);
    }

    @Test
    void allowsColumnBasedJoin() throws Exception {
        assertThat(analyze("SELECT * FROM a JOIN b ON a.id = b.id").joins())
                .extracting(SqlPolicyReport.JoinDecision::cartesian)
                .containsExactly(false);
    }

    @Test
    void capturesOuterLimitOnly() throws Exception {
        SqlPolicyReport inner = analyze("SELECT (SELECT COUNT(*) FROM t LIMIT 5) AS n FROM t2");
        assertThat(inner.outerLimit()).isNull();

        SqlPolicyReport outer = analyze("SELECT * FROM t2 LIMIT 100");
        assertThat(outer.outerLimit()).isEqualTo(100);
    }
}