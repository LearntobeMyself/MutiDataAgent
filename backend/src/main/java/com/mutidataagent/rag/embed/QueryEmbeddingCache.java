package com.mutidataagent.rag.embed;

import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Short-lived cache for identical query embedding texts.
 * Under concurrent hot questions this avoids re-running BGE for the same string.
 * Does not change retrieval Top-K or similarity threshold.
 */
@Component
public class QueryEmbeddingCache {

    static final int DEFAULT_MAX_ENTRIES = 256;
    static final Duration DEFAULT_TTL = Duration.ofMinutes(5);

    private final ConcurrentHashMap<String, Entry> entries = new ConcurrentHashMap<>();
    private final AtomicLong hits = new AtomicLong();
    private final AtomicLong misses = new AtomicLong();
    private final Clock clock;
    private final int maxEntries;
    private final Duration ttl;

    public QueryEmbeddingCache() {
        this(Clock.systemUTC(), DEFAULT_MAX_ENTRIES, DEFAULT_TTL);
    }

    QueryEmbeddingCache(Clock clock, int maxEntries, Duration ttl) {
        this.clock = clock;
        this.maxEntries = maxEntries;
        this.ttl = ttl;
    }

    public List<Double> get(String key) {
        if (key == null || key.isBlank()) {
            return null;
        }
        Entry entry = entries.get(key);
        if (entry == null) {
            misses.incrementAndGet();
            return null;
        }
        if (entry.expiresAt().isBefore(clock.instant())) {
            entries.remove(key, entry);
            misses.incrementAndGet();
            return null;
        }
        hits.incrementAndGet();
        return entry.vector();
    }

    public void put(String key, List<Double> vector) {
        if (key == null || key.isBlank() || vector == null || vector.isEmpty()) {
            return;
        }
        Instant expiresAt = clock.instant().plus(ttl);
        entries.put(key, new Entry(List.copyOf(vector), expiresAt));
        evictIfNeeded();
    }

    public long hits() {
        return hits.get();
    }

    public long misses() {
        return misses.get();
    }

    public int size() {
        return entries.size();
    }

    private void evictIfNeeded() {
        if (entries.size() <= maxEntries) {
            return;
        }
        Instant now = clock.instant();
        for (Iterator<Map.Entry<String, Entry>> it = entries.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<String, Entry> item = it.next();
            if (item.getValue().expiresAt().isBefore(now)) {
                it.remove();
            }
        }
        if (entries.size() <= maxEntries) {
            return;
        }
        List<Map.Entry<String, Entry>> ordered = new ArrayList<>(entries.entrySet());
        ordered.sort((a, b) -> a.getValue().expiresAt().compareTo(b.getValue().expiresAt()));
        int remove = entries.size() - maxEntries;
        for (int i = 0; i < remove && i < ordered.size(); i++) {
            entries.remove(ordered.get(i).getKey(), ordered.get(i).getValue());
        }
    }

    private record Entry(List<Double> vector, Instant expiresAt) {
    }
}
