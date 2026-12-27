package com.mutidataagent.nl2sql;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class SqlGuardMessagesTest {

    private final SqlGuard sqlGuard = new SqlGuard(100);

    @Test
    void emptyShellSelectNullGetsChineseExplanation() {
        SqlGuardResult result = sqlGuard.inspect("SELECT NULL AS growth_rate", Set.of("Artist"));
        assertThat(result.accepted()).isFalse();
        assertThat(result.code()).isEqualTo("TABLE_NOT_ALLOWED");
        assertThat(result.message()).isEqualTo("SQL must query a linked table");

        String user = SqlGuardMessages.userFacing(result);
        assertThat(user).contains("当前关联的表算不出该指标");
        assertThat(user).contains("销售额");
        assertThat(user).contains("数量");
        assertThat(user).doesNotContain("SQL must query a linked table");
    }

    @Test
    void outsideLinkedTableStillRejectedWithChinese() {
        SqlGuardResult result = sqlGuard.inspect("SELECT * FROM Customer", Set.of("Artist"));
        assertThat(result.accepted()).isFalse();
        String user = SqlGuardMessages.userFacing(result);
        assertThat(user).contains("未关联");
        assertThat(result.message()).contains("outside the linked schema");
    }
}
