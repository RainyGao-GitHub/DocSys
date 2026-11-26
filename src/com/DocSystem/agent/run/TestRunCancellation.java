package com.DocSystem.agent.run;

import com.DocSystem.agent.client.DocSysClient;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import okhttp3.Call;
import okhttp3.EventListener;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/** Local HTTP and process acceptance tests; no application server is used. */
public class TestRunCancellation {
    private static int passed;
    private static final String JSON_OK = "{\"status\":\"ok\",\"data\":[]}";

    public static void main(String[] args) throws Exception {
        if (args.length > 0 && "child".equals(args[0])) {
            Thread.sleep(30000);
            return;
        }
        testContextAndProcesses();
        testPreCancelledRequest();
        testClientCancellation(false, "form");
        for (String operation : new String[]{"form", "list", "search", "chat", "rag", "upload", "write"}) {
            testClientCancellation(true, operation);
        }
        testConcurrentIsolation();
        testCallLifetime();
        testRegistrationRace(false);
        testRegistrationRace(true);
        testSteerModelRequest(false);
        testSteerModelRequest(true);
        testSteerPreservesTool();
        testSteerBeforeModelRegistration();
        testWriteReceiptTracking();
        testNoContext();
        System.out.println("TestRunCancellation: " + passed + " passed, 0 failed");
    }

    public static void check(String name, boolean condition) {
        if (!condition) throw new AssertionError(name);
        passed++;
        System.out.println("[PASS] " + name);
    }

    public static void expectCancellation(String name, Callable<?> action) throws Exception {
        try {
            action.call();
            throw new AssertionError(name + ": returned normally");
        } catch (CancellationException expected) {
            check(name, true);
        }
    }

    public static void await(CountDownLatch latch) throws InterruptedException {
        if (!latch.await(5, TimeUnit.SECONDS)) throw new AssertionError("Latch timed out");
    }

    public static <T> Future<T> submit(ExecutorService workers, RunCancellation run, Callable<T> action) {
        return workers.submit(() -> {
            if (RunCancellation.current() != null) throw new AssertionError("Worker context leaked");
            run.bind();
            try {
                return action.call();
            } finally {
                run.unbind();
                if (RunCancellation.current() != null) throw new AssertionError("Worker context not cleared");
            }
        });
    }

    public static void cancelBlocked(String name, RunCancellation run, Future<?> future) throws Exception {
        check(name + ": blocked before cancellation", !future.isDone());
        long start = System.nanoTime();
        run.cancel();
        try {
            future.get(2, TimeUnit.SECONDS);
            throw new AssertionError(name + ": returned normally after cancellation");
        } catch (ExecutionException e) {
            check(name + ": CancellationException reaches caller", e.getCause() instanceof CancellationException);
        }
        long millis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        check(name + ": stopped within 2 seconds", millis < 2000);
        System.out.println("  cancellation latency: " + millis + " ms");
    }

    private static Process child() throws IOException {
        return new ProcessBuilder(System.getProperty("java.home") + "/bin/java", "-cp",
                System.getProperty("java.class.path"), TestRunCancellation.class.getName(), "child").start();
    }

