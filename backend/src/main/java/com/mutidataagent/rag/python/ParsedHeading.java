package com.mutidataagent.rag.python;

/**
 * Python 解析器输出的单个标题候选元数据（整改方案 §7.4）。
 * 字段按需为 null：PDF 无 Word 样式，DOCX 无坐标。
 */
public record ParsedHeading(
        String id,
        String text,
        Integer page,
        Double fontSize,
        Boolean bold,
        String wordHeading,
        Integer outlineLevel,
        String numbering,
        Double x,
        Double y
) {
}