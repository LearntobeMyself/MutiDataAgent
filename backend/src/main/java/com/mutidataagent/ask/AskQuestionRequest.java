package com.mutidataagent.ask;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

public record AskQuestionRequest(
        String question,
        String originalQuestion,
        String clarificationQuestion,
        String sessionId,
        String catalog,
        String requestId
) {
    public AskQuestionRequest(String question, String originalQuestion, String clarificationQuestion) {
        this(question, originalQuestion, clarificationQuestion, null, null, null);
    }

    public AskQuestionRequest(
            String question,
            String originalQuestion,
            String clarificationQuestion,
            String sessionId) {
        this(question, originalQuestion, clarificationQuestion, sessionId, null, null);
    }

    public AskQuestionRequest(
            String question,
            String originalQuestion,
            String clarificationQuestion,
            String sessionId,
            String catalog) {
        this(question, originalQuestion, clarificationQuestion, sessionId, catalog, null);
    }

    /**
     * 业务载荷哈希（整改方案 §6.2）：不含 requestId，用于判定同 requestId 下 payload 是否一致。
     */
    public String payloadHash() {
        return sha256(question, originalQuestion, clarificationQuestion, sessionId, catalog);
    }

    private static String sha256(String... parts) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (String part : parts) {
                digest.update((part == null ? "" : part).getBytes(StandardCharsets.UTF_8));
                digest.update((byte) 0x1F);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
