package com.mutidataagent.nl2sql.guard;

import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.select.FromItem;
import net.sf.jsqlparser.statement.select.Join;
import net.sf.jsqlparser.statement.select.Limit;
import net.sf.jsqlparser.statement.select.ParenthesedFromItem;
import net.sf.jsqlparser.statement.select.ParenthesedSelect;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.statement.select.SetOperationList;
import net.sf.jsqlparser.statement.select.TableStatement;
import net.sf.jsqlparser.statement.select.Values;
import net.sf.jsqlparser.statement.select.WithItem;
import net.sf.jsqlparser.expression.DoubleValue;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.LongValue;
import net.sf.jsqlparser.expression.StringValue;
import net.sf.jsqlparser.util.TablesNamesFinder;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Walks a parsed {@link Statement} and produces a {@link SqlPolicyReport}: the
 * physical bases tables (recursively through CTE bodies, derived tables and set
 * operations), the CTE names, every explicit JOIN decision and the outermost
 * LIMIT. Parse/AST only — no policy here.
 */
public final class SqlPolicyVisitor {

    private final List<SqlPolicyReport.JoinDecision> joins = new ArrayList<>();
    private Integer outerLimit;
    private Integer outerOffset;

    public SqlPolicyReport analyze(Statement statement) {
        Set<String> baseTables = new LinkedHashSet<>();
        List<String> rawTables = new TablesNamesFinder().getTableList(statement);
        for (String raw : rawTables) {
            String normalized = normalizeTableName(raw);
            if (normalized != null && !normalized.isBlank()) {
                baseTables.add(normalized);
            }
        }

        Set<String> cteNames = new LinkedHashSet<>();
        if (statement instanceof Select select) {
            collectCteNames(select, cteNames);
            collectWithItems(select.getWithItemsList());
            collectBody(select, true);
        }

        List<SqlPolicyReport.Violation> violations = new ArrayList<>();
        for (SqlPolicyReport.JoinDecision join : joins) {
            if (join.cartesian()) {
                violations.add(new SqlPolicyReport.Violation("CARTESIAN", "SQL 会产生笛卡尔积或常量连接条件"));
            }
        }
        if (!(statement instanceof Select) && statement != null && !(statement instanceof TableStatement)) {
            violations.add(new SqlPolicyReport.Violation("NOT_SELECT", "SQL 不是查询语句"));
        }

        return new SqlPolicyReport(
                statementType(statement),
                Collections.unmodifiableSet(baseTables),
                Collections.unmodifiableSet(cteNames),
                List.copyOf(joins),
                outerLimit,
                outerOffset,
                List.copyOf(violations),
                null);
    }

    private void collectWithItems(List<WithItem<?>> items) {
        if (items == null) {
            return;
        }
        for (WithItem<?> item : items) {
            ParenthesedSelect body = item.getSelect();
            if (body != null) {
                collectBody(body.getSelect(), false);
            }
        }
    }

    private void collectCteNames(Select select, Set<String> out) {
        List<WithItem<?>> items = select.getWithItemsList();
        if (items == null) {
            return;
        }
        for (WithItem<?> item : items) {
            String name = item.getUnquotedAliasName();
            if (name != null && !name.isBlank()) {
                out.add(normalizeIdent(name));
            }
        }
    }

    private void collectBody(Select select, boolean isOuter) {
        if (select == null) {
            return;
        }
        if (select instanceof PlainSelect plain) {
            collectPlain(plain, isOuter);
        } else if (select instanceof SetOperationList setOp) {
            if (setOp.getSelects() != null) {
                for (Select sub : setOp.getSelects()) {
                    collectBody(sub, false);
                }
            }
            if (isOuter) {
                captureLimit(setOp.getLimit());
            }
        } else if (select instanceof ParenthesedSelect parenthesed) {
            collectBody(parenthesed.getSelect(), isOuter);
        } else if (select instanceof Values) {
            // VALUES carries no joins and no limit.
        }
    }

    private void collectPlain(PlainSelect plain, boolean isOuter) {
        walkFrom(plain.getFromItem());
        if (plain.getJoins() != null) {
            for (Join join : plain.getJoins()) {
                recordJoin(join);
                walkFrom(join.getRightItem());
            }
        }
        if (isOuter) {
            captureLimit(plain.getLimit());
        }
    }

    private void walkFrom(FromItem item) {
        if (item == null) {
            return;
        }
        if (item instanceof ParenthesedSelect parenthesed) {
            collectBody(parenthesed.getSelect(), false);
        } else if (item instanceof ParenthesedFromItem parenthesedFrom) {
            walkFrom(parenthesedFrom.getFromItem());
            if (parenthesedFrom.getJoins() != null) {
                for (Join join : parenthesedFrom.getJoins()) {
                    recordJoin(join);
                    walkFrom(join.getRightItem());
                }
            }
        }
        // Table / TableFunction / ValuesList carry no nested join.
    }

    private void recordJoin(Join join) {
        joins.add(SqlJoinValidator.decide(join, null, null));
    }

    private void captureLimit(Limit limit) {
        if (limit == null || limit.isLimitNull()) {
            return;
        }
        Integer row = toInt(limit.getRowCount());
        if (row != null) {
            outerLimit = row;
        }
        Integer offset = toInt(limit.getOffset());
        if (offset != null) {
            outerOffset = offset;
        }
    }

    private static Integer toInt(Expression expression) {
        if (expression == null) {
            return null;
        }
        if (expression instanceof LongValue longValue) {
            return Math.toIntExact(longValue.getValue());
        }
        if (expression instanceof DoubleValue doubleValue) {
            return (int) doubleValue.getValue();
        }
        if (expression instanceof StringValue stringValue) {
            try {
                return Integer.parseInt(stringValue.getValue());
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return null;
    }

    private static String statementType(Statement statement) {
        if (statement instanceof TableStatement) {
            return "TABLE";
        }
        if (statement instanceof SetOperationList) {
            return "SET_OPERATION";
        }
        if (statement instanceof PlainSelect) {
            return "SELECT";
        }
        if (statement instanceof Values) {
            return "VALUES";
        }
        if (statement instanceof ParenthesedSelect) {
            return "PARENTHESED_SELECT";
        }
        return statement == null ? "NULL" : statement.getClass().getSimpleName().toUpperCase(Locale.ROOT);
    }

    static String normalizeTableName(String raw) {
        if (raw == null) {
            return null;
        }
        String[] parts = raw.split("\\.");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) {
                sb.append('.');
            }
            sb.append(unquote(parts[i].trim()));
        }
        return sb.toString().toLowerCase(Locale.ROOT);
    }

    static String normalizeIdent(String raw) {
        if (raw == null) {
            return null;
        }
        return unquote(raw.trim()).toLowerCase(Locale.ROOT);
    }

    private static String unquote(String value) {
        if (value.length() >= 2) {
            char first = value.charAt(0);
            char last = value.charAt(value.length() - 1);
            if ((first == '"' && last == '"')
                    || (first == '`' && last == '`')
                    || (first == '[' && last == ']')) {
                return value.substring(1, value.length() - 1);
            }
        }
        return value;
    }
}