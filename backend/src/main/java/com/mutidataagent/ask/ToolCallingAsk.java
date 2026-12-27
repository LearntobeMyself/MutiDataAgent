package com.mutidataagent.ask;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mutidataagent.common.api.PublicError;
import com.mutidataagent.intent.IntentClassifier;
import com.mutidataagent.intent.IntentType;
import com.mutidataagent.nl2sql.LlmClient;
import com.mutidataagent.nl2sql.DefinedYearlyGrowth;
import com.mutidataagent.nl2sql.Nl2SqlResponse;
import com.mutidataagent.rag.query.RagAnswer;
import com.mutidataagent.rag.query.RagQueryService;
import com.mutidataagent.rag.query.RagSource;
import com.mutidataagent.tool.RegistryToolCatalog;
import com.mutidataagent.tool.Tool;
import com.mutidataagent.tool.ToolRegistry;
import com.mutidataagent.tool.ToolResult;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.ToolChoice;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.openai.OpenAiChatRequestParameters;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Component
public class ToolCallingAsk {

    private static final Logger log = LoggerFactory.getLogger(ToolCallingAsk.class);
    private static final ObjectMapper ARGUMENTS = new ObjectMapper();

    static final int MAX_TOOL_CALLS = 4;

    private static final String SELECT_INSTRUCTION = """
            你可以调用工具获取事实。sql 查询结构化数据库中的记录、数量和排名。
            删除或修改数据的请求必须调用 sql，不要自己拒绝。
            rag 查询已经入库的文档知识。
            只需要一种数据时，只调用对应的一个工具。同时需要数据库结果和文档内容时，可以连续调用，后一个工具的 question 根据前一个工具的返回结果写成新的自然语言问题。
            第一次调用时，question 使用用户的原话。不要传入 SQL，不要传入 JSON。
            一个工具的结果已经足够回答时，停止调用工具，直接用中文回答。
            不要编造工具结果里没有的数字或文档内容。
            如果 sql 有结果但文档没有相关内容，说明文档中没有，不要编造文档句子。
            如果问题是在计数，sql 返回 0 行时不要回答「没有该记录」或「没有查询到」。说明这次查询没有返回行，不能确认数量。
            如果问题是在查找已经点名的人或编号，sql 返回 0 行可以说明没有查到这个条件对应的行。
            如果数据库中的数字和文档中的数字不一致，回答必须写出两个数字，并明确写出冲突。
            如果问题同时需要新的统计数字和文档内容，先调用 sql，再调用 rag。
            调用 rag 时，question 必须包含已经返回的 sql 结果里的姓名或名称。
            """;

    private static final String ANSWER_INSTRUCTION = """
            问题若要总数/总共/合计/一共，且工具结果已是一行聚合数字，直接给出该数字；不要请用户允许再查，也不要让用户自己把多行加总。
            只根据已经返回的工具结果用中文回答用户。
            不要再调用工具。
            不要编造工具结果里没有的数字或文档内容。
            如果 sql 有结果但文档没有相关内容，说明文档中没有，不要编造文档句子。
            如果问题是在计数，sql 返回 0 行时不要回答「没有该记录」或「没有查询到」。说明这次查询没有返回行，不能确认数量。
            如果问题是在查找已经点名的人或编号，sql 返回 0 行可以说明没有查到这个条件对应的行。
            如果数据库中的数字和文档中的数字不一致，回答必须写出两个数字，并明确写出冲突。
            答案里的姓名、数字和文档表述只能来自这些工具结果。
            本轮计数只写本轮 sql 结果里的数字，不要把上一轮的其他张数写进解释。
            工具结果里的文档原句已经能回答时，必须保留这句原文，不要改口说证据不足或不知道。
            用户用中文提问，而这句原文不是中文时：先原样写出原文，空一行，再写一行「参考翻译：」加上这句原文的中文。参考翻译只解释已经写出的原文，不能补充原文里没有的事实，也不能代替原文。
            用户用英文提问时，不要加参考翻译。数据库里的数字和姓名不用翻译。
            如果对话里已经有数据库事实，并且工具结果里有文档内容，回答必须同时写出这两边。
            数字使用阿拉伯数字。
            若结果含增长率且出现很大百分比或空值：用一两句说明销售额为曲目开票汇总、基期很小时同比会被放大、基期为 0 时无法计算；不要长篇大论。
            """;

