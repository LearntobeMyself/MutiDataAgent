package com.mutidataagent.nl2sql;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ExtraCatalogRegistrarTest {

    @Test
    void classpathSchemaLoadsTheClinicTables() throws Exception {
        var catalog = ExtraCatalogRegistrar.readCatalog("classpath:/schema/clinic-schema.json");

        assertThat(catalog.tableNames()).containsExactlyInAnyOrder(
                "Clinic", "Doctor", "Patient", "Visit", "Prescription");
    }

    @Test
    void schemaPathCannotEscape() {
        assertThatThrownBy(() -> ExtraCatalogRegistrar.readCatalog("classpath:../.env"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ExtraCatalogRegistrar.readCatalog("../.env"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void defaultConfigDoesNotMountTheClinic() throws Exception {
        String config = Files.readString(Path.of("src/main/resources/application.yml"));
        String prompt = Files.readString(Path.of(
                "src/main/java/com/mutidataagent/nl2sql/Nl2SqlPromptBuilder.java"));

        assertThat(config).doesNotContain("clinic-schema", "jdbc:h2");
        assertThat(prompt).doesNotContain("诊所", "处方", "就诊");
    }
}
