package com.mutidataagent.ask;

import com.mutidataagent.common.api.ApiResponse;
import com.mutidataagent.controller.AskController;
import com.mutidataagent.intent.IntentType;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AskControllerIdempotencyTest {

    @Test
    void sameRequestIdSamePayloadExecutesOnceAndReusesResult() {
        AskService askService = mock(AskService.class);
        AskResponse original = result("42");
        when(askService.ask(any(AskQuestionRequest.class))).thenReturn(original);
        AskController controller = new AskController(askService, mock(AskStreamService.class), registry());

        AskQuestionRequest request = new AskQuestionRequest("多少客户？", null, null, "s1", null, "r1");
        ApiResponse<AskResponse> first = controller.ask(request);
        ApiResponse<AskResponse> second = controller.ask(request);

        assertThat(first.isSuccess()).isTrue();
        assertThat(second.isSuccess()).isTrue();
        assertThat(second.getData()).isSameAs(original);
        verify(askService, times(1)).ask(any(AskQuestionRequest.class));
    }

    @Test
    void sameRequestIdDifferentPayloadConflict() {
        AskService askService = mock(AskService.class);
        when(askService.ask(any(AskQuestionRequest.class))).thenReturn(result("1"));
        AskController controller = new AskController(askService, mock(AskStreamService.class), registry());

        controller.ask(new AskQuestionRequest("多少客户？", null, null, "s1", null, "r1"));
        ApiResponse<AskResponse> conflict = controller.ask(new AskQuestionRequest("多少员工？", null, null, "s1", null, "r1"));

        assertThat(conflict.isSuccess()).isFalse();
        assertThat(conflict.getCode()).isEqualTo("CONFLICT");
        verify(askService, times(1)).ask(any(AskQuestionRequest.class));
    }

    @Test
    void runningReturnsRunningCodeWithoutExecuting() {
        AskService askService = mock(AskService.class);
        AskTaskRegistry registry = registry();
        AskController controller = new AskController(askService, mock(AskStreamService.class), registry);

        AskQuestionRequest request = new AskQuestionRequest("多少客户？", null, null, "s1", null, "r1");
        // 预占同一 requestId 的 RUNNING 状态（载荷一致）。
        registry.tryStart("r1", "s1", request.payloadHash());

        ApiResponse<AskResponse> running = controller.ask(request);

        assertThat(running.isSuccess()).isFalse();
        assertThat(running.getCode()).isEqualTo("RUNNING");
        verify(askService, never()).ask(any(AskQuestionRequest.class));
    }

    @Test
    void statusReturnsNotFoundForUnknownRequestId() {
        AskController controller = new AskController(mock(AskService.class), mock(AskStreamService.class), registry());
        ApiResponse<AskResponse> res = controller.askStatus("missing");
        assertThat(res.isSuccess()).isFalse();
        assertThat(res.getCode()).isEqualTo("NOT_FOUND");
    }

    @Test
    void statusReturnsRunningWhileInProgress() {
        AskTaskRegistry registry = registry();
        AskController controller = new AskController(mock(AskService.class), mock(AskStreamService.class), registry);
        AskQuestionRequest request = new AskQuestionRequest("多少客户？", null, null, "s1", null, "r1");
        registry.tryStart("r1", "s1", request.payloadHash());

        ApiResponse<AskResponse> res = controller.askStatus("r1");
        assertThat(res.isSuccess()).isFalse();
        assertThat(res.getCode()).isEqualTo("RUNNING");
    }

    @Test
    void statusReturnsDoneResultAfterComplete() {
        AskService askService = mock(AskService.class);
        AskResponse original = result("42");
        when(askService.ask(any(AskQuestionRequest.class))).thenReturn(original);
        AskController controller = new AskController(askService, mock(AskStreamService.class), registry());

        controller.ask(new AskQuestionRequest("多少客户？", null, null, "s1", null, "r1"));
        ApiResponse<AskResponse> res = controller.askStatus("r1");

        assertThat(res.isSuccess()).isTrue();
        assertThat(res.getData()).isSameAs(original);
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