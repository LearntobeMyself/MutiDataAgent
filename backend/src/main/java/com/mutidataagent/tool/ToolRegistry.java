package com.mutidataagent.tool;

import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Component
public class ToolRegistry {

    private final Map<String, Tool> tools;
    private final List<Tool> toolList;

    public ToolRegistry(List<Tool> tools) {
        Map<String, Tool> index = new LinkedHashMap<>();
        for (Tool tool : tools) {
            String name = tool.name();
            if (name == null || name.isBlank()) {
                throw new IllegalStateException("tool name is required");
            }
            String description = tool.description();
            if (description == null || description.isBlank()) {
                throw new IllegalStateException("tool description is required: " + name);
            }
            if (index.putIfAbsent(name, tool) != null) {
                throw new IllegalStateException("duplicate tool name: " + name);
            }
        }
        this.toolList = List.copyOf(index.values());
        this.tools = Map.copyOf(index);
    }

    public List<Tool> tools() {
        return toolList;
    }

    public Tool get(String name) {
        Tool tool = name == null ? null : tools.get(name);
        if (tool == null) {
            throw new IllegalArgumentException("unknown tool: " + name);
        }
        return tool;
    }
}
