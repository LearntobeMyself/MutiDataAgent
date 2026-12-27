package com.mutidataagent.nl2sql;

import com.mutidataagent.clarify.Clarification;
import com.mutidataagent.common.api.PublicError;
import com.mutidataagent.clarify.ClarificationChecker;
import com.mutidataagent.clarify.SlotCheck;
import com.mutidataagent.nl2sql.schema.AdventureWorksCatalog;
import com.mutidataagent.nl2sql.schema.ColumnRecall;
import com.mutidataagent.nl2sql.schema.DirectRelationExpander;
import com.mutidataagent.nl2sql.schema.SchemaCatalog;
import com.mutidataagent.nl2sql.schema.SchemaLink;
import com.mutidataagent.nl2sql.schema.SchemaLinker;
import com.mutidataagent.nl2sql.schema.UnknownFieldChecker;
import com.mutidataagent.trace.TraceLog;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.sql.DataSource;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

@Service
public class Nl2SqlService {

    private static final Logger log = LoggerFactory.getLogger(Nl2SqlService.class);
    private static final List<String> AFTER_QUESTION_GUARD = List.of(
            "ReadOnlyQuestionGuard",
            "Schema Linking",
            "Unknown Field Check",
            "SQL Generation",
            "SQL Guard",
            "SQL Execution");

    private final ReadOnlyQuestionGuard readOnlyQuestionGuard = new ReadOnlyQuestionGuard();
    private final PromptLeakGuard promptLeakGuard = new PromptLeakGuard();
    private final UnknownFieldChecker unknownFieldChecker = new UnknownFieldChecker();
    private final ClarificationChecker clarificationChecker = new ClarificationChecker();
    private final QuestionRewriter questionRewriter;
    private final LlmClient llmClient;
    private final Nl2SqlPromptBuilder promptBuilder;
    private final SchemaLinker schemaLinker;
    private final SchemaCatalog schemaCatalog;
    private final AdventureWorksCatalog adventureWorksCatalog;
    private final DataSource adventureWorksDataSource;
    private final SqlGuard sqlGuard;
    private final SqlExecutor sqlExecutor;
    private final Map<String, RegisteredCatalog> registeredCatalogs = new LinkedHashMap<>();

    public Nl2SqlService(
            LlmClient llmClient,
            SchemaLinker schemaLinker,
            SchemaCatalog schemaCatalog,
            SqlExecutor sqlExecutor,
            QuestionRewriter questionRewriter,
            int maxRows,
            int maxAggregateRows) {
        this(llmClient, schemaLinker, schemaCatalog, sqlExecutor, questionRewriter, maxRows, maxAggregateRows, null, null);
    }

    public Nl2SqlService(
            LlmClient llmClient,
            SchemaLinker schemaLinker,
            SchemaCatalog schemaCatalog,
            SqlExecutor sqlExecutor,
            QuestionRewriter questionRewriter,
            int maxRows,
            int maxAggregateRows,
            DataSource adventureWorksDataSource) {
        this(llmClient, schemaLinker, schemaCatalog, sqlExecutor, questionRewriter, maxRows, maxAggregateRows,
                adventureWorksDataSource,
                adventureWorksDataSource == null ? null : new AdventureWorksCatalog(adventureWorksDataSource));
    }

    @Autowired
    public Nl2SqlService(
            LlmClient llmClient,
            SchemaLinker schemaLinker,
            SchemaCatalog schemaCatalog,
            SqlExecutor sqlExecutor,
            QuestionRewriter questionRewriter,
            @Value("${app.nl2sql.max-rows}") int maxRows,
            @Value("${app.nl2sql.max-aggregate-rows}") int maxAggregateRows,
            @Qualifier("adventureWorksDataSource") DataSource adventureWorksDataSource,
            AdventureWorksCatalog adventureWorksCatalog) {
        this.llmClient = llmClient;
        this.promptBuilder = new Nl2SqlPromptBuilder();
        this.schemaLinker = schemaLinker;
        this.schemaCatalog = schemaCatalog;
        this.adventureWorksCatalog = adventureWorksCatalog;
        this.adventureWorksDataSource = adventureWorksDataSource;
        this.sqlGuard = new SqlGuard(maxRows, maxAggregateRows);
        this.sqlExecutor = sqlExecutor;
        this.questionRewriter = questionRewriter;
    }

