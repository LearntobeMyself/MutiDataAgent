package com.mutidataagent.common.api;

public record PublicError(String code, String message) {

    public static PublicError of(Throwable error) {
        String raw = firstMessage(error);
        if (isPython(error, raw)) {
            return new PublicError("PYTHON_UNAVAILABLE", "文档解析服务暂时不可用");
        }
        if (isDatabase(error)) {
            return new PublicError("DATABASE_UNAVAILABLE", "数据库暂时不可用");
        }
        if (isQueryError(error)) {
            return new PublicError("SQL_ERROR", sqlDetail(raw));
        }
        if (isTimeout(error)) {
            return new PublicError("LLM_TIMEOUT", "模型响应超时");
        }
        if (contains(raw, "LLM returned empty")
                || contains(raw, "模型没有给出最终回答")
                || contains(raw, "模型没有返回")) {
            return new PublicError("LLM_EMPTY", "模型没有返回内容");
        }
        if (contains(raw, "LLM_NOT_CONFIGURED")
                || contains(raw, "LLM is not configured")
                || contains(raw, "模型未配置")) {
            return new PublicError("LLM_NOT_CONFIGURED", "模型未配置");
        }
        if (raw == null || raw.isBlank() || unsafe(raw)) {
            return new PublicError("DEPENDENCY_ERROR", "服务暂时不可用");
        }
        return new PublicError("DEPENDENCY_ERROR", raw.trim());
    }

    private static String firstMessage(Throwable error) {
        for (Throwable current = error; current != null; current = current.getCause()) {
            if (current.getMessage() != null && !current.getMessage().isBlank()) {
                return current.getMessage();
            }
        }
        return null;
    }

    private static boolean isDatabase(Throwable error) {
        if (isPython(error, firstMessage(error))) {
            return false;
        }
        for (Throwable current = error; current != null; current = current.getCause()) {
            String name = current.getClass().getName().toLowerCase();
            String message = current.getMessage() == null ? "" : current.getMessage().toLowerCase();
            if (looksLikePython(message)) {
                continue;
            }
            if (message.contains("communications link")
                    || message.contains("connection refused")
                    || message.contains("connection reset")
                    || message.contains("could not connect")
                    || message.contains("connection attempt failed")
                    || message.contains("unable to acquire")
                    || message.contains("connection is not available")
                    || message.contains("this connection has been closed")
                    || name.contains("cannotgetjdbcconnection")
                    || name.contains("poolinitialization")) {
                return true;
            }
        }
        return false;
    }

    private static boolean isQueryError(Throwable error) {
        for (Throwable current = error; current != null; current = current.getCause()) {
            if (current instanceof java.sql.SQLException) {
                return true;
            }
            String name = current.getClass().getName().toLowerCase();
            if (name.contains("badsqlgrammar") || name.contains("psqlexception") || name.contains("pgsql")) {
                return true;
            }
        }
        return false;
    }

    private static String sqlDetail(String raw) {
        if (raw == null || raw.isBlank()) {
            return "查询没有执行成功";
        }
        String flat = raw.replaceAll("\\s+", " ").trim();
        int marker = flat.toLowerCase().indexOf("error:");
        String detail = marker >= 0 ? flat.substring(marker).trim() : flat;
        if (detail.length() > 200) {
            detail = detail.substring(0, 200).trim();
        }
        if (marker < 0 && unsafe(detail)) {
            return "查询没有执行成功";
        }
        if (unsafe(detail)) {
            return "查询没有执行成功";
        }
        return detail;
    }

    private static boolean isTimeout(Throwable error) {
        for (Throwable current = error; current != null; current = current.getCause()) {
            String name = current.getClass().getName().toLowerCase();
            if (name.contains("timeout")) {
                return true;
            }
            String message = current.getMessage();
            if (message != null && message.toLowerCase().contains("timeout")) {
                return true;
            }
            if (message != null && message.toLowerCase().contains("timed out")) {
                return true;
            }
        }
        return false;
    }

    private static boolean isPython(Throwable error, String raw) {
        if (looksLikePython(raw)) {
            return true;
        }
        for (Throwable current = error; current != null; current = current.getCause()) {
            if (looksLikePython(current.getMessage())) {
                return true;
            }
        }
        return false;
    }

    private static boolean looksLikePython(String message) {
        if (message == null) {
            return false;
        }
        String lower = message.toLowerCase();
        return lower.contains(":8000")
                || lower.contains("/documents/parse")
                || lower.contains("/api/embedding")
                || lower.contains("/health");
    }

    private static boolean unsafe(String raw) {
        String lower = raw.toLowerCase();
        return lower.contains("http://")
                || lower.contains("https://")
                || lower.contains("localhost")
                || lower.contains("jdbc:")
                || raw.contains("\n")
                || raw.contains("\tat ")
                || lower.contains("exception");
    }

    private static boolean contains(String raw, String part) {
        return raw != null && raw.contains(part);
    }
}
