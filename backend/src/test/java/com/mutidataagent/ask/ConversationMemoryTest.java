package com.mutidataagent.ask;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;

class ConversationMemoryTest {

    @Test
    void differentSessionIdsDoNotShareTurns() {
        ConversationMemory memory = new ConversationMemory();
        String first = "11111111-1111-1111-1111-111111111111";
        String second = "22222222-2222-2222-2222-222222222222";
        memory.append(first, turn("第一位客户"));
        memory.append(second, turn("第二位客户"));
        assertThat(memory.recent(first)).extracting(ConversationTurn::question).containsExactly("第一位客户");
        assertThat(memory.recent(second)).extracting(ConversationTurn::question).containsExactly("第二位客户");
    }

    @Test
    void shortSharedNameIsNotAStorageKey() {
        ConversationMemory memory = new ConversationMemory();
        memory.append("test", turn("不能落在共用名字上"));
        assertThat(memory.recent("test")).isEmpty();
        assertThat(SessionIds.accepts("test")).isFalse();
        assertThat(SessionIds.accepts("11111111-1111-1111-1111-111111111111")).isTrue();
    }

    @Test
    void repeatedClientSessionIdKeepsTurns() {
        ConversationMemory memory = new ConversationMemory();
        assertThat(SessionIds.accepts("MS-01")).isTrue();
        memory.append("MS-01", turn("加拿大客户有多少位？"));
        assertThat(memory.recent("MS-01")).extracting(ConversationTurn::question).containsExactly("加拿大客户有多少位？");
        memory.append("MS-02", turn("另一段对话"));
        assertThat(memory.recent("MS-01")).extracting(ConversationTurn::question).containsExactly("加拿大客户有多少位？");
    }

    @Test
    void idleSessionExpiresAfterThirtyMinutes() {
        AtomicLong now = new AtomicLong(1_000_000L);
        ConversationMemory memory = new ConversationMemory(clock(now));
        String sessionId = "33333333-3333-3333-3333-333333333333";
        memory.append(sessionId, turn("会过期"));
        now.addAndGet(30L * 60_000L - 1);
        assertThat(memory.recent(sessionId)).hasSize(1);
        now.addAndGet(30L * 60_000L);
        assertThat(memory.recent(sessionId)).isEmpty();
    }

    @Test
    void aNewProcessDoesNotKeepThePreviousSessions() {
        ConversationMemory running = new ConversationMemory();
        String sessionId = "44444444-4444-4444-4444-444444444444";
        running.append(sessionId, turn("重启前"));
        ConversationMemory restarted = new ConversationMemory();
        assertThat(restarted.recent(sessionId)).isEmpty();
        assertThat(SessionLease.processLocal().persistedAcrossRestart()).isFalse();
        assertThat(SessionLease.processLocal().storage()).isEqualTo("memory");
        assertThat(SessionLease.processLocal().note()).doesNotContain("Redis 保存会话内容");
        assertThat(SessionLease.processLocal().note()).contains("不使用 Redis 保存会话");
    }

    @Test
    void sameSessionSerializesConcurrentWork() throws InterruptedException {
        ConversationMemory memory = new ConversationMemory();
        String sessionId = "55555555-5555-5555-5555-555555555555";
        AtomicInteger active = new AtomicInteger();
        AtomicInteger maxActive = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch release = new CountDownLatch(1);
        for (int i = 0; i < 2; i++) {
            pool.submit(() -> memory.withSessionLock(sessionId, () -> {
                int now = active.incrementAndGet();
                maxActive.accumulateAndGet(now, Math::max);
                await(release);
                active.decrementAndGet();
                return null;
            }));
        }
        release.countDown();
        pool.shutdown();
        pool.awaitTermination(5, TimeUnit.SECONDS);
        assertThat(maxActive.get()).isEqualTo(1);
    }

    @Test
    void differentSessionsRunWithoutBlockingEachOther() throws InterruptedException {
        ConversationMemory memory = new ConversationMemory();
        String first = "66666666-6666-6666-6666-666666666666";
        String second = "77777777-7777-7777-7777-777777777777";
        CountDownLatch entered = new CountDownLatch(2);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        pool.submit(() -> memory.withSessionLock(first, () -> {
            entered.countDown();
            await(release);
            return null;
        }));
        pool.submit(() -> memory.withSessionLock(second, () -> {
            entered.countDown();
            await(release);
            return null;
        }));
        boolean bothEntered = entered.await(2, TimeUnit.SECONDS);
        release.countDown();
        pool.shutdown();
        pool.awaitTermination(5, TimeUnit.SECONDS);
        assertThat(bothEntered).isTrue();
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static ConversationTurn turn(String question) {
        return new ConversationTurn(question, question, Map.of(), null, null, null, null);
    }

    private static Clock clock(AtomicLong now) {
        return new Clock() {
            @Override
            public ZoneId getZone() {
                return ZoneId.of("Asia/Shanghai");
            }

            @Override
            public Clock withZone(ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return Instant.ofEpochMilli(now.get());
            }
        };
    }
}
