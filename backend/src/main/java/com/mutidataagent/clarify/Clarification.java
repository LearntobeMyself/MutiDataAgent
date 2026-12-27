package com.mutidataagent.clarify;

import java.util.List;
import java.util.Map;

public record Clarification(
        String originalQuestion,
        String clarificationQuestion,
        Map<String, String> slots,
        List<String> missing
) {
}
