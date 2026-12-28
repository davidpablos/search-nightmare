package com.searchnightmare.ingestion;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.searchnightmare.config.NightmareProperties;
import com.searchnightmare.domain.KeywordRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import redis.clients.jedis.Jedis;
import redis.clients.jedis.JedisPool;
import redis.clients.jedis.JedisPoolConfig;

import jakarta.annotation.PreDestroy;
import java.time.Duration;
import java.util.List;
import java.util.Locale;

/**
 * Two-tier distributed deduplication cache for Google Ads Keyword Planner seeds:
 * - L1: In-process Caffeine cache (nanosecond hits, bounded to 100k seeds)
 * - L2: Valkey (Redis-compatible) distributed cache with 30-day TTL (shared across worker replicas)
 *
 * Gracefully degrades to L1-only if Valkey is not running.
 */
@Component
public class SeedDeduplicationCache {

    private static final Logger log = LoggerFactory.getLogger(SeedDeduplicationCache.class);
    private static final String KEY_PREFIX = "sn:seed:";
    private static final TypeReference<List<KeywordRecord>> LIST_TYPE = new TypeReference<>() {};

    private final Cache<String, List<KeywordRecord>> l1;
    private final JedisPool jedisPool;
    private final ObjectMapper mapper;
    private final long ttlSeconds;

    public SeedDeduplicationCache(NightmareProperties props, ObjectMapper mapper) {
        this.mapper = mapper;
        this.ttlSeconds = props.getValkey().getSeedTtlDays() * 86_400L;
        this.l1 = Caffeine.newBuilder()
                .maximumSize(100_000)
                .expireAfterWrite(Duration.ofDays(props.getValkey().getSeedTtlDays()))
                .recordStats()
                .build();

        JedisPoolConfig cfg = new JedisPoolConfig();
        cfg.setMaxTotal(32);
        cfg.setMaxIdle(8);
        cfg.setMaxWait(Duration.ofMillis(500));
        this.jedisPool = new JedisPool(cfg, props.getValkey().getHost(), props.getValkey().getPort(), 1000);
    }

    public boolean isValkeyAvailable() {
        try (Jedis j = jedisPool.getResource()) {
            return "PONG".equalsIgnoreCase(j.ping());
        } catch (Exception e) {
            return false;
        }
    }

    public List<KeywordRecord> get(String seed, int variantsPerSeed) {
        String k = key(seed, variantsPerSeed);
        List<KeywordRecord> hit = l1.getIfPresent(k);
        if (hit != null) return hit;

        try (Jedis j = jedisPool.getResource()) {
            String raw = j.get(KEY_PREFIX + k);
            if (raw != null) {
                List<KeywordRecord> parsed = mapper.readValue(raw, LIST_TYPE);
                l1.put(k, parsed);
                return parsed;
            }
        } catch (Exception ignored) {
            // Valkey offline -> L1 only
        }
        return null;
    }

    public void put(String seed, int variantsPerSeed, List<KeywordRecord> records) {
        String k = key(seed, variantsPerSeed);
        l1.put(k, records);
        try (Jedis j = jedisPool.getResource()) {
            String json = mapper.writeValueAsString(records);
            j.setex(KEY_PREFIX + k, ttlSeconds, json);
        } catch (Exception ignored) {
            // Valkey offline -> L1 still populated
        }
    }

    public void clear() {
        l1.invalidateAll();
        try (Jedis j = jedisPool.getResource()) {
            j.flushDB();
        } catch (Exception ignored) {
        }
    }

    public long size() {
        try (Jedis j = jedisPool.getResource()) {
            return Math.max(l1.estimatedSize(), j.dbSize());
        } catch (Exception ignored) {
            return l1.estimatedSize();
        }
    }

    public String tierMode() {
        return isValkeyAvailable() ? "L1 Caffeine + L2 Valkey (Distributed)" : "L1 Caffeine (Valkey offline)";
    }

    private static String key(String seed, int variants) {
        return seed.trim().toLowerCase(Locale.ROOT) + "::" + variants;
    }

    @PreDestroy
    void close() {
        try {
            jedisPool.close();
        } catch (Exception e) {
            log.debug("Error closing Jedis pool", e);
        }
    }
}
