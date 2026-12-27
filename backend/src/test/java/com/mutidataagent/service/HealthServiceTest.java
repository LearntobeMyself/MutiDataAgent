package com.mutidataagent.service;

import com.mutidataagent.nl2sql.schema.AdventureWorksCatalog;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import javax.sql.DataSource;
import java.net.ConnectException;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

@ExtendWith(MockitoExtension.class)
class HealthServiceTest {

    @Mock
    private DataSource mysqlDataSource;

    @Mock
    private DataSource postgresDataSource;

    @Mock
    private RedisConnectionFactory redisConnectionFactory;

    @Mock
    private Connection connection;

    @Mock
    private Statement statement;

    @Mock
    private ResultSet resultSet;

    @Mock
    private RedisConnection redisConnection;

    @Mock
    private AdventureWorksCatalog adventureWorksCatalog;

    @Test
    void checkReturnsUpWhenAllComponentsAreUp() throws Exception {
        mockJdbc(mysqlDataSource);
        mockJdbc(postgresDataSource);
        when(redisConnectionFactory.getConnection()).thenReturn(redisConnection);
        when(redisConnection.ping()).thenReturn("PONG");
        when(adventureWorksCatalog.state()).thenReturn(liveCatalog());

        RestClient.Builder builder = RestClient.builder().baseUrl("http://localhost:8000");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("http://localhost:8000/health"))
                .andRespond(withSuccess(
                        "{\"status\":\"UP\",\"service\":\"ai-service\",\"embedding\":\"UP\",\"embeddingDetail\":\"dimension 1024\"}",
                        MediaType.APPLICATION_JSON));

        HealthService healthService = new HealthService(
                mysqlDataSource,
                postgresDataSource,
                redisConnectionFactory,
                builder.build(),
                adventureWorksCatalog);

        HealthReport report = healthService.check();
        HealthReport cached = healthService.check();

