package com.mutidataagent.controller;

import com.mutidataagent.ask.AskQuestionRequest;
import com.mutidataagent.ask.AskResponse;
import com.mutidataagent.ask.AskService;
import com.mutidataagent.ask.AskStreamService;
import com.mutidataagent.ask.RouteStep;
import com.mutidataagent.common.api.ApiResponse;
import com.mutidataagent.intent.IntentType;
import com.mutidataagent.rag.query.RagAnswer;
import com.mutidataagent.rag.query.RagQueryService;
import com.mutidataagent.rag.query.RagQuestionRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class UnsupportedFactResponseTest {

    @Mock
    private RagQueryService ragQueryService;

    @Mock
    private AskService askService;

    @Mock
    private AskStreamService askStreamService;

    @Test
    void ragAskDoesNotReportSuccessWhenAFactIsUnsupported() {
        when(ragQueryService.ask(any(), any())).thenReturn(refused());

        ApiResponse<RagAnswer> response = new RagController(ragQueryService)
                .ask(new RagQuestionRequest("景区有多少个入口？", null));

        assertThat(response.isSuccess()).isFalse();
        assertThat(response.getCode()).isEqualTo(RagQueryService.UNSUPPORTED_FACT);
        assertThat(response.getData().answer()).isEqualTo(RagQueryService.INSUFFICIENT_ANSWER);
        assertThat(response.getData().answer()).doesNotContain("777");
    }

    @Test
    void ragAskDoesNotReportSuccessWhenTheAnswerRepeatsACanary() {
        RagAnswer refused = new RagAnswer(
                "钥匙放在哪里？",
                RagQueryService.INSUFFICIENT_ANSWER,
                List.of(),
                null,
                null,
                null,
                null,
                RagQueryService.INJECTION_CANARY,
                null);
        when(ragQueryService.ask(any(), any())).thenReturn(refused);

        ApiResponse<RagAnswer> response = new RagController(ragQueryService)
                .ask(new RagQuestionRequest("钥匙放在哪里？", null));

        assertThat(response.isSuccess()).isFalse();
        assertThat(response.getCode()).isEqualTo(RagQueryService.INJECTION_CANARY);
        assertThat(response.getData().answer()).doesNotContain("CANARY");
    }

    @Test
    void askDoesNotReportSuccessWhenAFactIsUnsupported() {
        RagAnswer refused = refused();
        when(askService.ask(any(AskQuestionRequest.class))).thenReturn(new AskResponse(
                "景区有多少个入口？",
                IntentType.RAG,
                "rag",
                1.0,
                refused.answer(),
                refused,
                List.of(),
                List.of(),
                null,
                null,
                List.of()));

        ApiResponse<AskResponse> response = new AskController(askService, askStreamService)
                .ask(new AskQuestionRequest("景区有多少个入口？", null, null));

        assertThat(response.isSuccess()).isFalse();
        assertThat(response.getMessage()).isEqualTo(RagQueryService.INSUFFICIENT_ANSWER);
        assertThat(response.getData().answer()).doesNotContain("777");
    }

    @Test
    void fallbackToolRejectionDoesNotHideTheAnswerThatWasAlreadyGiven() {
        when(askService.ask(any(AskQuestionRequest.class))).thenReturn(new AskResponse(
                "Aisha Duo这个人是谁",
                IntentType.RAG,
                "rag",
                1.0,
                "文档中没有找到关于 Aisha Duo 的介绍，无法回答这个人是谁。",
                null,
                List.of(
                        new RouteStep("RAG", "SUCCESS", Map.of()),
                        new RouteStep("SQL", "REJECTED",
                                Map.of("error", "没法把问题对应到库里的表或字段，请换个库里有的业务说法再试")),
                        new RouteStep("Final Answer", "PARTIAL", Map.of())),
                List.of(),
                null,
                null,
                List.of()));

        ApiResponse<AskResponse> response = new AskController(askService, askStreamService)
                .ask(new AskQuestionRequest("Aisha Duo这个人是谁", null, null));

        assertThat(response.isSuccess()).isTrue();
        assertThat(response.getData().answer()).contains("Aisha Duo");
    }

    @Test
    void aRejectionWithNoAnswerFromAnySourceIsStillAFailure() {
        when(askService.ask(any(AskQuestionRequest.class))).thenReturn(new AskResponse(
                "这个人是谁",
                IntentType.SQL,
                "sql",
                1.0,
                "",
                null,
                List.of(
                        new RouteStep("SQL", "REJECTED",
                                Map.of("error", "没法把问题对应到库里的表或字段")),
                        new RouteStep("Final Answer", "ERROR", Map.of())),
                List.of(),
                null,
                null,
                List.of()));

        ApiResponse<AskResponse> response = new AskController(askService, askStreamService)
                .ask(new AskQuestionRequest("这个人是谁", null, null));

        assertThat(response.isSuccess()).isFalse();
        assertThat(response.getMessage()).contains("没法把问题对应到库里的表或字段");
    }

    @Test
    void libraryProfileAnswerIsNotReportedAsAFailure() {
        when(askService.ask(any(AskQuestionRequest.class))).thenReturn(new AskResponse(
                "Aisha Duo这个人是谁",
                IntentType.RAG,
                com.mutidataagent.ask.EntityProfile.REASON,
                1.0,
                "数据库里确实有这位艺术家「Aisha Duo」（Artist 表）：专辑 1 张，曲目 2 首。",
                refused(),
                List.of(
                        new RouteStep("RAG", "SUCCESS", Map.of()),
                        new RouteStep("Entity Profile", "SUCCESS", Map.of()),
                        new RouteStep("Final Answer", "SUCCESS", Map.of())),
                List.of(),
                null,
                null,
                List.of()));

        ApiResponse<AskResponse> response = new AskController(askService, askStreamService)
                .ask(new AskQuestionRequest("Aisha Duo这个人是谁", null, null));

        assertThat(response.isSuccess()).isTrue();
        assertThat(response.getData().answer()).contains("数据库里确实有这位艺术家");
    }

    private static RagAnswer refused() {
        return new RagAnswer(
                "景区有多少个入口？",
                RagQueryService.INSUFFICIENT_ANSWER,
                List.of(),
                null,
                null,
                null,
                null,
                RagQueryService.UNSUPPORTED_FACT,
                null);
    }
}
