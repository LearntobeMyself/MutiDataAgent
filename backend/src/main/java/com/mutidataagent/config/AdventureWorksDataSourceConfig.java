package com.mutidataagent.config;

import com.zaxxer.hikari.HikariDataSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import javax.sql.DataSource;

@Configuration
public class AdventureWorksDataSourceConfig {

    @Bean(name = "adventureWorksDataSource")
    public DataSource adventureWorksDataSource(
            @Value("${app.adventureworks.url}") String url,
            @Value("${app.adventureworks.username}") String username,
            @Value("${app.adventureworks.password}") String password) {
        HikariDataSource dataSource = new HikariDataSource();
        dataSource.setJdbcUrl(url);
        dataSource.setUsername(username);
        dataSource.setPassword(password);
        dataSource.setDriverClassName("org.postgresql.Driver");
        dataSource.setPoolName("adventureworks-pool");
        dataSource.setMaximumPoolSize(2);
        dataSource.setConnectionTimeout(3000);
        dataSource.setInitializationFailTimeout(-1);
        dataSource.setTransactionIsolation("TRANSACTION_READ_COMMITTED");
        return dataSource;
    }
}
