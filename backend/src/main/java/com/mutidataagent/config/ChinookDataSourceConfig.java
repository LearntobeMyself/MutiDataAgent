package com.mutidataagent.config;

import com.zaxxer.hikari.HikariDataSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import javax.sql.DataSource;

@Configuration
public class ChinookDataSourceConfig {

    @Bean(name = "chinookDataSource")
    public DataSource chinookDataSource(
            @Value("${app.chinook.url}") String url,
            @Value("${app.chinook.username}") String username,
            @Value("${app.chinook.password}") String password) {
        HikariDataSource dataSource = new HikariDataSource();
        dataSource.setJdbcUrl(url);
        dataSource.setUsername(username);
        dataSource.setPassword(password);
        dataSource.setDriverClassName("com.mysql.cj.jdbc.Driver");
        dataSource.setPoolName("chinook-pool");
        dataSource.setMaximumPoolSize(5);
        dataSource.setConnectionTimeout(3000);
        dataSource.setInitializationFailTimeout(-1);
        return dataSource;
    }
}