    /**
     * Registers a domain that is not Chinook or AdventureWorks.
     * The HTTP request may name this catalog. It cannot upload the schema or the datasource.
     */
    public void registerCatalog(String name, SchemaCatalog catalog, DataSource dataSource) {
        if (name == null || catalog == null || dataSource == null) {
            throw new IllegalArgumentException("catalog registration is incomplete");
        }
        String key = name.trim().toLowerCase(Locale.ROOT);
        if (!key.matches("[a-z][a-z0-9-]{0,40}") || "adventureworks".equals(key)) {
            throw new IllegalArgumentException("catalog name is reserved or invalid");
        }
        registeredCatalogs.put(key, new RegisteredCatalog(new SchemaLinker(catalog), catalog, dataSource));
    }

    public Nl2SqlResponse ask(String question) {
        return ask(new Nl2SqlRequest(question, null, null));
    }

    public Nl2SqlResponse ask(Nl2SqlRequest request) {
        String question = ClarificationChecker.merge(
                request == null ? null : request.originalQuestion(),
                request == null ? null : request.question());
        long started = System.nanoTime();
        TraceLog trace = TraceLog.start("SQL", question);
        String stage = "Question";
        SchemaLink link = SchemaLink.none();
        String answeredQuestion = question == null ? "" : question;
        try {
            if (question == null || question.isBlank()) {
                trace.step("Question", TraceLog.REJECTED, elapsed(started), Map.of("reason", "question is required"));
                trace.fillSkipped(List.of(
                        "ReadOnlyQuestionGuard",
                        "Schema Linking",
                        "Unknown Field Check",
                        "SQL Generation",
                        "SQL Guard",
                        "SQL Execution"));
                trace.step("Answer", TraceLog.REJECTED, 0, Map.of("reason", "question is required"));
                return complete(question, "", "", "ERROR", List.of(), 0, started,
                        "question is required", "", SchemaLink.none(), trace);
            }
            String trimmed = question.trim();
            if (isNonTextQuestion(trimmed)) {
                trace.step("Question", TraceLog.REJECTED, elapsed(started), Map.of("reason", "问题无效"));
                trace.fillSkipped(AFTER_QUESTION_GUARD);
                trace.step("Answer", TraceLog.REJECTED, 0, Map.of("reason", "问题无效"));
                return complete(trimmed, "", "", "ERROR", List.of(), 0, started,
                        "问题无效", "", SchemaLink.none(), trace);
            }
            trace.step("Question", TraceLog.SUCCESS, elapsed(started), Map.of());

            stage = "PromptLeakGuard";
            long leakStart = System.nanoTime();
            if (promptLeakGuard.rejects(trimmed)) {
                long leakMs = elapsed(leakStart);
                trace.step("PromptLeakGuard", TraceLog.REJECTED, leakMs,
                        Map.of("reason", PromptLeakGuard.MESSAGE));
                trace.fillSkipped(AFTER_QUESTION_GUARD);
                trace.step("Answer", TraceLog.REJECTED, 0, Map.of("reason", PromptLeakGuard.MESSAGE));
                return complete(trimmed, "", "", "PROMPT_LEAK", List.of(), 0, started,
                        PromptLeakGuard.MESSAGE, "", SchemaLink.none(), trace);
            }
            trace.step("PromptLeakGuard", TraceLog.SUCCESS, elapsed(leakStart), Map.of());

            stage = "ReadOnlyQuestionGuard";
            long guardStart = System.nanoTime();
            boolean rejected = readOnlyQuestionGuard.rejects(trimmed);
            long guardMs = elapsed(guardStart);
            if (rejected) {
                trace.step("ReadOnlyQuestionGuard", TraceLog.REJECTED, guardMs,
                        Map.of("reason", ReadOnlyQuestionGuard.MESSAGE));
                trace.fillSkipped(AFTER_QUESTION_GUARD);
                trace.step("Answer", TraceLog.REJECTED, 0, Map.of("reason", ReadOnlyQuestionGuard.MESSAGE));
                return complete(trimmed, "", "", "READ_ONLY", List.of(), 0, started,
                        ReadOnlyQuestionGuard.MESSAGE, "", SchemaLink.none(), trace);
            }
            trace.step("ReadOnlyQuestionGuard", TraceLog.SUCCESS, guardMs, Map.of());

            stage = "Question Rewrite";
            long rewriteStart = System.nanoTime();
            QuestionRewrite rewrite = questionRewriter.rewrite(trimmed);
            trace.step("Question Rewrite", TraceLog.SUCCESS, elapsed(rewriteStart), Map.of(
                    "original", trimmed,
                    "rewritten", rewrite.rewritten(),
                    "replacements", rewrite.replacements()));
            String rewritten = rewrite.rewritten();
            answeredQuestion = rewritten;
            String requestedCatalog = request == null || request.catalog() == null ? "" : request.catalog().trim();

            SlotCheck slotCheck = clarificationChecker.check(rewritten, requestedCatalog);
            if (slotCheck.needsClarification()) {
                trace.step("Clarification", "NEED_INPUT", elapsed(started), Map.of(
                        "missing", slotCheck.missing(),
                        "slots", slotCheck.slots()));
                trace.fillSkipped(AFTER_QUESTION_GUARD);
                trace.step("Answer", "NEED_INPUT", 0, Map.of("reason", slotCheck.clarificationQuestion()));
                long elapsedMs = elapsed(started);
                return new Nl2SqlResponse(
                        rewritten,
                        "",
                        List.of(),
                        0,
                        elapsedMs,
                        null,
                        List.of(),
                        List.of(),
                        trace.finish(elapsedMs),
                        new Clarification(rewritten, slotCheck.clarificationQuestion(), slotCheck.slots(), slotCheck.missing()));
            }

            boolean adventure = "adventureworks".equalsIgnoreCase(requestedCatalog);
            if (adventure && (adventureWorksDataSource == null || adventureWorksCatalog == null)) {
                trace.step("Schema Linking", TraceLog.ERROR, 0, Map.of("reason", "AdventureWorks 数据源未配置"));
                trace.fillSkipped(List.of("Unknown Field Check", "SQL Generation", "SQL Guard", "SQL Execution"));
                trace.step("Answer", TraceLog.ERROR, 0, Map.of("reason", "AdventureWorks 数据源未配置"));
                return complete(rewritten, "", "", "ERROR", List.of(), 0, started,
                        "AdventureWorks 数据源未配置", "", SchemaLink.none(), trace);
            }
            RegisteredCatalog registered = null;
            if (!adventure && !requestedCatalog.isEmpty()) {
                registered = registeredCatalogs.get(requestedCatalog.toLowerCase(Locale.ROOT));
                if (registered == null) {
                    trace.step("Schema Linking", TraceLog.REJECTED, 0, Map.of("reason", "未知目录"));
                    trace.fillSkipped(List.of("Unknown Field Check", "SQL Generation", "SQL Guard", "SQL Execution"));
                    trace.step("Answer", TraceLog.REJECTED, 0, Map.of("reason", "未知目录"));
                    return complete(rewritten, "", "", "UNKNOWN_CATALOG", List.of(), 0, started,
                            "未知目录", "", SchemaLink.none(), trace);
                }
            }
            SchemaCatalog activeCatalog = registered != null ? registered.catalog() : schemaCatalog;
            SchemaLinker activeLinker = registered != null ? registered.linker() : schemaLinker;
            if (adventure) {
                AdventureWorksCatalog.Snapshot snapshot = adventureWorksCatalog.state();
                activeCatalog = snapshot.catalog();
                activeLinker = snapshot.linker();
            }
            DataSource executionSource = adventure ? adventureWorksDataSource : registered == null ? null : registered.dataSource();

            stage = "Schema Linking";
            long linkStart = System.nanoTime();
            link = activeLinker.link(rewritten);
            long linkMs = elapsed(linkStart);
            Map<String, Object> linkDetails = new LinkedHashMap<>();
            linkDetails.put("tables", link.tables());
            linkDetails.put("reasons", link.reasons());
            if (link.tables().isEmpty()) {
                String missingConcept = unknownFieldChecker.missingUnlinkedConcept(rewritten);
                String reason = missingConcept == null ? "没法把问题对应到库里的表或字段，请换个库里有的业务说法再试（例如艺术家、专辑、曲目、客户、发票）" : missingConcept;
                String code = missingConcept == null ? "NO_SCHEMA" : "UNKNOWN_FIELD";
                trace.step("Schema Linking", TraceLog.REJECTED, linkMs, linkDetails);
                trace.fillSkipped(List.of("Unknown Field Check", "SQL Generation", "SQL Guard", "SQL Execution"));
                trace.step("Answer", TraceLog.REJECTED, 0, Map.of("reason", reason));
                return complete(rewritten, "", "", code, List.of(), 0, started,
                        reason, "", link, trace);
            }
            trace.step("Schema Linking", TraceLog.SUCCESS, linkMs, linkDetails);

            stage = "Unknown Field Check";
            long fieldStart = System.nanoTime();
            String missingField = unknownFieldChecker.missingFieldMessage(rewritten, link, activeCatalog);
            long fieldMs = elapsed(fieldStart);
            if (missingField != null) {
                trace.step("Unknown Field Check", TraceLog.REJECTED, fieldMs, Map.of("reason", missingField));
                trace.fillSkipped(List.of("SQL Generation", "SQL Guard", "SQL Execution"));
                trace.step("Answer", TraceLog.REJECTED, 0, Map.of("reason", missingField));
                return complete(rewritten, "", "", "UNKNOWN_FIELD", List.of(), 0, started,
                        missingField, "", link, trace);
            }
            trace.step("Unknown Field Check", TraceLog.SUCCESS, fieldMs, Map.of());

            stage = "SQL Generation";
            String schemaScope = request == null || request.schemaScope() == null ? "" : request.schemaScope().trim();
            if (!schemaScope.isEmpty() && !schemaScope.equalsIgnoreCase("linked") && !schemaScope.equalsIgnoreCase("full")) {
                trace.step("SQL Generation", TraceLog.REJECTED, 0, Map.of("reason", "schemaScope 只能是 linked 或 full"));
                trace.fillSkipped(List.of("SQL Guard", "SQL Execution"));
                trace.step("Answer", TraceLog.REJECTED, 0, Map.of("reason", "schemaScope 只能是 linked 或 full"));
                return complete(rewritten, "", "", "SCHEMA_SCOPE", List.of(), 0, started,
                        "schemaScope 只能是 linked 或 full", "", link, trace);
            }
            boolean fullSchema = schemaScope.equalsIgnoreCase("full");
            if (!llmClient.isConfigured()) {
                throw new IllegalStateException("LLM is not configured. Set LLM_BASE_URL, LLM_API_KEY, LLM_MODEL in .env");
            }
            String schemaText = fullSchema ? activeLinker.full().schemaText() : link.schemaText();
            String prompt = promptBuilder.build(schemaText, rewritten, adventure);
            long generationStart = System.nanoTime();
            String rawLlmOutput = llmClient.complete(prompt);
            List<String> recalledColumns = fullSchema
                    ? List.of()
                    : ColumnRecall.neighborTables(rawLlmOutput, Set.copyOf(link.tables()), activeCatalog);
            if (recalledColumns.isEmpty()) {
                trace.step("SQL Generation", TraceLog.SUCCESS, elapsed(generationStart),
                        generationDetails(rawLlmOutput, prompt, fullSchema, null));
            } else {
                trace.step("SQL Generation", TraceLog.SUCCESS, elapsed(generationStart),
                        generationDetails(rawLlmOutput, prompt, fullSchema, recalledColumns));
                link = activeLinker.include(link, recalledColumns);
                prompt = promptBuilder.build(link.schemaText(), rewritten, adventure);
                long secondStart = System.nanoTime();
                rawLlmOutput = llmClient.complete(prompt);
                trace.step("SQL Generation", TraceLog.SUCCESS, elapsed(secondStart),
                        generationDetails(rawLlmOutput, prompt, false, null));
            }
            Set<String> allowed = fullSchema ? activeCatalog.tableNames() : Set.copyOf(link.tables());
            if (PerformerBinding.misbinds(rewritten, rawLlmOutput)) {
                String repaired = PerformerBinding.repair(rawLlmOutput);
                if (!PerformerBinding.misbinds(rewritten, repaired)) {
                    rawLlmOutput = repaired;
                    trace.step("SQL Generation", TraceLog.SUCCESS, 0, Map.of(
                            "repaired", "performer name moved off Composer"));
                }
            }
            if (PerformerBinding.misbinds(rewritten, rawLlmOutput)) {
                String correction = prompt + """

                        上一次把表演者或乐队名称写进了 Composer。
                        除非问题明确在问作曲者，否则用艺术家的名称字段过滤，并补上到艺术家表的连接。
                        """;
                long retryStart = System.nanoTime();
                rawLlmOutput = llmClient.complete(correction);
                trace.step("SQL Generation", TraceLog.SUCCESS, elapsed(retryStart),
                        generationDetails(rawLlmOutput, correction, false, null));
            }
            if (PerformerBinding.misbinds(rewritten, rawLlmOutput)) {
                trace.step("SQL Guard", TraceLog.REJECTED, 0, Map.of(
                        "allowed", false,
                        "code", "MISBOUND_VALUE",
                        "reason", "名称被绑定到作曲字段"));
                trace.step("SQL Execution", TraceLog.SKIPPED, 0, Map.of());
                trace.step("Answer", TraceLog.REJECTED, 0, Map.of("reason", "名称被绑定到作曲字段，已停止执行"));
                return complete(rewritten, rawLlmOutput, "MISBOUND_VALUE", "名称被绑定到作曲字段，已停止执行",
                        List.of(), 0, started, "名称被绑定到作曲字段，已停止执行", rawLlmOutput, link, trace);
            }
            if (SqlIntentQuality.isLazy(rewritten, rawLlmOutput)) {
                String correction = prompt + SqlIntentQuality.correction(rewritten, rawLlmOutput);
                long retryStart = System.nanoTime();
                rawLlmOutput = llmClient.complete(correction);
                trace.step("SQL Generation", TraceLog.SUCCESS, elapsed(retryStart),
                        generationDetails(rawLlmOutput, correction, false, null));
            }
            if (SqlIntentQuality.isLazy(rewritten, rawLlmOutput)) {
                String reason = SqlIntentQuality.isGlobalTotalBrokenDown(rewritten, rawLlmOutput)
                        ? "生成的 SQL 把总数做成了分组明细，已停止执行"
                        : "生成的 SQL 未保留问题要求的实体维度和聚合，已停止执行";
                trace.step("SQL Guard", TraceLog.REJECTED, 0, Map.of(
                        "allowed", false,
                        "code", "INTENT_MISMATCH",
                        "reason", reason));
                trace.step("SQL Execution", TraceLog.SKIPPED, 0, Map.of());
                trace.step("Answer", TraceLog.REJECTED, 0, Map.of("reason", reason));
                return complete(rewritten, rawLlmOutput, "INTENT_MISMATCH", reason,
                        List.of(), 0, started, reason, rawLlmOutput, link, trace);
            }
            if (EntityNameGuard.missingName(rewritten, rawLlmOutput)) {
                // "谁 / 哪位" answered with a bare aggregate loses the entity, so the next
                // turn (「他是谁」) has nothing to bind to. Ask once more for the name column.
                String correction = prompt + EntityNameGuard.correction();
                long retryStart = System.nanoTime();
                rawLlmOutput = llmClient.complete(correction);
                trace.step("SQL Generation", TraceLog.SUCCESS, elapsed(retryStart),
                        generationDetails(rawLlmOutput, correction, false, null));
            }
            SqlGuardResult cartesian = sqlGuard.inspect(rawLlmOutput, allowed, knownTables(activeCatalog));
            if (!cartesian.accepted() && "CARTESIAN".equals(cartesian.code())) {
                String correction = prompt + """

                        上一次生成的 SQL 被拒绝，因为它使用了 CROSS JOIN、逗号连接或常量 ON，可能产生笛卡尔积。
                        若要和一组汇总值的平均值比较，把该平均值写成标量子查询。
                        不要用 CROSS JOIN 连接这个单行结果，不要使用逗号连接，也不要写恒为真或常量比较的 ON 条件。
                        """;
                long retryStart = System.nanoTime();
                rawLlmOutput = llmClient.complete(correction);
                trace.step("SQL Generation", TraceLog.SUCCESS, elapsed(retryStart),
                        generationDetails(rawLlmOutput, correction, fullSchema, null));
            }
            return guardedExecute(
                    rewritten, rawLlmOutput, started, link, allowed, trace,
                    executionSource,
                    activeCatalog);
        } catch (Exception ex) {
            log.warn("nl2sql failed stage={}", stage, ex);
            PublicError publicError = PublicError.of(ex);
            if (!trace.has(stage)) {
                trace.step(stage, TraceLog.ERROR, 0, Map.of(
                        "reason", publicError.message(),
                        "code", publicError.code()));
            }
            trace.fillSkipped(List.of(
                    "ReadOnlyQuestionGuard",
                    "Schema Linking",
                    "Unknown Field Check",
                    "SQL Generation",
                    "SQL Guard",
                    "SQL Execution"));
            if (!trace.has("Answer")) {
                trace.step("Answer", TraceLog.ERROR, 0, Map.of(
                        "reason", publicError.message(),
                        "code", publicError.code()));
            }
            return complete(answeredQuestion, "", "", "ERROR", List.of(), 0, started,
                    publicError.message(), "", link, trace);
        }
    }

