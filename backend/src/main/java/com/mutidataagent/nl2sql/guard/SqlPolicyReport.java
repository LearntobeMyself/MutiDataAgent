package com.mutidataagent.nl2sql.guard;

import java.util.List;
import java.util.Set;

/**
 * Result of the AST-only SQL structural analysis (Stage B). The report exposes
 * what the parser actually saw — physical tables, CTE names, joins and the
 * outermost limit — without applying any accept/reject policy. Policy lives in
 * SqlGuard so the two concerns stay separated.
 */
public record SqlPolicyReport(
        String statementType,
        Set<String> baseTables,
        Set<String> cteNames,
        List<JoinDecision> joins,
        Integer outerLimit,
        Integer outerOffset,
        List<Violation> violations,
        String rewrittenSql
) {

    public record JoinDecision(
            String leftItem,
            String rightItem,
            boolean cross,
            boolean commaJoin,
            boolean natural,
            boolean hasOn,
            boolean hasUsing,
            boolean constantPredicate,
            boolean cartesian
    ) {}

    public record Violation(String code, String message) {}
}