        assertThat(report.status()).isEqualTo("UP");
        assertThat(cached).isSameAs(report);
        assertThat(report.components()).containsKeys("app", "mysql", "postgres", "adventureworks", "redis", "python");
        assertThat(report.components().get("adventureworks").detail()).contains("tables=68");
        assertThat(report.components().values()).allMatch(ComponentStatus::isUp);
        verify(mysqlDataSource, times(1)).getConnection();
        verify(postgresDataSource, times(1)).getConnection();
        verify(redisConnectionFactory, times(1)).getConnection();
        server.verify();
    }

    @Test
    void checkReturnsDegradedWhenMysqlIsDown() throws Exception {
        when(mysqlDataSource.getConnection()).thenThrow(new RuntimeException("MySQL refused"));
        mockJdbc(postgresDataSource);
        when(redisConnectionFactory.getConnection()).thenReturn(redisConnection);
        when(redisConnection.ping()).thenReturn("PONG");
        when(adventureWorksCatalog.state()).thenReturn(liveCatalog());

        RestClient.Builder builder = RestClient.builder().baseUrl("http://localhost:8000");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("http://localhost:8000/health"))
                .andRespond(withSuccess(
                        "{\"status\":\"UP\",\"service\":\"ai-service\",\"embedding\":\"UP\",\"embeddingDetail\":\"dimension 1024\"}",
                        MediaType.APPLICATION_JSON));

        HealthService healthService = new HealthService(
                mysqlDataSource,
                postgresDataSource,
                redisConnectionFactory,
                builder.build(),
                adventureWorksCatalog);

        HealthReport report = healthService.check();

        assertThat(report.status()).isEqualTo("DEGRADED");
        assertThat(report.components().get("mysql").status()).isEqualTo("DOWN");
        server.verify();
    }

    @Test
    void checkReturnsDegradedWhenEmbeddingModelIsMissing() throws Exception {
        mockJdbc(mysqlDataSource);
        mockJdbc(postgresDataSource);
        when(redisConnectionFactory.getConnection()).thenReturn(redisConnection);
        when(redisConnection.ping()).thenReturn("PONG");
        when(adventureWorksCatalog.state()).thenReturn(liveCatalog());

        RestClient.Builder builder = RestClient.builder().baseUrl("http://localhost:8000");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("http://localhost:8000/health"))
                .andRespond(withSuccess(
                        "{\"status\":\"DEGRADED\",\"service\":\"ai-service\",\"embedding\":\"DOWN\",\"embeddingDetail\":\"Set BGE_MODEL_DIR\"}",
                        MediaType.APPLICATION_JSON));

        HealthService healthService = new HealthService(
                mysqlDataSource,
                postgresDataSource,
                redisConnectionFactory,
                builder.build(),
                adventureWorksCatalog);

        HealthReport report = healthService.check();

        assertThat(report.status()).isEqualTo("DEGRADED");
        assertThat(report.components().get("python").status()).isEqualTo("DOWN");
        assertThat(report.components().get("python").detail()).contains("BGE_MODEL_DIR");
        server.verify();
    }

    @Test
    void pythonConnectionFailureDoesNotLeakLocalhost() throws Exception {
        mockJdbc(mysqlDataSource);
        mockJdbc(postgresDataSource);
        when(redisConnectionFactory.getConnection()).thenReturn(redisConnection);
        when(redisConnection.ping()).thenReturn("PONG");
        when(adventureWorksCatalog.state()).thenReturn(liveCatalog());

        RestClient.Builder builder = RestClient.builder().baseUrl("http://localhost:8000");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("http://localhost:8000/health"))
                .andRespond(withException(new ConnectException(
                        "I/O error on GET request for \"http://localhost:8000/health\": Connection refused")));

        HealthService healthService = new HealthService(
                mysqlDataSource,
                postgresDataSource,
                redisConnectionFactory,
                builder.build(),
                adventureWorksCatalog);

        HealthReport report = healthService.check();

        assertThat(report.components().get("python").status()).isEqualTo("DOWN");
        assertThat(report.components().get("python").detail()).isEqualTo("文档解析服务暂时不可用");
        assertThat(report.components().get("python").detail()).doesNotContain("localhost");
        server.verify();
    }

    @Test
    void checkReturnsDegradedWhenAdventureCatalogIsCheckedInOnly() throws Exception {
        mockJdbc(mysqlDataSource);
        mockJdbc(postgresDataSource);
        when(redisConnectionFactory.getConnection()).thenReturn(redisConnection);
        when(redisConnection.ping()).thenReturn("PONG");
        when(adventureWorksCatalog.state()).thenReturn(new AdventureWorksCatalog.Snapshot(false, null, null, 40, 50, 10));

        RestClient.Builder builder = RestClient.builder().baseUrl("http://localhost:8000");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("http://localhost:8000/health"))
                .andRespond(withSuccess(
                        "{\"status\":\"UP\",\"service\":\"ai-service\",\"embedding\":\"UP\",\"embeddingDetail\":\"dimension 1024\"}",
                        MediaType.APPLICATION_JSON));

        HealthService healthService = new HealthService(
                mysqlDataSource,
                postgresDataSource,
                redisConnectionFactory,
                builder.build(),
                adventureWorksCatalog);

        HealthReport report = healthService.check();

        assertThat(report.status()).isEqualTo("DEGRADED");
        assertThat(report.components().get("adventureworks").status()).isEqualTo("DOWN");
        assertThat(report.components().get("adventureworks").detail()).contains("checked-in schema only");
        assertThat(report.components().get("mysql").isUp()).isTrue();
        server.verify();
    }

    private static AdventureWorksCatalog.Snapshot liveCatalog() {
        return new AdventureWorksCatalog.Snapshot(true, null, null, 68, 465, 92);
    }

    private void mockJdbc(DataSource dataSource) throws Exception {
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.createStatement()).thenReturn(statement);
        when(statement.executeQuery("SELECT 1")).thenReturn(resultSet);
        when(resultSet.next()).thenReturn(true);
    }
}
