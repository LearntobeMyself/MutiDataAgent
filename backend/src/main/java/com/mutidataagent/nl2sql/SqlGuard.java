package com.mutidataagent.nl2sql;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import com.mutidataagent.nl2sql.guard.SqlAstParser;
import com.mutidataagent.nl2sql.guard.SqlLimitRewriter;
import com.mutidataagent.nl2sql.guard.ScalarAggregate;
import com.mutidataagent.nl2sql.guard.SqlPolicyReport;
import com.mutidataagent.nl2sql.guard.SqlPolicyVisitor;
import net.sf.jsqlparser.JSQLParserException;

public class SqlGuard {

    private static final Set<String> FORBIDDEN = Set.of(
            "INSERT", "UPDATE", "DELETE", "DROP", "ALTER", "TRUNCATE",
            "CREATE", "GRANT", "REVOKE", "RENAME", "CALL", "MERGE", "REPLACE", "EXECUTE"
    );
    private static final List<String> DANGEROUS_FUNCTIONS = List.of(
            "SLEEP", "BENCHMARK", "LOAD_FILE", "GET_LOCK", "PG_SLEEP", "UPDATEXML", "EXTRACTVALUE"
    );
    private static final List<String> SYSTEM_SCHEMAS = List.of(
            "mysql.", "information_schema.", "performance_schema.", "sys.", "pg_catalog."
    );

