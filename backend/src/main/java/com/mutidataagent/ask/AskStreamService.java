package com.mutidataagent.ask;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mutidataagent.clarify.ClarificationChecker;
import com.mutidataagent.common.api.ApiResponse;
import com.mutidataagent.common.api.QuestionLimit;
import com.mutidataagent.intent.IntentType;
import com.mutidataagent.nl2sql.Nl2SqlResponse;
import com.mutidataagent.rag.query.RagAnswer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

@Service
public class AskStreamService {

    private static final Logger log = LoggerFactory.getLogger(AskStreamService.class);
    private static final long SSE_TIMEOUT_MS = 5 * 60 * 1000L;

    private final AskService askService;
    private final ObjectMapper objectMapper;
    private final AskTaskRegistry askTaskRegistry;
    private final ClarificationChecker clarificationChecker = new ClarificationChecker();
    private final ExecutorService workers;

    public AskStreamService(AskService askService, ObjectMapper objectMapper) {
        this(askService, objectMapper, new AskTaskRegistry(), boundedExecutor());
    }

    @Autowired
    public AskStreamService(AskService askService, ObjectMapper objectMapper, AskTaskRegistry askTaskRegistry) {
        this(askService, objectMapper, askTaskRegistry, boundedExecutor());
    }

    AskStreamService(AskService askService, ObjectMapper objectMapper, ExecutorService workers) {
        this(askService, objectMapper, new AskTaskRegistry(), workers);
    }

    AskStreamService(
            AskService askService,
            ObjectMapper objectMapper,
            AskTaskRegistry askTaskRegistry,
            ExecutorService workers) {
        this.askService = askService;
        this.objectMapper = objectMapper;
        this.askTaskRegistry = askTaskRegistry;
        this.workers = workers;
    }

    /** 有界线程池：避免无界 cached pool 在请求洪峰下耗尽内存（整改方案 §6.4）。 */
    private static ExecutorService boundedExecutor() {
        return new ThreadPoolExecutor(
                2, 8, 60, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(64),
                r -> {
                    Thread t = new Thread(r, "ask-stream");
                    t.setDaemon(true);
                    return t;
                },
                new ThreadPoolExecutor.AbortPolicy());
    }

    ExecutorService workers() {
        return workers;
    }

    public SseEmitter stream(AskQuestionRequest request) {
        AskQuestionRequest safe = request == null ? new AskQuestionRequest(null, null, null) : request;
        QuestionLimit.check(safe.question(), safe.originalQuestion(), safe.clarificationQuestion());

        SseEmitter emitter = new SseEmitter(SSE_TIMEOUT_MS);
        emitter.onTimeout(() -> log.warn("ask stream timed out"));
        emitter.onError(ex -> log.debug("ask stream closed: {}", ex.toString()));
        emitter.onCompletion(() -> log.debug("ask stream completed"));

        // 幂等受理（整改方案 §6.3/§6.4）：SSE 与同步 POST 共享同一注册表。
        AskTaskRegistry.Registration reg = askTaskRegistry.tryStart(safe.requestId(), safe.sessionId(), safe.payloadHash());
        if (reg.outcome() == AskTaskRegistry.Outcome.RUNNING) {
            send(emitter, "error", "该请求正在处理中，请稍后按 requestId 查询结果。", Map.of("code", "RUNNING"));
            emitter.complete();
            return emitter;
        }
        if (reg.outcome() == AskTaskRegistry.Outcome.CONFLICT) {
            send(emitter, "error", "同一 requestId 的请求内容不一致，请更换 requestId。", Map.of("code", "CONFLICT"));
            emitter.complete();
            return emitter;
        }
        if (reg.outcome() == AskTaskRegistry.Outcome.DONE) {
            emitDone(emitter, reg.result());
            return emitter;
        }

        try {
            workers.execute(() -> run(emitter, safe));
        } catch (RejectedExecutionException ex) {
            log.warn("ask stream rejected: workers saturated");
            askTaskRegistry.release(safe.requestId());
            send(emitter, "error", "服务繁忙，请稍后重试。", Map.of("code", "SERVICE_UNAVAILABLE"));
            emitter.complete();
        }
        return emitter;
    }

    private void run(SseEmitter emitter, AskQuestionRequest request) {
        AskProgress progress = (type, message, data) -> send(emitter, type, message, data);
        try {
            progress.step("正在理解问题…", Map.of("phase", "thinking"));
            AskResponse response = askService.ask(request, progress);
            // 无论结果是否带路由/嵌套错误，都登记为已完成，保证重复请求拿到同一 outcome/route/证据。
            askTaskRegistry.complete(request.requestId(), response);

            String answer = response.answer() == null ? "" : response.answer();
            if (!answer.isBlank()) {
                progress.step("正在生成回答…", Map.of("phase", "answering"));
                streamAnswerTokens(progress, answer);
            }
            emitDone(emitter, response);
        } catch (Exception ex) {
            log.warn("ask stream failed", ex);
            askTaskRegistry.release(request.requestId());
            try {
                send(emitter, "error", ex.getMessage() == null ? "stream failed" : ex.getMessage(),
                        Map.of("error", String.valueOf(ex.getMessage())));
                emitter.completeWithError(ex);
            } catch (Exception ignored) {
                emitter.completeWithError(ex);
            }
        }
    }

    private void emitDone(SseEmitter emitter, AskResponse response) {
        String error = nestedError(response);
        if (error == null) {
            error = routeError(response);
        }
        ApiResponse<AskResponse> body = error == null
                ? ApiResponse.ok(response)
                : ApiResponse.fail(error, response);
        Map<String, Object> done = new LinkedHashMap<>();
        done.put("success", body.isSuccess());
        done.put("code", body.getCode());
        done.put("message", body.getMessage());
        done.put("data", body.getData());
        try {
            // Ensure payload is JSON-serializable (records / enums)
            objectMapper.writeValueAsBytes(done);
        } catch (IOException ex) {
            throw new IllegalStateException("SSE done payload serialization failed", ex);
        }
        send(emitter, "done", body.isSuccess() ? "完成" : body.getMessage(), done);
        emitter.complete();
    }

    private void streamAnswerTokens(AskProgress progress, String answer) throws InterruptedException {
        int i = 0;
        while (i < answer.length()) {
            int end = Math.min(answer.length(), i + chunkSize(answer, i));
            String delta = answer.substring(i, end);
            progress.token(delta);
            i = end;
        }
    }

    private static int chunkSize(String answer, int index) {
        // Prefer breaking on CJK / whitespace boundaries for smoother typing.
        int max = 18;
        int end = Math.min(answer.length(), index + max);
        if (end >= answer.length()) {
            return end - index;
        }
        for (int j = end; j > index + 4; j--) {
            char c = answer.charAt(j - 1);
            if (c == ' ' || c == '\n' || c == '，' || c == '。' || c == '、' || c == '；') {
                return j - index;
            }
        }
        return end - index;
    }

    private void send(SseEmitter emitter, String type, String message, Map<String, Object> data) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", type);
        payload.put("message", message == null ? "" : message);
        payload.put("data", data == null ? Map.of() : data);
        payload.put("ts", System.currentTimeMillis());
        try {
            // Send the map so Spring writes one JSON object as the SSE data line
            emitter.send(SseEmitter.event().name(type).data(payload, MediaType.APPLICATION_JSON));
        } catch (IOException ex) {
            throw new IllegalStateException("SSE send failed", ex);
        }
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
            // 库内实体核对给出的确定性回答，不按文档检索失败处理。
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
            return rag.error();
        }
        return null;
    }
}
