package com.mutidataagent.tool;

import com.mutidataagent.rag.query.RagAnswer;
import com.mutidataagent.rag.query.RagQueryService;
import org.springframework.stereotype.Component;

@Component
public class RagTool implements Tool {

    public static final String NAME = "rag";

    private final RagQueryService ragQueryService;

    public RagTool(RagQueryService ragQueryService) {
        this.ragQueryService = ragQueryService;
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public String description() {
        return "根据已入库文档回答问题，例如景区指南里的说明。不要用它统计或查询数据库记录。";
    }

    @Override
    public ToolResult execute(String question) {
        RagAnswer response = ragQueryService.ask(question);
        boolean success = response.error() == null;
        return new ToolResult(NAME, success, response, success ? null : response.error());
    }
}