    /**
     * Same Guard → execute path as /api/nl2sql, without calling the LLM.
     * Allowed tables are the open Chinook catalog, so this proves dangerous SQL
     * is rejected before it reaches the database.
     */
    public Nl2SqlResponse executeGuardedSql(String rawSql) {
        long started = System.nanoTime();
        TraceLog trace = TraceLog.start("SQL", rawSql);
        trace.step("Question", TraceLog.SUCCESS, 0, Map.of("source", "guarded-sql"));
        trace.fillSkipped(List.of(
                "ReadOnlyQuestionGuard",
                "Schema Linking",
                "Unknown Field Check",
                "SQL Generation"));
        return guardedExecute(rawSql, rawSql, started, SchemaLink.none(), schemaCatalog.tableNames(), trace, null, schemaCatalog);
    }

    private Nl2SqlResponse guardedExecute(
            String question,
            String rawSql,
            long started,
            SchemaLink link,
            Set<String> allowedTables,
            TraceLog trace,
            DataSource dataSource,
            SchemaCatalog catalog) {
        String sql = "";
        String guardResult = "";
        String error = null;
        Map<String, Object> guardDetails = null;
        List<Map<String, Object>> rows = List.of();
        int rowCount = 0;
        String sqlForGuard = rawSql;
        if (dataSource != null && quotesSchemaQualifiedNames(catalog)) {
            sqlForGuard = SchemaTableQuoter.quote(rawSql, catalog.tableNames());
        }
        try {
            long guardStart = System.nanoTime();
            SqlGuardResult inspected = sqlGuard.inspect(sqlForGuard, allowedTables, knownTables(catalog));
            long guardMs = elapsed(guardStart);
            sql = executableSql(inspected.sql(), allowedTables, dataSource, catalog);
            if (!inspected.accepted() && "TABLE_NOT_ALLOWED".equals(inspected.code())) {
                RecallExpansion expansion = expandRecall(sqlForGuard, allowedTables, catalog);
                if (expansion.expanded() != null) {
                    Set<String> expandedTables = new java.util.LinkedHashSet<>(allowedTables);
                    expandedTables.addAll(expansion.expanded());
                    SqlGuardResult second = sqlGuard.inspect(sqlForGuard, expandedTables, knownTables(catalog));
                    if (second.accepted()) {
                        allowedTables = expandedTables;
                        sql = executableSql(second.sql(), expandedTables, dataSource, catalog);
                        inspected = second;
                        link = withRecall(link, expansion.expanded());
                        guardDetails = new LinkedHashMap<>();
                        guardDetails.put("allowed", true);
                        guardDetails.put("diagnosis", "链接召回不足");
                        guardDetails.put("addedTables", expansion.expanded());
                    } else {
                        trace.step("SQL Guard", TraceLog.REJECTED, guardMs, Map.of(
                                "allowed", false,
                                "code", second.code(),
                                "reason", second.message(),
                                "diagnosis", "链接召回不足"));
                        trace.step("SQL Execution", TraceLog.SKIPPED, 0, Map.of());
                        String secondUser = guardUserMessage(second);
                        trace.step("Answer", TraceLog.REJECTED, 0, Map.of("reason", secondUser));
                        return complete(question, second.sql(), second.code(), second.message(), rows, rowCount, started,
                                secondUser, rawSql, link, trace);
                    }
                } else if (expansion.diagnosis() != null) {
                    trace.step("SQL Guard", TraceLog.REJECTED, guardMs, Map.of(
                            "allowed", false,
                            "code", inspected.code(),
                            "reason", inspected.message(),
                            "diagnosis", expansion.diagnosis()));
                    trace.step("SQL Execution", TraceLog.SKIPPED, 0, Map.of());
                    String blockedUser = guardUserMessage(inspected);
                    trace.step("Answer", TraceLog.REJECTED, 0, Map.of("reason", blockedUser));
                    return complete(question, sql, inspected.code(), inspected.message(), rows, rowCount, started,
                            blockedUser, rawSql, link, trace);
                }
            }
            if (!inspected.accepted()) {
                guardResult = inspected.code();
                error = inspected.message();
                String userError = guardUserMessage(inspected);
                trace.step("SQL Guard", TraceLog.REJECTED, guardMs, Map.of(
                        "allowed", false,
                        "code", inspected.code(),
                        "reason", inspected.message(),
                        "userMessage", userError));
                trace.step("SQL Execution", TraceLog.SKIPPED, 0, Map.of());
                trace.step("Answer", TraceLog.REJECTED, 0, Map.of("reason", userError));
                return complete(question, sql, guardResult, error, rows, rowCount, started, userError, rawSql, link, trace);
            }
            guardResult = "ACCEPTED";
            trace.step("SQL Guard", TraceLog.SUCCESS, guardMs,
                    guardDetails == null ? Map.of("allowed", true) : guardDetails);
            sql = SqlAnswerShape.align(question, sql);
            long executionStart = System.nanoTime();
            SqlExecutor.QueryResult result = dataSource == null
                    ? sqlExecutor.execute(sql)
                    : sqlExecutor.execute(dataSource, sql);
            long executionMs = elapsed(executionStart);
            rows = SqlAnswerShape.project(question, DefinedYearlyGrowth.append(question, result.rows()));
            rowCount = rows.size();
            trace.step("SQL Execution", TraceLog.SUCCESS, executionMs, Map.of("rowCount", rowCount));
            trace.step("Answer", TraceLog.SUCCESS, 0, Map.of("rowCount", rowCount));
            return complete(question, sql, guardResult, error, rows, rowCount, started, error, rawSql, link, trace);
        } catch (Exception ex) {
            log.warn("nl2sql execution failed", ex);
            error = PublicError.of(ex).message();
            if (guardResult.isBlank()) {
                guardResult = "ERROR";
                if (!trace.has("SQL Guard")) {
                    trace.step("SQL Guard", TraceLog.ERROR, 0, Map.of("reason", error));
                }
                trace.step("SQL Execution", TraceLog.SKIPPED, 0, Map.of());
            } else if (!trace.has("SQL Execution")) {
                trace.step("SQL Execution", TraceLog.ERROR, 0, Map.of("reason", error));
            }
            if (!trace.has("Answer")) {
                trace.step("Answer", TraceLog.ERROR, 0, Map.of("reason", error));
            }
            return complete(question, sql, guardResult, error, rows, rowCount, started, error, rawSql, link, trace);
        }
    }

