package com.searchnightmare.ingestion;

/**
 * Simple Virtual-Thread-friendly token bucket rate limiter to honor external API QPS quotas.
 */
public class TokenBucketRateLimiter {

    private final double tokensPerNanos;
    private final double maxTokens;
    private double availableTokens;
    private long lastRefillNanos;

    public TokenBucketRateLimiter(int permitsPerSecond) {
        int safeQps = Math.max(1, permitsPerSecond);
        this.maxTokens = Math.max(2.0, safeQps);
        this.availableTokens = this.maxTokens;
        this.tokensPerNanos = safeQps / 1_000_000_000.0;
        this.lastRefillNanos = System.nanoTime();
    }

    public void acquire() throws InterruptedException {
        while (true) {
            long waitNanos;
            synchronized (this) {
                long now = System.nanoTime();
                double added = (now - lastRefillNanos) * tokensPerNanos;
                if (added > 0) {
                    availableTokens = Math.min(maxTokens, availableTokens + added);
                    lastRefillNanos = now;
                }
                if (availableTokens >= 1.0) {
                    availableTokens -= 1.0;
                    return;
                }
                double deficit = 1.0 - availableTokens;
                waitNanos = (long) Math.ceil(deficit / tokensPerNanos);
            }
            long ms = waitNanos / 1_000_000L;
            int ns = (int) (waitNanos % 1_000_000L);
            Thread.sleep(ms, ns);
        }
    }
}
