package com.mutidataagent.ask;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mutidataagent.intent.IntentType;
import org.junit.jupiter.api.Test;
import org.mockito.MockedConstruction;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AskStreamServiceTest {

    @Test
    void defaultWorkersAreBounded() {
        AskStreamService service = new AskStreamService(mock(AskService.class), new ObjectMapper());
        ExecutorService workers = service.workers();
        assertThat(workers).isInstanceOf(ThreadPoolExecutor.class);
        ThreadPoolExecutor pool = (ThreadPoolExecutor) workers;
        assertThat(pool.getCorePoolSize()).isEqualTo(2);
        assertThat(pool.getMaximumPoolSize()).isEqualTo(8);
        assertThat(pool.getQueue()).isInstanceOf(ArrayBlockingQueue.class);
        assertThat(pool.getQueue().remainingCapacity()).isEqualTo(64);
    }

    @Test
    void saturatedWorkersSendErrorEventWithoutThrowing() throws IOException {
        ExecutorService workers = mock(ExecutorService.class);
        doThrow(new RejectedExecutionException("saturated")).when(workers).execute(any(Runnable.class));
        AskStreamService service = new AskStreamService(mock(AskService.class), new ObjectMapper(), workers);

        try (MockedConstruction<SseEmitter> emitters = mockConstruction(SseEmitter.class)) {
            SseEmitter emitter = service.stream(new AskQuestionRequest("多少客户？", null, null));
            assertThat(emitter).isSameAs(emitters.constructed().get(0));
            verify(emitter).send(any(SseEmitter.SseEventBuilder.class));
        }
    }

    @Test
    void doneRequestReemitsResultWithoutReexecuting() throws IOException {
        AskService askService = mock(AskService.class);
        AskTaskRegistry registry = registry();
        String requestId = "r1";
        String sessionId = "s1";
        AskQuestionRequest request = new AskQuestionRequest("多少客户？", null, null, sessionId, null, requestId);
        registry.tryStart(requestId, sessionId, request.payloadHash());
        registry.complete(requestId, result("42"));

        AskStreamService service = new AskStreamService(askService, new ObjectMapper(), registry, mock(ExecutorService.class));
        try (MockedConstruction<SseEmitter> emitters = mockConstruction(SseEmitter.class)) {
            SseEmitter emitter = service.stream(request);
            assertThat(emitter).isSameAs(emitters.constructed().get(0));
            verify(askService, never()).ask(any(AskQuestionRequest.class));
            verify(emitter).complete();
            verify(emitter).send(any(SseEmitter.SseEventBuilder.class));
        }
    }

    @Test
    void runningRequestSendsErrorWithoutReexecuting() throws IOException {
        AskService askService = mock(AskService.class);
        AskTaskRegistry registry = registry();
        String requestId = "r1";
        String sessionId = "s1";
        AskQuestionRequest request = new AskQuestionRequest("多少客户？", null, null, sessionId, null, requestId);
        registry.tryStart(requestId, sessionId, request.payloadHash());

        AskStreamService service = new AskStreamService(askService, new ObjectMapper(), registry, mock(ExecutorService.class));
        try (MockedConstruction<SseEmitter> emitters = mockConstruction(SseEmitter.class)) {
            SseEmitter emitter = service.stream(request);
            assertThat(emitter).isSameAs(emitters.constructed().get(0));
            verify(askService, never()).ask(any(AskQuestionRequest.class));
            verify(emitter).complete();
            verify(emitter).send(any(SseEmitter.SseEventBuilder.class));
        }
    }

    @Test
    void conflictRequestSendsErrorWithoutReexecuting() throws IOException {
        AskService askService = mock(AskService.class);
        AskTaskRegistry registry = registry();
        String requestId = "r1";
        String sessionId = "s1";
        registry.tryStart(requestId, sessionId, new AskQuestionRequest("别的题？", null, null, sessionId, null, requestId).payloadHash());
        AskQuestionRequest request = new AskQuestionRequest("多少客户？", null, null, sessionId, null, requestId);

        AskStreamService service = new AskStreamService(askService, new ObjectMapper(), registry, mock(ExecutorService.class));
        try (MockedConstruction<SseEmitter> emitters = mockConstruction(SseEmitter.class)) {
            SseEmitter emitter = service.stream(request);
            assertThat(emitter).isSameAs(emitters.constructed().get(0));
            verify(askService, never()).ask(any(AskQuestionRequest.class));
            verify(emitter).complete();
            verify(emitter).send(any(SseEmitter.SseEventBuilder.class));
        }
    }

    @Test
    void successfulStreamCompletesRegistry() {
        AskService askService = mock(AskService.class);
        AskResponse response = result("42");
        when(askService.ask(any(AskQuestionRequest.class), any(AskProgress.class))).thenReturn(response);
        AskTaskRegistry registry = registry();
        String requestId = "r1";
        String sessionId = "s1";
        AskQuestionRequest request = new AskQuestionRequest("多少客户？", null, null, sessionId, null, requestId);

        ExecutorService direct = mock(ExecutorService.class);
        doAnswer(invocation -> {
            ((Runnable) invocation.getArgument(0)).run();
            return null;
        }).when(direct).execute(any(Runnable.class));

        AskStreamService service = new AskStreamService(askService, new ObjectMapper(), registry, direct);
        try (MockedConstruction<SseEmitter> emitters = mockConstruction(SseEmitter.class)) {
            service.stream(request);
        }
        assertThat(registry.resultOf(requestId)).isSameAs(response);
    }

    private static AskTaskRegistry registry() {
        return new AskTaskRegistry(Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC));
    }

    private static AskResponse result(String answer) {
        return new AskResponse(
                "q", IntentType.SQL, null, 1.0, answer, null,
                List.of(), List.of(), null, "s1", List.of());
    }
}