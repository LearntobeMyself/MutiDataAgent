package com.mutidataagent.service;

import com.mutidataagent.common.api.PublicError;
import com.mutidataagent.nl2sql.schema.AdventureWorksCatalog;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

@Service
public class HealthService {

    private static final long CACHE_NANOS = TimeUnit.SECONDS.toNanos(5);

    private final DataSource mysqlDataSource;
    private final DataSource postgresDataSource;
    private final RedisConnectionFactory redisConnectionFactory;
    private final RestClient pythonRestClient;
    private final AdventureWorksCatalog adventureWorksCatalog;
    private volatile CachedHealth cachedHealth;

    public HealthService(
            @Qualifier("mysqlDataSource") DataSource mysqlDataSource,
            @Qualifier("postgresDataSource") DataSource postgresDataSource,
            RedisConnectionFactory redisConnectionFactory,
            RestClient pythonRestClient,
            AdventureWorksCatalog adventureWorksCatalog) {
        this.mysqlDataSource = mysqlDataSource;
        this.postgresDataSource = postgresDataSource;
        this.redisConnectionFactory = redisConnectionFactory;
        this.pythonRestClient = pythonRestClient;
        this.adventureWorksCatalog = adventureWorksCatalog;
    }

    public HealthReport check() {
        long now = System.nanoTime();
        CachedHealth snapshot = cachedHealth;
        if (snapshot != null && now < snapshot.expiresAtNanos()) {
            return snapshot.report();
        }
        synchronized (this) {
            now = System.nanoTime();
            snapshot = cachedHealth;
            if (snapshot != null && now < snapshot.expiresAtNanos()) {
                return snapshot.report();
            }
            HealthReport report = checkDependencies();
            cachedHealth = new CachedHealth(report, now + CACHE_NANOS);
            return report;
        }
    }

    private HealthReport checkDependencies() {
        Map<String, ComponentStatus> components = new LinkedHashMap<>();
        components.put("app", ComponentStatus.up("muti-data-agent"));
        components.put("mysql", checkJdbc(mysqlDataSource, "MySQL"));
        components.put("postgres", checkJdbc(postgresDataSource, "PostgreSQL"));
        components.put("adventureworks", checkAdventureWorks());
        components.put("redis", checkRedis());
        components.put("python", checkPython());

        boolean allUp = components.values().stream().allMatch(ComponentStatus::isUp);
        return new HealthReport(allUp ? "UP" : "DEGRADED", components);
    }

    private ComponentStatus checkAdventureWorks() {
        AdventureWorksCatalog.Snapshot snapshot = adventureWorksCatalog.state();
        if (snapshot.live()) {
            return ComponentStatus.up(
                    "open catalog tables=" + snapshot.tables()
                            + " columns=" + snapshot.columns()
                            + " relations=" + snapshot.relations());
        }
        return ComponentStatus.down("checked-in schema only; live catalog unavailable");
    }

    private ComponentStatus checkJdbc(DataSource dataSource, String name) {
        try (Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery("SELECT 1")) {
            if (resultSet.next()) {
                return ComponentStatus.up(name + " connected");
            }
            return ComponentStatus.down(name + " returned no result");
        } catch (Exception ex) {
            return ComponentStatus.down(safeMessage(ex));
        }
    }

    private ComponentStatus checkRedis() {
        try (RedisConnection connection = redisConnectionFactory.getConnection()) {
            String pong = connection.ping();
            if (pong != null && !pong.isBlank()) {
                return ComponentStatus.up("Redis " + pong);
            }
            return ComponentStatus.down("Redis ping returned empty");
        } catch (Exception ex) {
            return ComponentStatus.down(safeMessage(ex));
        }
    }

    private ComponentStatus checkPython() {
        try {
            PythonHealthResponse response = pythonRestClient.get()
                    .uri("/health")
                    .retrieve()
                    .body(PythonHealthResponse.class);
            if (response != null && "UP".equalsIgnoreCase(response.embedding())) {
                String service = response.service() == null ? "ai-service" : response.service();
                String detail = response.embeddingDetail() == null ? service : service + " " + response.embeddingDetail();
                return ComponentStatus.up(detail);
            }
            if (response != null && response.embeddingDetail() != null && !response.embeddingDetail().isBlank()) {
                return ComponentStatus.down(response.embeddingDetail());
            }
            return ComponentStatus.down("python health did not report the embedding model");
        } catch (Exception ex) {
            return ComponentStatus.down(safeMessage(ex));
        }
    }

    private String safeMessage(Exception ex) {
        return PublicError.of(ex).message();
    }

    public record PythonHealthResponse(String status, String service, String embedding, String embeddingDetail) {
    }

    private record CachedHealth(HealthReport report, long expiresAtNanos) {
    }
}
