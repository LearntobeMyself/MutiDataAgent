package com.mutidataagent.ask;

import java.time.Instant;

/**
 * 一个幂等任务的登记项（整改方案 §6.2）。
 * 同一 requestId + payloadHash 只执行一次；DONE 后直接返回原结果。
 */
public record AskTask(
        String requestId,
        String sessionId,
        String payloadHash,
        TaskStatus status,
        AskResponse result,
        Instant expiresAt
) {
    /** 以 DONE 状态并带上执行结果返回。 */
    public AskTask done(AskResponse result) {
        return new AskTask(requestId, sessionId, payloadHash, TaskStatus.DONE, result, expiresAt);
    }
}