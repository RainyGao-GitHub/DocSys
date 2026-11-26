package com.DocSystem.agent.browser;

import com.DocSystem.agent.session.SessionEntity;
import com.DocSystem.agent.session.SessionService;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Stream;

/** Offline lifecycle tests: no Node, browser binary or real subprocess is used. */
public class TestBrowserLifecycle {
    private static int checks;

    public static void main(String[] args) throws Exception {
        testWorkers();
        testArtifacts();
        System.out.println("TestBrowserLifecycle: " + checks + " checks passed; no browser or subprocess launched");
    }

    @SuppressWarnings("unchecked")
    private static void testWorkers() throws Exception {
        BrowserService service = new BrowserService(null, "", "");
        Map<String, Object> workers = (Map<String, Object>) field(service, "workers");
        Class<?> type = Class.forName(BrowserService.class.getName() + "$Worker");
        Constructor<?> constructor = type.getDeclaredConstructor(Process.class);
        constructor.setAccessible(true);
        Method call = type.getDeclaredMethod("call", String.class, JSONObject.class);
        call.setAccessible(true);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        FakeProcess idle = new FakeProcess();
        FakeProcess recent = new FakeProcess();
        FakeProcess exited = new FakeProcess();
        FakeProcess busy = new FakeProcess();
        CountDownLatch unlock = new CountDownLatch(1);
        try {
            Object idleWorker = constructor.newInstance(idle);
            Object recentWorker = constructor.newInstance(recent);
            Object exitedWorker = constructor.newInstance(exited);
            Object busyWorker = constructor.newInstance(busy);
            workers.put("idle", idleWorker);
            workers.put("recent", recentWorker);
            workers.put("exited", exitedWorker);
            workers.put("busy", busyWorker);
            long beforeThirtyMinutes = System.nanoTime() - TimeUnit.MINUTES.toNanos(31);
            setLastUsed(idleWorker, beforeThirtyMinutes);
            setLastUsed(recentWorker, System.nanoTime() - TimeUnit.MINUTES.toNanos(29));
            setLastUsed(busyWorker, beforeThirtyMinutes);
            exited.destroy();

            // Hold the same lock as a real call from a different thread.
            ReentrantLock busyLock = (ReentrantLock) field(busyWorker, "lock");
            CountDownLatch locked = new CountDownLatch(1);
            Future<?> holding = executor.submit(() -> {
                busyLock.lock();
                try {
                    locked.countDown();
                    unlock.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally { busyLock.unlock(); }
            });
            check(locked.await(2, TimeUnit.SECONDS), "busy worker holds the call lock");
            long started = System.nanoTime();
            service.removeExitedWorkers();
            check(System.nanoTime() - started < TimeUnit.SECONDS.toNanos(1), "sweep never waits on a busy call lock");
            check(!idle.isAlive() && !workers.containsKey("idle"), "31-minute idle process and map entry are reclaimed");
            check(recent.isAlive() && workers.containsKey("recent"), "29-minute idle process is retained");
            check(!workers.containsKey("exited"), "exited worker entry is reclaimed");
            check(busy.isAlive() && workers.containsKey("busy"), "old timestamp never kills an in-flight action");
            unlock.countDown();
            holding.get(2, TimeUnit.SECONDS);

            busy.automaticReplies = true;
            long callStarted = System.nanoTime();
            JSONObject response = (JSONObject) call.invoke(busyWorker, "read", new JSONObject());
            long lastUsed = (Long) field(busyWorker, "lastUsedNanos");
            check(response.getBooleanValue("acknowledged"), "actual Worker.call consumes a fake reply");
            check(lastUsed >= callStarted && lastUsed <= System.nanoTime(), "call refreshes monotonic last-used time");
            service.removeExitedWorkers();
            check(busy.isAlive() && workers.containsKey("busy"), "recently completed call is retained");

            busy.automaticReplies = false;
            busy.written = new CountDownLatch(1);
            Future<?> waiting = executor.submit(() -> {
                try { call.invoke(busyWorker, "click", new JSONObject()); }
                catch (Exception e) { throw new IllegalStateException(e); }
            });
            check(busy.written.await(2, TimeUnit.SECONDS), "real Worker.call is waiting for a browser action reply");
            setLastUsed(busyWorker, beforeThirtyMinutes);
            service.removeExitedWorkers();
            check(busy.isAlive() && workers.containsKey("busy"), "waiting action is protected even with an expired timestamp");
            busy.respond();
            waiting.get(2, TimeUnit.SECONDS);
            service.removeExitedWorkers();
            check(busy.isAlive(), "completion starts a new idle interval");
            setLastUsed(busyWorker, beforeThirtyMinutes);
            service.removeExitedWorkers();
            check(!busy.isAlive() && !workers.containsKey("busy"), "finished action can be reaped after its new idle interval");
            check(recent.isAlive(), "reaping one chat preserves another chat");
            check(!service.readiness().getBooleanValue("ready"), "readiness remains filesystem-only with no runtime");
        } finally {
            unlock.countDown();
            service.shutdown();
            idle.destroy(); recent.destroy(); exited.destroy(); busy.destroy();
            executor.shutdownNow();
        }
    }

    private static void testArtifacts() throws Exception {
        Path root = Files.createTempDirectory("docsys-browser-lifecycle-");
        Path artifacts = root.resolve("artifacts");
        Map<String, SessionEntity> owned = new HashMap<>();
        owned.put("chat-a", new SessionEntity("chat-a", "alice", null));
        owned.put("chat-b", new SessionEntity("chat-b", "alice", null));
        owned.put("chat-c", new SessionEntity("chat-c", "bob", null));
        SessionService sessions = new SessionService() {
            @Override public SessionEntity findBySessionId(String id) { return owned.get(id); }
        };
        BrowserService service = new BrowserService(sessions, "", artifacts.toString());
        try {
            check(service.sweepExpiredArtifacts() == 0, "missing artifact root is a no-op");
            service.purgeArtifacts("alice", "chat-a");
            check(!Files.exists(artifacts), "purge does not create a directory");
            Path a = artifacts.resolve(ownerKey("alice", "chat-a"));
            Path b = artifacts.resolve(ownerKey("alice", "chat-b"));
            Path c = artifacts.resolve(ownerKey("bob", "chat-c"));
            long now = System.currentTimeMillis();
            Path old = png(a, now - TimeUnit.DAYS.toMillis(8));
            Path young = png(a, now - TimeUnit.DAYS.toMillis(6));
            Path otherChat = png(b, now);
            Path otherUser = png(c, now);
            Path empty = artifacts.resolve(ownerKey("alice", "orphan"));
            png(empty, now - TimeUnit.DAYS.toMillis(8));
            Path unrelated = artifacts.resolve("unrelated");
            Path unrelatedFile = png(unrelated, now - TimeUnit.DAYS.toMillis(8));
            Path extra = a.resolve("notes.txt");
            Files.write(extra, new byte[] {9});
            Files.setLastModifiedTime(extra, FileTime.fromMillis(now - TimeUnit.DAYS.toMillis(8)));
            Path outside = root.resolve("outside");
            Path outsideFile = png(outside, now - TimeUnit.DAYS.toMillis(8));
            Path linkedDirectory = artifacts.resolve(ownerKey("alice", "linked"));
            Files.createSymbolicLink(linkedDirectory, outside);
            Path linkedFile = a.resolve(UUID.randomUUID() + ".png");
            Files.createSymbolicLink(linkedFile, outsideFile);

            FileTime created = Files.getLastModifiedTime(old);
            check(service.readArtifact("alice", "chat-a", id(old)).length == 4, "owner reads an existing artifact");
            check(created.equals(Files.getLastModifiedTime(old)), "artifact read never refreshes retention timestamp");
            check(service.sweepExpiredArtifacts() == 2, "sweep removes only PNGs older than seven days");
            check(!Files.exists(old) && !Files.exists(empty), "expired PNGs and empty owned directories are removed");
            check(Files.exists(young) && Files.exists(otherChat) && Files.exists(otherUser), "younger artifacts and other owners remain");
            check(Files.exists(unrelatedFile) && Files.exists(extra), "sweeper ignores unrelated directories and files");
            check(Files.isSymbolicLink(linkedDirectory) && Files.isSymbolicLink(linkedFile) && Files.exists(outsideFile),
                    "sweeper never follows directory or file symlinks");
            check(service.sweepExpiredArtifacts() == 0, "repeated sweep is idempotent");
            try {
                service.purgeArtifacts("bob", "chat-a");
                throw new AssertionError("wrong owner purge succeeded");
            } catch (SecurityException expected) { check(Files.exists(young), "wrong owner cannot purge another chat"); }
            service.purgeArtifacts("alice", "chat-a");
            check(!Files.exists(a), "purge removes the selected chat artifact directory");
            check(Files.exists(otherChat) && Files.exists(otherUser) && Files.exists(outsideFile),
                    "purge preserves other chats, users and symlink targets");
            service.purgeArtifacts("alice", "chat-a");
            check(!Files.exists(a), "repeated purge is harmless");
            owned.remove("chat-a");
            try {
                service.purgeArtifacts("alice", "chat-a");
                throw new AssertionError("deleted chat bypassed ownership");
            } catch (SecurityException expected) { check(true, "purge requires the chat record to still authorize its owner"); }
        } finally {
            try (Stream<Path> files = Files.walk(root)) {
                for (Path path : (Iterable<Path>) files.sorted(Comparator.reverseOrder())::iterator) Files.delete(path);
            }
        }
    }

    private static Path png(Path directory, long createdAt) throws IOException {
        Files.createDirectories(directory);
        Path file = directory.resolve(UUID.randomUUID() + ".png");
        Files.write(file, new byte[] {(byte) 137, 80, 78, 71});
        Files.setLastModifiedTime(file, FileTime.fromMillis(createdAt));
        return file;
    }

    private static String id(Path file) { return file.getFileName().toString().replace(".png", ""); }

    private static String ownerKey(String user, String chat) throws Exception {
        Method method = BrowserService.class.getDeclaredMethod("ownerKey", String.class, String.class);
        method.setAccessible(true);
        return (String) method.invoke(null, user, chat);
    }

    private static Object field(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }

    private static void setLastUsed(Object worker, long nanos) throws Exception {
        Field field = worker.getClass().getDeclaredField("lastUsedNanos");
        field.setAccessible(true);
        field.setLong(worker, nanos);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        checks++;
    }

    private static final class FakeProcess extends Process {
        final PipedInputStream output = new PipedInputStream();
        final PipedOutputStream response = new PipedOutputStream(output);
        volatile boolean alive = true;
        volatile boolean automaticReplies;
        volatile CountDownLatch written = new CountDownLatch(1);
        volatile long lastId;
        final OutputStream input = new ByteArrayOutputStream() {
            @Override public void flush() throws IOException {
                String line = toString("UTF-8").trim();
                if (line.isEmpty()) return;
                reset();
                lastId = JSON.parseObject(line).getLongValue("id");
                written.countDown();
                if (automaticReplies) respond();
            }
        };

        FakeProcess() throws IOException { }

        synchronized void respond() throws IOException {
            response.write(("{\"id\":" + lastId + ",\"success\":true,\"data\":{\"acknowledged\":true}}\n")
                    .getBytes(StandardCharsets.UTF_8));
            response.flush();
        }

        @Override public OutputStream getOutputStream() { return input; }
        @Override public InputStream getInputStream() { return output; }
        @Override public InputStream getErrorStream() { return new ByteArrayInputStream(new byte[0]); }
        @Override public synchronized int waitFor() throws InterruptedException {
            while (alive) wait();
            return 0;
        }
        @Override public int exitValue() {
            if (alive) throw new IllegalThreadStateException();
            return 0;
        }
        @Override public boolean isAlive() { return alive; }
        @Override public synchronized void destroy() {
            alive = false;
            try { response.close(); } catch (IOException ignored) { }
            notifyAll();
        }
    }
}
