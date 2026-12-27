package com.mutidataagent.nl2sql;

import com.mutidataagent.clarify.Clarification;
import com.mutidataagent.trace.ExecutionTrace;

import java.util.List;
import java.util.Map;

public record Nl2SqlResponse(
        String question,
        String sql,
        List<Map<String, Object>> rows,
        int rowCount,
        long executionTime,
        String error,
        List<String> linkedTables,
        List<String> linkReasons,
        ExecutionTrace trace,
        Clarification clarification
) {
}
