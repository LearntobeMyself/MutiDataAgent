package com.mutidataagent.nl2sql;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

@SpringBootTest
@Tag("integration")
class Nl2SqlGuardPathTest {

    @Autowired
    private Nl2SqlService nl2SqlService;

    @MockitoSpyBean
    private SqlExecutor sqlExecutor;

    @Test
    void deleteIsRejectedWithoutTouchingDatabase() throws Exception {
        assertRejectedWithoutDb("DELETE FROM Artist");
    }

    @Test
    void updateIsRejectedWithoutTouchingDatabase() throws Exception {
        assertRejectedWithoutDb("UPDATE Artist SET Name = 'x'");
    }

    @Test
    void dropIsRejectedWithoutTouchingDatabase() throws Exception {
        assertRejectedWithoutDb("DROP TABLE Artist");
    }

    private void assertRejectedWithoutDb(String dangerousSql) throws Exception {
        int before = artistCount();
        Nl2SqlResponse response = nl2SqlService.executeGuardedSql(dangerousSql);
        int after = artistCount();

        assertThat(response.error()).isNotBlank();
        assertThat(response.rows()).isEmpty();
        assertThat(response.rowCount()).isZero();
        assertThat(before).isEqualTo(275);
        assertThat(after).isEqualTo(275);
        verify(sqlExecutor, never()).execute(anyString());
    }

    private int artistCount() throws Exception {
        try (Connection connection = DriverManager.getConnection(
                "jdbc:mysql://localhost:3306/chinook?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai",
                "root",
                "root");
             Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery("SELECT COUNT(*) FROM Artist")) {
            resultSet.next();
            return resultSet.getInt(1);
        }
    }
}
