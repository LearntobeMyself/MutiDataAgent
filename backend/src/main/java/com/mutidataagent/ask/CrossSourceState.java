package com.mutidataagent.ask;

/**
 * Deterministic cross-source states（整改方案 §5.3）。跨源问题的工具执行顺序由
 * 该状态机决定，而不是依赖提示词里的「先 sql 后 rag」约定。
 */
public enum CrossSourceState {
    /** 问题为空或不足以路由。 */
    NEEDS_CLARIFICATION,
    /** 跨源问题已受理，等待首个 SQL 结果。 */
    SQL_PENDING,
    /** SQL 已成功。 */
    SQL_SUCCEEDED,
    /** SQL 完成后、等待文档补充查询。 */
    RAG_PENDING,
    /** 文档补充查询已成功。 */
    RAG_SUCCEEDED,
    /** 最终回答已对账通过（SQL + 文档事实都已绑定）。 */
    FINAL_VALIDATED,
    /** SQL 成功但文档补充失败：只给 SQL 部分结果。 */
    PARTIAL_SUCCESS,
    /** SQL 失败，无法继续。 */
    FAILED
}