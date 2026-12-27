package com.mutidataagent.controller;

import com.mutidataagent.common.api.ApiResponse;
import com.mutidataagent.common.api.QuestionLimit;
import com.mutidataagent.rag.query.RagAnswer;
import com.mutidataagent.rag.query.RagQueryService;
import com.mutidataagent.rag.query.RagQuestionRequest;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api")
public class RagController {

    private final RagQueryService ragQueryService;

    public RagController(RagQueryService ragQueryService) {
        this.ragQueryService = ragQueryService;
    }

    @PostMapping("/rag/ask")
    public ApiResponse<RagAnswer> ask(@RequestBody RagQuestionRequest request) {
        String question = request == null ? null : request.question();
        QuestionLimit.check(question);
        List<String> documentNames = request == null ? null : request.documentNames();
        RagAnswer answer = ragQueryService.ask(question, documentNames);
        if (answer.error() != null) {
            return ApiResponse.fail(answer.error(), answer);
        }
        if (RagQueryService.UNSUPPORTED_FACT.equals(answer.refusalReason())
                || RagQueryService.INJECTION_CANARY.equals(answer.refusalReason())) {
            return ApiResponse.fail(answer.refusalReason(), answer.answer(), answer);
        }
        return ApiResponse.ok(answer);
    }
}
