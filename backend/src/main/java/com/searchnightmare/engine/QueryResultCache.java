package com.searchnightmare.engine;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.searchnightmare.config.NightmareProperties;
import com.searchnightmare.domain.SearchFilter;
import com.searchnightmare.domain.SearchResult;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Component;
import redis.clients.jedis.Jedis;
import redis.clients.jedis.JedisPool;
import redis.clients.jedis.JedisPoolConfig;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;

/**
 * Short-TTL (60s) two-tier query result cache (L1 Caffeine + L2 Valkey) for interactive UI filtering.
 * Always bypassed during benchmark runs so raw engine latencies are measured honestly.
 */
@Component
public class QueryResultCache {

    private static final String KEY_PREFIX = "sn:q:";
    private final Cache<String, SearchResult> l1;
    private final JedisPool jedisPool;
    private final ObjectMapper mapper;
    private final long ttlSeconds;

    public QueryResultCache(NightmareProperties props, ObjectMapper mapper) {
        this.mapper = mapper;
        this.ttlSeconds = props.getValkey().getQueryTtlSeconds();
        this.l1 = Caffeine.newBuilder()
                .maximumSize(2000)
                .expireAfterWrite(Duration.ofSeconds(ttlSeconds))
                .build();

        JedisPoolConfig cfg = new JedisPoolConfig();
        cfg.setMaxTotal(16);
        cfg.setMaxWait(Duration.ofMillis(300));
        this.jedisPool = new JedisPool(cfg, props.getValkey().getHost(), props.getValkey().getPort(), 500);
    }

    public CachedLookup get(String engineId, SearchFilter filter) {
        String k = hashKey(engineId, filter);
        SearchResult hit = l1.getIfPresent(k);
        if (hit != null) return new CachedLookup(hit, "L1 Caffeine");

        try (Jedis j = jedisPool.getResource()) {
            String raw = j.get(KEY_PREFIX + k);
            if (raw != null) {
                SearchResult parsed = mapper.readValue(raw, SearchResult.class);
                l1.put(k, parsed);
                return new CachedLookup(parsed, "L2 Valkey");
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    public void put(String engineId, SearchFilter filter, SearchResult result) {
        String k = hashKey(engineId, filter);
        l1.put(k, result);
        try (Jedis j = jedisPool.getResource()) {
            j.setex(KEY_PREFIX + k, ttlSeconds, mapper.writeValueAsString(result));
        } catch (Exception ignored) {
        }
    }

    public void invalidateAll() {
        l1.invalidateAll();
    }

    private String hashKey(String engineId, SearchFilter filter) {
        try {
            String payload = engineId + "|" + mapper.writeValueAsString(filter);
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(payload.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest).substring(0, 24);
        } catch (Exception e) {
            return engineId + "|" + filter.hashCode();
        }
    }

    public record CachedLookup(SearchResult result, String tier) {}

    @PreDestroy
    void close() {
        try { jedisPool.close(); } catch (Exception ignored) {}
    }
}
