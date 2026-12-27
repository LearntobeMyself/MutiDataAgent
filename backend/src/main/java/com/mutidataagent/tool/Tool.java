package com.mutidataagent.tool;

/**
 * One callable capability. A later model may read the name and description to
 * choose a tool, then pass the user's question to {@code execute}. This type
 * does not choose the tool.
 */
public interface Tool {

    /** Stable unique name, such as {@code sql} or {@code rag}. */
    String name();

    /** When to use this tool, and when not to. */
    String description();

    /** Runs the tool for one natural-language question. */
    ToolResult execute(String question);

    /**
     * Same as {@link #execute(String)}. SQL uses {@code catalog} to pick Chinook
     * or AdventureWorks. Other tools ignore it. Null means Chinook.
     */
    default ToolResult execute(String question, String catalog) {
        return execute(question);
    }
}
