package com.mutidataagent.nl2sql;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Component
public class SqlExecutor {

    private final DataSource chinookDataSource;
    private final int queryTimeoutSeconds;
    private final int maxRows;

    public SqlExecutor(
            @Qualifier("chinookDataSource") DataSource chinookDataSource,
            @Value("${app.nl2sql.query-timeout-seconds}") int queryTimeoutSeconds,
            @Value("${app.nl2sql.max-aggregate-rows}") int maxRows) {
        this.chinookDataSource = chinookDataSource;
        this.queryTimeoutSeconds = queryTimeoutSeconds;
        this.maxRows = maxRows;
    }

    public QueryResult execute(String sql) throws Exception {
        return execute(chinookDataSource, sql);
    }

    public QueryResult execute(DataSource dataSource, String sql) throws Exception {
        try (Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement()) {
            connection.setReadOnly(true);
            statement.setQueryTimeout(queryTimeoutSeconds);
            statement.setMaxRows(maxRows);
            try (ResultSet resultSet = statement.executeQuery(sql)) {
                return map(resultSet);
            }
        }
    }

    /**
     * Read-only query with bound parameters. Used by deterministic lookups whose
     * argument comes from the user (an entity name), so it must never be concatenated.
     */
    public QueryResult execute(String sql, List<Object> params) throws Exception {
        return execute(chinookDataSource, sql, params);
    }

    public QueryResult execute(DataSource dataSource, String sql, List<Object> params) throws Exception {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            connection.setReadOnly(true);
            statement.setQueryTimeout(queryTimeoutSeconds);
            statement.setMaxRows(maxRows);
            for (int i = 0; i < params.size(); i++) {
                statement.setObject(i + 1, params.get(i));
            }
            try (ResultSet resultSet = statement.executeQuery()) {
                return map(resultSet);
            }
        }
    }

    private static QueryResult map(ResultSet resultSet) throws Exception {
        ResultSetMetaData metaData = resultSet.getMetaData();
        int columnCount = metaData.getColumnCount();
        List<Map<String, Object>> rows = new ArrayList<>();
        while (resultSet.next()) {
            Map<String, Object> row = new LinkedHashMap<>();
            for (int i = 1; i <= columnCount; i++) {
                row.put(metaData.getColumnLabel(i), resultSet.getObject(i));
            }
            rows.add(row);
        }
        return new QueryResult(rows, rows.size());
    }

    public record QueryResult(List<Map<String, Object>> rows, int rowCount) {
    }
}
