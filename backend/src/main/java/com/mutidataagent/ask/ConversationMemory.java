package com.mutidataagent.ask;

import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

@Component
public class ConversationMemory {

    static final int MAX_TURNS = 8;
    static final int IDLE_MINUTES = 30;

    private final Clock clock;
    private final ConcurrentHashMap<String, Session> sessions = new ConcurrentHashMap<>();

    public ConversationMemory() {
        this(Clock.system(ZoneId.of("Asia/Shanghai")));
    }

    ConversationMemory(Clock clock) {
        this.clock = clock;
    }

    public List<ConversationTurn> recent(String sessionId) {
        if (!SessionIds.accepts(sessionId)) {
            return List.of();
        }
        purgeExpired();
        Session session = sessions.get(sessionId);
        if (session == null) {
            return List.of();
        }
        synchronized (session) {
            if (expired(session)) {
                sessions.remove(sessionId, session);
                return List.of();
            }
            session.touch(clock.millis());
            return List.copyOf(session.turns);
        }
    }

    public void append(String sessionId, ConversationTurn turn) {
        if (!SessionIds.accepts(sessionId) || turn == null) {
            return;
        }
        purgeExpired();
        Session session = sessions.computeIfAbsent(sessionId, id -> new Session(clock.millis()));
        synchronized (session) {
            if (expired(session)) {
                session.turns.clear();
            }
            session.touch(clock.millis());
            session.turns.add(turn);
            while (session.turns.size() > MAX_TURNS) {
                session.turns.remove(0);
            }
        }
    }

    /**
     * 同一 session 串行执行（整改方案 §6.5）：读取历史 → 执行 → 追加轮次，防止并发分叉。
     * 无有效 sessionId（新会话）时不加锁；不同 session 之间不互相阻塞。
     */
    public <T> T withSessionLock(String sessionId, Supplier<T> action) {
        if (!SessionIds.accepts(sessionId)) {
            return action.get();
        }
        Session session = sessions.computeIfAbsent(sessionId, id -> new Session(clock.millis()));
        synchronized (session) {
            return action.get();
        }
    }

    private void purgeExpired() {
        long now = clock.millis();
        sessions.entrySet().removeIf(entry -> now - entry.getValue().lastAccessEpochMs >= idleMillis());
    }

    private boolean expired(Session session) {
        return clock.millis() - session.lastAccessEpochMs >= idleMillis();
    }

    private static long idleMillis() {
        return IDLE_MINUTES * 60_000L;
    }

    private static final class Session {
        private final List<ConversationTurn> turns = new ArrayList<>();
        private volatile long lastAccessEpochMs;

        private Session(long now) {
            this.lastAccessEpochMs = now;
        }

        private void touch(long now) {
            this.lastAccessEpochMs = now;
        }
    }
}
