package com.mutidataagent.nl2sql.schema;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mutidataagent.nl2sql.LlmClient;
import com.mutidataagent.nl2sql.Nl2SqlPromptBuilder;
import com.mutidataagent.nl2sql.Nl2SqlRequest;
import com.mutidataagent.nl2sql.Nl2SqlResponse;
import com.mutidataagent.nl2sql.Nl2SqlService;
import com.mutidataagent.nl2sql.QuestionRewriter;
import com.mutidataagent.nl2sql.SqlExecutor;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import javax.sql.DataSource;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertAll;

/**
 * A clinic the SQL prompt has never seen. DeepSeek writes every query.
 * The answer key is the rows in H2, checked by local queries that are not sent to the model.
 */
@Tag("integration")
class ClinicLiveModelTest {

    private static final String ORACLE = "/*oracle*/";

    private static DataSource clinicDb;
    private static Nl2SqlService service;
    private static RecordingClient client;

    @BeforeAll
    static void setUp() throws Exception {
        assertThat(new Nl2SqlPromptBuilder().build("", ""))
                .doesNotContain("诊所", "医生", "患者", "就诊", "处方", "Clinic", "Doctor", "Visit");
        clinicDb = database("clinic-" + UUID.randomUUID());
        execute(clinicDb, """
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
        assertThat(scalar(ORACLE + """
                SELECT COUNT(*) FROM Visit
                WHERE VisitDate >= DATE '2024-03-01' AND VisitDate < DATE '2024-04-01'
                """)).isEqualTo(4L);
        assertThat(scalar(ORACLE + """
                SELECT COUNT(*) FROM Doctor d
                WHERE NOT EXISTS (SELECT 1 FROM Visit v WHERE v.DoctorId = d.DoctorId)
                """)).isEqualTo(1L);

        client = new RecordingClient(env("LLM_BASE_URL"), env("LLM_API_KEY"), env("LLM_MODEL"));
        assertThat(client.isConfigured()).isTrue();
        SchemaCatalog clinic = load("/schema/clinic-schema.json");
        service = new Nl2SqlService(
                client,
                new SchemaLinker(clinic),
                clinic,
                new SqlExecutor(clinicDb, 10, 1000),
                new QuestionRewriter(),
                100,
                1000);
        service.registerCatalog("clinic", clinic, clinicDb);
    }

    @Test
    void deepseekAnswersClinicQuestionsFromMetadata() {
        assertAll(
                () -> scalarQuestion("一共有多少位医生？", 4),
                () -> scalarQuestion("2024年3月有多少次就诊？", 4),
                () -> breakdownQuestion("每个医生各接诊了多少次？", Map.of("张伟", 3L, "李娜", 1L, "王强", 2L, "赵敏", 0L)),
                () -> whoQuestion("哪位医生的接诊次数最多？", "张伟", 3),
                () -> scalarQuestion("张伟医生开出的处方总金额是多少？", 55),
                () -> scalarQuestion("有多少次就诊没有开处方？", 2),
                () -> scalarQuestion("西城社区诊所有多少位患者来就诊过？", 3),
                () -> scalarQuestion("有多少次就诊开出了两种药品？", 1),
                () -> scalarQuestion("东城社区诊所在2024年3月有多少次就诊？", 1),
                () -> scalarQuestion("药名是阿莫西林的处方总金额是多少？", 52));
        assertThat(client.prompts).isNotEmpty();
        assertThat(String.join("\n", client.prompts)).doesNotContain(ORACLE);
    }

    private static void scalarQuestion(String question, long expected) {
        Nl2SqlResponse response = ask(question);
        assertThat(response.error()).as("sql=" + response.sql()).isNull();
        assertThat(response.clarification()).isNull();
        assertThat(numbers(response)).as("sql=" + response.sql()).containsExactly(expected);
    }

    private static void whoQuestion(String question, String name, long count) {
        Nl2SqlResponse response = ask(question);
        assertThat(response.error()).as("sql=" + response.sql()).isNull();
        Map<String, Long> rows = pairs(response);
        long best = rows.values().stream().mapToLong(Long::longValue).max().orElse(-1);
        List<String> winners = rows.entrySet().stream()
                .filter(entry -> entry.getValue() == best)
                .map(Map.Entry::getKey)
                .toList();
        assertThat(winners).as("sql=" + response.sql() + " rows=" + rows).containsExactly(name);
        assertThat(best).isEqualTo(count);
    }

    private static void breakdownQuestion(String question, Map<String, Long> expected) {
        Nl2SqlResponse response = ask(question);
        assertThat(response.error()).as("sql=" + response.sql()).isNull();
        assertThat(pairs(response)).as("sql=" + response.sql()).isEqualTo(expected);
    }

    private static Nl2SqlResponse ask(String question) {
        int before = client.prompts.size();
        Nl2SqlResponse response = service.ask(new Nl2SqlRequest(question, null, null, "clinic"));
        assertThat(client.prompts.size()).as(question).isGreaterThan(before);
        String prompt = client.prompts.get(before);
        int rules = prompt.indexOf("Rules:");
        assertThat(rules).isGreaterThan(0);
        assertThat(prompt.substring(0, rules)).doesNotContain("Album", "Artist", ORACLE);
        return response;
    }

    private static Map<String, Long> pairs(Nl2SqlResponse response) {
        Map<String, Long> pairs = new LinkedHashMap<>();
        for (var row : response.rows()) {
            String name = null;
            Long value = null;
            for (var entry : row.entrySet()) {
                if (entry.getKey() != null && entry.getKey().toLowerCase(java.util.Locale.ROOT).contains("id")) {
                    continue;
                }
                Object cell = entry.getValue();
                if (cell instanceof String text && !text.isBlank()) {
                    name = text;
                } else if (cell instanceof Number number) {
                    value = number.longValue();
                }
            }
            if (name != null && value != null) {
                pairs.put(name, value);
            }
        }
        return pairs;
    }

    private static List<Long> numbers(Nl2SqlResponse response) {
        List<Long> values = new ArrayList<>();
        for (var row : response.rows()) {
            for (Object cell : row.values()) {
                if (cell instanceof Number number) {
                    values.add(number.longValue());
                }
            }
        }
        return values;
    }

    private static long scalar(String sql) throws Exception {
        String executable = sql.replace(ORACLE, "");
        try (Connection connection = clinicDb.getConnection();
             Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery(executable)) {
            assertThat(result.next()).isTrue();
            return result.getLong(1);
        }
    }

    private static SchemaCatalog load(String resource) throws Exception {
        try (var input = ClinicLiveModelTest.class.getResourceAsStream(resource)) {
            assertThat(input).as(resource).isNotNull();
            return new SchemaCatalog(new ObjectMapper().readValue(input, SchemaDocument.class));
        }
    }

    private static String env(String key) throws Exception {
        Path env = Files.exists(Path.of(".env")) ? Path.of(".env") : Path.of("..", ".env");
        assertThat(Files.exists(env)).isTrue();
        for (String line : Files.readAllLines(env)) {
            String trimmed = line.trim();
            if (trimmed.startsWith(key + "=")) {
                String value = trimmed.substring(key.length() + 1).trim();
                assertThat(value).as(key).isNotBlank();
                return value;
            }
        }
        throw new IllegalStateException("missing " + key);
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

    private static DataSource database(String name) {
        DriverManagerDataSource dataSource = new DriverManagerDataSource();
        dataSource.setDriverClassName("org.h2.Driver");
        dataSource.setUrl("jdbc:h2:mem:" + name + ";DB_CLOSE_DELAY=-1;MODE=MySQL");
        dataSource.setUsername("sa");
        dataSource.setPassword("");
        return dataSource;
    }

    static final class RecordingClient extends LlmClient {
        final List<String> prompts = new ArrayList<>();

        RecordingClient(String baseUrl, String apiKey, String model) {
            super(baseUrl, apiKey, model);
        }

        @Override
        public String complete(String prompt) {
            prompts.add(prompt);
            return super.complete(prompt);
        }
    }
}
