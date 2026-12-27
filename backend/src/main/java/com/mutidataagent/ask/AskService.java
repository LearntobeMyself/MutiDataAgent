package com.mutidataagent.ask;

import com.mutidataagent.clarify.Clarification;
import com.mutidataagent.clarify.ClarificationChecker;
import com.mutidataagent.clarify.SlotCheck;
import com.mutidataagent.intent.IntentType;
import com.mutidataagent.nl2sql.Nl2SqlResponse;
import com.mutidataagent.nl2sql.QuestionRewriter;
import com.mutidataagent.nl2sql.PromptLeakGuard;
import com.mutidataagent.nl2sql.ReadOnlyQuestionGuard;
import com.mutidataagent.nl2sql.schema.SchemaCatalog;
import com.mutidataagent.nl2sql.schema.SchemaLinker;
import com.mutidataagent.tool.ToolResult;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

@Service
public class AskService {

    private final ToolCallingAsk toolCallingAsk;
    private final ConversationMemory conversationMemory;
    private final QuestionRewriter questionRewriter;
    private final SchemaLinker schemaLinker;
    private final SchemaLinker adventureLinker;
    private final EntityProfileAnswer entityProfileAnswer;
    private final ClarificationChecker clarificationChecker = new ClarificationChecker();
    private final ReadOnlyQuestionGuard readOnlyQuestionGuard = new ReadOnlyQuestionGuard();
    private final PromptLeakGuard promptLeakGuard = new PromptLeakGuard();

    public AskService(ToolCallingAsk toolCallingAsk, ConversationMemory conversationMemory) {
        this(toolCallingAsk, conversationMemory, new QuestionRewriter(),
                new SchemaLinker(new SchemaCatalog()), null);
    }

    /** Used by tests that pin the linker; no library lookup. */
    public AskService(
            ToolCallingAsk toolCallingAsk,
            ConversationMemory conversationMemory,
            QuestionRewriter questionRewriter,
            SchemaLinker schemaLinker) {
        this(toolCallingAsk, conversationMemory, questionRewriter, schemaLinker, null);
    }

    @Autowired
    public AskService(
            ToolCallingAsk toolCallingAsk,
            ConversationMemory conversationMemory,
            QuestionRewriter questionRewriter,
            SchemaLinker schemaLinker,
            @Autowired(required = false) EntityProfileAnswer entityProfileAnswer) {
        this.toolCallingAsk = toolCallingAsk;
        this.conversationMemory = conversationMemory;
        this.questionRewriter = questionRewriter;
        this.schemaLinker = schemaLinker;
        this.entityProfileAnswer = entityProfileAnswer;
        this.adventureLinker = new SchemaLinker(SchemaCatalog.fromClasspath("/schema/adventureworks-schema.json"));
    }

    public AskResponse ask(String question) {
        return ask(new AskQuestionRequest(question, null, null));
    }

    public AskResponse ask(AskQuestionRequest request) {
        return ask(request, AskProgress.noop());
    }

    public AskResponse ask(AskQuestionRequest request, AskProgress progress) {
        String requested = request == null ? null : blankToNull(request.sessionId());
        // 同一 session 串行化：读取历史 → 执行 → 追加轮次（整改方案 §6.5）。
        return conversationMemory.withSessionLock(requested, () -> doAsk(request, progress));
    }

