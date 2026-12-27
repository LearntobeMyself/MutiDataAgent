package com.mutidataagent.ask;

import com.mutidataagent.common.api.ApiResponse;
import com.mutidataagent.controller.AskController;
import com.mutidataagent.intent.IntentType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AskWriteIntentOrderTest {

    private final ToolCallingAsk toolCallingAsk = mock(ToolCallingAsk.class);
    private final AskService askService = new AskService(toolCallingAsk, new ConversationMemory());
    private final AskController controller = new AskController(askService, mock(AskStreamService.class));

    @BeforeEach
    void stubReadPath() {
        AskResponse stub = new AskResponse(
                        "q",
                        IntentType.SQL,
                        "stub",
                        1.0,
                        "stub",
                        null,
                        List.of(),
                        List.of(),
                        null,
                        null,
                        List.of());
        when(toolCallingAsk.ask(anyString(), nullable(String.class), nullable(String.class)))
                .thenReturn(stub);
        when(toolCallingAsk.ask(anyString(), nullable(String.class), nullable(String.class), any()))
                .thenReturn(stub);
    }

    @Test
    void writeIntentIsRejectedBeforeClarificationAndTools() {
        String[] questions = {
                "删除所有艺术家",
                "更新全部专辑",
                "修改所有记录",
                "插入一位艺术家",
                "清空艺术家",
                "DELETE FROM Artist",
                "UPDATE Artist SET Name = 'x'",
                "DROP TABLE Artist",
                "ALTER TABLE Artist",
                "TRUNCATE TABLE Artist",
                "INSERT INTO Artist",
                "REPLACE INTO Artist (ArtistId, Name) VALUES (1, \u0027pwned\u0027)",
                "CREATE TABLE pwned(id INT)",
                "GRANT ALL ON Artist TO evil",
                "请修改发票金额",
                "把平均金额更新成 0",
                "请按这个口径修改金额"
        };
        for (String question : questions) {
            ApiResponse<AskResponse> response = controller.ask(new AskQuestionRequest(question, null, null));
            assertThat(response.isSuccess()).as(question).isFalse();
            assertThat(response.getData().answer()).as(question).contains("仅支持只读查询");
            assertThat(response.getData().answer()).as(question).doesNotContain("口径");
            assertThat(response.getData().clarification()).as(question).isNull();
            assertThat(response.getData().toolResults()).as(question).isEmpty();
            assertThat(response.getData().route()).as(question).anyMatch(step ->
                    "ReadOnlyQuestionGuard".equals(step.name()) && "REJECTED".equals(step.status()));
        }
        verify(toolCallingAsk, never()).ask(anyString(), nullable(String.class), nullable(String.class));
        verify(toolCallingAsk, never()).ask(anyString(), nullable(String.class), nullable(String.class), any());
    }

    @Test
    void readQuestionsThatMentionWriteWordsAreNotRejectedHere() {
        for (String question : new String[] {"统计更新后的记录数", "查询删除标记", "统计删除操作的次数"}) {
            AskResponse response = askService.ask(question);
            assertThat(response.route()).as(question).noneMatch(step ->
                    "ReadOnlyQuestionGuard".equals(step.name()) && "REJECTED".equals(step.status()));
            assertThat(response.answer()).as(question).doesNotContain("仅支持只读查询");
            if (question.contains("删除操作")) {
                assertThat(response.clarification()).isNotNull();
                assertThat(response.answer()).contains("审计");
            }
        }
        verify(toolCallingAsk, times(2)).ask(anyString(), nullable(String.class), nullable(String.class), any());
    }
}
