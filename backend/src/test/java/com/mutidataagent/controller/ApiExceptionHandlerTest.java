package com.mutidataagent.controller;

import com.mutidataagent.ask.AskService;
import com.mutidataagent.ask.AskStreamService;
import com.mutidataagent.ask.AskTaskRegistry;
import com.mutidataagent.common.api.ApiExceptionHandler;
import com.mutidataagent.config.SecurityConfig;
import com.mutidataagent.nl2sql.Nl2SqlService;
import com.mutidataagent.rag.DocumentIngestService;
import com.mutidataagent.rag.query.RagQueryService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.Mockito.verifyNoInteractions;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = {
        AskController.class,
        Nl2SqlController.class,
        RagController.class,
        DocumentController.class
})
@Import({ApiExceptionHandler.class, SecurityConfig.class})
class ApiExceptionHandlerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private AskService askService;

    @MockitoBean
    private AskStreamService askStreamService;

    @MockitoBean
    private AskTaskRegistry askTaskRegistry;

    @MockitoBean
    private Nl2SqlService nl2SqlService;

    @MockitoBean
    private RagQueryService ragQueryService;

    @MockitoBean
    private DocumentIngestService documentIngestService;

    @Test
    void illegalJsonUsesTheApiResponse() throws Exception {
        mockMvc.perform(post("/api/ask")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.code").value("BAD_JSON"))
                .andExpect(jsonPath("$.message").value("请求体不是合法 JSON"))
                .andExpect(jsonPath("$.timestamp").doesNotExist())
                .andExpect(content().string(not(containsString("localhost"))))
                .andExpect(content().string(not(containsString("Exception"))));
    }

    @Test
    void missingBodyUsesTheApiResponse() throws Exception {
        mockMvc.perform(post("/api/nl2sql").contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.code").value("MISSING_FIELD"))
                .andExpect(jsonPath("$.message").value("缺少请求体"))
                .andExpect(content().string(not(containsString("localhost"))));
    }

    @Test
    void wrongFieldTypeUsesTheApiResponse() throws Exception {
        mockMvc.perform(post("/api/ask")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":{\"nested\":true}}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.code").value("TYPE_ERROR"))
                .andExpect(jsonPath("$.message").value("字段类型不正确"))
                .andExpect(content().string(not(containsString("Exception"))))
                .andExpect(content().string(not(containsString("localhost"))));
    }

    @Test
    void oversizedQuestionIsRejectedBeforeTheService() throws Exception {
        String question = "艺术家".repeat(5000);
        mockMvc.perform(post("/api/ask")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"" + question + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.code").value("QUESTION_TOO_LONG"));
        verifyNoInteractions(askService);
    }

    @Test
    void unknownRouteIsNotAnInternalError() throws Exception {
        mockMvc.perform(get("/api/no-such-route"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.code").value("NOT_FOUND"))
                .andExpect(jsonPath("$.message").value("接口不存在"))
                .andExpect(content().string(not(containsString("DEPENDENCY_ERROR"))));
    }

    @Test
    void wrongMethodIsNotAnInternalError() throws Exception {
        mockMvc.perform(get("/api/ask"))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.code").value("METHOD_NOT_ALLOWED"))
                .andExpect(jsonPath("$.message").value("请求方法不正确"))
                .andExpect(content().string(not(containsString("DEPENDENCY_ERROR"))));
    }

    @Test
    void missingUploadUsesTheApiResponse() throws Exception {
        mockMvc.perform(multipart("/api/documents"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.code").value("MISSING_FIELD"))
                .andExpect(jsonPath("$.message").value("缺少必填字段"));
    }
}
