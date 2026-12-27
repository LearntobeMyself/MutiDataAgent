package com.mutidataagent.tool;

import com.mutidataagent.nl2sql.Nl2SqlRequest;
import com.mutidataagent.nl2sql.Nl2SqlResponse;
import com.mutidataagent.nl2sql.Nl2SqlService;
import org.springframework.stereotype.Component;

@Component
public class SqlTool implements Tool {

    public static final String NAME = "sql";

    private final Nl2SqlService nl2SqlService;

    public SqlTool(Nl2SqlService nl2SqlService) {
        this.nl2SqlService = nl2SqlService;
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public String description() {
        return "查询数据库中的记录，适合统计数量、排名和筛选。删除或修改请求也要调用本工具，由系统拒绝。不要用它回答文档里的内容。";
    }

    @Override
    public ToolResult execute(String question) {
        return execute(question, null);
    }

    @Override
    public ToolResult execute(String question, String catalog) {
        Nl2SqlResponse response = nl2SqlService.ask(new Nl2SqlRequest(question, null, null, catalog));
        boolean success = response.error() == null;
        return new ToolResult(NAME, success, response, success ? null : response.error());
    }
}
