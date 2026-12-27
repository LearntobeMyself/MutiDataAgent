package com.mutidataagent.ask;

import com.mutidataagent.nl2sql.Nl2SqlResponse;

import java.util.List;
import java.util.regex.Pattern;

/**
 * 跨源编排的确定性规则（整改方案 §5.3）：跨源问题必须 SQL 先行、由代码构造 RAG
 * 参数（携带 SQL 实际实体与指标），RAG 失败只给 PARTIAL_SUCCESS。
 */
public final class CrossSourceOrchestrator {

    private static final Pattern STRUCTURED = Pattern.compile(
            "有多少|统计|多少[位张首个条]|[几幾][位张張首个個条條名]|销量|查询.{0,24}最高");

    private CrossSourceOrchestrator() {
    }

    /** 跨源问题同时需要文档补充与结构化统计。 */
    public static boolean isCrossSource(String question) {
        return question != null
                && CrossSourceFollowUp.needsDocumentAfterSql(question)
                && STRUCTURED.matcher(question).find();
    }

    /** 首轮 RAG 是否必须被拒绝并强制先查 SQL。 */
    public static boolean mustRejectRag(String question, boolean sqlSucceeded) {
        return isCrossSource(question) && !sqlSucceeded;
    }

    public static CrossSourceState initialState(String question) {
        if (question == null || question.isBlank()) {
            return CrossSourceState.NEEDS_CLARIFICATION;
        }
        return CrossSourceState.SQL_PENDING;
    }

    /** SQL 完成后的状态转移。 */
    public static CrossSourceState onSql(boolean success) {
        return success ? CrossSourceState.SQL_SUCCEEDED : CrossSourceState.FAILED;
    }

    /** RAG 完成后的状态转移。 */
    public static CrossSourceState onRag(boolean success) {
        return success ? CrossSourceState.RAG_SUCCEEDED : CrossSourceState.PARTIAL_SUCCESS;
    }

    /**
     * 文档补充问题 = 文档子句 + SQL 实际实体 + SQL 实际指标（金额/数量/增长率/排名），
     * 满足「下一跳不仅传名字，也传指标」（整改方案 §5.9）。
     */
    public static String documentQuestion(String userQuestion, Nl2SqlResponse sql) {
        String base = CrossSourceFollowUp.documentQuestion(userQuestion, sql);
        String metric = metricClause(sql, userQuestion);
        return metric.isEmpty() ? base : base + "（" + metric + "）";
    }

    public static String metricClause(Nl2SqlResponse sql, String question) {
        List<SqlFact> facts = SqlFactExtractor.facts(sql, question);
        StringBuilder clause = new StringBuilder();
        for (SqlFact fact : facts) {
            if (fact.metric() == null || fact.value() == null) {
                continue;
            }
            if (clause.length() > 0) {
                clause.append('，');
            }
            clause.append(fact.metric()).append(plain(fact.value()))
                    .append(fact.unit() == null ? "" : fact.unit());
        }
        return clause.toString();
    }

    private static String plain(Object value) {
        if (value instanceof Number number) {
            double raw = number.doubleValue();
            if (raw == Math.rint(raw) && !Double.isInfinite(raw) && !Double.isNaN(raw)) {
                return String.valueOf(number.longValue());
            }
            return String.valueOf(number);
        }
        return String.valueOf(value);
    }
}