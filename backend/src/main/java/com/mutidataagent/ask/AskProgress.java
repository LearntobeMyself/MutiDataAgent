package com.mutidataagent.ask;

import java.util.Map;

/**
 * Optional sink for progressive ask updates (SSE). Implementations must be thread-safe
 * or only used from the ask worker thread.
 */
@FunctionalInterface
public interface AskProgress {

    void emit(String type, String message, Map<String, Object> data);

    static AskProgress noop() {
        return (type, message, data) -> {
        };
    }

    default void step(String message) {
        emit("step", message, Map.of());
    }

    default void step(String message, Map<String, Object> data) {
        emit("step", message, data == null ? Map.of() : data);
    }

    default void token(String delta) {
        emit("token", delta, Map.of("delta", delta == null ? "" : delta));
    }
}