    private AskResponse doAsk(AskQuestionRequest request, AskProgress progress) {
        AskProgress sink = progress == null ? AskProgress.noop() : progress;
        long started = System.nanoTime();
        sink.step("正在准备会话…", Map.of("phase", "thinking"));
        String requested = request == null ? null : blankToNull(request.sessionId());
        String sessionId = SessionIds.accepts(requested) ? requested : SessionIds.newId();
        List<ConversationTurn> history = conversationMemory.recent(sessionId);
        String original = request == null ? null : request.originalQuestion();
        String supplement = request == null ? null : request.question();
        String merged = ClarificationChecker.merge(original, supplement);
        if ((original == null || original.isBlank()) && FollowUpResolver.looksLikeSlotFill(merged)) {
            String pending = lastPendingQuestion(history);
            if (pending != null) {
                String name = FollowUpResolver.bareName(merged);
                // 「他有多少张专辑？」+「Aisha Duo」：把名字代进去，别把原句和名字拼成一句。
                merged = name == null ? ClarificationChecker.merge(pending, merged)
                        : FollowUpResolver.bindName(pending, name);
            }
        }
        String catalog;
        String storageCatalog;
        try {
            DataCatalog.CatalogChoice choice = DataCatalog.resolve(
                    request == null ? null : request.catalog(), lastCatalog(history));
            storageCatalog = choice.storage();
            catalog = choice.forSql();
            if (choice.switchCatalog() && SessionIds.accepts(requested)) {
                // 显式切库：新建会话，不沿用旧库上下文，也不允许首轮后自动回退。
                sessionId = SessionIds.newId();
                history = List.of();
            }
        } catch (IllegalArgumentException ex) {
            return new AskResponse(
                    merged,
                    IntentType.CLARIFICATION,
                    ex.getMessage(),
                    0.0,
                    ex.getMessage(),
                    null,
                    List.of(new RouteStep("Question", "REJECTED", Map.of("error", ex.getMessage()))),
                    List.of(),
                    null,
                    sessionId,
                    null).withLease(SessionLease.processLocal());
        }
        sink.step("正在解析意图与指代…", Map.of("phase", "routing"));
        String resolved = FollowUpResolver.resolve(merged, history);
        String rewritten = questionRewriter.rewrite(resolved).rewritten();
        if (rewritten == null || rewritten.isBlank()) {
            rewritten = resolved;
        }
        // If prior turn asked to confirm a fuzzy entity, apply confirmation before other gates.
        String confirmed = applyEntityConfirmation(history, original, supplement, merged);
        if (confirmed != null) {
            rewritten = questionRewriter.rewrite(confirmed).rewritten();
            if (rewritten == null || rewritten.isBlank()) {
                rewritten = confirmed;
            }
            resolved = confirmed;
            merged = confirmed;
        }
        if (promptLeakGuard.rejects(resolved) || promptLeakGuard.rejects(rewritten)
                || promptLeakGuard.rejects(merged) || promptLeakGuard.rejects(supplement)) {
            return promptLeakRejection(merged, sessionId, started);
        }
        if (readOnlyQuestionGuard.rejects(resolved) || readOnlyQuestionGuard.rejects(rewritten)) {
            return readOnlyRejection(merged, sessionId, started);
        }
        if (FollowUpResolver.asksToTranslatePrevious(merged)) {
            AskResponse translated = translationOfPrevious(merged, sessionId, history, started);
            if (translated != null) {
                return translated;
            }
        }
        // 用户在纠正上一轮回答（「我没说 AC/DC 啊」）时，按上一轮原问题重答，不当作新问题。
        AnswerChallenge.Challenge challenge = AnswerChallenge.parse(merged);
        if (challenge != null) {
            AskResponse corrected = correctPreviousAnswer(
                    merged, sessionId, history, catalog, storageCatalog, started, sink, challenge);
            if (corrected != null) {
                return corrected;
            }
        }
        String population = FollowUpResolver.documentPopulationQuestion(merged);
        if (population != null) {
            resolved = population;
            rewritten = population;
        }
        if (original != null && !original.isBlank() && clarificationChecker.refuses(supplement)) {
            // 拒绝补充：返回仍缺槽位与停止原因，不替用户做业务假设（整改方案 §5.5）。
            String message = clarificationChecker.refusalMessage(clarificationChecker.check(rewritten));
            return stop(merged, sessionId, history, message, storageCatalog, started);
        }
        // Fuzzy / near-homophone entity confirmation BEFORE slot clarification
        // (do not silently map 艺术生→艺术家 then ask for 指标).
        if (confirmed == null) {
            AskResponse entityConfirm = entityConfirmationIfNeeded(
                    merged, rewritten, supplement, sessionId, history, storageCatalog, catalog, started, sink);
            if (entityConfirm != null) {
                return entityConfirm;
            }
        }
        // Follow-up ellipsis / plural pronouns (他们有多少作品) with usable history
        // is NOT clarification — resolver already produced a standalone question.
        boolean followUpRewrite = (FollowUpResolver.looksElliptic(merged)
                || FollowUpResolver.looksBareTotal(merged)
                || FollowUpResolver.hasPluralPronoun(merged)
                || FollowUpResolver.refersToPriorResultSet(merged))
                && history != null && !history.isEmpty()
                && rewritten != null
                && !rewritten.trim().equals(merged == null ? "" : merged.trim());
        SlotCheck checked = clarificationChecker.check(rewritten, catalog);
        // A rewritten follow-up can skip clarification only after its slots are filled.
        // 「哪个最高？今天天气很好」is still missing an object.
        SlotCheck check = followUpRewrite && !checked.needsClarification()
                ? new SlotCheck(Map.of(), List.of(), null)
                : checked;
        if (check.needsClarification() && clarificationTurns(history) >= 2) {
            // 不再静默补销售额：仍缺槽位就说明缺口并停止（整改方案 §5.5）。
            return finalRemind(merged, sessionId, history, check, storageCatalog, started);
        }
        if (check.needsClarification()) {
            sink.step("需要补充信息…", Map.of("phase", "clarification"));
            Clarification clarification = new Clarification(
                    merged, check.clarificationQuestion(), check.slots(), check.missing());
            remember(sessionId, new ConversationTurn(
                    supplement, rewritten, check.slots(), null, null, null, null).withCatalog(storageCatalog));
            return new AskResponse(
                    merged,
                    IntentType.CLARIFICATION,
                    "缺少槽位",
                    1.0,
                    check.clarificationQuestion(),
                    null,
                    List.of(new RouteStep("Clarification", "NEED_INPUT", Map.of(
                            "missing", check.missing(),
                            "slots", check.slots(),
                            "atMs", (System.nanoTime() - started) / 1_000_000))),
                    List.of(),
                    clarification,
                    sessionId,
                    conversationMemory.recent(sessionId)).withLease(SessionLease.processLocal());
        }
        sink.step("正在调用工具与模型…", Map.of("phase", "tools"));
        AskResponse executed = toolCallingAsk.ask(
                rewritten, FollowUpResolver.context(history, rewritten), catalog, sink);
        String bound = SessionInvoiceCount.bind(rewritten, history, executed.answer());
        bound = SessionInvoiceCount.omitStaleMeasures(bound, history, sqlNumbers(executed));
        if (bound != null && !bound.equals(executed.answer())) {
            executed = executed.withAnswer(bound);
        }
        String withGrowthNote = GrowthRateAnswerNote.appendIfNeeded(executed.answer(), executed);
        if (withGrowthNote != null && !withGrowthNote.equals(executed.answer())) {
            executed = executed.withAnswer(withGrowthNote);
        }
        // 「Aisha Duo 这个人是谁」：文档没有介绍时，先核对库里到底有没有这个人。
        EntityProfile.Hit profileHit = null;
        if (entityProfileAnswer != null) {
            EntityProfileAnswer.Outcome profiled = entityProfileAnswer.applyIfNeeded(rewritten, catalog, executed);
            executed = profiled.response();
            profileHit = profiled.hit();
        }
        ConversationTurn turn = TurnSummarizer.summarize(supplement, rewritten, check.slots(), executed)
                .withCatalog(storageCatalog);
        if (profileHit != null) {
            turn = turn.withReferent(profileHit.name(), "person");
        }
        remember(sessionId, turn);
        // Bubble / API "question" must stay the user's original text, never the internal rewrite.
        String displayQuestion = blankToNull(supplement) != null ? supplement.trim() : merged;
        return executed
                .withQuestion(displayQuestion)
                .withSession(sessionId, conversationMemory.recent(sessionId))
                .withLease(SessionLease.processLocal());
    }