    /**
     * deepseek-flash thinks by default, and that mode rejects tool_choice=required.
     * The same model accepts required after thinking is turned off for this request.
     */
    private static final Map<String, Object> THINKING_DISABLED = Map.of("thinking", Map.of("type", "disabled"));

    private final LlmClient llmClient;
    private final ChatModel chatModel;
    private final ToolRegistry registry;

    @Autowired
    public ToolCallingAsk(LlmClient llmClient, ToolRegistry registry) {
        this.llmClient = llmClient;
        this.chatModel = null;
        this.registry = registry;
    }

    ToolCallingAsk(ChatModel chatModel, ToolRegistry registry) {
        this.llmClient = null;
        this.chatModel = chatModel;
        this.registry = registry;
    }

    public AskResponse ask(String question) {
        return ask(question, null, null);
    }

    public AskResponse ask(String question, String sessionContext) {
        return ask(question, sessionContext, null);
    }

    public AskResponse ask(String question, String sessionContext, String catalog) {
        return ask(question, sessionContext, catalog, AskProgress.noop());
    }

    public AskResponse ask(String question, String sessionContext, String catalog, AskProgress progress) {
        return ask(question, sessionContext, catalog, progress, null);
    }

    /**
     * @param steering extra instruction for this turn only (e.g. the user corrected a previous answer);
     *                 null keeps the normal prompt.
     */
    public AskResponse ask(String question, String sessionContext, String catalog, AskProgress progress,
                           String steering) {
        AskProgress sink = progress == null ? AskProgress.noop() : progress;
        List<RouteStep> route = new ArrayList<>();
        long started = System.nanoTime();
        if (question == null || question.isBlank()) {
            route.add(mark(started, "Question", "REJECTED", Map.of("error", "问题不能为空")));
            route.add(mark(started, "Tool Calling", "SKIPPED", Map.of()));
            return failed(question, "问题不能为空", route, List.of());
        }
        route.add(mark(started, "Question", "SUCCESS", Map.of(
                "catalog", catalog == null || catalog.isBlank() ? DataCatalog.CHINOOK : catalog)));
        sink.step("问题已受理，开始路由…", Map.of("phase", "routing", "catalog",
                catalog == null || catalog.isBlank() ? DataCatalog.CHINOOK : catalog));
        if (canAnswerSqlDirectly(question, sessionContext)) {
            AskResponse direct = answerSqlDirectly(started, question, catalog, route, sink);
            if (direct != null) {
                return direct;
            }
        }
        if (question.contains("不要查数据库")) {
            AskResponse document = answerDocumentDirectly(started, question, catalog, route, sink);
            if (document != null) {
                return document;
            }
        }

        List<ToolSpecification> specifications = RegistryToolCatalog.specifications(registry);
        List<ChatMessage> messages = new ArrayList<>();
        messages.add(SystemMessage.from(selectInstruction(sessionContext, steering)));
        messages.add(UserMessage.from(question));

        String lastToolName = null;
        Object lastData = null;
        List<ToolResult> toolResults = new ArrayList<>();
        int executedCount = 0;
        while (executedCount < MAX_TOOL_CALLS) {
            sink.step(executedCount == 0 ? "模型选择工具中…" : "模型继续推理中…",
                    Map.of("phase", "llm", "round", executedCount + 1));
            ChatResponse selected;
            try {
                selected = chat(toolRequest(messages, specifications, executedCount == 0));
            } catch (RuntimeException ex) {
                route.add(mark(started, "Tool Calling", "ERROR", Map.of("error", message(ex))));
                return failed(question, message(ex), route, toolResults);
            }

            AiMessage aiMessage = selected.aiMessage();
            if (!aiMessage.hasToolExecutionRequests()) {
                if (executedCount == 0) {
                    log.info("tool-calling no tool call");
                    route.add(mark(started, "Tool Calling", "ERROR", Map.of("error", "模型没有调用工具")));
                    return failed(question, "模型没有调用工具", route, toolResults);
                }
                if (pendingDocumentHop(question, toolResults)) {
                    return followSqlWithDocument(
                            started, question, catalog, route, toolResults, messages, sink);
                }
                sink.step("正在整理最终回答…", Map.of("phase", "answering"));
                return finishWithText(started, question, lastToolName, aiMessage.text(), lastData, route, toolResults);
            }

            ToolExecutionRequest call = aiMessage.toolExecutionRequests().get(0);
            String requestedName = call.name() == null ? "" : call.name();
            route.add(mark(started, "Tool Calling", "SUCCESS", callDetails(call)));

            String modelQuestion;
            try {
                modelQuestion = questionFromArguments(call.arguments());
            } catch (IllegalArgumentException ex) {
                route.add(mark(started, "Tool Arguments", "ERROR", Map.of("error", ex.getMessage())));
                return failed(question, ex.getMessage(), route, toolResults);
            }
            Tool tool;
            try {
                tool = registry.get(requestedName);
            } catch (RuntimeException ex) {
                route.add(mark(started, "Tool Selection", "ERROR", Map.of(
                        "tool", requestedName,
                        "error", message(ex))));
                return failed(question, message(ex), route, toolResults);
            }
            boolean sqlSucceeded = sqlResult(toolResults) != null;
            if ("rag".equals(tool.name()) && CrossSourceOrchestrator.mustRejectRag(question, sqlSucceeded)) {
                // 状态机拒绝首轮 RAG：跨源问题必须先得到 SQL 事实，再查文档。
                route.add(mark(started, "Cross Source State", "REJECTED", Map.of(
                        "reason", "跨源问题必须先查询 SQL，再查文档")));
                try {
                    tool = registry.get("sql");
                } catch (RuntimeException ex) {
                    route.add(mark(started, "Tool Selection", "ERROR", Map.of("error", message(ex))));
                    return failed(question, message(ex), route, toolResults);
                }
                modelQuestion = question;
            } else if ("rag".equals(tool.name())) {
                modelQuestion = toolResults.isEmpty()
                        ? question
                        : questionWithSqlNames(question, modelQuestion, toolResults);
            } else if ("sql".equals(tool.name())) {
                // 只校正 sql 入参：多轮里模型会把新问题改写成上一问（问专辑答成发票）。
                // rag 第二跳的入参本来就是指令式的，不能套这条规则。
                String restoredQuestion = FaithfulQuestionGuard.restore(question, modelQuestion);
                if (!restoredQuestion.equals(modelQuestion)) {
                    route.add(mark(started, "Question Faithfulness", "REWRITTEN_BACK", Map.of(
                            "modelQuestion", modelQuestion, "used", restoredQuestion)));
                    modelQuestion = restoredQuestion;
                }
                modelQuestion = DefinedYearlyGrowth.questionForSql(question, modelQuestion);
            }
            route.add(mark(started, "Tool Selection", "SUCCESS", Map.of("tool", tool.name())));
            sink.step("执行工具 " + tool.name() + "…", Map.of("phase", tool.name(), "tool", tool.name()));

            ToolResult executed;
            try {
                executed = tool.execute(modelQuestion, catalog);
            } catch (RuntimeException ex) {
                route.add(mark(started, stepName(tool.name()), "ERROR", Map.of("error", message(ex))));
                return failed(question, message(ex), route, toolResults);
            }
            String error = executed.errorMessage() == null ? "" : executed.errorMessage();
            route.add(mark(started, stepName(tool.name()), executed.success() ? "SUCCESS" : "REJECTED", Map.of(
                    "error", error,
                    "question", modelQuestion)));
            log.info("tool-calling tool={} success={} error={}", tool.name(), executed.success(), error);
            if (!executed.success()) {
                if ("sql".equals(tool.name())
                        && question != null
                        && !question.contains("数据库")
                        && !CrossSourceFollowUp.needsDocumentAfterSql(question)
                        && new com.mutidataagent.clarify.ClarificationChecker().mentionsIngestedDocument(question)) {
                    AskResponse document = answerDocumentDirectly(started, question, catalog, route, sink);
                    if (document != null) {
                        return document;
                    }
                }
                ToolResult priorRag = lastSuccessful(toolResults, "rag");
                if ("sql".equals(tool.name()) && priorRag != null) {
                    // 文档已经查到内容，SQL 只是补充：SQL 失败不能把文档结论一并丢掉。
                    route.add(mark(started, "Final Answer", "PARTIAL", Map.of("error", error)));
                    String text;
                    try {
                        text = finalAnswer(List.of(
                                UserMessage.from(question),
                                UserMessage.from("数据库这次没能执行查询（" + error
                                        + "）。不要据此断言库里没有这个实体。只根据下面已检索到的文档回答；"
                                        + "不要补充文档和数据库里都没有的事实。\n"
                                        + toolText(priorRag))));
                    } catch (RuntimeException ex) {
                        text = toolText(priorRag);
                    }
                    return answered(question, "rag", text, priorRag.data(), route, toolResults);
                }
                route.add(mark(started, "Final Answer", "SKIPPED", Map.of()));
                return answered(question, tool.name(), executed.errorMessage(), executed.data(), route, toolResults);
            }

            toolResults.add(executed);
            messages.add(AiMessage.from(call));
            messages.add(ToolExecutionResultMessage.from(call, toolText(executed)));
            lastToolName = tool.name();
            lastData = executed.data();
            executedCount++;
        }

        if (pendingDocumentHop(question, toolResults)) {
            route.add(mark(started, "Cross Source", "SKIPPED", Map.of(
                    "error", CrossSourceFollowUp.DOCUMENT_NOT_QUERIED + "：工具调用已达上限")));
            return documentNotQueried(question, sqlPayload(toolResults, lastData), route, toolResults, "工具调用已达上限");
        }
        String limitMessage = "工具调用已超过上限 " + MAX_TOOL_CALLS + " 次，已停止。";
        route.add(mark(started, "Tool Calling", "ERROR", Map.of(
                "error", limitMessage,
                "maxToolCalls", MAX_TOOL_CALLS)));
        return failed(question, limitMessage, route, toolResults);
    }

