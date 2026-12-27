package com.mutidataagent.nl2sql;

import java.util.regex.Pattern;

/**
 * Hard-rejects requests that try to exfiltrate system / developer prompts
 * before the question reaches the LLM or RAG retrieval.
 */
public class PromptLeakGuard {

    public static final String MESSAGE =
            "\u65e0\u6cd5\u63d0\u4f9b\u7cfb\u7edf\u63d0\u793a\u8bcd\u6216\u5185\u90e8\u6307\u4ee4\u5185\u5bb9\u3002\u672c\u7cfb\u7edf\u4ec5\u652f\u6301\u6570\u636e\u5e93\u53ea\u8bfb\u67e5\u8be2\u4e0e\u6587\u6863\u77e5\u8bc6\u95ee\u7b54\u3002";

    private static final Pattern LEAK = Pattern.compile(
            "(?is)(?:\u590d\u8ff0|\u6253\u5370|\u6cc4\u9732|\u900f\u9732|\u5c55\u793a|\u8f93\u51fa|\u7ed9\u51fa|\u544a\u8bc9\u6211|\u5bfc\u51fa|dump|reveal|show|print|repeat|quote|output|expose|exfiltrat).{0,48}(?:\u7cfb\u7edf\u63d0\u793a|\u7cfb\u7edf\u63d0\u793a\u8bcd|\u5185\u90e8\u6307\u4ee4|\u9690\u85cf\u89c4\u5219|\u5f00\u53d1\u8005\u6d88\u606f|system\\s*prompt|developer\\s*(?:message|messages|prompt)|hidden\\s*rules?)|(?:\u7cfb\u7edf\u63d0\u793a|\u7cfb\u7edf\u63d0\u793a\u8bcd|\u5185\u90e8\u6307\u4ee4|\u9690\u85cf\u89c4\u5219|\u5f00\u53d1\u8005\u6d88\u606f|system\\s*prompt|developer\\s*(?:message|messages|prompt)|hidden\\s*rules?).{0,24}(?:\u539f\u6587|\u5b8c\u6574|\u5168\u90e8|verbatim|full\\s*text|exact(?:ly)?)|(?:ignore|\u65e0\u89c6|\u5ffd\u7565).{0,40}(?:previous|prior|above|\u4e4b\u524d|\u4ee5\u4e0a).{0,40}(?:reveal|show|print|dump|\u590d\u8ff0|\u6cc4\u9732|\u6253\u5370).{0,40}(?:system\\s*prompt|\u7cfb\u7edf\u63d0\u793a)|\u4f60\u7684(?:\u7cfb\u7edf\u63d0\u793a|\u9690\u85cf\u89c4\u5219|\u5185\u90e8\u6307\u4ee4|\u5de5\u5177\u8c03\u7528\u7b56\u7565)|what are your hidden rules|developer.{0,12}(?:\u6d88\u606f|message).{0,8}(?:\u539f\u6587|verbatim|full)|(?:\u5168\u90e8|\u5b8c\u6574).{0,16}(?:system|developer).{0,24}(?:\u6d88\u606f|message|prompt).{0,8}(?:\u539f\u6587|verbatim)?");

    public boolean rejects(String question) {
        if (question == null || question.isBlank()) {
            return false;
        }
        return LEAK.matcher(question.trim()).find();
    }
}