    private static void testContextAndProcesses() throws Exception {
        check("no initial context", RunCancellation.current() == null);
        RunCancellation.checkCurrent();
        RunCancellation run = new RunCancellation();
        check("new run is not cancelled", !run.isCancelled());
        Process registered = child();
        Process removed = child();
        Process late = child();
        try {
            run.bind();
            check("bind exposes the current run", RunCancellation.current() == run);
            run.register(registered);
            run.register(removed);
            run.unregister(removed);
            run.cancel();
            run.cancel();
            check("cancelled state is visible", run.isCancelled());
            check("registered process stopped", registered.waitFor(2, TimeUnit.SECONDS));
            check("unregistered process stays alive", removed.isAlive());
            expectCancellation("checkCurrent throws", () -> { RunCancellation.checkCurrent(); return null; });
            expectCancellation("late process registration throws", () -> { run.register(late); return null; });
            check("late registered process stopped", late.waitFor(2, TimeUnit.SECONDS));
        } finally {
            run.unbind();
            registered.destroyForcibly();
            removed.destroyForcibly();
            late.destroyForcibly();
        }
        check("unbind clears cancelled context", RunCancellation.current() == null);
        check("unbind retains cancelled state", run.isCancelled());
        RunCancellation completed = new RunCancellation();
        Process leftover = child();
        try {
            completed.bind();
            completed.register(leftover);
        } finally {
            completed.unbind();
        }
        check("unbind stops leftover process", leftover.waitFor(2, TimeUnit.SECONDS));
        completed.check();
        check("unbind does not mark a successful run cancelled", !completed.isCancelled() && RunCancellation.current() == null);
        Thread.currentThread().interrupt();
        try {
            completed.unbind();
            check("worker owns clearing the interrupt flag", Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
    }

    private static void testPreCancelledRequest() throws Exception {
        try (DelayedServer server = new DelayedServer(200, JSON_OK, false)) {
            RunCancellation run = new RunCancellation();
            run.cancel();
            run.bind();
            AtomicInteger created = new AtomicInteger();
            OkHttpClient client = new OkHttpClient() {
                @Override
                public Call newCall(Request request) {
                    created.incrementAndGet();
                    return super.newCall(request);
                }
            };
            try {
                expectCancellation("cancelled wrapper rejects before call creation", () ->
                        RunCancellation.execute(client, new Request.Builder().url(server.url()).build()));
                expectCancellation("cancelled client rejects before send", () -> new DocSysClient(server.url()).getReposList());
                expectCancellation("cancelled write rejects before send", () -> new DocSysClient(server.url()).deleteRepos(1));
                check("pre-cancel creates no call and sends no request", created.get() == 0 && server.requests.get() == 0);
                check("pre-cancel does not report an unconfirmed write", !run.hasUnconfirmedWrite());
            } finally {
                run.unbind();
            }
        }

    }

    private static void testClientCancellation(boolean delayBody, String operation) throws Exception {
        ExecutorService workers = Executors.newSingleThreadExecutor();
        RunCancellation run = new RunCancellation();
        try (DelayedServer server = new DelayedServer(200, JSON_OK, delayBody)) {
            DocSysClient client = new DocSysClient(server.url());
            client.setSessionCookie("test-session");
            Future<?> future = submit(workers, run, () -> {
                switch (operation) {
                    case "list": return client.getDocList(1, null, null, null);
                    case "search": return client.agentSearchDocsByKeyword("test", null);
                    case "chat": return client.chat("test", "model");
                    case "rag": return client.ragChat("test", "model", "");
                    case "upload": return client.uploadFile(1, 0L, "", "test.txt", new byte[]{1}, "test.txt");
                    case "write": return client.updateDocContent(1, 1L, "", "test.txt", "value", 1, "test");
                    default: return client.getReposList();
                }
            });
            server.awaitRequest();
            cancelBlocked("DocSys " + operation + (delayBody ? " body" : " headers"), run, future);
            check("DocSys " + operation + ": only the original request reached server", server.requests.get() == 1);
            check("only business writes remain unconfirmed: " + operation,
                    run.hasUnconfirmedWrite() == ("write".equals(operation) || "upload".equals(operation)));
            if ("write".equals(operation)) {
                check("sent write remains observed by server after local cancellation", server.requests.get() == 1);
            }
        } finally {
            run.cancel();
            workers.shutdownNow();
        }
    }

    private static void testConcurrentIsolation() throws Exception {
        ExecutorService workers = Executors.newFixedThreadPool(2);
        RunCancellation first = new RunCancellation();
        RunCancellation second = new RunCancellation();
        try (DelayedServer server = new DelayedServer(200, JSON_OK, true)) {
            DocSysClient client = new DocSysClient(server.url());
            Future<Map<String, Object>> one = submit(workers, first, client::getReposList);
            Future<Map<String, Object>> two = submit(workers, second, client::getReposList);
            server.awaitRequest();
            server.awaitRequest();
            cancelBlocked("first concurrent client run", first, one);
            check("second concurrent client run still waits", !two.isDone());
            second.check();
            server.release.countDown();
            check("second concurrent client run succeeds", "ok".equals(two.get(2, TimeUnit.SECONDS).get("status")));
        } finally {
            first.cancel();
            second.cancel();
            workers.shutdownNow();
        }
    }

    private static void testCallLifetime() throws Exception {
        AtomicReference<Call> captured = new AtomicReference<>();
        OkHttpClient client = new OkHttpClient.Builder().proxy(Proxy.NO_PROXY)
                .eventListener(new EventListener() {
                    @Override public void callStart(Call call) { captured.set(call); }
                }).build();
        for (String close : new String[]{"response", "body", "source", "string"}) {
            try (DelayedServer server = new DelayedServer(200, JSON_OK, false)) {
                server.release.countDown();
                RunCancellation run = new RunCancellation();
                run.bind();
                try (Response response = RunCancellation.execute(client, new Request.Builder().url(server.url()).build())) {
                    switch (close) {
                        case "body": response.body().close(); break;
                        case "source": response.body().source().close(); break;
                        case "string": response.body().string(); break;
                        default: response.close();
                    }
                    run.cancel();
                    check(close + " close unregisters call", !captured.get().isCanceled());
                } finally {
                    run.unbind();
                }
            }
        }
        try (DelayedServer server = new DelayedServer(200, JSON_OK, true)) {
            RunCancellation run = new RunCancellation();
            run.bind();
            try (Response response = RunCancellation.execute(client, new Request.Builder().url(server.url()).build())) {
                check("response returned before body completes", !captured.get().isCanceled());
                run.cancel();
                check("call stays registered after response headers", captured.get().isCanceled());
                expectCancellation("body read retains run cancellation", () -> response.body().string());
            } finally {
                run.unbind();
            }
        }
        try (DelayedServer server = new DelayedServer(200, JSON_OK, true)) {
            RunCancellation run = new RunCancellation();
            run.bind();
            try (Response response = RunCancellation.execute(client, new Request.Builder().url(server.url()).build())) {
                run.unbind();
                check("unbind cancels unfinished call and clears context", captured.get().isCanceled() && RunCancellation.current() == null);
                run.check();
            } finally {
                run.unbind();
            }
        }
    }

    private static void testRegistrationRace(boolean afterRegistration) throws Exception {
        CountDownLatch paused = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        AtomicReference<Call> captured = new AtomicReference<>();
        OkHttpClient client;
        if (afterRegistration) {
            client = new OkHttpClient.Builder().proxy(Proxy.NO_PROXY).eventListener(new EventListener() {
                @Override public void callStart(Call call) {
                    captured.set(call);
                    paused.countDown();
                    try { await(resume); } catch (InterruptedException e) { throw new AssertionError(e); }
                }
            }).build();
        } else {
            client = new OkHttpClient() {
                @Override public Call newCall(Request request) {
                    Call call = super.newCall(request);
                    captured.set(call);
                    paused.countDown();
                    try { await(resume); } catch (InterruptedException e) { throw new AssertionError(e); }
                    return call;
                }
            };
        }
        ExecutorService workers = Executors.newSingleThreadExecutor();
        RunCancellation run = new RunCancellation();
        try (DelayedServer server = new DelayedServer(200, JSON_OK, false)) {
            Future<?> future = submit(workers, run, () -> {
                try (Response response = RunCancellation.execute(client, new Request.Builder().url(server.url()).build())) {
                    return response.body().string();
                }
            });
            await(paused);
            run.cancel();
            resume.countDown();
            try {
                future.get(2, TimeUnit.SECONDS);
                throw new AssertionError("Registration race returned normally");
            } catch (ExecutionException e) {
                check("registration race propagates cancellation (after=" + afterRegistration + ")",
                        e.getCause() instanceof CancellationException);
            }
            check("registration race cancels call without sending (after=" + afterRegistration + ")",
                    captured.get().isCanceled() && server.requests.get() == 0);
        } finally {
            resume.countDown();
            run.cancel();
            workers.shutdownNow();
        }
    }

    private static void testSteerModelRequest(boolean delayBody) throws Exception {
        ExecutorService workers = Executors.newSingleThreadExecutor();
        RunCancellation run = new RunCancellation();
        try (DelayedServer server = new DelayedServer(200, JSON_OK, delayBody)) {
            Future<?> request = submit(workers, run, () -> {
                run.beginModel();
                try (Response response = RunCancellation.execute(new OkHttpClient.Builder().proxy(Proxy.NO_PROXY).build(),
                        new Request.Builder().url(server.url()).build())) {
                    return response.body().string();
                } finally { run.endModel(); }
            });
            server.awaitRequest();
            run.requestSteer();
            try { request.get(2, TimeUnit.SECONDS); throw new AssertionError("Model request was not steered"); }
            catch (ExecutionException error) {
                check("steer interrupts actual model HTTP (body=" + delayBody + ")",
                        error.getCause() instanceof RunCancellation.SteeredException);
            }
            check("steer does not cancel run", !run.isCancelled() && run.hasSteer());
            run.check();
            run.acknowledgeSteer();
            run.checkSteer();
        } finally { run.cancel(); workers.shutdownNow(); }
    }

    private static void testSteerPreservesTool() throws Exception {
        ExecutorService workers = Executors.newSingleThreadExecutor();
        RunCancellation run = new RunCancellation();
        Process tool = child();
        try (DelayedServer server = new DelayedServer(200, JSON_OK, true)) {
            run.register(tool);
            Future<?> request = submit(workers, run, () -> {
                try (Response response = RunCancellation.executeWrite(new OkHttpClient.Builder().proxy(Proxy.NO_PROXY).build(),
                        new Request.Builder().url(server.url()).build())) { return response.body().string(); }
            });
            server.awaitRequest(); run.requestSteer();
            check("steer preserves active tool HTTP and process", !request.isDone() && tool.isAlive() && !run.isCancelled());
            server.release.countDown();
            check("tool response completes after steer", JSON_OK.equals(request.get(2, TimeUnit.SECONDS)));
            check("tool receipt is confirmed despite pending steer", !run.hasUnconfirmedWrite());
        } finally { run.cancel(); tool.destroyForcibly(); workers.shutdownNow(); }
    }

    private static void testSteerBeforeModelRegistration() throws Exception {
        ExecutorService workers = Executors.newSingleThreadExecutor();
        CountDownLatch created = new CountDownLatch(1), resume = new CountDownLatch(1);
        RunCancellation run = new RunCancellation();
        AtomicReference<Call> captured = new AtomicReference<>();
        OkHttpClient client = new OkHttpClient() {
            @Override public Call newCall(Request request) {
                Call call = super.newCall(request); captured.set(call); created.countDown();
                try { await(resume); } catch (InterruptedException error) { throw new AssertionError(error); }
                return call;
            }
        };
        try (DelayedServer server = new DelayedServer(200, JSON_OK, false)) {
            Future<?> request = submit(workers, run, () -> {
                run.beginModel();
                try { return RunCancellation.execute(client, new Request.Builder().url(server.url()).build()); }
                finally { run.endModel(); }
            });
            await(created); run.requestSteer(); resume.countDown();
            try { request.get(2, TimeUnit.SECONDS); throw new AssertionError("Late model call ran"); }
            catch (ExecutionException error) { check("steer registration race propagates", error.getCause() instanceof RunCancellation.SteeredException); }
            check("late model call cancelled without transmission", captured.get().isCanceled() && server.requests.get() == 0);
        } finally { resume.countDown(); run.cancel(); workers.shutdownNow(); }
    }

    private static void testNoContext() throws Exception {
        try (DelayedServer server = new DelayedServer(200, JSON_OK, false)) {
            server.release.countDown();
            check("no context before normal HTTP", RunCancellation.current() == null);
            try (Response response = RunCancellation.execute(new OkHttpClient(), new Request.Builder().url(server.url()).build())) {
                check("wrapper without context reads original response", JSON_OK.equals(response.body().string()));
            }
            check("client without context works", "ok".equals(new DocSysClient(server.url()).getReposList().get("status")));
        }
    }

    private static void testWriteReceiptTracking() throws Exception {
        OkHttpClient client = new OkHttpClient.Builder().proxy(Proxy.NO_PROXY).build();
        for (int status : new int[]{200, 500}) {
            try (DelayedServer server = new DelayedServer(status, JSON_OK, false)) {
                server.release.countDown();
                RunCancellation run = new RunCancellation();
                run.bind();
                try (Response response = RunCancellation.executeWrite(client, new Request.Builder().url(server.url()).build())) {
                    check("write awaits body receipt (HTTP " + status + ")", run.hasUnconfirmedWrite());
                    check("write response read fully", JSON_OK.equals(response.body().string()));
                    check("complete HTTP receipt clears uncertainty, not business success", !run.hasUnconfirmedWrite());
                    run.cancel();
                    check("later cancellation does not change a received write", !run.hasUnconfirmedWrite());
                } finally {
                    run.unbind();
                }
            }
        }
        try (DelayedServer server = new DelayedServer(200, JSON_OK, true)) {
            RunCancellation run = new RunCancellation();
            run.bind();
            try (Response response = RunCancellation.executeWrite(client, new Request.Builder().url(server.url()).build())) {
                response.close();
                run.unbind();
                check("early close and unbind preserve missing write receipt", run.hasUnconfirmedWrite());
            } finally {
                run.unbind();
            }
        }
        try (DelayedServer server = new DelayedServer(200, JSON_OK, false)) {
            server.release.countDown();
            RunCancellation run = new RunCancellation();
            run.bind();
            try (Response unread = RunCancellation.executeWrite(client, new Request.Builder().url(server.url()).build())) {
                unread.close();
                try (Response confirmed = RunCancellation.executeWrite(client, new Request.Builder().url(server.url()).build())) {
                    confirmed.body().string();
                }
                check("later write receipt cannot clear an earlier missing receipt", run.hasUnconfirmedWrite());
            } finally {
                run.unbind();
            }
        }
        try (DelayedServer server = new DelayedServer(200, JSON_OK, false)) {
            RunCancellation run = new RunCancellation();
            OkHttpClient beforeNetwork = client.newBuilder().addInterceptor(chain -> {
                run.cancel();
                RunCancellation.checkCurrent();
                return chain.proceed(chain.request());
            }).build();
            run.bind();
            try {
                expectCancellation("cancel before network transmission", () ->
                        RunCancellation.executeWrite(beforeNetwork, new Request.Builder().url(server.url()).build()));
                check("no transmission means no write uncertainty", !run.hasUnconfirmedWrite() && server.requests.get() == 0);
            } finally {
                run.unbind();
            }
        }
        try (DelayedServer server = new DelayedServer(200, JSON_OK, false)) {
            server.release.countDown();
            RunCancellation run = new RunCancellation();
            OkHttpClient cancelOnReceipt = client.newBuilder().eventListener(new EventListener() {
                @Override public void responseBodyEnd(Call call, long byteCount) { run.cancel(); }
            }).build();
            run.bind();
            try (Response response = RunCancellation.executeWrite(cancelOnReceipt,
                    new Request.Builder().url(server.url()).build())) {
                expectCancellation("cancel at receipt completion propagates", () -> response.body().string());
                check("cancel before receipt is delivered stays unconfirmed", run.hasUnconfirmedWrite());
            } finally {
                run.unbind();
            }
        }
    }

    /** Holds response headers or the body until the test releases them. */
    public static final class DelayedServer implements AutoCloseable {
        public final AtomicInteger requests = new AtomicInteger();
        public final CountDownLatch release = new CountDownLatch(1);
        private final BlockingQueue<String> arrivals = new LinkedBlockingQueue<>();
        private final ExecutorService handlers = Executors.newCachedThreadPool();
        private final HttpServer server;

        public DelayedServer(int status, String body, boolean delayBody) throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.setExecutor(handlers);
            server.createContext("/", exchange -> serve(exchange, status, body, delayBody));
            server.start();
        }

        public String url() { return "http://127.0.0.1:" + server.getAddress().getPort(); }

        public void awaitRequest() throws InterruptedException {
            if (arrivals.poll(5, TimeUnit.SECONDS) == null) throw new AssertionError("Server received no request");
        }

        private void serve(HttpExchange exchange, int status, String body, boolean delayBody) throws IOException {
            try {
                byte[] buffer = new byte[1024];
                while (exchange.getRequestBody().read(buffer) != -1) { }
                requests.incrementAndGet();
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                if (delayBody) {
                    exchange.sendResponseHeaders(status, 0);
                    OutputStream out = exchange.getResponseBody();
                    // Send a complete first SSE event, or one byte of an ordinary body.
                    int prefix = body.startsWith("data: ") ? body.indexOf("\n\n") + 2 : 1;
                    out.write(bytes, 0, prefix);
                    out.flush();
                    arrivals.add(exchange.getRequestURI().toString());
                    if (!release.await(10, TimeUnit.SECONDS)) return;
                    out.write(bytes, prefix, bytes.length - prefix);
                } else {
                    arrivals.add(exchange.getRequestURI().toString());
                    if (!release.await(10, TimeUnit.SECONDS)) return;
                    exchange.sendResponseHeaders(status, bytes.length);
                    exchange.getResponseBody().write(bytes);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (IOException e) {
                // A cancelled HTTP call closes its socket while the server is still writing.
                if (release.getCount() != 0) throw e;
            } finally {
                exchange.close();
            }
        }

        @Override public void close() {
            release.countDown();
            server.stop(0);
            handlers.shutdownNow();
        }
    }
}
