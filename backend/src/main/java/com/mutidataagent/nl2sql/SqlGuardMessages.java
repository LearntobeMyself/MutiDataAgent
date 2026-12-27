package com.mutidataagent.nl2sql;

/**
 * Maps SqlGuard reject codes to short Chinese messages for the Ask UI.
 * Guard still rejects; this only changes what the user reads.
 */
public final class SqlGuardMessages {

    private SqlGuardMessages() {
    }

    public static String userFacing(SqlGuardResult result) {
        if (result == null) {
            return null;
        }
        if (result.accepted()) {
            return null;
        }
        return userFacing(result.code(), result.message(), result.sql());
    }

    public static String userFacing(String code, String message, String sql) {
        String english = message == null ? "" : message;
        String upper = sql == null ? "" : sql.toUpperCase(java.util.Locale.ROOT);

        boolean emptyShell = "SQL must query a linked table".equals(english)
                || english.contains("No tables were linked")
                || looksLikeEmptyShell(upper);

        if ("TABLE_NOT_ALLOWED".equals(code) && emptyShell) {
            return "当前关联的表算不出该指标（例如只有名称表、没有带日期的金额/数量）。"
                    + "请说明要算的是销售额、数量还是其他可统计字段，并尽量点明业务对象（如发票、订单）。"
                    + "系统已拒绝执行该 SQL，数据库未被修改。";
        }
        if ("TABLE_NOT_ALLOWED".equals(code) && english.startsWith("Table is outside the linked schema")) {
            return "生成的 SQL 使用了本题未关联的表，已拒绝执行以保护数据安全。"
                    + "请换一种说法，或说明要查的业务对象与指标。";
        }
        if ("TABLE_NOT_ALLOWED".equals(code)) {
            return "SQL 未查询到允许的关联表，已拒绝执行。" + (english.isBlank() ? "" : "（" + english + "）");
        }
        if ("EMPTY_SQL".equals(code)) {
            return "模型没有生成可用的 SQL，请换一种更具体的问法后再试。";
        }
        if ("ONLY_SELECT_OR_WITH".equals(code) || "FORBIDDEN_KEYWORD".equals(code)) {
            return "只允许只读查询，写操作已被拒绝。";
        }
        if ("CARTESIAN".equals(code)) {
            return "生成的 SQL 可能产生笛卡尔积，已拒绝执行。请缩小查询范围或换一种问法。";
        }
        if ("DANGEROUS_FUNCTION".equals(code)
                || "SYSTEM_TABLE".equals(code)
                || "MULTIPLE_STATEMENTS".equals(code)
                || "CTE_NAME_CONFLICT".equals(code)) {
            return "SQL 未通过安全检查，已拒绝执行。" + (english.isBlank() ? "" : "（" + english + "）");
        }
        return english.isBlank() ? "SQL 未通过安全检查，已拒绝执行。" : english;
    }

    private static boolean looksLikeEmptyShell(String upperSql) {
        if (upperSql == null || upperSql.isBlank()) {
            return false;
        }
        String compact = upperSql.replaceAll("\\s+", " ").trim();
        boolean selectNull = compact.contains("SELECT NULL");
        boolean noFrom = !(" " + compact + " ").contains(" FROM ");
        return selectNull || (compact.startsWith("SELECT") && noFrom);
    }
}
