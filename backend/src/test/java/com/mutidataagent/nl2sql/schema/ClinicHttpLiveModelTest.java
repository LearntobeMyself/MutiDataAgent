package com.mutidataagent.nl2sql.schema;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.TestPropertySource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import javax.sql.DataSource;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertAll;

/**
 * Starts the application with the clinic schema and JDBC URL in configuration.
 * The test does not call registerCatalog. DeepSeek writes the SQL for POST /api/nl2sql.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Tag("integration")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestPropertySource(properties = {
        "app.nl2sql.extra.catalogs.clinic.schema=classpath:/schema/clinic-schema.json",
        "app.nl2sql.extra.catalogs.clinic.jdbc-url=jdbc:h2:mem:clinic-configured;DB_CLOSE_DELAY=-1;MODE=MySQL",
        "app.nl2sql.extra.catalogs.clinic.username=sa",
        "app.nl2sql.extra.catalogs.clinic.password="
})
class ClinicHttpLiveModelTest {

    private static final String CLINIC_URL =
            "jdbc:h2:mem:clinic-configured;DB_CLOSE_DELAY=-1;MODE=MySQL";

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    @LocalServerPort
    private int port;

    @Value("${app.auth.token:}")
    private String userToken;

    @BeforeAll
    void seedClinicRows() throws Exception {
        DataSource database = database(CLINIC_URL);
        execute(database, """
                CREATE TABLE Clinic (ClinicId INT PRIMARY KEY, Name VARCHAR(100));
                CREATE TABLE Doctor (DoctorId INT PRIMARY KEY, ClinicId INT, Name VARCHAR(100));
                CREATE TABLE Patient (PatientId INT PRIMARY KEY, Name VARCHAR(100));
                CREATE TABLE Visit (VisitId INT PRIMARY KEY, ClinicId INT, DoctorId INT, PatientId INT, VisitDate DATE);
                CREATE TABLE Prescription (PrescriptionId INT PRIMARY KEY, VisitId INT, DrugName VARCHAR(100), Amount INT);
                INSERT INTO Clinic (ClinicId, Name) VALUES (1, '西城社区诊所'), (2, '东城社区诊所');
                INSERT INTO Doctor (DoctorId, ClinicId, Name) VALUES (1, 1, '张伟'), (2, 1, '李娜'), (3, 2, '王强'), (4, 2, '赵敏');
                INSERT INTO Patient (PatientId, Name) VALUES (1, '陈一'), (2, '刘二'), (3, '孙三'), (4, '周四'), (5, '吴五');
                INSERT INTO Visit (VisitId, ClinicId, DoctorId, PatientId, VisitDate) VALUES
                  (1, 1, 1, 1, DATE '2024-03-02'),
                  (2, 1, 1, 2, DATE '2024-03-18'),
                  (3, 1, 2, 1, DATE '2024-03-20'),
                  (4, 2, 3, 3, DATE '2024-04-05'),
                  (5, 1, 1, 3, DATE '2024-02-11'),
                  (6, 2, 3, 5, DATE '2024-03-28');
                INSERT INTO Prescription (PrescriptionId, VisitId, DrugName, Amount) VALUES
                  (1, 1, '阿莫西林', 20),
                  (2, 1, '维生素C', 15),
                  (3, 2, '阿莫西林', 20),
                  (4, 4, '布洛芬', 30),
                  (5, 6, '阿莫西林', 12);
                """);
    }

    @Test
    void clinicQuestionsGoThroughTheHttpEndpoint() {
        assertAll(
                () -> scalar("一共有多少位医生？", 4),
                () -> scalar("2024年3月有多少次就诊？", 4),
                () -> breakdown("每个医生各接诊了多少次？", Map.of("张伟", 3L, "李娜", 1L, "王强", 2L, "赵敏", 0L)),
                () -> who("哪位医生的接诊次数最多？", "张伟", 3),
                () -> scalar("张伟医生开出的处方总金额是多少？", 55),
                () -> scalar("有多少次就诊没有开处方？", 2),
                () -> scalar("西城社区诊所有多少位患者来就诊过？", 3),
                () -> scalar("有多少次就诊开出了两种药品？", 1),
                () -> scalar("东城社区诊所在2024年3月有多少次就诊？", 1),
                () -> scalar("药名是阿莫西林的处方总金额是多少？", 52));
    }

    @Test
    void clinicQuestionWithoutCatalogStaysOffTheClinic() throws Exception {
        JsonNode body = post("一共有多少位医生？", null);
        assertThat(body.get("success").asBoolean()).isFalse();
        JsonNode data = body.get("data");
        assertThat(data.get("linkedTables")).isEmpty();
        assertThat(data.get("sql").asText()).doesNotContain("Doctor");
        assertThat(numbers(data.get("rows"))).doesNotContain(4L);
    }

    @Test
    void unknownCatalogIsRejectedByTheEndpoint() throws Exception {
        JsonNode body = post("一共有多少位医生？", "not-a-clinic");

        assertThat(body.get("success").asBoolean()).isFalse();
        assertThat(body.get("data").get("error").asText()).isEqualTo("未知目录");
        assertThat(body.get("data").get("sql").asText()).isEmpty();
    }

    private void scalar(String question, long expected) throws Exception {
        JsonNode data = clinicData(question);
        assertThat(numbers(data.get("rows"))).as("sql=" + data.get("sql").asText()).containsExactly(expected);
    }

    private void who(String question, String name, long count) throws Exception {
        JsonNode data = clinicData(question);
        Map<String, Long> rows = pairs(data.get("rows"));
        long best = rows.values().stream().mapToLong(Long::longValue).max().orElse(-1);
        List<String> winners = rows.entrySet().stream()
                .filter(entry -> entry.getValue() == best)
                .map(Map.Entry::getKey)
                .toList();
        assertThat(winners).as("sql=" + data.get("sql").asText() + " rows=" + rows).containsExactly(name);
        assertThat(best).isEqualTo(count);
    }

    private void breakdown(String question, Map<String, Long> expected) throws Exception {
        JsonNode data = clinicData(question);
        assertThat(pairs(data.get("rows"))).as("sql=" + data.get("sql").asText()).isEqualTo(expected);
    }

    private JsonNode clinicData(String question) throws Exception {
        JsonNode body = post(question, "clinic");
        assertThat(body.get("success").asBoolean()).as(body.toString()).isTrue();
        JsonNode data = body.get("data");
        assertThat(data.get("error").isNull()).as(data.get("sql").asText()).isTrue();
        return data;
    }

    private JsonNode post(String question, String catalog) throws Exception {
        ObjectNode payload = MAPPER.createObjectNode();
        payload.put("question", question);
        if (catalog != null) {
            payload.put("catalog", catalog);
        }
        HttpRequest.Builder request = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + port + "/api/nl2sql"))
                .timeout(Duration.ofSeconds(70))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(MAPPER.writeValueAsString(payload), StandardCharsets.UTF_8));
        if (userToken != null && !userToken.isBlank()) {
            request.header("Authorization", "Bearer " + userToken);
        }
        HttpResponse<String> response = HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        assertThat(response.body()).doesNotContain("LLM_API_KEY");
        return MAPPER.readTree(response.body());
    }

    private static List<Long> numbers(JsonNode rows) {
        List<Long> values = new ArrayList<>();
        if (rows == null || rows.isNull()) {
            return values;
        }
        for (JsonNode row : rows) {
            row.fields().forEachRemaining(entry -> {
                if (entry.getValue().isNumber()) {
                    values.add(entry.getValue().longValue());
                }
            });
        }
        return values;
    }

    private static Map<String, Long> pairs(JsonNode rows) {
        Map<String, Long> pairs = new LinkedHashMap<>();
        for (JsonNode row : rows) {
            String name = null;
            Long value = null;
            var fields = row.fields();
            while (fields.hasNext()) {
                var entry = fields.next();
                if (entry.getKey().toLowerCase(java.util.Locale.ROOT).contains("id")) {
                    continue;
                }
                if (entry.getValue().isTextual() && !entry.getValue().asText().isBlank()) {
                    name = entry.getValue().asText();
                } else if (entry.getValue().isNumber()) {
                    value = entry.getValue().longValue();
                }
            }
            if (name != null && value != null) {
                pairs.put(name, value);
            }
        }
        return pairs;
    }

    private static void execute(DataSource dataSource, String sql) throws Exception {
        try (Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement()) {
            for (String command : sql.split(";")) {
                if (!command.isBlank()) {
                    statement.execute(command.trim());
                }
            }
        }
    }

    private static DataSource database(String url) {
        DriverManagerDataSource dataSource = new DriverManagerDataSource();
        dataSource.setDriverClassName("org.h2.Driver");
        dataSource.setUrl(url);
        dataSource.setUsername("sa");
        dataSource.setPassword("");
        return dataSource;
    }
}
