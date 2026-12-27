package com.mutidataagent.ask;

import com.mutidataagent.intent.IntentType;
import com.mutidataagent.nl2sql.QuestionRewriter;
import com.mutidataagent.nl2sql.schema.SchemaCatalog;
import com.mutidataagent.nl2sql.schema.SchemaLinker;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AdventureCatalogGateTest {

    @Mock
    private ToolCallingAsk toolCallingAsk;

    private AskService service;

    @BeforeEach
    void setUp() {
        service = new AskService(
                toolCallingAsk,
                new ConversationMemory(),
                new QuestionRewriter(),
                new SchemaLinker(new SchemaCatalog()));
        when(toolCallingAsk.ask(any(), any(), eq("adventureworks"), any())).thenReturn(new AskResponse(
                "q",
                IntentType.SQL,
                "ok",
                1.0,
                "1",
                null,
                List.of(),
                List.of(),
                null,
                "awx-1234abcd5678",
                List.of()));
    }

    @Test
    void salesOrderIsNotRewrittenIntoAnInvoice() {
        AskResponse response = service.ask(new AskQuestionRequest(
                "销售订单一共有多少张？", null, null, "awx-1234abcd5678", "adventureworks"));

        assertThat(response.intent()).isEqualTo(IntentType.SQL);
        verify(toolCallingAsk).ask(eq("销售订单一共有多少张？"), any(), eq("adventureworks"), any());
    }

    @Test
    void personCountDoesNotAskWhichChinookRole() {
        AskResponse response = service.ask(new AskQuestionRequest(
                "人员一共有多少位？", null, null, "awx-1234abcd5678", "adventureworks"));

        assertThat(response.intent()).isEqualTo(IntentType.SQL);
        verify(toolCallingAsk).ask(eq("人员一共有多少位？"), any(), eq("adventureworks"), any());
    }
}
