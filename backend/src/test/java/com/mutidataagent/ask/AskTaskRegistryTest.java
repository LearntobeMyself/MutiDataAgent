package com.mutidataagent.ask;

import com.mutidataagent.intent.IntentType;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class AskTaskRegistryTest {

    @Test
    void newRequestIsAccepted() {
        AskTaskRegistry registry = registry(Instant.parse("2026-01-01T00:00:00Z"));
        AskTaskRegistry.Registration reg = registry.tryStart("r1", "s1", "h1");
        assertThat(reg.outcome()).isEqualTo(AskTaskRegistry.Outcome.ACCEPTED);
        assertThat(registry.size()).isEqualTo(1);
    }

    @Test
    void sameRequestWhileRunningReturnsRunning() {
        AskTaskRegistry registry = registry(Instant.parse("2026-01-01T00:00:00Z"));
        registry.tryStart("r1", "s1", "h1");
        AskTaskRegistry.Registration again = registry.tryStart("r1", "s1", "h1");
        assertThat(again.outcome()).isEqualTo(AskTaskRegistry.Outcome.RUNNING);
    }

    @Test
    void sameRequestAfterDoneReturnsOriginalResult() {
        AskTaskRegistry registry = registry(Instant.parse("2026-01-01T00:00:00Z"));
        registry.tryStart("r1", "s1", "h1");
        AskResponse original = result("答案是 42");
        registry.complete("r1", original);

        AskTaskRegistry.Registration reg = registry.tryStart("r1", "s1", "h1");
        assertThat(reg.outcome()).isEqualTo(AskTaskRegistry.Outcome.DONE);
        assertThat(reg.result()).isSameAs(original);
        assertThat(registry.resultOf("r1")).isSameAs(original);
    }

    @Test
    void pollReturnsRunningWhileInProgress() {
        AskTaskRegistry registry = registry(Instant.parse("2026-01-01T00:00:00Z"));
        registry.tryStart("r1", "s1", "h1");
        AskTaskRegistry.Registration reg = registry.poll("r1");
        assertThat(reg).isNotNull();
        assertThat(reg.outcome()).isEqualTo(AskTaskRegistry.Outcome.RUNNING);
        assertThat(reg.result()).isNull();
    }

    @Test
    void pollReturnsDoneResultAfterComplete() {
        AskTaskRegistry registry = registry(Instant.parse("2026-01-01T00:00:00Z"));
        registry.tryStart("r1", "s1", "h1");
        AskResponse original = result("答案是 42");
        registry.complete("r1", original);
        AskTaskRegistry.Registration reg = registry.poll("r1");
        assertThat(reg.outcome()).isEqualTo(AskTaskRegistry.Outcome.DONE);
        assertThat(reg.result()).isSameAs(original);
    }

    @Test
    void pollReturnsNullWhenNotAcceptedOrReleased() {
        AskTaskRegistry registry = registry(Instant.parse("2026-01-01T00:00:00Z"));
        assertThat(registry.poll("missing")).isNull();
        registry.tryStart("r1", "s1", "h1");
        registry.release("r1");
        assertThat(registry.poll("r1")).isNull();
    }

    @Test
    void sameRequestDifferentPayloadConflicts() {
        AskTaskRegistry registry = registry(Instant.parse("2026-01-01T00:00:00Z"));
        registry.tryStart("r1", "s1", "h1");
        AskTaskRegistry.Registration reg = registry.tryStart("r1", "s1", "h2");
        assertThat(reg.outcome()).isEqualTo(AskTaskRegistry.Outcome.CONFLICT);
    }

    @Test
    void expiredTaskIsPurgedAndAcceptedAgain() {
        MutableClock clock = new MutableClock(Instant.parse("2026-01-01T00:00:00Z"));
        AskTaskRegistry registry = new AskTaskRegistry(clock);
        registry.tryStart("r1", "s1", "h1");
        assertThat(registry.size()).isEqualTo(1);

        clock.advance(AskTaskRegistry.TTL.plus(Duration.ofSeconds(1)));
        AskTaskRegistry.Registration reg = registry.tryStart("r1", "s1", "h1");
        assertThat(reg.outcome()).isEqualTo(AskTaskRegistry.Outcome.ACCEPTED);
        assertThat(registry.size()).isEqualTo(1);
    }

    @Test
    void blankRequestIdBypassesIdempotency() {
        AskTaskRegistry registry = registry(Instant.parse("2026-01-01T00:00:00Z"));
        AskTaskRegistry.Registration reg = registry.tryStart("", "s1", "h1");
        assertThat(reg.outcome()).isEqualTo(AskTaskRegistry.Outcome.ACCEPTED);
        assertThat(registry.size()).isZero();
    }

    @Test
    void payloadHashIsStableAndIgnoresRequestId() {
        AskQuestionRequest a = new AskQuestionRequest("有多少客户？", null, null, "s1", null, "req-a");
        AskQuestionRequest b = new AskQuestionRequest("有多少客户？", null, null, "s1", null, "req-b");
        assertThat(a.payloadHash()).isEqualTo(b.payloadHash());

        AskQuestionRequest different = new AskQuestionRequest("有多少客户？", null, null, "s1", "adventureworks", "req-a");
        assertThat(a.payloadHash()).isNotEqualTo(different.payloadHash());
    }

    private static AskTaskRegistry registry(Instant now) {
        return new AskTaskRegistry(Clock.fixed(now, ZoneOffset.UTC));
    }

    private static AskResponse result(String answer) {
        return new AskResponse(
                "q", IntentType.SQL, null, 1.0, answer, null,
                List.of(), List.of(), null, "s1", List.of());
    }

    private static final class MutableClock extends Clock {
        private Instant instant;

        private MutableClock(Instant instant) {
            this.instant = instant;
        }

        private void advance(Duration duration) {
            instant = instant.plus(duration);
        }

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
            return instant;
        }
    }
}