    private static final Pattern FENCE = Pattern.compile("```(?:sql)?\\s*(.*?)```", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    private static final Pattern GROUP_BY = Pattern.compile("\\bGROUP\\s+BY\\b", Pattern.CASE_INSENSITIVE);

    private final int maxRows;
    private final int maxAggregateRows;

    public SqlGuard(int maxRows) {
        this(maxRows, maxRows);
    }

    public SqlGuard(int maxRows, int maxAggregateRows) {
        this.maxRows = maxRows;
        this.maxAggregateRows = maxAggregateRows;
    }

    public SqlGuardResult inspect(String rawLlmOutput) {
        return inspect(rawLlmOutput, Set.of("Artist"));
    }

    public SqlGuardResult inspect(String rawLlmOutput, Set<String> allowedTables) {
        return inspect(rawLlmOutput, allowedTables, Set.of());
    }

    public SqlGuardResult inspect(String rawLlmOutput, Set<String> allowedTables, Set<String> knownTables) {
        String extracted = extractSql(rawLlmOutput);
        if (extracted.isBlank()) {
            return SqlGuardResult.rejected("", "EMPTY_SQL", "LLM output did not contain SQL");
        }

        String analysisSql = stripComments(stripStringLiterals(extracted)).trim();
        if (analysisSql.endsWith(";")) {
            analysisSql = analysisSql.substring(0, analysisSql.length() - 1).trim();
        }
        if (analysisSql.contains(";")) {
            return SqlGuardResult.rejected(extracted, "MULTIPLE_STATEMENTS", "Only one SQL statement is allowed");
        }

        String upper = analysisSql.toUpperCase(Locale.ROOT);
        if (!(upper.startsWith("SELECT") || upper.startsWith("WITH"))) {
            return SqlGuardResult.rejected(extracted, "ONLY_SELECT_OR_WITH", "Only SELECT / WITH statements are allowed");
        }

        if (Pattern.compile("\\bINTO\\s+(OUTFILE|DUMPFILE)\\b", Pattern.CASE_INSENSITIVE).matcher(analysisSql).find()
                || Pattern.compile("\\bFOR\\s+UPDATE\\b", Pattern.CASE_INSENSITIVE).matcher(analysisSql).find()
                || Pattern.compile("\\bLOCK\\s+IN\\s+SHARE\\s+MODE\\b", Pattern.CASE_INSENSITIVE).matcher(analysisSql).find()) {
            return SqlGuardResult.rejected(extracted, "DANGEROUS_FUNCTION", "SQL contains a write or lock clause");
        }
        for (String keyword : FORBIDDEN) {
            if (containsKeyword(upper, keyword)) {
                return SqlGuardResult.rejected(extracted, "FORBIDDEN_KEYWORD", "SQL contains forbidden keyword: " + keyword);
            }
        }
        for (String function : DANGEROUS_FUNCTIONS) {
            if (Pattern.compile("\\b" + function + "\\s*\\(", Pattern.CASE_INSENSITIVE).matcher(analysisSql).find()) {
                return SqlGuardResult.rejected(extracted, "DANGEROUS_FUNCTION", "SQL contains dangerous function: " + function);
            }
        }
        if (hasCommaJoin(analysisSql)
                || Pattern.compile("\\bCROSS\\s+JOIN\\b", Pattern.CASE_INSENSITIVE).matcher(analysisSql).find()
                || joinCount(analysisSql) > conditionCount(analysisSql)) {
            return SqlGuardResult.rejected(extracted, "CARTESIAN", "SQL expands a cartesian product");
        }

        if (allowedTables == null || allowedTables.isEmpty()) {
            return SqlGuardResult.rejected(extracted, "TABLE_NOT_ALLOWED", "No tables were linked for this question");
        }
        Set<String> allowed = allowedTables.stream()
                .map(table -> table.toLowerCase(Locale.ROOT))
                .collect(Collectors.toSet());
        Set<String> reserved = new java.util.HashSet<>(allowed);
        if (knownTables != null) {
            knownTables.stream().map(table -> table.toLowerCase(Locale.ROOT)).forEach(reserved::add);
        }
        Set<String> cteNames = cteNames(analysisSql);
        for (String cteName : cteNames) {
            if (reserved.contains(cteName)) {
                return SqlGuardResult.rejected(extracted, "CTE_NAME_CONFLICT", "CTE name conflicts with a real table: " + cteName);
            }
        }
        SqlPolicyReport report = analyze(extracted);
        if (report == null) {
            return SqlGuardResult.rejected(extracted, "SQL_PARSE_ERROR", "SQL could not be parsed as a safe query");
        }
        boolean sawTable = false;
        for (String table : report.baseTables()) {
            sawTable = true;
            for (String schema : SYSTEM_SCHEMAS) {
                if (table.startsWith(schema)) {
                    return SqlGuardResult.rejected(extracted, "SYSTEM_TABLE", "SQL reads a system table: " + table);
                }
            }
            if (!allowed.contains(table)) {
                return SqlGuardResult.rejected(extracted, "TABLE_NOT_ALLOWED", "Table is outside the linked schema: " + table);
            }
        }
        if (!sawTable) {
            return SqlGuardResult.rejected(extracted, "TABLE_NOT_ALLOWED", "SQL must query a linked table");
        }
        for (SqlPolicyReport.JoinDecision join : report.joins()) {
            if (join.constantPredicate()) {
                return SqlGuardResult.rejected(extracted, "CARTESIAN", "SQL joins on a constant condition");
            }
        }

        boolean grouped = GROUP_BY.matcher(analysisSql).find();
        String candidateSql = trimTrailingSemicolon(stripComments(extracted.trim()));
        // 标量聚合（COUNT/SUM/... 且无 GROUP BY）结果恒为一行，追加行数上限没有意义，
        // 反而会让演示看起来像"计数也要分页"，因此只对这类语句去掉 LIMIT。
        if (!grouped && ScalarAggregate.isScalarAggregate(candidateSql)) {
            return SqlGuardResult.accepted(ScalarAggregate.stripTrailingLimit(candidateSql));
        }
        String executableSql = SqlLimitRewriter.apply(
                candidateSql,
                report.outerLimit(),
                report.outerOffset(),
                grouped ? maxAggregateRows : maxRows);
        return SqlGuardResult.accepted(executableSql);
    }

    public List<String> baseTables(String rawSql) {
        String extracted = extractSql(rawSql);
        if (extracted.isBlank()) {
            return List.of();
        }
        SqlPolicyReport report = analyze(extracted);
        if (report == null) {
            return List.of();
        }
        return List.copyOf(report.baseTables());
    }

    private SqlPolicyReport analyze(String extracted) {
        try {
            String astSource = trimTrailingSemicolon(stripComments(extracted)).trim();
            return new SqlPolicyVisitor().analyze(SqlAstParser.parse(astSource));
        } catch (JSQLParserException e) {
            return null;
        }
    }

    String extractSql(String rawLlmOutput) {
        if (rawLlmOutput == null) {
            return "";
        }
        String text = rawLlmOutput.trim();
        Matcher fence = FENCE.matcher(text);
        if (fence.find()) {
            text = fence.group(1).trim();
        }
        Matcher select = Pattern.compile("(?is)(WITH\\b.*|SELECT\\b.*)").matcher(text);
        if (select.find()) {
            return select.group(1).trim();
        }
        return text;
    }

    private boolean hasCommaJoin(String sql) {
        Matcher from = Pattern.compile("(?i)\\bFROM\\b").matcher(sql);
        while (from.find()) {
            int depth = 0;
            for (int i = from.end(); i < sql.length(); i++) {
                char current = sql.charAt(i);
                if (current == '(') {
                    depth++;
                } else if (current == ')' && depth > 0) {
                    depth--;
                } else if (depth == 0 && current == ')') {
                    break;
                } else if (depth == 0 && current == ',') {
                    return true;
                } else if (depth == 0 && startsClause(sql, i)) {
                    break;
                }
            }
        }
        return false;
    }

    private boolean startsClause(String sql, int index) {
        if (index > 0 && isIdentifierChar(sql.charAt(index - 1))) {
            return false;
        }
        for (String token : List.of("WHERE", "GROUP", "ORDER", "LIMIT", "HAVING", "UNION", "JOIN")) {
            if (!regionMatchesIgnoreCase(sql, index, token)) {
                continue;
            }
            int end = index + token.length();
            if (end < sql.length() && isIdentifierChar(sql.charAt(end))) {
                continue;
            }
            return true;
        }
        return false;
    }

    private int joinCount(String sql) {
        return countTokens(sql, "\\bJOIN\\b");
    }

    private int conditionCount(String sql) {
        return countTokens(sql, "\\bON\\b") + countTokens(sql, "\\bUSING\\b");
    }

    private int countTokens(String sql, String pattern) {
        int count = 0;
        Matcher matcher = Pattern.compile(pattern, Pattern.CASE_INSENSITIVE).matcher(sql);
        while (matcher.find()) {
            count++;
        }
        return count;
    }

    private Set<String> cteNames(String sql) {
        Set<String> names = new java.util.HashSet<>();
        Matcher with = Pattern.compile("(?i)\\bWITH\\s+([A-Za-z_][A-Za-z0-9_]*)\\s+AS\\b").matcher(sql);
        if (with.find()) {
            names.add(with.group(1).toLowerCase(Locale.ROOT));
        }
        Matcher more = Pattern.compile("(?i),\\s*([A-Za-z_][A-Za-z0-9_]*)\\s+AS\\s*\\(").matcher(sql);
        while (more.find()) {
            names.add(more.group(1).toLowerCase(Locale.ROOT));
        }
        return names;
    }

    private String trimTrailingSemicolon(String sql) {
        int end = sql.length() - 1;
        while (end >= 0 && Character.isWhitespace(sql.charAt(end))) {
            end--;
        }
        if (end >= 0 && sql.charAt(end) == ';' && !isInsideString(sql, end)) {
            return sql.substring(0, end).stripTrailing();
        }
        return sql;
    }

    private boolean isInsideString(String sql, int index) {
        boolean inString = false;
        for (int i = 0; i < index; i++) {
            char current = sql.charAt(i);
            if (inString) {
                if (current == '\'' && i + 1 < index && sql.charAt(i + 1) == '\'') {
                    i++;
                    continue;
                }
                if (current == '\'') {
                    inString = false;
                }
            } else if (current == '\'') {
                inString = true;
            }
        }
        return inString;
    }

    private boolean containsKeyword(String upperSql, String keyword) {
        Matcher matcher = Pattern.compile("\\b" + keyword + "\\b").matcher(upperSql);
        return matcher.find();
    }

    private String stripStringLiterals(String sql) {
        StringBuilder out = new StringBuilder(sql.length());
        boolean inString = false;
        for (int i = 0; i < sql.length(); i++) {
            char current = sql.charAt(i);
            if (inString) {
                if (current == '\'' && i + 1 < sql.length() && sql.charAt(i + 1) == '\'') {
                    i++;
                    continue;
                }
                if (current == '\'') {
                    inString = false;
                    out.append("''");
                }
                continue;
            }
            if (current == '\'') {
                inString = true;
                continue;
            }
            out.append(current);
        }
        return out.toString();
    }

    private String stripComments(String sql) {
        StringBuilder out = new StringBuilder(sql.length());
        boolean inString = false;
        for (int i = 0; i < sql.length(); i++) {
            char current = sql.charAt(i);
            if (inString) {
                out.append(current);
                if (current == '\'' && i + 1 < sql.length() && sql.charAt(i + 1) == '\'') {
                    out.append(sql.charAt(i + 1));
                    i++;
                    continue;
                }
                if (current == '\'') {
                    inString = false;
                }
                continue;
            }
            if (current == '\'') {
                inString = true;
                out.append(current);
                continue;
            }
            if (current == '-' && i + 1 < sql.length() && sql.charAt(i + 1) == '-') {
                i += 2;
                while (i < sql.length() && sql.charAt(i) != '\n') {
                    i++;
                }
                out.append(' ');
                if (i < sql.length()) {
                    out.append('\n');
                }
                continue;
            }
            if (current == '/' && i + 1 < sql.length() && sql.charAt(i + 1) == '*') {
                i += 2;
                while (i + 1 < sql.length() && !(sql.charAt(i) == '*' && sql.charAt(i + 1) == '/')) {
                    i++;
                }
                i++;
                out.append(' ');
                continue;
            }
            out.append(current);
        }
        return out.toString();
    }

    private boolean regionMatchesIgnoreCase(String sql, int index, String token) {
        return sql.regionMatches(true, index, token, 0, token.length());
    }

    private boolean isIdentifierChar(char value) {
        return Character.isLetterOrDigit(value) || value == '_';
    }
}
