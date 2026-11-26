package com.DocSystem.agent.controller;

import com.DocSystem.agent.monitoring.RateLimitService;
import com.DocSystem.entity.User;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.util.ReflectionTestUtils;

/** Offline tests that invoke the production preHandle method with HTTP mocks. */
public class TestApiAuthInterceptor {
    private static int checks;

    public static void main(String[] args) throws Exception {
        testAuthentication();
        testPublicPaths();
        testExecutionLimits();
        testRedispatch();
        System.out.println("TestApiAuthInterceptor: " + checks + " checks passed");
    }

    private static void testAuthentication() throws Exception {
        ApiAuthInterceptor interceptor = new ApiAuthInterceptor(limiter(1));
        MockHttpServletRequest anonymous = request("POST", "/agent/execute", false);
        anonymous.addHeader("Host", "localhost:8110");
        anonymous.addHeader("Referer", "http://localhost:8110/agent/index.html");
        anonymous.addHeader("X-Requested-With", "XMLHttpRequest");
        anonymous.addHeader("X-API-Key", "offline-key");
        anonymous.addHeader("Authorization", "Bearer offline-key");
        MockHttpServletResponse denied = new MockHttpServletResponse();
        check(!interceptor.preHandle(anonymous, denied, null), "origin and key headers cannot authenticate");
        check(denied.getStatus() == 401 && denied.getContentAsString().contains("NOT_LOGGED_IN"),
                "anonymous requests receive an explicit 401");
        check(anonymous.getSession(false) == null, "authentication does not create a session");

        MockHttpServletRequest wrongType = request("POST", "/agent/execute", false);
        wrongType.getSession().setAttribute("login_user", "admin");
        check(!interceptor.preHandle(wrongType, new MockHttpServletResponse(), null),
                "login_user must be a DocSys User");

        MockHttpServletRequest loggedIn = request("POST", "/agent/execute", true);
        Object user = loggedIn.getSession().getAttribute("login_user");
        loggedIn.addHeader("X-API-Key", "untrusted-key");
        check(interceptor.preHandle(loggedIn, new MockHttpServletResponse(), null),
                "shared DocSys session works without an API key requirement");
        check(loggedIn.getSession().getAttribute("login_user") == user,
                "the interceptor preserves the controller's user identity");
        check(!interceptor.preHandle(request("POST", "/agent/execute", true),
                new MockHttpServletResponse(), null), "anonymous attempts did not consume the first token");

        for (String path : new String[] {"/agent/confirm", "/agent/stop", "/agent/sessions/other/messages"}) {
            MockHttpServletRequest keyOnly = request("POST", path, false);
            keyOnly.addHeader("Authorization", "Bearer offline-key");
            check(!interceptor.preHandle(keyOnly, new MockHttpServletResponse(), null),
                    "a key is not a session owner: " + path);
        }
    }

    private static void testPublicPaths() throws Exception {
        ApiAuthInterceptor interceptor = new ApiAuthInterceptor(limiter(1));
        for (String context : new String[] {"", "/DocSystem"}) {
            for (String path : new String[] {"/agent/health", "/agent/"}) {
                for (String method : new String[] {"GET", "HEAD"}) {
                    MockHttpServletRequest req = request(method, path, false);
                    req.setContextPath(context);
                    req.setRequestURI(context + path);
                    check(interceptor.preHandle(req, new MockHttpServletResponse(), null),
                            "exact public read: " + context + path + " " + method);
                }
            }
        }
        for (String path : new String[] {"/agent", "/agent/health/", "/agent/health.json", "/agent/health/extra",
                "/agent/private/health", "/agent/api/evolution/health", "/agent/login",
                "/agent/skills/validate", "/agent/current-key", "/agent/widget-config", "/agent/docsys-user"}) {
            MockHttpServletResponse response = new MockHttpServletResponse();
            check(!interceptor.preHandle(request("GET", path, false), response, null)
                    && response.getStatus() == 401, "no broad public suffix or prefix: " + path);
        }
        check(!interceptor.preHandle(request("POST", "/agent/health", false),
                new MockHttpServletResponse(), null), "public whitelist is read-only");
    }

    private static void testExecutionLimits() throws Exception {
        for (String method : new String[] {"GET", "POST"}) {
            for (String path : new String[] {"/agent/execute", "/agent/executeSmart", "/agent/stream",
                    "/agent/stream/", "/agent/execute.json", "/agent/stream;client=1"}) {
                ApiAuthInterceptor interceptor = new ApiAuthInterceptor(limiter(1));
                check(interceptor.preHandle(request(method, path, true), new MockHttpServletResponse(), null),
                        "first execution allowed: " + method + " " + path);
                MockHttpServletRequest next = request(method, path, true);
                next.addHeader("X-Forwarded-For", "198.51.100.99");
                next.addHeader("X-Real-IP", "198.51.100.98");
                next.addHeader("X-API-Key", "rotated-key");
                MockHttpServletResponse limited = new MockHttpServletResponse();
                check(!interceptor.preHandle(next, limited, null) && limited.getStatus() == 429,
                        "execution limit cannot be bypassed with headers: " + path);
                check(Long.parseLong(limited.getHeader("Retry-After")) >= 1
                                && limited.getContentAsString().contains("Rate limit exceeded"),
                        "429 includes retry guidance");

                for (String control : new String[] {"/agent/confirm", "/agent/confirm/pending",
                        "/agent/stop", "/agent/cancel", "/agent/sessions"}) {
                    check(interceptor.preHandle(request("POST", control, true),
                            new MockHttpServletResponse(), null), "controls remain available: " + control);
                }
                MockHttpServletRequest otherIp = request(method, path, true);
                otherIp.setRemoteAddr("192.0.2.2");
                check(interceptor.preHandle(otherIp, new MockHttpServletResponse(), null),
                        "different socket peers have separate buckets");
            }
        }
    }

    private static void testRedispatch() throws Exception {
        ApiAuthInterceptor interceptor = new ApiAuthInterceptor(limiter(1));
        MockHttpServletRequest request = request("POST", "/agent/stream", true);
        check(interceptor.preHandle(request, new MockHttpServletResponse(), null), "initial stream admitted");
        request.setDispatcherType(javax.servlet.DispatcherType.ASYNC);
        check(interceptor.preHandle(request, new MockHttpServletResponse(), null),
                "async redispatch does not consume another token");
        request.getSession().removeAttribute("login_user");
        check(!interceptor.preHandle(request, new MockHttpServletResponse(), null),
                "redispatch does not bypass session authentication");
    }

    private static RateLimitService limiter(int capacity) {
        RateLimitService service = new RateLimitService();
        ReflectionTestUtils.setField(service, "requestsPerMinute", 1);
        ReflectionTestUtils.setField(service, "burstCapacity", capacity);
        ReflectionTestUtils.setField(service, "sseMaxConcurrentPerIp", 3);
        return service;
    }

    private static MockHttpServletRequest request(String method, String path, boolean loggedIn) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, "/DocSystem" + path);
        request.setContextPath("/DocSystem");
        request.setServletPath(path);
        request.setRemoteAddr("192.0.2.1");
        if (loggedIn) {
            MockHttpSession session = new MockHttpSession();
            User user = new User();
            user.setName("offline-user");
            session.setAttribute("login_user", user);
            request.setSession(session);
        }
        return request;
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        checks++;
    }
}