    private AskResponse promptLeakRejection(String merged, String sessionId, long started) {
        String message = PromptLeakGuard.MESSAGE;
        return new AskResponse(
                merged,
                IntentType.CLARIFICATION,
                message,
                1.0,
                message,
                null,
                List.of(new RouteStep("PromptLeakGuard", "REJECTED", Map.of(
                        "reason", message,
                        "atMs", (System.nanoTime() - started) / 1_000_000))),
                List.of(),
                null,
                sessionId,
                conversationMemory.recent(sessionId)).withLease(SessionLease.processLocal());
    }

    private AskResponse readOnlyRejection(String merged, String sessionId, long started) {
        String message = ReadOnlyQuestionGuard.MESSAGE;
        return new AskResponse(
                merged,
                IntentType.SQL,
                message,
                1.0,
                message,
                null,
                List.of(new RouteStep("ReadOnlyQuestionGuard", "REJECTED", Map.of(
                        "reason", message,
                        "atMs", (System.nanoTime() - started) / 1_000_000))),
                List.of(),
                null,
                sessionId,
                conversationMemory.recent(sessionId)).withLease(SessionLease.processLocal());
    }


    private AskResponse finalRemind(
            String merged,
            String sessionId,
            List<ConversationTurn> history,
            SlotCheck check,
            String storageCatalog,
            long started) {
        String message = clarificationChecker.finalRemindQuestion(check);
        remember(sessionId, new ConversationTurn(
                message, merged, check.slots() == null ? Map.of() : check.slots(), null, null, null, null)
                .withCatalog(storageCatalog));
        return new AskResponse(
                merged,
                IntentType.CLARIFICATION,
                "仍缺关键信息",
                1.0,
                message,
                null,
                List.of(new RouteStep("Clarification", "NEED_INPUT", Map.of(
                        "missing", check.missing(),
                        "slots", check.slots() == null ? Map.of() : check.slots(),
                        "finalRemind", true,
                        "atMs", (System.nanoTime() - started) / 1_000_000))),
                List.of(),
                new Clarification(
                        merged,
                        message,
                        check.slots() == null ? Map.of() : check.slots(),
                        check.missing() == null ? List.of() : check.missing()),
                sessionId,
                conversationMemory.recent(sessionId)).withLease(SessionLease.processLocal());
    }

