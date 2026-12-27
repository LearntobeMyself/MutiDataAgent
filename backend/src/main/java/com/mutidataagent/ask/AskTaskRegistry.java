package com.mutidataagent.ask;

import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 进程内幂等注册表（整改方案 §6.2/§6.3）：按 requestId 去重。
 * 同 requestId 同 payload 的 RUNNING/DONE 不重复执行；不同 payload 返回冲突；任务带 TTL 防止内存无限增长。
 * 单机 Demo 优先进程内实现，不扩大 Redis 依赖。
 */
@Component
public class AskTaskRegistry {

    static final Duration TTL = Duration.ofMinutes(5);

    private final Clock clock;
    private final ConcurrentHashMap<String, AskTask> tasks = new ConcurrentHashMap<>();

    public AskTaskRegistry() {
        this(Clock.system(ZoneId.of("Asia/Shanghai")));
    }

    AskTaskRegistry(Clock clock) {
        this.clock = clock;
    }

    /** 幂等受理结论。 */
    public enum Outcome {
        /** 首次出现，本次请求接管执行。 */
        ACCEPTED,
        /** 同 requestId 同 payload 仍在执行，不重复执行。 */
        RUNNING,
        /** 同 requestId 同 payload 已完成，返回原结果。 */
        DONE,
        /** 同 requestId 但 payload 不同，冲突（对应 409）。 */
        CONFLICT
    }

    /** 受理结果；DONE 时携带原结果。 */
    public record Registration(Outcome outcome, AskResponse result) {
        public static Registration accepted() {
            return new Registration(Outcome.ACCEPTED, null);
        }

        public static Registration running() {
            return new Registration(Outcome.RUNNING, null);
        }

        public static Registration done(AskResponse result) {
            return new Registration(Outcome.DONE, result);
        }

        public static Registration conflict() {
            return new Registration(Outcome.CONFLICT, null);
        }
    }

    /**
     * 原子受理一个请求：
     * - 新 requestId → ACCEPTED（登记 RUNNING，接管执行）。
     * - 同 requestId 不同 payloadHash → CONFLICT。
     * - 同 requestId 同 payloadHash RUNNING → RUNNING（已受理）。
     * - 同 requestId 同 payloadHash DONE → DONE（返回原结果）。
     * - requestId 为空（老客户端未带）→ 直接 ACCEPTED，不走幂等。
     */
    public Registration tryStart(String requestId, String sessionId, String payloadHash) {
        if (requestId == null || requestId.isBlank()) {
            return Registration.accepted();
        }
        purge();
        Instant now = clock.instant();
        String key = key(requestId);
        AskTask candidate = new AskTask(requestId, sessionId, payloadHash, TaskStatus.RUNNING, null, now.plus(TTL));
        AskTask existing = tasks.putIfAbsent(key, candidate);
        if (existing == null) {
            return Registration.accepted();
        }
        if (!existing.payloadHash().equals(payloadHash)) {
            return Registration.conflict();
        }
        if (existing.status() == TaskStatus.DONE) {
            return Registration.done(existing.result());
        }
        return Registration.running();
    }

    /** 执行完成后登记结果；requestId 不存在时忽略。 */
    public void complete(String requestId, AskResponse result) {
        if (requestId == null || requestId.isBlank()) {
            return;
        }
        tasks.computeIfPresent(key(requestId), (k, task) -> task.done(result));
    }

    /** 执行失败/未受理时释放登记，允许客户端重试。 */
    public void release(String requestId) {
        if (requestId == null || requestId.isBlank()) {
            return;
        }
        tasks.remove(key(requestId));
    }

    /** 查询已完成结果；未完成或不存在返回 null。 */
    public AskResponse resultOf(String requestId) {
        if (requestId == null || requestId.isBlank()) {
            return null;
        }
        AskTask task = tasks.get(key(requestId));
        return task != null && task.status() == TaskStatus.DONE ? task.result() : null;
    }

    /**
     * 查询处理状态（供前端超时后按 requestId 查询）：未受理/已释放/已过期返回 null；
     * RUNNING 返回无结果的 running；DONE 返回原结果。
     */
    public Registration poll(String requestId) {
        if (requestId == null || requestId.isBlank()) {
            return null;
        }
        purge();
        AskTask task = tasks.get(key(requestId));
        if (task == null) {
            return null;
        }
        if (task.status() == TaskStatus.DONE) {
            return Registration.done(task.result());
        }
        return Registration.running();
    }

    int size() {
        purge();
        return tasks.size();
    }

    private static String key(String requestId) {
        return requestId.trim();
    }

    private void purge() {
        Instant now = clock.instant();
        tasks.entrySet().removeIf(entry -> !entry.getValue().expiresAt().isAfter(now));
    }
}