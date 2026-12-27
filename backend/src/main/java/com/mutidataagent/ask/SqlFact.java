package com.mutidataagent.ask;

/**
 * One declared fact pulled from a SQL result, ready to be propagated into the
 * next cross-source hop or bound back to the final answer.
 *
 * <p>{@code metric} is one of 数量 / 金额 / 增长率 / 排名 (or null when the row
 * only carries an entity). {@code value} is the numeric cell; {@code unit} is
 * 元 / % / 名 as appropriate. {@code entity} and {@code timeRange} come from the
 * same row so the document hop can ask about the concrete object and period,
 * and {@code rowRef} points back to the originating row.
 */
public record SqlFact(
        String metric,
        Object value,
        String unit,
        String entity,
        String timeRange,
        String rowRef
) {
}