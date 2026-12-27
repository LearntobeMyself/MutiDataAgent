package com.mutidataagent.nl2sql;

public record SqlGuardResult(boolean accepted, String sql, String code, String message) {

    public static SqlGuardResult accepted(String sql) {
        return new SqlGuardResult(true, sql, "ACCEPTED", "ok");
    }

    public static SqlGuardResult rejected(String sql, String code, String message) {
        return new SqlGuardResult(false, sql, code, message);
    }
}
