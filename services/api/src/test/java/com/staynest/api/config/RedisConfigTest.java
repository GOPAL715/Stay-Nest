package com.staynest.api.config;

import org.junit.jupiter.api.Test;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.cache.support.NoOpCacheManager;
import org.springframework.cache.support.SimpleCacheManager;
import org.springframework.data.redis.connection.RedisConnectionFactory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * Covers the three CacheManager beans and their cache definitions without
 * a running Redis (Lettuce connects lazily, and RedisCacheManager only
 * touches the factory on first use). The profile expressions themselves
 * are covered by the integration tests booting each profile, plus the
 * Docker e2e run that proved the Redis path populates keys.
 */
class RedisConfigTest {

    private final RedisConfig config = new RedisConfig();

    @Test
    void inMemoryManagerHasAllThreeCaches() {
        CacheManager manager = config.inMemoryCacheManager();

        assertThat(manager.getCache("property-search")).isNotNull();
        assertThat(manager.getCache("property-detail")).isNotNull();
        assertThat(manager.getCache("amenities")).isNotNull();
        // The dev manager is backed by concurrent-map caches.
        assertThat(manager).isInstanceOf(org.springframework.cache.concurrent.ConcurrentMapCacheManager.class);
    }

    @Test
    void inMemoryCacheActuallyStoresValues() {
        CacheManager manager = config.inMemoryCacheManager();
        Cache cache = manager.getCache("amenities");

        cache.put("all", "WiFi,Pool");

        assertThat(cache.get("all", String.class)).isEqualTo("WiFi,Pool");
    }

    @Test
    void testManagerIsNoOp() {
        CacheManager manager = config.noOpCacheManager();

        assertThat(manager).isInstanceOf(NoOpCacheManager.class);
        Cache cache = manager.getCache("property-search");
        cache.put("k", "v");
        assertThat(cache.get("k")).isNull();
    }

    @Test
    void redisManagerBuildsWithMockConnectionFactory() {
        CacheManager manager = config.redisCacheManager(mock(RedisConnectionFactory.class));

        assertThat(manager).isNotNull();
        // Building the manager wires the named caches + TTL configuration;
        // resolving one must not connect eagerly by itself.
        assertThat(manager.getCache("property-search")).isNotNull();
        assertThat(manager.getCache("property-detail")).isNotNull();
        assertThat(manager.getCache("amenities")).isNotNull();
    }
}