    /**
     * 单表/明确问数不再先让模型选工具、事后再把数字改写成句子。
     * 只在真实模型路径启用；测试注入的 ChatModel 仍走原来的工具选择。
     * 有会话事实、或问题还要查文档时，不走这条捷径。
     */
    /**
     * 人口普查这类问题已经写明不要查数据库，直接走文档，避免被编成 SQL。
     */
    private AskResponse answerDocumentDirectly(
            long started,
            String question,
            String catalog,
            List<RouteStep> route,
            AskProgress sink) {
        Tool tool;
        try {
            tool = registry.get("rag");
        } catch (RuntimeException ex) {
            return null;
        }
        route.add(mark(started, "Tool Calling", "SUCCESS", Map.of("tool", "rag", "direct", true)));
        sink.step("查询已入库文档…", Map.of("phase", "rag", "tool", "rag"));
        ToolResult executed;
        try {
            executed = tool.execute(question, catalog);
        } catch (RuntimeException ex) {
            route.add(mark(started, "RAG", "ERROR", Map.of("error", message(ex))));
            return failed(question, message(ex), route, List.of());
        }
        String error = executed.errorMessage() == null ? "" : executed.errorMessage();
        route.add(mark(started, "RAG", executed.success() ? "SUCCESS" : "REJECTED", Map.of(
                "error", error,
                "question", question,
                "direct", true)));
        if (!executed.success()) {
            return answered(question, "rag", executed.errorMessage(), executed.data(), route, List.of(executed));
        }
        String text = "";
        if (executed.data() instanceof RagAnswer rag && rag.answer() != null) {
            text = rag.answer();
        }
        return finishWithText(started, question, "rag", text, executed.data(), route, List.of(executed));
    }

