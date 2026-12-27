package com.mutidataagent.tool;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
class ToolRegistryTest {

    @Autowired
    private ToolRegistry registry;

    @Autowired
    private SqlTool sqlTool;

    @Autowired
    private RagTool ragTool;

    @Test
    void resolvesRegisteredToolsByName() {
        assertThat(registry.get("sql")).isSameAs(sqlTool);
        assertThat(registry.get("rag")).isSameAs(ragTool);
    }

    @Test
    void unknownNameIsRejected() {
        assertThatThrownBy(() -> registry.get("unknown"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("unknown tool: unknown");
    }
}