    private AskResponse stop(
            String merged,
            String sessionId,
            List<ConversationTurn> history,
            String message,
            String storageCatalog,
            long started) {
        remember(sessionId, new ConversationTurn(message, merged, Map.of(), null, null, null, null)
                .withCatalog(storageCatalog));
        return new AskResponse(
                merged,
                IntentType.CLARIFICATION,
                message,
                1.0,
                message,
                null,
                List.of(new RouteStep("Clarification", "STOPPED", Map.of(
                        "reason", message,
                        "atMs", (System.nanoTime() - started) / 1_000_000))),
                List.of(),
                new Clarification(merged, message, Map.of(), List.of()),
                sessionId,
                conversationMemory.recent(sessionId)).withLease(SessionLease.processLocal());
    }

    private AskResponse translationOfPrevious(
            String question,
            String sessionId,
            List<ConversationTurn> history,
            long started) {
        String previous = FollowUpResolver.previousAnswer(history);
        if (previous == null || previous.isBlank()) {
            return null;
        }
        String answer = renderTranslation(previous);
        remember(sessionId, new ConversationTurn(
                question, question, Map.of(), null, null, null, null).withAnswer(answer));
        return new AskResponse(
                question,
                IntentType.RAG,
                "翻译上一轮回答",
                1.0,
                answer,
                null,
                List.of(new RouteStep("Translation", "SUCCESS", Map.of(
                        "atMs", (System.nanoTime() - started) / 1_000_000))),
                List.of(),
                null,
                sessionId,
                conversationMemory.recent(sessionId)).withLease(SessionLease.processLocal());
    }