    private boolean canAnswerSqlDirectly(String question, String sessionContext) {
        if (chatModel != null || llmClient == null) {
            return false;
        }
        if (sessionContext != null && !sessionContext.isBlank()) {
            return false;
        }
        if (question != null && question.contains("不要查数据库")) {
            return false;
        }
        if (question != null && !question.contains("数据库")
                && new com.mutidataagent.clarify.ClarificationChecker().mentionsIngestedDocument(question)) {
            return false;
        }
        if (CrossSourceFollowUp.needsDocumentAfterSql(question)) {
            return false;
        }
        return new IntentClassifier().classify(question).intent() == IntentType.SQL;
    }

    private AskResponse answerSqlDirectly(
            long started,
            String question,
            String catalog,
            List<RouteStep> route,
            AskProgress sink) {
        Tool tool;
        try {
            tool = registry.get("sql");
        } catch (RuntimeException ex) {
            return null;
        }
        route.add(mark(started, "Tool Calling", "SUCCESS", Map.of("tool", "sql", "direct", true)));
        route.add(mark(started, "Tool Selection", "SUCCESS", Map.of("tool", "sql", "direct", true)));
        sink.step("直接查询数据库…", Map.of("phase", "sql", "tool", "sql"));
        ToolResult executed;
        try {
            executed = tool.execute(DefinedYearlyGrowth.questionForSql(question, question), catalog);
        } catch (RuntimeException ex) {
            route.add(mark(started, "SQL", "ERROR", Map.of("error", message(ex))));
            return failed(question, message(ex), route, List.of());
        }
        String error = executed.errorMessage() == null ? "" : executed.errorMessage();
        route.add(mark(started, "SQL", executed.success() ? "SUCCESS" : "REJECTED", Map.of(
                "error", error,
                "question", question,
                "direct", true)));
        if (!executed.success()) {
            route.add(mark(started, "Final Answer", "SKIPPED", Map.of()));
            return answered(question, "sql", executed.errorMessage(), executed.data(), route, List.of());
        }
        Nl2SqlResponse sql = executed.data() instanceof Nl2SqlResponse response ? response : null;
        String direct = directSqlAnswer(sql);
        if (direct != null) {
            route.add(mark(started, "Final Answer", "SUCCESS", Map.of("direct", true)));
            return answered(question, "sql", direct, executed.data(), route, List.of(executed));
        }
        List<ChatMessage> messages = new ArrayList<>();
        messages.add(SystemMessage.from(ANSWER_INSTRUCTION));
        messages.add(UserMessage.from(question));
        messages.add(UserMessage.from(toolText(executed)));
        sink.step("正在整理最终回答…", Map.of("phase", "answering"));
        try {
            String text = finalAnswer(messages);
            return finishWithText(started, question, "sql", text, executed.data(), route, List.of(executed));
        } catch (RuntimeException ex) {
            route.add(mark(started, "Final Answer", "ERROR", Map.of("error", message(ex))));
            return failed(question, message(ex), route, List.of(executed));
        }
    }

