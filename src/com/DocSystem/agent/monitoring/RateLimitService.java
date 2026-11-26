package com.DocSystem.agent.monitoring;

import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.Bucket4j;
import io.github.bucket4j.Refill;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.context.request.async.DeferredResult;
import org.springframework.web.context.request.async.DeferredResultProcessingInterceptorAdapter;
import org.springframework.web.context.request.async.WebAsyncUtils;

import javax.servlet.http.HttpServletRequest;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Token-bucket rate limiter using Bucket4j.
 * Limits requests per IP (or per API key when provided).
 * Also tracks concurrent SSE connections per IP.
 */
@Service
public class RateLimitService {

    private static final String SSE_SLOT_ATTRIBUTE = RateLimitService.class.getName() + ".sseSlot";

    @Value("${rate-limit.requests-per-minute:60}")
    private int requestsPerMinute;

    @Value("${rate-limit.burst-capacity:100}")
    private int burstCapacity;

    @Value("${rate-limit.sse-max-concurrent-per-ip:3}")
    private int sseMaxConcurrentPerIp;

    // Per-IP (or per-API-key) buckets
    private final Map<String, Bucket> buckets = new ConcurrentHashMap<>();

    // Concurrent SSE connections per IP
    private final Map<String, Integer> sseConnections = new ConcurrentHashMap<>();

    /**
     * Resolve the bucket for a given client identity.
     * Uses API key if provided, otherwise falls back to IP address.
     */
    private Bucket resolveBucket(String ip, String apiKey) {
        String key = (apiKey != null && !apiKey.trim().isEmpty()) ? apiKey : ip;
        return buckets.computeIfAbsent(key, k -> createBucket());
    }

    private Bucket createBucket() {
        Bandwidth limit = Bandwidth.classic(
            burstCapacity,
            Refill.greedy(requestsPerMinute, Duration.ofMinutes(1))
        );
        return Bucket4j.builder().addLimit(limit).build();
    }

    /**
     * Try to consume one token from the bucket.
     * @return true if request is allowed, false if rate limit exceeded
     */
    public boolean tryConsume(String ip, String apiKey) {
        Bucket bucket = resolveBucket(ip, apiKey);
        return bucket.tryConsume(1);
    }

    /**
     * Get seconds until the next token is available (for Retry-After header).
     */
    public long getSecondsUntilNextAvailable(String ip, String apiKey) {
        Bucket bucket = resolveBucket(ip, apiKey);
        long nanos = bucket.estimateAbilityToConsume(1).getNanosToWaitForRefill();
        return nanos / 1_000_000_000 + (nanos % 1_000_000_000 == 0 ? 0 : 1);
    }

    // ===== SSE concurrent connection limiting =====

    /**
     * Acquire one slot for the supplied request using its socket peer address.
     * @return true if allowed, false if max concurrent connections reached
     */
    public boolean tryAcquireSseSlot(HttpServletRequest request) {
        SseSlot existing = (SseSlot) request.getAttribute(SSE_SLOT_ATTRIBUTE);
        if (existing != null) {
            return !existing.released.get();
        }

        String ip = request.getRemoteAddr();
        AtomicBoolean acquired = new AtomicBoolean();
        sseConnections.compute(ip, (key, count) -> {
            int current = count == null ? 0 : count;
            if (current >= sseMaxConcurrentPerIp) {
                return count;
            }
            acquired.set(true);
            return current + 1;
        });
        if (!acquired.get()) {
            return false;
        }

        SseSlot slot = new SseSlot(ip);
        request.setAttribute(SSE_SLOT_ATTRIBUTE, slot);
        WebAsyncUtils.getAsyncManager(request).registerDeferredResultInterceptor(SSE_SLOT_ATTRIBUTE,
                new DeferredResultProcessingInterceptorAdapter() {
                    @Override
                    public <T> void afterCompletion(NativeWebRequest webRequest, DeferredResult<T> result) {
                        slot.release();
                    }
                });
        return true;
    }

    /**
     * Release this request's slot at most once, including duplicate async callbacks.
     */
    public void releaseSseSlot(HttpServletRequest request) {
        SseSlot slot = (SseSlot) request.getAttribute(SSE_SLOT_ATTRIBUTE);
        if (slot != null) {
            slot.release();
        }
    }

    private final class SseSlot {
        private final String ip;
        private final AtomicBoolean released = new AtomicBoolean();

        private SseSlot(String ip) {
            this.ip = ip;
        }

        private void release() {
            if (released.compareAndSet(false, true)) {
                sseConnections.computeIfPresent(ip, (key, count) -> count > 1 ? count - 1 : null);
            }
        }
    }

    /**
     * Get current SSE connection count for an IP.
     */
    public int getSseConnectionCount(String ip) {
        return sseConnections.getOrDefault(ip, 0);
    }

    /**
     * Get configured requests-per-minute limit.
     */
    public int getRequestsPerMinute() {
        return requestsPerMinute;
    }

    /**
     * Get configured max concurrent SSE connections per IP.
     */
    public int getSseMaxConcurrentPerIp() {
        return sseMaxConcurrentPerIp;
    }
}
