package com.mutidataagent.config;

import com.zaxxer.hikari.HikariDataSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import javax.sql.DataSource;

@Configuration
public class PostgresDataSourceConfig {

    @Bean(name = "postgresDataSource")
    public DataSource postgresDataSource(
            @Value("${app.postgres.url}") String url,
            @Value("${app.postgres.username}") String username,
            @Value("${app.postgres.password}") String password) {
        HikariDataSource dataSource = new HikariDataSource();
        dataSource.setJdbcUrl(url);
        dataSource.setUsername(username);
        dataSource.setPassword(password);
        dataSource.setDriverClassName("org.postgresql.Driver");
        dataSource.setPoolName("postgres-pool");
        // RAG concurrent retrieval used to queue on 2 connections; 8 matches typical
        // local demo concurrency without changing Top-K / similarity threshold.
        dataSource.setMaximumPoolSize(8);
        dataSource.setConnectionTimeout(3000);
        dataSource.setInitializationFailTimeout(-1);
        // Hikari leaves isolation at -1 when the first detection fails, then calls
        // setTransactionIsolation(-1). PostgreSQL JDBC 42.7.5 rejects that and the pool stays empty.
        dataSource.setTransactionIsolation("TRANSACTION_READ_COMMITTED");
        return dataSource;
    }
}