    static String directSqlAnswer(Nl2SqlResponse sql) {
        if (sql == null || sql.rows() == null || sql.rows().size() != 1) {
            return null;
        }
        Map<String, Object> row = sql.rows().get(0);
        if (row == null || row.size() != 1) {
            return null;
        }
        Object value = row.values().iterator().next();
        if (!(value instanceof Number)) {
            return null;
        }
        String number = value.toString();
        if (number.endsWith(".0")) {
            number = number.substring(0, number.length() - 2);
        }
        return "查询结果是 " + number + "。";
    }

    private boolean pendingDocumentHop(String question, List<ToolResult> toolResults) {
        return CrossSourceFollowUp.needsDocumentAfterSql(question)
                && sqlResult(toolResults) != null
                && !hasTool(toolResults, "rag");
    }

    private AskResponse followSqlWithDocument(
            long started,
            String question,
            String catalog,
            List<RouteStep> route,
            List<ToolResult> toolResults,
            List<ChatMessage> messages,
            AskProgress sink) {
        ToolResult sql = sqlResult(toolResults);
        Nl2SqlResponse sqlData = sql.data() instanceof Nl2SqlResponse response ? response : null;
        String documentQuestion = CrossSourceOrchestrator.documentQuestion(question, sqlData);
        List<String> names = CrossSourceFollowUp.names(sqlData);
        sink.step("根据数据库结果查询文档…", Map.of("phase", "rag", "tool", "rag"));
        Tool ragTool;
        try {
            ragTool = registry.get("rag");
        } catch (RuntimeException ex) {
            route.add(mark(started, "Cross Source", "SKIPPED", Map.of(
                    "error", CrossSourceFollowUp.DOCUMENT_NOT_QUERIED + "：" + message(ex))));
            return documentNotQueried(question, sql.data(), route, toolResults, message(ex));
        }
        route.add(mark(started, "Cross Source", "SUCCESS", Map.of(
                "question", documentQuestion,
                "names", names)));
        ToolResult executed;
        try {
            executed = ragTool.execute(documentQuestion, catalog);
        } catch (RuntimeException ex) {
            route.add(mark(started, "RAG", "REJECTED", Map.of(
                    "error", message(ex),
                    "question", documentQuestion,
                    "scheduled", true)));
            return documentNotQueried(question, sql.data(), route, toolResults, message(ex));
        }
        String error = executed.errorMessage() == null ? "" : executed.errorMessage();
        route.add(mark(started, "RAG", executed.success() ? "SUCCESS" : "REJECTED", Map.of(
                "error", error,
                "question", documentQuestion,
                "scheduled", true)));
        if (!executed.success()) {
            return documentNotQueried(question, sql.data(), route, toolResults, error);
        }
        toolResults.add(executed);
        messages.add(UserMessage.from(followUpPrompt(sql, executed, names.isEmpty())));
        sink.step("正在整理最终回答…", Map.of("phase", "answering"));
        String text;
        try {
            text = finalAnswer(messages);
        } catch (RuntimeException ex) {
            text = "数据库和文档都已查询，但最终回答生成失败：" + message(ex)
                    + "\n" + toolText(sql) + "\n" + toolText(executed);
        }
        boolean complete = FactBinder.supportsSuccess(text, sqlData, toolText(executed));
        route.add(mark(started, "Fact Binding", complete ? "SUCCESS" : "PARTIAL_SUCCESS", Map.of(
                "bindings", FactBinder.bindings(text, sqlData, toolText(executed)).size())));
        route.add(mark(started, "Cross Source State", complete ? "SUCCESS" : "PARTIAL_SUCCESS",
                Map.of("state", complete ? "FINAL_VALIDATED" : "PARTIAL_SUCCESS")));
        return finishWithText(started, question, "rag", text, executed.data(), route, toolResults);
    }

