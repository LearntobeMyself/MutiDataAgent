package com.mutidataagent.nl2sql.guard;

import net.sf.jsqlparser.JSQLParserException;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.statement.Statement;

/**
 * Thin facade over JSqlParser. Callers get a parsed {@link Statement} or a
 * checked exception; SqlGuard decides what a parse failure means (fail-closed).
 */
public final class SqlAstParser {

    private SqlAstParser() {
    }

    public static Statement parse(String sql) throws JSQLParserException {
        if (sql == null || sql.isBlank()) {
            throw new JSQLParserException("SQL 不能为空");
        }
        return CCJSqlParserUtil.parse(sql);
    }
}