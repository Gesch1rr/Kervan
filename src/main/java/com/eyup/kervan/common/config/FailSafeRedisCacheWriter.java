package com.eyup.kervan.common.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.cache.CacheStatistics;
import org.springframework.data.redis.cache.CacheStatisticsCollector;
import org.springframework.data.redis.cache.RedisCacheWriter;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

// Keeps the application working when Redis is down: a failed read counts as a cache miss, so the value comes
// from the database, and a failed write or eviction is only logged.
//
// This sits below the cache instead of using a CacheErrorHandler, because evictions run after the transaction
// commits, where no CacheErrorHandler is called. An exception there would turn a stored order into an error
// response and skip the listeners that publish its event.
//
// The trade-off: after a lost eviction the old entry can be served until its TTL ends.
@Slf4j
@RequiredArgsConstructor
class FailSafeRedisCacheWriter implements RedisCacheWriter {

    private final RedisCacheWriter delegate;

    @Override
    public byte[] get(String name, byte[] key) {
        return attempt("read", name, () -> delegate.get(name, key), null);
    }

    @Override
    public byte[] get(String name, byte[] key, Duration ttl) {
        return attempt("read", name, () -> delegate.get(name, key, ttl), null);
    }

    @Override
    public void put(String name, byte[] key, byte[] value, Duration ttl) {
        attempt("write", name, () -> delegate.put(name, key, value, ttl));
    }

    @Override
    public byte[] putIfAbsent(String name, byte[] key, byte[] value, Duration ttl) {
        return attempt("write", name, () -> delegate.putIfAbsent(name, key, value, ttl), null);
    }

    @Override
    public void evict(String name, byte[] key) {
        attempt("evict", name, () -> delegate.evict(name, key));
    }

    @Override
    public boolean evictIfPresent(String name, byte[] key) {
        return attempt("evict", name, () -> delegate.evictIfPresent(name, key), false);
    }

    @Override
    public void clear(String name, byte[] pattern) {
        attempt("clear", name, () -> delegate.clear(name, pattern));
    }

    @Override
    public boolean invalidate(String name, byte[] pattern) {
        return attempt("clear", name, () -> delegate.invalidate(name, pattern), false);
    }

    // The async methods are not used by @Cacheable on blocking methods, so they are passed through unchanged.
    @Override
    public boolean supportsAsyncRetrieve() {
        return delegate.supportsAsyncRetrieve();
    }

    @Override
    public CompletableFuture<byte[]> retrieve(String name, byte[] key, Duration ttl) {
        return delegate.retrieve(name, key, ttl);
    }

    @Override
    public CompletableFuture<Void> store(String name, byte[] key, byte[] value, Duration ttl) {
        return delegate.store(name, key, value, ttl);
    }

    @Override
    public void clearStatistics(String name) {
        delegate.clearStatistics(name);
    }

    @Override
    public CacheStatistics getCacheStatistics(String name) {
        return delegate.getCacheStatistics(name);
    }

    @Override
    public RedisCacheWriter withStatisticsCollector(CacheStatisticsCollector collector) {
        return new FailSafeRedisCacheWriter(delegate.withStatisticsCollector(collector));
    }

    private static void attempt(String operation, String cacheName, Runnable action) {
        attempt(operation, cacheName, () -> {
            action.run();
            return null;
        }, null);
    }

    private static <T> T attempt(String operation, String cacheName, Supplier<T> action, T fallback) {
        try {
            return action.get();
        } catch (DataAccessException e) {
            log.warn("Redis {} failed for cache '{}', continuing without it: {}", operation, cacheName, e.toString());
            return fallback;
        }
    }
}