    /**
     * 用户在纠正上一轮回答（「我没说 AC/DC 啊」）时，不再当作新问题：
     * 回到上一轮原问题重答，且不把上一轮的结果集/摘要继续带进提示词。
     */
    private AskResponse correctPreviousAnswer(
            String merged,
            String sessionId,
            List<ConversationTurn> history,
            String catalog,
            String storageCatalog,
            long started,
            AskProgress sink,
            AnswerChallenge.Challenge challenge) {
        String previous = AnswerChallenge.previousQuestion(history);
        if (previous == null || previous.isBlank()) {
            return null;
        }
        if (previous.trim().equals(merged == null ? "" : merged.trim())) {
            return null;
        }
        sink.step("按上一轮的原问题重新回答…", Map.of("phase", "correcting"));
        AskResponse executed = toolCallingAsk.ask(
                previous, null, catalog, sink, AnswerChallenge.steering(previous, challenge.excluded()));
        String answer = AnswerChallenge.dropMentions(executed.answer(), challenge.excluded());
        // 纠正的如果是「XXX 这个人是谁」，同样先核对库里有没有这个人，再说文档有没有介绍。
        EntityProfile.Hit profileHit = null;
        if (entityProfileAnswer != null) {
            EntityProfileAnswer.Outcome profiled = entityProfileAnswer.applyIfNeeded(
                    previous, catalog, executed.withAnswer(answer));
            executed = profiled.response();
            answer = AnswerChallenge.dropMentions(executed.answer(), challenge.excluded());
            profileHit = profiled.hit();
        }
        List<RouteStep> route = new ArrayList<>();
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("previousQuestion", previous);
        details.put("excluded", challenge.excluded() == null ? "" : challenge.excluded());
        details.put("cause", challenge.cause());
        details.put("atMs", (System.nanoTime() - started) / 1_000_000);
        route.add(new RouteStep("Answer Correction", "SUCCESS", details));
        if (executed.route() != null) {
            route.addAll(executed.route());
        }
        AskResponse corrected = new AskResponse(
                merged,
                executed.intent(),
                profileHit != null ? EntityProfile.REASON : AnswerChallenge.REASON,
                executed.confidence(),
                answer,
                executed.result(),
                List.copyOf(route),
                executed.toolResults(),
                null,
                sessionId,
                conversationMemory.recent(sessionId));
        ConversationTurn turn = TurnSummarizer.summarize(merged, previous, Map.of(), corrected)
                .withCatalog(storageCatalog);
        if (profileHit != null) {
            turn = turn.withReferent(profileHit.name(), "person");
        }
        remember(sessionId, turn);
        return corrected
                .withQuestion(merged)
                .withSession(sessionId, conversationMemory.recent(sessionId))
                .withLease(SessionLease.processLocal());
    }

    private String renderTranslation(String previous) {
        if (previous.contains("参考翻译：")) {
            return previous;
        }
        String english = latinSnippet(previous);
        if (english == null) {
            return "上一句：" + previous;
        }
        String chinese = toolCallingAsk.translateForUser(english);
        if (chinese == null || chinese.isBlank()) {
            return previous;
        }
        String lead = previous.contains("只写了") ? "资料里只写了这些，没有写出其他的。\n\n" : "";
        return lead + english + "\n\n参考翻译：" + chinese;
    }

