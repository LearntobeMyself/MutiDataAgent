package com.mutidataagent.tool;

import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;

import java.util.ArrayList;
import java.util.List;

/**
 * Turns the tools already registered in {@link ToolRegistry} into the
 * specifications a chat model can read. It does not execute them.
 */
public final class RegistryToolCatalog {

    private RegistryToolCatalog() {
    }

    public static List<ToolSpecification> specifications(ToolRegistry registry) {
        List<ToolSpecification> specs = new ArrayList<>();
        for (Tool tool : registry.tools()) {
            specs.add(ToolSpecification.builder()
                    .name(tool.name())
                    .description(tool.description())
                    .parameters(JsonObjectSchema.builder()
                            .addStringProperty("question", "交给这个工具的自然语言问题。第一次调用使用用户原话。后续调用可以根据前一个工具的结果写成新问题。不要传入 SQL 或 JSON。")
                            .required("question")
                            .build())
                    .build());
        }
        return List.copyOf(specs);
    }
}
