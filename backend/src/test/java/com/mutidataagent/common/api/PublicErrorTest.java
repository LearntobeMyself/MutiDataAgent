package com.mutidataagent.common.api;

import org.junit.jupiter.api.Test;

import java.util.concurrent.TimeoutException;

import static org.assertj.core.api.Assertions.assertThat;

class PublicErrorTest {

    @Test
    void timeoutDropsTheInternalUrl() {
        PublicError error = PublicError.of(new RuntimeException(
                "request to https://api.example.com/v1/chat/completions timed out",
                new TimeoutException("timed out")));

        assertThat(error.code()).isEqualTo("LLM_TIMEOUT");
        assertThat(error.message()).isEqualTo("模型响应超时");
        assertThat(error.message()).doesNotContain("http").doesNotContain("example.com");
    }

    @Test
    void emptyModelResponseUsesAStableMessage() {
        PublicError error = PublicError.of(new IllegalStateException("LLM returned empty response"));

        assertThat(error.code()).isEqualTo("LLM_EMPTY");
        assertThat(error.message()).isEqualTo("模型没有返回内容");
    }

    @Test
    void nestedConnectionRefusedToPythonIsNotADatabase() {
        PublicError error = PublicError.of(new RuntimeException(
                "I/O error on GET request for \"http://127.0.0.1:8000/health\": Connection refused",
                new java.net.ConnectException("Connection refused")));

        assertThat(error.code()).isEqualTo("PYTHON_UNAVAILABLE");
        assertThat(error.message()).isEqualTo("文档解析服务暂时不可用");
        assertThat(error.message()).doesNotContain("数据库");
    }

    @Test
    void pythonFailureDropsLocalhost() {
        PublicError error = PublicError.of(new RuntimeException(
                "I/O error on POST request for \"http://localhost:8000/api/embedding\": Connection refused"));

        assertThat(error.code()).isEqualTo("PYTHON_UNAVAILABLE");
        assertThat(error.message()).isEqualTo("文档解析服务暂时不可用");
        assertThat(error.message()).doesNotContain("localhost").doesNotContain("8000");
    }

    @Test
    void databaseTimeoutIsNotReportedAsAModelTimeout() {
        PublicError error = PublicError.of(new java.sql.SQLException("Communications link failure",
                new java.net.SocketTimeoutException("Read timed out")));

        assertThat(error.code()).isEqualTo("DATABASE_UNAVAILABLE");
        assertThat(error.message()).isEqualTo("数据库暂时不可用");
    }

    @Test
    void missingColumnIsNotReportedAsDatabaseDown() {
        PublicError error = PublicError.of(new java.sql.SQLException(
                "ERROR: column \"territoryid\" does not exist"));

        assertThat(error.code()).isEqualTo("SQL_ERROR");
        assertThat(error.message()).contains("territoryid");
        assertThat(error.message()).doesNotContain("暂时不可用");
    }

    @Test
    void wrappedMissingColumnKeepsTheDatabaseSentence() {
        PublicError error = PublicError.of(new RuntimeException(
                "PreparedStatementCallback; bad SQL grammar [SELECT]; nested exception is org.postgresql.util.PSQLException: ERROR: column \"territoryid\" does not exist",
                new java.sql.SQLException("ERROR: column \"territoryid\" does not exist")));

        assertThat(error.code()).isEqualTo("SQL_ERROR");
        assertThat(error.message()).contains("territoryid");
        assertThat(error.message()).doesNotContain("exception");
    }

    @Test
    void ordinaryDatabaseMessageStays() {
        PublicError error = PublicError.of(new RuntimeException("MySQL refused"));

        assertThat(error.message()).isEqualTo("MySQL refused");
    }

    @Test
    void stackTraceIsNotReturned() {
        PublicError error = PublicError.of(new RuntimeException("failed\n\tat com.mutidataagent.Secret.method(Secret.java:1)"));

        assertThat(error.message()).isEqualTo("服务暂时不可用");
        assertThat(error.message()).doesNotContain("Secret");
    }
}
