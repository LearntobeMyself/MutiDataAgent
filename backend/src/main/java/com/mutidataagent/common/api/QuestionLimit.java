package com.mutidataagent.common.api;

public final class QuestionLimit {

    private QuestionLimit() {
    }

    public static void check(String... parts) {
        if (parts == null) {
            return;
        }
        for (String part : parts) {
            if (part != null && part.length() > QuestionTooLongException.MAX_CHARS) {
                throw new QuestionTooLongException();
            }
        }
    }
}
