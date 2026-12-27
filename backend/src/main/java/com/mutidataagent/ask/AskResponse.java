package com.mutidataagent.ask;

import com.mutidataagent.clarify.Clarification;
import com.mutidataagent.intent.IntentType;
import com.mutidataagent.tool.ToolResult;

import java.util.List;

public record AskResponse(
        String question,
        IntentType intent,
        String reason,
        double confidence,
        String answer,
        Object result,
        List<RouteStep> route,
        List<ToolResult> toolResults,
        Clarification clarification,
        String sessionId,
        List<ConversationTurn> turns,
        SessionLease sessionLease
) {
    public AskResponse(
            String question,
            IntentType intent,
            String reason,
            double confidence,
            String answer,
            Object result,
            List<RouteStep> route,
            List<ToolResult> toolResults,
            Clarification clarification,
            String sessionId,
            List<ConversationTurn> turns) {
        this(question, intent, reason, confidence, answer, result, route, toolResults, clarification, sessionId, turns, null);
    }

    public AskResponse withAnswer(String answer) {
        return new AskResponse(
                question,
                intent,
                reason,
                confidence,
                answer,
                result,
                route,
                toolResults,
                clarification,
                sessionId,
                turns,
                sessionLease);
    }

    /** Keep the user-visible question as the original utterance (never the internal rewrite). */
    public AskResponse withQuestion(String question) {
        return new AskResponse(
                question,
                intent,
                reason,
                confidence,
                answer,
                result,
                route,
                toolResults,
                clarification,
                sessionId,
                turns,
                sessionLease);
    }

    /** Replace the route while keeping the answer already produced. */
    public AskResponse withRoute(List<RouteStep> route) {
        return new AskResponse(
                question,
                intent,
                reason,
                confidence,
                answer,
                result,
                route,
                toolResults,
                clarification,
                sessionId,
                turns,
                sessionLease);
    }

    /** Replace the reason (e.g. a deterministic answer replaces a refusal). */
    public AskResponse withReason(String reason) {
        return new AskResponse(
                question,
                intent,
                reason,
                confidence,
                answer,
                result,
                route,
                toolResults,
                clarification,
                sessionId,
                turns,
                sessionLease);
    }

    public AskResponse withSession(String sessionId, List<ConversationTurn> turns) {
        return new AskResponse(
                question,
                intent,
                reason,
                confidence,
                answer,
                result,
                route,
                toolResults,
                clarification,
                sessionId,
                turns,
                sessionLease);
    }

    public AskResponse withLease(SessionLease sessionLease) {
        return new AskResponse(
                question,
                intent,
                reason,
                confidence,
                answer,
                result,
                route,
                toolResults,
                clarification,
                sessionId,
                turns,
                sessionLease);
    }
}
