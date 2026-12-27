package com.mutidataagent.ask;

import java.util.List;
import java.util.Map;

public record ConversationTurn(
        String question,
        String resolvedQuestion,
        Map<String, String> slots,
        String sqlSummary,
        String documentSummary,
        String referent,
        String referentKind,
        List<String> resultEntities,
        String catalog,
        String answerText
) {
    /** Backward-compatible 7-arg constructor used by existing call sites / tests. */
    public ConversationTurn(
            String question,
            String resolvedQuestion,
            Map<String, String> slots,
            String sqlSummary,
            String documentSummary,
            String referent,
            String referentKind) {
        this(question, resolvedQuestion, slots, sqlSummary, documentSummary, referent, referentKind, List.of(), null, null);
    }

    /** Backward-compatible 8-arg constructor (catalog defaults to null). */
    public ConversationTurn(
            String question,
            String resolvedQuestion,
            Map<String, String> slots,
            String sqlSummary,
            String documentSummary,
            String referent,
            String referentKind,
            List<String> resultEntities) {
        this(question, resolvedQuestion, slots, sqlSummary, documentSummary, referent, referentKind, resultEntities, null, null);
    }

    public ConversationTurn {
        resultEntities = resultEntities == null ? List.of() : List.copyOf(resultEntities);
        catalog = catalog == null ? null : catalog.trim();
        if (answerText != null && answerText.length() > 800) {
            answerText = answerText.substring(0, 800);
        }
    }

    public boolean hasResultEntities() {
        return resultEntities != null && !resultEntities.isEmpty();
    }

    public ConversationTurn withCatalog(String value) {
        return new ConversationTurn(
                question, resolvedQuestion, slots, sqlSummary, documentSummary,
                referent, referentKind, resultEntities, value, answerText);
    }

    public ConversationTurn withAnswer(String answer) {
        return new ConversationTurn(
                question, resolvedQuestion, slots, sqlSummary, documentSummary,
                referent, referentKind, resultEntities, catalog, answer);
    }

    /** 本轮已核实的实体：结果里没有名字列时也能让下一轮的「他/她」接上。 */
    public ConversationTurn withReferent(String referent, String kind) {
        if (this.referent != null && !this.referent.isBlank()) {
            return this;
        }
        return new ConversationTurn(
                question, resolvedQuestion, slots, sqlSummary, documentSummary,
                referent, kind, resultEntities, catalog, answerText);
    }
}