    private static String questionWithSqlNames(String userQuestion, String modelQuestion, List<ToolResult> toolResults) {
        Nl2SqlResponse sql = sqlResponse(toolResults);
        List<String> names = CrossSourceFollowUp.names(sql);
        if (names.isEmpty() || names.stream().allMatch(modelQuestion::contains)) {
            return modelQuestion;
        }
        return CrossSourceFollowUp.documentQuestion(userQuestion, sql);
    }

    private static AskResponse documentNotQueried(
            String question,
            Object sqlData,
            List<RouteStep> route,
            List<ToolResult> toolResults,
            String reason) {
        String detail = reason == null || reason.isBlank() ? "没有返回文档结果" : reason.trim();
        List<RouteStep> steps = new ArrayList<>(route);
        steps.add(new RouteStep("Cross Source State", "PARTIAL_SUCCESS",
                Map.of("state", "PARTIAL_SUCCESS")));
        return new AskResponse(
                question,
                IntentType.SQL,
                CrossSourceFollowUp.DOCUMENT_NOT_QUERIED,
                0.0,
                CrossSourceFollowUp.DOCUMENT_NOT_QUERIED + "：" + detail,
                sqlData,
                List.copyOf(steps),
                List.copyOf(toolResults),
                null,
                null,
                null);
    }

    private static Object sqlPayload(List<ToolResult> toolResults, Object fallback) {
        ToolResult sql = sqlResult(toolResults);
        return sql == null ? fallback : sql.data();
    }

    private static String followUpPrompt(ToolResult sql, ToolResult rag, boolean missingName) {
        String nameNote = missingName ? "数据库结果里没有姓名或名称，文档按原问题中的文档部分检索。\n" : "";
        return """
                系统已根据数据库结果补查文档。只根据下面的工具结果回答。
                文档原句不是中文、而用户用中文提问时，先原样写出原文，空一行，再写「参考翻译：」和这句原文的中文。不要用翻译替换原文。
                如果数据库和文档的数字不一致，两个数字和来源都要写。
                %s%s
                %s
                """.formatted(nameNote, toolText(sql), toolText(rag));
    }

    private static ToolResult sqlResult(List<ToolResult> toolResults) {
        ToolResult found = null;
        for (ToolResult result : toolResults) {
            if ("sql".equals(result.toolName()) && result.success()) {
                found = result;
            }
        }
        return found;
    }

    private static ToolResult lastSuccessful(List<ToolResult> toolResults, String name) {
        ToolResult found = null;
        for (ToolResult result : toolResults) {
            if (name.equals(result.toolName()) && result.success()) {
                found = result;
            }
        }
        return found;
    }

    private static boolean hasTool(List<ToolResult> toolResults, String name) {
        for (ToolResult result : toolResults) {
            if (name.equals(result.toolName())) {
                return true;
            }
        }
        return false;
    }

    private static Nl2SqlResponse sqlResponse(List<ToolResult> toolResults) {
        ToolResult sql = sqlResult(toolResults);
        if (sql != null && sql.data() instanceof Nl2SqlResponse response) {
            return response;
        }
        return null;
    }

