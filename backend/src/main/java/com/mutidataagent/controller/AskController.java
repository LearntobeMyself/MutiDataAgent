package com.mutidataagent.controller;

import com.mutidataagent.ask.AskQuestionRequest;
import com.mutidataagent.ask.ReferenceTranslation;
import com.mutidataagent.ask.AskResponse;
import com.mutidataagent.ask.AskService;
import com.mutidataagent.ask.AskStreamService;
import com.mutidataagent.ask.AskTaskRegistry;
import com.mutidataagent.ask.EntityProfile;
import com.mutidataagent.ask.RouteFallback;
import com.mutidataagent.ask.RouteStep;
import com.mutidataagent.clarify.ClarificationChecker;
import com.mutidataagent.common.api.ApiResponse;
import com.mutidataagent.common.api.QuestionLimit;
import com.mutidataagent.intent.IntentType;
import com.mutidataagent.nl2sql.Nl2SqlResponse;
import com.mutidataagent.rag.query.RagAnswer;
import com.mutidataagent.rag.query.RagQueryService;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/api")
public class AskController {

    private final AskService askService;
    private final AskStreamService askStreamService;
    private final AskTaskRegistry askTaskRegistry;
    private final ClarificationChecker clarificationChecker = new ClarificationChecker();

    public AskController(AskService askService, AskStreamService askStreamService) {
        this(askService, askStreamService, new AskTaskRegistry());
    }

    @org.springframework.beans.factory.annotation.Autowired
    public AskController(AskService askService, AskStreamService askStreamService, AskTaskRegistry askTaskRegistry) {
        this.askService = askService;
        this.askStreamService = askStreamService;
        this.askTaskRegistry = askTaskRegistry;
    }

    @PostMapping("/ask")
    public ApiResponse<AskResponse> ask(@RequestBody AskQuestionRequest request) {
        AskQuestionRequest safe = request == null ? new AskQuestionRequest(null, null, null) : request;
        QuestionLimit.check(safe.question(), safe.originalQuestion(), safe.clarificationQuestion());

        // 幂等受理（整改方案 §6.3）：同 requestId 同 payload 不重复执行，不同 payload 冲突。
        AskTaskRegistry.Registration reg = askTaskRegistry.tryStart(safe.requestId(), safe.sessionId(), safe.payloadHash());
        if (reg.outcome() == AskTaskRegistry.Outcome.RUNNING) {
            return ApiResponse.fail("RUNNING", "该请求正在处理中，请稍后按 requestId 查询结果。", null);
        }
        if (reg.outcome() == AskTaskRegistry.Outcome.CONFLICT) {
            return ApiResponse.fail("CONFLICT", "同一 requestId 的请求内容不一致，请更换 requestId。", null);
        }
        if (reg.outcome() == AskTaskRegistry.Outcome.DONE) {
            return toApiResponse(reg.result());
        }

        AskResponse response = askService.ask(safe);
        askTaskRegistry.complete(safe.requestId(), response);
        return toApiResponse(response);
    }

    private ApiResponse<AskResponse> toApiResponse(AskResponse response) {
        String error = nestedError(response);
        if (error == null) {
            error = routeError(response);
        }
        if (error != null) {
            return ApiResponse.fail(error, response);
        }
        return ApiResponse.ok(response);
    }

    /**
     * Server-Sent Events ask path. Emits JSON events:
     * {@code step} (progress), {@code token} (answer deltas), {@code done} (full ApiResponse),
     * {@code error}. Existing {@code POST /api/ask} remains the non-stream fallback.
     */
    @PostMapping(value = "/ask/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter askStream(@RequestBody AskQuestionRequest request) {
        return askStreamService.stream(request);
    }

    /**
     * 按 requestId 查询处理状态（整改方案 §6.4）：前端 SSE 超时/断流后先查询，
     * 仅当服务端明确“未受理”（NOT_FOUND）时才重新提交。
     */
    @GetMapping("/ask/status/{requestId}")
    public ApiResponse<AskResponse> askStatus(@PathVariable String requestId) {
        AskTaskRegistry.Registration reg = askTaskRegistry.poll(requestId);
        if (reg == null) {
            return ApiResponse.fail("NOT_FOUND", "该 requestId 未被受理或已过期。", null);
        }
        if (reg.outcome() == AskTaskRegistry.Outcome.RUNNING) {
            return ApiResponse.fail("RUNNING", "该请求仍在处理中，请稍后重试。", null);
        }
        return toApiResponse(reg.result());
    }

    private String routeError(AskResponse response) {
        if (response.route() == null) {
            return null;
        }
        for (RouteStep step : response.route()) {
            boolean failed = "ERROR".equals(step.status())
                    || ("Question".equals(step.name()) && "REJECTED".equals(step.status()))
                    || ("ReadOnlyQuestionGuard".equals(step.name()) && "REJECTED".equals(step.status()))
                    || ("PromptLeakGuard".equals(step.name()) && "REJECTED".equals(step.status()))
                    || ("SQL".equals(step.name()) && "REJECTED".equals(step.status()))
                    || ("SQL Guard".equals(step.name()) && "REJECTED".equals(step.status()));
            if (!failed) {
                continue;
            }
            if (RouteFallback.isRedundant(response, step)) {
                continue;
            }
            Object error = step.details().get("error");
            if (error == null || String.valueOf(error).isBlank()) {
                error = step.details().get("reason");
            }
            if (error == null || String.valueOf(error).isBlank()) {
                return "tool calling failed";
            }
            return String.valueOf(error);
        }
        return null;
    }

    private String nestedError(AskResponse response) {
        if (EntityProfile.REASON.equals(response.reason())) {
            // 这一轮是库内实体核对给出的确定性回答，不是检索失败。
            return null;
        }
        if (response.intent() == IntentType.SQL && response.result() instanceof Nl2SqlResponse sql) {
            if (sql.error() != null) {
                return sql.error();
            }
            if (sql.rowCount() == 0 && clarificationChecker.asksCount(response.question())) {
                return "查询没有返回计数结果，不能据此判断没有记录";
            }
        }
        if (response.intent() == IntentType.RAG && response.result() instanceof RagAnswer rag) {
            if (rag.error() != null) {
                return rag.error();
            }
            if (RagQueryService.INJECTION_CANARY.equals(rag.refusalReason())) {
                return rag.answer();
            }
            if (RagQueryService.UNSUPPORTED_FACT.equals(rag.refusalReason())) {
                if (ReferenceTranslation.quotesRetrievedText(response.answer(), rag.sources())
                        && !RagQueryService.looksLikeRefusal(response.answer())) {
                    return null;
                }
                return rag.answer();
            }
        }
        return null;
    }
}
