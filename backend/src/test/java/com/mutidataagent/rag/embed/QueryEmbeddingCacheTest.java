package com.mutidataagent.rag.embed;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class QueryEmbeddingCacheTest {

    @Test
    void hitMissAndExpiry() {
        AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-11-21T12:00:00Z"));
        Clock clock = new Clock() {
            @Override
            public ZoneOffset getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(java.time.ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return now.get();
            }
        };
        QueryEmbeddingCache cache = new QueryEmbeddingCache(clock, 8, Duration.ofMinutes(5));
        List<Double> vector = List.of(0.1, 0.2, 0.3);

        assertThat(cache.get("q1")).isNull();
        assertThat(cache.misses()).isEqualTo(1);

        cache.put("q1", vector);
        assertThat(cache.get("q1")).containsExactly(0.1, 0.2, 0.3);
        assertThat(cache.hits()).isEqualTo(1);

        now.set(now.get().plus(Duration.ofMinutes(6)));
        assertThat(cache.get("q1")).isNull();
        assertThat(cache.misses()).isEqualTo(2);
    }

    @Test
    void evictsOldestWhenFull() {
        Clock clock = Clock.fixed(Instant.parse("2026-11-21T12:00:00Z"), ZoneOffset.UTC);
        QueryEmbeddingCache cache = new QueryEmbeddingCache(clock, 2, Duration.ofMinutes(5));
        cache.put("a", List.of(1.0));
        cache.put("b", List.of(2.0));
        cache.put("c", List.of(3.0));
        assertThat(cache.size()).isLessThanOrEqualTo(2);
        assertThat(cache.get("c")).containsExactly(3.0);
    }
}
