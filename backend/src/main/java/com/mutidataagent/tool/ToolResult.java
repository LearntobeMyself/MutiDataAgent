package com.mutidataagent.tool;

/**
 * {@code success} is false when the call is rejected or fails.
 * {@code errorMessage} explains that failure. {@code data} keeps the
 * underlying service response.
 */
public record ToolResult(
        String toolName,
        boolean success,
        Object data,
        String errorMessage
) {
}
