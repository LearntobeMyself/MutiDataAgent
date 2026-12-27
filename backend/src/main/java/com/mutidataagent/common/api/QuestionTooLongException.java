package com.mutidataagent.common.api;

public class QuestionTooLongException extends RuntimeException {

    public static final int MAX_CHARS = 2000;

    public QuestionTooLongException() {
        super("问题超过 " + MAX_CHARS + " 字");
    }
}
