package com.mutidataagent.ask;

/**
 * One fact span in the final answer bound back to its supporting source
 * (整改方案 §5.6)。{@code sourceType} 为 SQL / RAG，{@code sourceRef} 为 SQL 行引用
 * 或文档来源，{@code supported} 表示该 span 能被来源支撑（未支撑即虚构事实）。
 */
public record FactBinding(
        String answerSpan,
        String sourceType,
        String sourceRef,
        boolean supported
) {
}