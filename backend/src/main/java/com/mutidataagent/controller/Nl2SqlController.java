package com.mutidataagent.controller;

import com.mutidataagent.common.api.ApiResponse;
import com.mutidataagent.common.api.QuestionLimit;
import com.mutidataagent.nl2sql.Nl2SqlRequest;
import com.mutidataagent.nl2sql.Nl2SqlResponse;
import com.mutidataagent.nl2sql.Nl2SqlService;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
public class Nl2SqlController {

    private final Nl2SqlService nl2SqlService;

    public Nl2SqlController(Nl2SqlService nl2SqlService) {
        this.nl2SqlService = nl2SqlService;
    }

    @PostMapping("/nl2sql")
    public ApiResponse<Nl2SqlResponse> nl2sql(@RequestBody Nl2SqlRequest request) {
        Nl2SqlRequest safe = request == null ? new Nl2SqlRequest(null, null, null) : request;
        QuestionLimit.check(safe.question(), safe.originalQuestion(), safe.clarificationQuestion());
        Nl2SqlResponse response = nl2SqlService.ask(safe);
        if (response.error() != null) {
            return ApiResponse.fail(response.error(), response);
        }
        return ApiResponse.ok(response);
    }
}