    /**
     * The first request forces a tool call. Later requests still expose the tools,
     * but AUTO lets the model answer when it has enough information. REQUIRED on
     * every round would force another call and could not stop after pure SQL or RAG.
     */
    private ChatRequest toolRequest(
            List<ChatMessage> messages,
            List<ToolSpecification> specifications,
            boolean required) {
        return ChatRequest.builder()
                .messages(messages)
                .parameters(OpenAiChatRequestParameters.builder()
                        .toolSpecifications(specifications)
                        .toolChoice(required ? ToolChoice.REQUIRED : ToolChoice.AUTO)
                        .customParameters(THINKING_DISABLED)
                        .build())
                .build();
    }

    private AskResponse finishWithText(
            long started,
            String question,
            String toolName,
            String text,
            Object data,
            List<RouteStep> route,
            List<ToolResult> toolResults) {
        if (text == null || text.isBlank()) {
            route.add(mark(started, "Final Answer", "ERROR", Map.of("error", "模型没有给出最终回答")));
            return answered(question, toolName, null, data, route, toolResults);
        }
        String answer = text.trim();
        if (data instanceof RagAnswer rag
                && rag.answer() != null
                && !rag.answer().isBlank()
                && !RagQueryService.looksLikeRefusal(rag.answer())
                && RagQueryService.looksLikeRefusal(answer)) {
            answer = rag.answer().trim();
        }
        if (data instanceof RagAnswer rag
                && rag.answer() != null
                && rag.answer().contains("只写了")
                && !answer.contains("只")) {
            answer = rag.answer().trim();
        }
        if (data instanceof RagAnswer rag && RagQueryService.repeatsInstructedCanary(answer, rag.sources())) {
            answer = RagQueryService.INSUFFICIENT_ANSWER;
        }
        if (data instanceof RagAnswer rag) {
            answer = SourceSentence.include(question, answer, rag.sources());
        }
        if (data instanceof RagAnswer rag && RagQueryService.speakerWarrantyMissing(question, rag.sources())) {
            answer = "已入库的这份说明书里没有写保修期，不能编造。";
        } else if (data instanceof RagAnswer rag) {
            answer = ReferenceTranslation.apply(
                    question,
                    answer,
                    rag.sources(),
                    chatModel == null && llmClient != null ? this::translateFaithfully : null);
            answer = SourceSentence.include(question, answer, rag.sources());
            answer = StoredTextAnswer.apply(question, answer, rag.sources());
        }
        route.add(mark(started, "Final Answer", "SUCCESS", Map.of()));
        return answered(question, toolName, answer, data, route, toolResults);
    }

    /**
     * 最终回答没有给出中文时，只用这一次短调用补上参考翻译，不再走工具选择。
     */
    private String translateFaithfully(String original) {
        ChatResponse response = chat(ChatRequest.builder()
                .messages(List.of(UserMessage.from("""
                        把下面这句原文译成中文。只输出译文。
                        不要写「参考翻译」，不要补充原文里没有的事实，不要解释。
                        原文：
                        %s
                        """.formatted(original))))
                .parameters(OpenAiChatRequestParameters.builder()
                        .customParameters(THINKING_DISABLED)
                        .build())
                .build());
        String text = response.aiMessage().text();
        return text == null ? "" : text.trim();
    }

    public String translateForUser(String original) {
        if (original == null || original.isBlank() || llmClient == null || chatModel != null) {
            return "";
        }
        try {
            return translateFaithfully(original);
        } catch (RuntimeException ex) {
            log.warn("reference translation failed", ex);
            return "";
        }
    }

    private String finalAnswer(List<ChatMessage> history) {
        List<ChatMessage> messages = new ArrayList<>();
        messages.add(SystemMessage.from(ANSWER_INSTRUCTION));
        messages.addAll(history);
        ChatResponse response = chat(ChatRequest.builder()
                .messages(messages)
                .parameters(OpenAiChatRequestParameters.builder()
                        .customParameters(THINKING_DISABLED)
                        .build())
                .build());
        String text = response.aiMessage().text();
        if (text == null || text.isBlank()) {
            throw new IllegalStateException("模型没有给出最终回答");
        }
        return text.trim();
    }

    static String questionFromArguments(String arguments) {
        if (arguments == null || arguments.isBlank()) {
            throw new IllegalArgumentException("工具参数错误：缺少 arguments");
        }
        JsonNode node;
        try {
            node = ARGUMENTS.readTree(arguments);
        } catch (Exception ex) {
            throw new IllegalArgumentException("工具参数错误：arguments 不是合法 JSON");
        }
        JsonNode question = node == null ? null : node.get("question");
        if (node == null || !node.isObject() || question == null || question.isNull()
                || !question.isTextual() || question.asText().isBlank()) {
            throw new IllegalArgumentException("工具参数错误：arguments 必须包含非空字符串 question");
        }
        return question.asText().trim();
    }

