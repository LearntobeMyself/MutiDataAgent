package com.mutidataagent.tool;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ToolContractTest {

    private final SqlTool sqlTool = new SqlTool(null);
    private final RagTool ragTool = new RagTool(null);

    @Test
    void sqlAndRagDescriptionsTellThemApart() {
        assertThat(sqlTool.name()).isEqualTo("sql");
        assertThat(ragTool.name()).isEqualTo("rag");
        assertThat(sqlTool.name()).isNotEqualTo(ragTool.name());

        assertThat(sqlTool.description()).isNotBlank();
        assertThat(sqlTool.description()).contains("数据库");
        assertThat(sqlTool.description()).contains("不要用它回答文档");
        assertThat(sqlTool.description()).doesNotContain("守卫", "链路");

        assertThat(ragTool.description()).isNotBlank();
        assertThat(ragTool.description()).contains("文档");
        assertThat(ragTool.description()).contains("不要用它统计或查询数据库");
        assertThat(ragTool.description()).doesNotContain("阈值", "链路");
    }

    @Test
    void registryListsSqlAndRagByNameAndDescription() {
        ToolRegistry registry = new ToolRegistry(List.of(sqlTool, ragTool));

        assertThat(registry.tools()).containsExactly(sqlTool, ragTool);
        assertThat(registry.tools()).extracting(Tool::name).containsExactly("sql", "rag");
        assertThat(registry.tools()).allSatisfy(tool -> assertThat(tool.description()).isNotBlank());
        assertThat(registry.tools()).extracting(Tool::name).doesNotHaveDuplicates();
    }

    @Test
    void registryRejectsBlankNameBlankDescriptionAndDuplicateName() {
        assertThatThrownBy(() -> new ToolRegistry(List.of(tool("  ", "usable"))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("tool name is required");
        assertThatThrownBy(() -> new ToolRegistry(List.of(tool("sql", "  "))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("tool description is required");
        assertThatThrownBy(() -> new ToolRegistry(List.of(tool("sql", "one"), tool("sql", "two"))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("duplicate tool name: sql");
    }

    private static Tool tool(String name, String description) {
        return new Tool() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public String description() {
                return description;
            }

            @Override
            public ToolResult execute(String question) {
                return new ToolResult(name, true, null, null);
            }
        };
    }
}