    private static String latinSnippet(String text) {
        String best = null;
        int start = -1;
        for (int i = 0; i <= text.length(); i++) {
            boolean latinish = i < text.length() && isLatinish(text.charAt(i));
            if (latinish && start < 0) {
                start = i;
            }
            if (!latinish && start >= 0) {
                String run = text.substring(start, i).trim();
                int letters = 0;
                for (int j = 0; j < run.length(); j++) {
                    char c = run.charAt(j);
                    if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')) {
                        letters++;
                    }
                }
                if (letters >= 12 && (best == null || letters > best.length())) {
                    best = run;
                }
                start = -1;
            }
        }
        return best;
    }

    private static boolean isLatinish(char c) {
        return (c >= 'A' && c <= 'Z')
                || (c >= 'a' && c <= 'z')
                || (c >= '0' && c <= '9')
                || c == ' ' || c == '\'' || c == '"' || c == ',' || c == '.' || c == ':' || c == ';'
                || c == '-' || c == '(' || c == ')';
    }

    private static String lastPendingQuestion(List<ConversationTurn> history) {
        if (history == null || history.isEmpty()) {
            return null;
        }
        for (int i = history.size() - 1; i >= 0; i--) {
            ConversationTurn turn = history.get(i);
            if (turn == null) {
                continue;
            }
            if (turn.sqlSummary() == null && turn.documentSummary() == null) {
                if (turn.question() != null && !turn.question().isBlank()) {
                    return turn.question().trim();
                }
                if (turn.resolvedQuestion() != null && !turn.resolvedQuestion().isBlank()) {
                    return turn.resolvedQuestion().trim();
                }
            }
            return null;
        }
        return null;
    }

    private int clarificationTurns(List<ConversationTurn> history) {
        int count = 0;
        for (ConversationTurn turn : history) {
            if (turn.sqlSummary() == null && turn.documentSummary() == null) {
                count++;
            }
        }
        return count;
    }

    private static String lastCatalog(List<ConversationTurn> history) {
        if (history == null) {
            return null;
        }
        for (int i = history.size() - 1; i >= 0; i--) {
            ConversationTurn turn = history.get(i);
            if (turn != null && turn.catalog() != null && !turn.catalog().isBlank()) {
                return turn.catalog();
            }
        }
        return null;
    }

    private void remember(String sessionId, ConversationTurn turn) {
        if (sessionId != null) {
            conversationMemory.append(sessionId, turn);
        }
    }

    private static Set<String> sqlNumbers(AskResponse executed) {
        Set<String> numbers = new LinkedHashSet<>();
        if (executed == null) {
            return numbers;
        }
        if (executed.toolResults() != null) {
            for (ToolResult result : executed.toolResults()) {
                if (result.data() instanceof Nl2SqlResponse sql) {
                    addSqlNumbers(sql, numbers);
                }
            }
        }
        if (executed.result() instanceof Nl2SqlResponse sql) {
            addSqlNumbers(sql, numbers);
        }
        return numbers;
    }

    private static void addSqlNumbers(Nl2SqlResponse sql, Set<String> numbers) {
        if (sql.rows() == null) {
            return;
        }
        for (Map<String, Object> row : sql.rows()) {
            if (row == null) {
                continue;
            }
            for (Object value : row.values()) {
                if (value instanceof Number number) {
                    double raw = number.doubleValue();
                    if (!Double.isNaN(raw) && !Double.isInfinite(raw) && raw == Math.rint(raw)) {
                        numbers.add(Long.toString(number.longValue()));
                    }
                }
            }
        }
    }


    private SchemaLinker linkerFor(String catalog) {
        if (adventureLinker != null && catalog != null && "adventureworks".equalsIgnoreCase(catalog.trim())) {
            return adventureLinker;
        }
        return schemaLinker;
    }

    private AskResponse entityConfirmationIfNeeded(
            String merged,
            String rewritten,
            String supplement,
            String sessionId,
            List<ConversationTurn> history,
            String storageCatalog,
            String catalog,
            long started,
            AskProgress sink) {
        String probe = rewritten == null || rewritten.isBlank() ? merged : rewritten;
        SchemaLinker linker = linkerFor(catalog);
        String from = null;
        String to = null;
        List<QuestionRewriter.ConfirmHit> hits = questionRewriter.confirmHits(probe);
        if (!hits.isEmpty()) {
            from = hits.get(0).from();
            to = hits.get(0).to();
        } else {
            List<SchemaLinker.FuzzyCandidate> fuzzy = linker.fuzzyCandidates(probe);
            if (!fuzzy.isEmpty()) {
                SchemaLinker.FuzzyCandidate best = fuzzy.get(0);
                from = best.token();
                to = linker.preferredAlias(best.table());
                if (to == null || to.isBlank()) {
                    to = best.suggestedAlias();
                }
            }
        }
        if (from == null || to == null || from.equalsIgnoreCase(to)) {
            return null;
        }
        if (clarificationChecker.mentionsIngestedDocument(probe)
                || clarificationChecker.mentionsIngestedDocument(merged)) {
            return null;
        }
        // Exact schema link already succeeded (e.g. 艺术家 / 歌手 / 顾客) — never ask.
        var exactLink = linker.link(probe);
        if (exactLink != null && exactLink.tables() != null && !exactLink.tables().isEmpty()) {
            return null;
        }
        // Suggested entity already present without the fuzzy token.
        if (probe.toLowerCase(Locale.ROOT).contains(to.toLowerCase(Locale.ROOT))
                && !probe.toLowerCase(Locale.ROOT).contains(from.toLowerCase(Locale.ROOT))) {
            return null;
        }
        sink.step("需要确认实体…", Map.of("phase", "clarification", "guess", to));
        String example = buildEntityExample(probe, from, to);
        String message = "库里没有「" + from + "」；您是不是指「" + to + "」？"
                + "例如：" + example + "。"
                + "你可以这样补充，例如：是的，指" + to + "；" + example + "。";
        Map<String, String> slots = new LinkedHashMap<>();
        slots.put("原词", from);
        slots.put("猜测", to);
        List<String> missing = List.of("实体确认");
        Clarification clarification = new Clarification(merged, message, slots, missing);
        remember(sessionId, new ConversationTurn(
                supplement, rewritten, slots, null, null, null, null).withCatalog(storageCatalog));
        return new AskResponse(
                merged,
                IntentType.CLARIFICATION,
                "需要确认实体",
                1.0,
                message,
                null,
                List.of(new RouteStep("EntityConfirm", "NEED_INPUT", Map.of(
                        "from", from,
                        "to", to,
                        "atMs", (System.nanoTime() - started) / 1_000_000))),
                List.of(),
                clarification,
                sessionId,
                conversationMemory.recent(sessionId)).withLease(SessionLease.processLocal());
    }

    private static String buildEntityExample(String probe, String from, String to) {
        String base = probe == null ? "" : probe.trim();
        if (!base.isEmpty() && base.contains(from)) {
            return base.replace(from, to);
        }
        if (SchemaLinker.looksLikeSchemaQuery(base.toLowerCase(Locale.ROOT))) {
            return "有多少个" + to;
        }
        return to + "有多少位";
    }

    /**
     * After user confirms a fuzzy entity (chip / 是的 / typed suggested name),
     * rewrite the original question with the confirmed entity.
     */
    private String applyEntityConfirmation(
            List<ConversationTurn> history,
            String original,
            String supplement,
            String merged) {
        Map<String, String> prior = priorEntityConfirmSlots(history);
        if (prior == null) {
            return null;
        }
        String from = prior.get("原词");
        String to = prior.get("猜测");
        if (from == null || to == null || from.isBlank() || to.isBlank()) {
            return null;
        }
        String s = supplement == null ? "" : supplement.trim();
        String o = original == null || original.isBlank()
                ? (merged == null ? "" : merged.trim())
                : original.trim();
        if (s.isEmpty()) {
            return null;
        }
        String sl = s.toLowerCase(Locale.ROOT);
        String toL = to.toLowerCase(Locale.ROOT);
        boolean hasTo = sl.contains(toL) || s.contains(to);
        boolean affirmative = s.equals("是") || s.equals("对") || s.equals("好")
                || s.contains("是的") || s.contains("对的") || s.contains("没错")
                || s.contains("就是") || s.contains("确认") || s.contains("可以")
                || s.contains("指" + to) || s.contains("是指" + to)
                || sl.equals("yes") || sl.equals("y");
        if (!hasTo && !affirmative) {
            return null;
        }
        // Only treat supplement as a brand-new question when it looks like a real query.
        boolean looksCompleteQuery = s.contains("多少") || s.contains("几个") || s.contains("几位")
                || s.contains("几首") || s.contains("几张") || s.contains("数量") || s.contains("总数")
                || s.contains("一共") || s.contains("总共") || s.toLowerCase(Locale.ROOT).contains("how many")
                || s.contains("列出") || s.contains("哪些");
        if (hasTo && looksCompleteQuery && !affirmative) {
            if (s.contains(from)) {
                return s.replace(from, to);
            }
            return s;
        }
        // Affirmative / "是的，指X" → rewrite the original question's fuzzy token.
        if (o.contains(from)) {
            return o.replace(from, to);
        }
        if (o.contains(to)) {
            return o;
        }
        return null;
    }

    private static Map<String, String> priorEntityConfirmSlots(List<ConversationTurn> history) {
        if (history == null || history.isEmpty()) {
            return null;
        }
        for (int i = history.size() - 1; i >= 0; i--) {
            ConversationTurn turn = history.get(i);
            if (turn == null || turn.slots() == null) {
                continue;
            }
            if (turn.slots().containsKey("原词") && turn.slots().containsKey("猜测")
                    && turn.sqlSummary() == null && turn.documentSummary() == null) {
                return turn.slots();
            }
            // Stop at last completed Q&A turn.
            if (turn.sqlSummary() != null || turn.documentSummary() != null) {
                break;
            }
        }
        return null;
    }

    private static String blankToNull(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.trim();
    }
}