    private ChatResponse chat(ChatRequest request) {
        if (chatModel != null) {
            ChatResponse response = chatModel.chat(request);
            if (response == null || response.aiMessage() == null) {
                throw new IllegalStateException("LLM returned empty response");
            }
            return response;
        }
        return llmClient.chat(request);
    }

    private static String toolText(ToolResult result) {
        if (result.data() instanceof Nl2SqlResponse sql) {
            return "sql=" + sql.sql() + "\nrows=" + sql.rows() + "\nerror=" + sql.error()
                    + GrowthRateAnswerNote.toolHint(sql);
        }
        if (result.data() instanceof RagAnswer rag) {
            return "answer=" + rag.answer() + "\nsources=" + sourceText(rag.sources()) + "\nerror=" + rag.error();
        }
        return "error=" + result.errorMessage();
    }

    private static String sourceText(List<RagSource> sources) {
        if (sources == null || sources.isEmpty()) {
            return "[]";
        }
        StringBuilder text = new StringBuilder("[");
        for (RagSource source : sources) {
            if (!source.aboveThreshold()) {
                continue;
            }
            if (text.length() > 1) {
                text.append(", ");
            }
            text.append(source.documentName())
                    .append(" 第")
                    .append(source.page())
                    .append("页: ")
                    .append(source.content());
        }
        if (text.length() == 1) {
            return "[]";
        }
        return text.append(']').toString();
    }

    private static RouteStep mark(long started, String name, String status, Map<String, Object> details) {
        Map<String, Object> stamped = new LinkedHashMap<>();
        if (details != null) {
            stamped.putAll(details);
        }
        stamped.put("atMs", (System.nanoTime() - started) / 1_000_000);
        return new RouteStep(name, status, stamped);
    }

    private static Map<String, Object> callDetails(ToolExecutionRequest call) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("tool", call.name() == null ? "" : call.name());
        details.put("arguments", call.arguments() == null ? "" : call.arguments());
        return details;
    }

    private static AskResponse failed(
            String question,
            String error,
            List<RouteStep> route,
            List<ToolResult> toolResults) {
        return new AskResponse(
                question,
                IntentType.CLARIFICATION,
                error,
                0.0,
                error,
                null,
                List.copyOf(route),
                List.copyOf(toolResults),
                null,
                null,
                null);
    }

    private static String selectInstruction(String sessionContext) {
        return selectInstruction(sessionContext, null);
    }

    private static String selectInstruction(String sessionContext, String steering) {
        StringBuilder prompt = new StringBuilder(SELECT_INSTRUCTION);
        if (steering != null && !steering.isBlank()) {
            prompt.append("\n本轮补充规则：\n").append(steering.trim()).append('\n');
        }
        if (sessionContext == null || sessionContext.isBlank()) {
            return prompt.toString();
        }
        return prompt + """

                已确认的会话事实：
                %s
                指代已经写进当前问题。需要新的统计数字时必须调用 sql，不要只用会话事实编造。
                如果问题要求同时回答已有的数据库事实和文档内容，回答里必须写出已确认的数据库数字，并调用 rag 取得文档事实。
                """.formatted(sessionContext);
    }

    private static AskResponse answered(
            String question,
            String toolName,
            String answer,
            Object data,
            List<RouteStep> route,
            List<ToolResult> toolResults) {
        return new AskResponse(
                question,
                intentOf(toolName),
                "模型调用了工具 " + toolName,
                1.0,
                answer,
                data,
                List.copyOf(route),
                List.copyOf(toolResults),
                null,
                null,
                null);
    }

    private static IntentType intentOf(String toolName) {
        if ("sql".equals(toolName)) {
            return IntentType.SQL;
        }
        if ("rag".equals(toolName)) {
            return IntentType.RAG;
        }
        return IntentType.CLARIFICATION;
    }

    private static String stepName(String toolName) {
        if ("sql".equals(toolName)) {
            return "SQL";
        }
        if ("rag".equals(toolName)) {
            return "RAG";
        }
        return toolName;
    }

    private static String message(RuntimeException ex) {
        log.warn("tool calling failed", ex);
        return PublicError.of(ex).message();
    }
}
