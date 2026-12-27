package com.mutidataagent.nl2sql;

public record Nl2SqlRequest(
        String question,
        String originalQuestion,
        String clarificationQuestion,
        String catalog,
        String schemaScope) {

    public Nl2SqlRequest(String question, String originalQuestion, String clarificationQuestion) {
        this(question, originalQuestion, clarificationQuestion, null, null);
    }

    public Nl2SqlRequest(String question, String originalQuestion, String clarificationQuestion, String catalog) {
        this(question, originalQuestion, clarificationQuestion, catalog, null);
    }
}