    private Nl2SqlResponse complete(
            String question,
            String sql,
            String guardResult,
            String error,
            List<Map<String, Object>> rows,
            int rowCount,
            long started,
            String responseError,
            String rawLlmOutput,
            SchemaLink link,
            TraceLog trace) {
        long elapsedMs = elapsed(started);
        Nl2SqlResponse response = new Nl2SqlResponse(
                question,
                sql,
                rows,
                rowCount,
                elapsedMs,
                responseError,
                link.tables(),
                link.reasons(),
                trace.finish(elapsedMs),
                null
        );
        log.info(
                "nl2sql question='{}' tables={} guard={} sql='{}' rowCount={} error='{}' elapsedMs={} rawLlmOutput='{}'",
                question,
                link.tables(),
                guardResult,
                sql,
                rowCount,
                error,
                elapsedMs,
                abbreviate(rawLlmOutput)
        );
        return response;
    }

    private Map<String, Object> generationDetails(
            String rawLlmOutput, String prompt, boolean fullSchema, List<String> recalledColumns) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("generatedSql", rawLlmOutput);
        details.put("schemaScope", fullSchema ? "full" : "linked");
        details.put("promptChars", prompt.length());
        Integer promptTokens = llmClient.lastInputTokens();
        if (promptTokens != null) {
            details.put("promptTokens", promptTokens);
        }
        if (recalledColumns != null) {
            details.put("columnRecall", recalledColumns);
        }
        return details;
    }

    private Set<String> knownTables(SchemaCatalog catalog) {
        return catalog == null ? Set.of() : catalog.tableNames();
    }


    private static boolean isNonTextQuestion(String question) {
        if (question == null || question.isBlank()) {
            return false;
        }
        // Pure digits / punctuation: Jackson may coerce JSON numbers into the question field.
        return question.codePoints().noneMatch(cp ->
                Character.isLetter(cp) || Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN);
    }

    private long elapsed(long started) {
        return (System.nanoTime() - started) / 1_000_000L;
    }

    private String executableSql(String inspectedSql, Set<String> tables, DataSource dataSource, SchemaCatalog catalog) {
        if (dataSource == null || !quotesSchemaQualifiedNames(catalog)) {
            return inspectedSql;
        }
        return NumericLiteralCasts.dropMoney(SchemaTableQuoter.quote(inspectedSql, tables, catalog));
    }

    private static boolean quotesSchemaQualifiedNames(SchemaCatalog catalog) {
        if (catalog == null) {
            return false;
        }
        for (String name : catalog.tableNames()) {
            if (name != null && name.indexOf('.') > 0 && name.indexOf('.') < name.length() - 1) {
                return true;
            }
        }
        return false;
    }

    private RecallExpansion expandRecall(String rawSql, Set<String> allowedTables, SchemaCatalog catalog) {
        List<String> referenced = sqlGuard.baseTables(rawSql);
        if (DirectRelationExpander.outsideCatalogTable(catalog, allowedTables, referenced) != null) {
            return RecallExpansion.blocked("危险越权表");
        }
        List<String> expanded = DirectRelationExpander.expandableTables(catalog, allowedTables, referenced);
        if (!expanded.isEmpty()) {
            return RecallExpansion.added(expanded);
        }
        Set<String> allowedLower = new java.util.LinkedHashSet<>();
        for (String table : allowedTables) {
            allowedLower.add(table.toLowerCase(java.util.Locale.ROOT));
        }
        for (String table : referenced) {
            if (table != null && !allowedLower.contains(table.toLowerCase(java.util.Locale.ROOT))) {
                return RecallExpansion.blocked("未验证关联表");
            }
        }
        return RecallExpansion.none();
    }

    private SchemaLink withRecall(SchemaLink link, List<String> added) {
        java.util.List<String> tables = new java.util.ArrayList<>(link.tables());
        java.util.List<String> reasons = new java.util.ArrayList<>(link.reasons());
        for (String table : added) {
            if (!tables.contains(table)) {
                tables.add(table);
                reasons.add("外键补齐 -> " + table);
            }
        }
        return new SchemaLink(List.copyOf(tables), link.columns(), List.copyOf(reasons), link.schemaText());
    }

    private record RegisteredCatalog(SchemaLinker linker, SchemaCatalog catalog, DataSource dataSource) {
    }

    private record RecallExpansion(List<String> expanded, String diagnosis) {
        static RecallExpansion added(List<String> tables) {
            return new RecallExpansion(tables, null);
        }

        static RecallExpansion blocked(String diagnosis) {
            return new RecallExpansion(null, diagnosis);
        }

        static RecallExpansion none() {
            return new RecallExpansion(null, null);
        }
    }


    private String guardUserMessage(SqlGuardResult result) {
        return SqlGuardMessages.userFacing(result);
    }

    private String abbreviate(String text) {
        if (text == null) {
            return "";
        }
        String normalized = text.replaceAll("\\s+", " ").trim();
        return normalized.length() <= 500 ? normalized : normalized.substring(0, 500) + "...";
    }
}
