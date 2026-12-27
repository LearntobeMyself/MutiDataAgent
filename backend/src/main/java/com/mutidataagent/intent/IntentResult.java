package com.mutidataagent.intent;

public record IntentResult(IntentType intent, String reason, double confidence) {

    public IntentResult {
        if (intent == null) {
            throw new IllegalArgumentException("intent is required");
        }
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("reason is required");
        }
        if (Double.isNaN(confidence) || confidence < 0 || confidence > 1) {
            throw new IllegalArgumentException("confidence must be between 0 and 1");
        }
    }
}
