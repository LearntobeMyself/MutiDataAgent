package com.mutidataagent.rag.query;

import java.util.List;

public record RagQuestionRequest(String question, List<String> documentNames) {
}
