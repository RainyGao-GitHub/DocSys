package com.DocSystem.agent.monitoring;

import com.DocSystem.agent.controller.ApiAuthInterceptor;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.servlet.AsyncEvent;
import javax.servlet.AsyncListener;
import org.springframework.mock.web.MockAsyncContext;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.context.request.async.DeferredResult;
import org.springframework.web.context.request.async.WebAsyncManager;
import org.springframework.web.context.request.async.WebAsyncUtils;

/** Offline concurrency and real Spring 4 async lifecycle tests. */
public class TestRateLimitService {
    private static int checks;

    public static void main(String[] args) throws Exception {
        testConcurrentTokens();
        testConcurrentSse();
        testRequestOwnership();
        testAsyncCompletion();
        System.out.println("TestRateLimitService: " + checks + " checks passed");
    }

    private static void testConcurrentTokens() throws Exception {
        RateLimitService service = limiter(3);
        ExecutorService executor = Executors.newFixedThreadPool(32);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<Boolean>> results = new ArrayList<>();
            for (int i = 0; i < 32; i++) {
                results.add(executor.submit(() -> {
                    start.await();
                    return service.tryConsume("192.0.2.1", null);
                }));
            }
            start.countDown();
            int accepted = 0;
            for (Future<Boolean> result : results) if (result.get(10, TimeUnit.SECONDS)) accepted++;
            check(accepted == 3, "atomic token bucket admits exactly its burst capacity");
            long retry = service.getSecondsUntilNextAvailable("192.0.2.1", null);
            check(retry > 0 && retry <= 60, "retry time is rounded up to a usable number of seconds");
        } finally {
            executor.shutdownNow();
        }
    }

    private static void testConcurrentSse() throws Exception {
        RateLimitService service = limiter(3);
        ExecutorService executor = Executors.newFixedThreadPool(32);
        try {
            for (int round = 0; round < 40; round++) {
                CountDownLatch ready = new CountDownLatch(32);
                CountDownLatch start = new CountDownLatch(1);
                List<MockHttpServletRequest> requests = new ArrayList<>();
                List<Future<Boolean>> results = new ArrayList<>();
                for (int i = 0; i < 32; i++) {
                    MockHttpServletRequest request = request("192.0.2.1");
                    requests.add(request);
                    results.add(executor.submit(() -> {
                        ready.countDown();
                        start.await();
                        return service.tryAcquireSseSlot(request);
                    }));
                }
                check(ready.await(10, TimeUnit.SECONDS), "all contenders reached the barrier");
                start.countDown();
                int accepted = 0;
                for (Future<Boolean> result : results) if (result.get(10, TimeUnit.SECONDS)) accepted++;
                check(accepted == 3 && service.getSseConnectionCount("192.0.2.1") == 3,
                        "concurrent SSE acquisition never exceeds three slots");
                check(service.getSseConnectionCount("forged-forwarded-address") == 0,
                        "forwarded IP headers do not create extra quotas");
                List<Future<?>> releases = new ArrayList<>();
                for (MockHttpServletRequest request : requests) {
                    for (int duplicate = 0; duplicate < 3; duplicate++) {
                        releases.add(executor.submit(() -> service.releaseSseSlot(request)));
                    }
                }
                for (Future<?> result : releases) result.get(10, TimeUnit.SECONDS);
                check(service.getSseConnectionCount("192.0.2.1") == 0,
                        "duplicate concurrent releases do not produce negative counts");
            }
        } finally {
            executor.shutdownNow();
        }
    }

    private static void testRequestOwnership() throws Exception {
        RateLimitService service = limiter(3);
        MockHttpServletRequest first = request("192.0.2.1");
        MockHttpServletRequest second = request("192.0.2.1");
        MockHttpServletRequest third = request("192.0.2.1");
        check(service.tryAcquireSseSlot(first) && service.tryAcquireSseSlot(first),
                "repeated acquisition is request-idempotent");
        check(service.getSseConnectionCount("192.0.2.1") == 1, "one request owns one slot");
        check(service.tryAcquireSseSlot(second) && service.tryAcquireSseSlot(third), "two more requests fit");
        MockHttpServletRequest denied = request("192.0.2.1");
        check(!service.tryAcquireSseSlot(denied), "fourth request is rejected");
        service.releaseSseSlot(denied);
        check(service.getSseConnectionCount("192.0.2.1") == 3, "a denied request cannot release another slot");
        service.releaseSseSlot(first);
        check(service.tryAcquireSseSlot(denied), "capacity is reusable after release");
        service.releaseSseSlot(first);
        check(service.getSseConnectionCount("192.0.2.1") == 3,
                "a late duplicate release cannot steal a newer request's slot");
        check(!service.tryAcquireSseSlot(first), "a completed request cannot acquire a new slot");
        MockHttpServletRequest otherIp = request("192.0.2.2");
        check(service.tryAcquireSseSlot(otherIp), "a second peer has independent SSE capacity");
        new ApiAuthInterceptor(service).afterCompletion(second, new MockHttpServletResponse(), null,
                new IllegalStateException("offline controller failure"));
        check(service.getSseConnectionCount("192.0.2.1") == 2,
                "synchronous handler failure releases the request slot");
        service.releaseSseSlot(third);
        service.releaseSseSlot(denied);
        service.releaseSseSlot(otherIp);
    }

    private static void testAsyncCompletion() throws Exception {
        for (boolean explicitCallbacks : new boolean[] {false, true}) {
            testAsyncCompletion(explicitCallbacks);
        }
    }

    private static void testAsyncCompletion(boolean explicitCallbacks) throws Exception {
        for (String outcome : new String[] {"complete", "timeout", "error"}) {
            RateLimitService service = limiter(3);
            MockHttpServletRequest first = request("192.0.2.1");
            MockHttpServletRequest second = request("192.0.2.1");
            check(service.tryAcquireSseSlot(first) && service.tryAcquireSseSlot(second), "two async requests admitted");
            MockHttpServletResponse response = new MockHttpServletResponse();
            WebAsyncManager manager = WebAsyncUtils.getAsyncManager(first);
            manager.setAsyncWebRequest(WebAsyncUtils.createAsyncWebRequest(first, response));
            DeferredResult<String> result = new DeferredResult<>();
            if (explicitCallbacks) {
                result.onCompletion(() -> service.releaseSseSlot(first));
                result.onTimeout(() -> service.releaseSseSlot(first));
            }
            manager.startDeferredResultProcessing(result);
            MockAsyncContext async = (MockAsyncContext) first.getAsyncContext();
            AsyncEvent event = new AsyncEvent(async);
            check(service.getSseConnectionCount("192.0.2.1") == 2,
                    "starting async processing retains capacity");
            if ("complete".equals(outcome)) {
                result.setResult("done");
            } else {
                for (AsyncListener listener : async.getListeners()) {
                    if ("timeout".equals(outcome)) listener.onTimeout(event);
                    else listener.onError(event);
                }
            }
            async.complete();
            check(service.getSseConnectionCount("192.0.2.1") == 1,
                    "async " + outcome + " releases exactly one slot; explicit callbacks=" + explicitCallbacks);
            new ApiAuthInterceptor(service).afterCompletion(first, response, null, null);
            service.releaseSseSlot(first);
            check(service.getSseConnectionCount("192.0.2.1") == 1,
                    "duplicate callback preserves the other active stream");
            service.releaseSseSlot(second);
            check(service.getSseConnectionCount("192.0.2.1") == 0, "all async slots released");
        }
    }

    private static MockHttpServletRequest request(String ip) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/agent/stream");
        request.setRemoteAddr(ip);
        request.addHeader("X-Forwarded-For", "forged-forwarded-address");
        request.addHeader("X-Real-IP", "another-forged-address");
        request.setAsyncSupported(true);
        return request;
    }

    private static RateLimitService limiter(int capacity) {
        RateLimitService service = new RateLimitService();
        ReflectionTestUtils.setField(service, "requestsPerMinute", 1);
        ReflectionTestUtils.setField(service, "burstCapacity", capacity);
        ReflectionTestUtils.setField(service, "sseMaxConcurrentPerIp", 3);
        return service;
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        checks++;
    }
}
