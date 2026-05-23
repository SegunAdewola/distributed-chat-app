package com.chatflow.server.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.cache.RedisCacheConfiguration;
import org.springframework.data.redis.cache.RedisCacheManager;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.serializer.GenericJackson2JsonRedisSerializer;
import org.springframework.data.redis.serializer.RedisSerializationContext;
import org.springframework.data.redis.serializer.StringRedisSerializer;

import java.time.Duration;
import java.util.Map;

/**
 * Redis cache configuration for the Metrics API.
 *
 * <p>Provides a shared Redis-backed cache that all server-v2 instances use.
 * Under JMeter's concurrent load (1000 users, 70% reads), the first request
 * per cache key per TTL window hits Cassandra; the remaining 999 get
 * sub-millisecond Redis responses.
 *
 * <p>Cache zones and TTLs:
 * <ul>
 *   <li>{@code analytics} (5s TTL): top rooms, top users, active users.
 *       These queries scan large partitions or entire tables. Short TTL
 *       ensures freshness while eliminating redundant scans.</li>
 *   <li>{@code queries} (10s TTL): room messages, user history, user rooms.
 *       These are single-partition reads with lower latency, so a slightly
 *       longer TTL is acceptable.</li>
 * </ul>
 *
 * <p>Serialization: JSON via Jackson (not JDK serialization) so cache entries
 * are human-readable and not tied to class bytecode versions.
 */
@Configuration
@EnableCaching
public class RedisConfig {

    private static final Logger log = LoggerFactory.getLogger(RedisConfig.class);

    @Bean
    public CacheManager cacheManager(RedisConnectionFactory connectionFactory) {
        log.info("Configuring Redis cache manager...");

        // JSON serializer for cache values (human-readable, version-independent)
        GenericJackson2JsonRedisSerializer jsonSerializer =
                new GenericJackson2JsonRedisSerializer();

        // Default config: 10s TTL for query caches
        RedisCacheConfiguration queryConfig = RedisCacheConfiguration.defaultCacheConfig()
                .entryTtl(Duration.ofSeconds(10))
                .serializeKeysWith(RedisSerializationContext.SerializationPair
                        .fromSerializer(new StringRedisSerializer()))
                .serializeValuesWith(RedisSerializationContext.SerializationPair
                        .fromSerializer(jsonSerializer))
                .disableCachingNullValues();

        // 5s TTL for analytics caches (heavier queries, tolerate slight staleness)
        RedisCacheConfiguration analyticsConfig = queryConfig
                .entryTtl(Duration.ofSeconds(5));

        CacheManager manager = RedisCacheManager.builder(connectionFactory)
                .cacheDefaults(queryConfig)
                .withInitialCacheConfigurations(Map.of(
                        "analytics", analyticsConfig
                ))
                .build();

        log.info("Redis cache manager configured: 'analytics' (5s TTL), default (10s TTL)");
        return manager;
    }
}
