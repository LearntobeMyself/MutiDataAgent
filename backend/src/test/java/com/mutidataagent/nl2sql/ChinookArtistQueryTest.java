package com.mutidataagent.nl2sql;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;

import static org.assertj.core.api.Assertions.assertThat;

@Tag("integration")
class ChinookArtistQueryTest {

    @Test
    void artistTableHasChinookRows() throws Exception {
        try (Connection connection = DriverManager.getConnection(
                "jdbc:mysql://localhost:3306/chinook?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai",
                "root",
                "root");
             Statement statement = connection.createStatement();
             ResultSet countRs = statement.executeQuery("SELECT COUNT(*) FROM Artist")) {
            assertThat(countRs.next()).isTrue();
            assertThat(countRs.getInt(1)).isGreaterThan(0);
        }
    }

    @Test
    void ironArtistsExist() throws Exception {
        try (Connection connection = DriverManager.getConnection(
                "jdbc:mysql://localhost:3306/chinook?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai",
                "root",
                "root");
             Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery("SELECT Name FROM Artist WHERE Name LIKE '%Iron%'")) {
            assertThat(resultSet.next()).isTrue();
            assertThat(resultSet.getString("Name")).containsIgnoringCase("Iron");
        }
    }
}
