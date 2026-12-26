package com.smartexpensemanager.service;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.ConcurrentLruCache;

import java.time.Duration;
import java.time.LocalDate;
import java.util.UUID;
import java.util.function.Supplier;

/** Single writer JVM only. Each generation is unique even after a process restart or LRU eviction. */
@Component
public class FinancialCache {
    private final ConcurrentLruCache<Long, UUID> generations = new ConcurrentLruCache<>(4096, id -> UUID.randomUUID());
    private final RedisTemplate<String, Object> redis;
    private final MeterRegistry metrics;
    private volatile long retryAt;

    public FinancialCache(@Qualifier("redisTemplate") ObjectProvider<RedisTemplate<String, Object>> templates,
                          Environment env, MeterRegistry metrics) {
        this.metrics = metrics;
        this.redis = env.acceptsProfiles(Profiles.of("dev", "test", "cloud-free")) ? null : templates.getObject();
    }

    public void invalidateAfterCommit(Long owner) {
        if (redis == null) return;
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() {
                // No network I/O after commit. A failed Redis delete cannot resurrect an old value.
                generations.remove(owner);
            }
        });
    }

    public <T> T read(Long owner, String view, Class<T> type, Supplier<T> compute) {
        if (redis == null || System.currentTimeMillis() < retryAt
                || !TransactionSynchronizationManager.isCurrentTransactionReadOnly()) return compute.get();
        // Retain the original key throughout a slow fill, even if another thread commits a write.
        String key = "sem:v2:" + owner + ":" + generations.get(owner) + ":" + LocalDate.now() + ":" + view;
        try {
            Object value = redis.opsForValue().get(key);
            if (type.isInstance(value)) return type.cast(value);
        } catch (org.springframework.dao.DataAccessException ex) {
            unavailable();
            return compute.get();
        }
        T value = compute.get();
        try {
            redis.opsForValue().set(key, value, Duration.ofMinutes(15));
        } catch (org.springframework.dao.DataAccessException ex) {
            unavailable();
        }
        return value;
    }

    private void unavailable() {
        retryAt = System.currentTimeMillis() + 2000;
        metrics.counter("sem.redis.bypass").increment();
    }
}
