package com.mutidataagent.rag.python;

import java.util.List;

/**
 * 单页解析结果：文本 + 该页标题候选。文本字段与后端 PageText 同名，便于扁平化。
 */
public record ParsedPage(
        int page,
        String text,
        List<ParsedHeading> headings
) {
}