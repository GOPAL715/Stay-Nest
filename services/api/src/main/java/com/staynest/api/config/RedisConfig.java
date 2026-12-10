package com.staynest.api.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.CacheManager;
import org.springframework.cache.concurrent.ConcurrentMapCacheManager;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.data.redis.cache.RedisCacheConfiguration;
import org.springframework.data.redis.cache.RedisCacheManager;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.serializer.GenericJacksonJsonRedisSerializer;
import org.springframework.data.redis.serializer.RedisSerializationContext;
import org.springframework.data.redis.serializer.StringRedisSerializer;

import java.time.Duration;

@Configuration
@Slf4j
public class RedisConfig {

    /**
     * Production / Docker profile — uses Redis for distributed caching.
     */
    @Bean
    @Profile("!dev")
    public CacheManager redisCacheManager(RedisConnectionFactory redisConnectionFactory) {
        // Jackson 3 (Spring Boot 4): GenericJacksonJsonRedisSerializer is
        // the successor of GenericJackson2JsonRedisSerializer. Default
        // typing stays on because cached values are read back as Object
        // and must round-trip to their concrete type; the previous
        // LaissezFaire validator + NON_FINAL default typing is preserved
        // via enableUnsafeDefaultTyping(). Cache entries are internal and
        // short-lived (TTL below), never user-supplied JSON. Java-time
        // support is built into Jackson 3 databind and picked up via
        // findAndAddModules(), replacing the Jackson 2 JavaTimeModule.
        GenericJacksonJsonRedisSerializer serializer =
                GenericJacksonJsonRedisSerializer.builder()
                        .enableUnsafeDefaultTyping()
                        .customize(builder -> builder.findAndAddModules())
                        .build();

        RedisCacheConfiguration cacheConfig = RedisCacheConfiguration.defaultCacheConfig()
                .entryTtl(Duration.ofMinutes(10))
                .serializeKeysWith(
                        RedisSerializationContext.SerializationPair.fromSerializer(new StringRedisSerializer()))
                .serializeValuesWith(
                        RedisSerializationContext.SerializationPair.fromSerializer(serializer))
                .disableCachingNullValues();

        return RedisCacheManager.builder(redisConnectionFactory)
                .cacheDefaults(cacheConfig)
                .withCacheConfiguration("property-search",
                        cacheConfig.entryTtl(Duration.ofMinutes(10)))
                .withCacheConfiguration("property-detail",
                        cacheConfig.entryTtl(Duration.ofMinutes(30)))
                .withCacheConfiguration("amenities",
                        cacheConfig.entryTtl(Duration.ofHours(1)))
                .build();
    }

    /**
     * Dev profile — simple in-memory cache so Redis is not required locally.
     */
    @Bean
    @Profile("dev")
    public CacheManager inMemoryCacheManager() {
        log.info("Dev profile: using in-memory cache (Redis not required)");
        return new ConcurrentMapCacheManager(
                "property-search", "property-detail", "amenities");
    }
}
