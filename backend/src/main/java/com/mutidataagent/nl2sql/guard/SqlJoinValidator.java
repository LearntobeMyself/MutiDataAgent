package com.mutidataagent.nl2sql.guard;

import net.sf.jsqlparser.expression.BooleanValue;
import net.sf.jsqlparser.expression.BinaryExpression;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.Parenthesis;
import net.sf.jsqlparser.expression.operators.conditional.AndExpression;
import net.sf.jsqlparser.expression.operators.conditional.OrExpression;
import net.sf.jsqlparser.expression.DoubleValue;
import net.sf.jsqlparser.expression.HexValue;
import net.sf.jsqlparser.expression.LongValue;
import net.sf.jsqlparser.expression.NullValue;
import net.sf.jsqlparser.expression.StringValue;
import net.sf.jsqlparser.expression.DateValue;
import net.sf.jsqlparser.expression.TimeValue;
import net.sf.jsqlparser.expression.TimestampValue;
import net.sf.jsqlparser.statement.select.Join;

import java.util.Collection;

/**
 * Decides, per explicit JOIN, whether it expands a cartesian product. A join is
 * cartesian when it has no ON/USING/NATURAL relationship, or when its ON clause
 * is a constant predicate (e.g. {@code ON TRUE} / {@code ON 1 = 1}) that does
 * not relate the two sides at all.
 */
public final class SqlJoinValidator {

    private SqlJoinValidator() {
    }

    public static SqlPolicyReport.JoinDecision decide(Join join, String leftItem, String rightItem) {
        boolean cross = join.isCross();
        boolean commaJoin = join.isSimple();
        boolean natural = join.isNatural();

        Collection<Expression> onExpressions = join.getOnExpressions();
        boolean hasOn = onExpressions != null && !onExpressions.isEmpty();
        boolean hasUsing = join.getUsingColumns() != null && !join.getUsingColumns().isEmpty();

        boolean constantPredicate = false;
        if (hasOn) {
            for (Expression expr : onExpressions) {
                if (isConstantPredicate(expr)) {
                    constantPredicate = true;
                    break;
                }
            }
        }

        boolean cartesian = (!hasOn && !hasUsing && !natural) || constantPredicate;

        return new SqlPolicyReport.JoinDecision(
                leftItem, rightItem, cross, commaJoin, natural, hasOn, hasUsing, constantPredicate, cartesian);
    }

    static boolean isConstantPredicate(Expression expr) {
        if (expr == null) {
            return false;
        }
        if (expr instanceof Parenthesis parenthesis) {
            return isConstantPredicate(parenthesis.getExpression());
        }
        if (expr instanceof BooleanValue) {
            return true;
        }
        if (expr instanceof AndExpression and) {
            return isConstantPredicate(and.getLeftExpression()) && isConstantPredicate(and.getRightExpression());
        }
        if (expr instanceof OrExpression or) {
            return isConstantPredicate(or.getLeftExpression()) && isConstantPredicate(or.getRightExpression());
        }
        if (expr instanceof BinaryExpression binary) {
            return isLiteral(binary.getLeftExpression()) && isLiteral(binary.getRightExpression());
        }
        return false;
    }

    private static boolean isLiteral(Expression expr) {
        return expr instanceof BooleanValue
                || expr instanceof LongValue
                || expr instanceof DoubleValue
                || expr instanceof StringValue
                || expr instanceof NullValue
                || expr instanceof DateValue
                || expr instanceof TimeValue
                || expr instanceof TimestampValue
                || expr instanceof HexValue;
    }
}