package com.mutidataagent.ask;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mutidataagent.common.api.ApiResponse;
import com.mutidataagent.controller.AskController;
import com.mutidataagent.intent.IntentType;
import org.junit.jupiter.api.Test;
import org.mockito.MockedConstruction;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.ExecutorService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 6.7 断言「同步 POST 与 SSE 返回同一 outcome/route/证据」的确定性单元覆盖：
 * 两者共享同一个 {@link AskTaskRegistry}，先完成的路径会登记结果，另一路径直接复用。
 */
class AskPathParityTest {

    @Test
    void postReusesResultAfterSseCompleted() {
        AskService askService = mock(AskService.class);
        AskResponse result = result("42");
        // SSE 路径走两参 ask(request, progress)；同步 POST 走单参 ask(request)。
        when(askService.ask(any(AskQuestionRequest.class), any(AskProgress.class))).thenReturn(result);
        when(askService.ask(any(AskQuestionRequest.class))).thenReturn(result);

        AskTaskRegistry registry = new AskTaskRegistry(Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC));
        String requestId = "r1";
        String sessionId = "s1";
        AskQuestionRequest request = new AskQuestionRequest("多少客户？", null, null, sessionId, null, requestId);

        // 线程内直接执行，避免线程池时序影响断言。
        ExecutorService direct = mock(ExecutorService.class);
        doAnswer(invocation -> {
            ((Runnable) invocation.getArgument(0)).run();
            return null;
        }).when(direct).execute(any(Runnable.class));

        AskStreamService streamService = new AskStreamService(askService, new ObjectMapper(), registry, direct);
        try (MockedConstruction<SseEmitter> emitters = mockConstruction(SseEmitter.class)) {
            streamService.stream(request);
        }

        // SSE 已把结果登记为 DONE，随后同步 POST 应复用同一结果，不再执行同步路径。
        AskController controller = new AskController(askService, streamService, registry);
        ApiResponse<AskResponse> post = controller.ask(request);

        assertThat(post.getData()).isSameAs(result);
        verify(askService, times(1)).ask(any(AskQuestionRequest.class), any(AskProgress.class));
        verify(askService, never()).ask(any(AskQuestionRequest.class));
    }

    private static AskResponse result(String answer) {
        return new AskResponse(
                "q", IntentType.SQL, null, 1.0, answer, null,
                List.of(), List.of(), null, "s1", List.of());
    }
}