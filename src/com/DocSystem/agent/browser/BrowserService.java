package com.DocSystem.agent.browser;

import com.DocSystem.agent.run.RunCancellation;
import com.DocSystem.agent.session.SessionEntity;
import com.DocSystem.agent.session.SessionService;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Comparator;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Stream;
import javax.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** One isolated browser worker per authenticated user and chat. */
@Service
public class BrowserService {
    private static final int MAX_PNG_BYTES = 10 * 1024 * 1024;
    private static final long IDLE_TIMEOUT_NANOS = TimeUnit.MINUTES.toNanos(30);
    private static final long ARTIFACT_RETENTION_MILLIS = TimeUnit.DAYS.toMillis(7);
    private final SessionService sessions;
    private final Path runtime;
    private final Path artifacts;
    private final Map<String, Worker> workers = new ConcurrentHashMap<>();

    @Autowired
    public BrowserService(SessionService sessions,
            @Value("${docsys.browser.runtime:}") String runtimePath,
            @Value("${docsys.browser.artifacts:}") String artifactPath) {
        this.sessions = sessions;
        this.runtime = runtimePath.trim().isEmpty() ? null : Paths.get(runtimePath).toAbsolutePath().normalize();
        this.artifacts = artifactPath.trim().isEmpty()
                ? (runtime == null ? null : runtime.resolve("artifacts"))
                : Paths.get(artifactPath).toAbsolutePath().normalize();
    }

    /** Filesystem-only readiness; does not launch Node/Chromium or disclose paths. */
    public JSONObject readiness() {
        boolean ready = false;
        String reason;
        if (runtime == null) {
            reason = "未配置浏览器运行环境";
        } else if (!Files.isRegularFile(runtime.resolve("bin/node"))
                || !Files.isExecutable(runtime.resolve("bin/node"))) {
            reason = "Node 可执行文件缺失或不可执行";
        } else if (!Files.isRegularFile(runtime.resolve("worker.mjs"))) {
            reason = "浏览器 worker 文件缺失";
        } else if (!Files.isRegularFile(runtime.resolve("node_modules/playwright-core/package.json"))) {
            reason = "Playwright 依赖未安装";
        } else {
            reason = "Chromium 可执行文件缺失或不可执行";
            try {
                JSONObject manifest = JSON.parseObject(new String(Files.readAllBytes(
                        runtime.resolve("node_modules/playwright-core/browsers.json")), StandardCharsets.UTF_8));
                JSONArray browsers = manifest == null ? null : manifest.getJSONArray("browsers");
                String revision = null;
                for (int i = 0; browsers != null && i < browsers.size(); i++) {
                    JSONObject browser = browsers.getJSONObject(i);
                    if (browser != null && "chromium-headless-shell".equals(browser.getString("name"))) {
                        revision = browser.getString("revision");
                    }
                }
                if (revision == null || !revision.matches("[0-9]+")) {
                    reason = "Playwright 浏览器清单无效";
                } else {
                    Path directory = runtime.resolve("browsers/chromium_headless_shell-" + revision);
                    if (Files.isDirectory(directory)) {
                        try (Stream<Path> files = Files.walk(directory, 2)) {
                            ready = files.anyMatch(file ->
                                    ("chrome-headless-shell".equals(file.getFileName().toString())
                                            || "chrome-headless-shell.exe".equals(file.getFileName().toString()))
                                    && Files.isRegularFile(file) && Files.isExecutable(file));
                        }
                    }
                }
            } catch (IOException | com.alibaba.fastjson.JSONException e) {
                reason = "Playwright 浏览器清单或文件无法读取";
            }
            if (ready) reason = "浏览器运行文件已就绪；未执行启动检查";
        }
        JSONObject result = new JSONObject(true);
        result.put("ready", ready);
        result.put("reason", reason);
        return result;
    }

    public JSONObject execute(String username, String chatSessionId, String action, JSONObject params) throws Exception {
        requireOwner(username, chatSessionId);
        RunCancellation.checkCurrent();
        String key = ownerKey(username, chatSessionId);
        if ("close".equals(action)) {
            cancel(username, chatSessionId);
            JSONObject result = new JSONObject();
            result.put("closed", true);
            return result;
        }
        Worker worker;
        synchronized (workers) {
            worker = workers.get(key);
            if (worker != null && !worker.process.isAlive()) {
                workers.remove(key);
                worker.stop();
                worker = null;
            }
            if (worker == null) {
                if (!"open".equals(action)) throw new IllegalStateException("浏览器未打开，请先调用 browser_open");
                if (runtime == null || !Files.isExecutable(runtime.resolve("bin/node"))
                        || !Files.isRegularFile(runtime.resolve("worker.mjs"))
                        || !Files.isDirectory(runtime.resolve("node_modules/playwright-core"))
                        || !Files.isDirectory(runtime.resolve("browsers"))) {
                    throw new IllegalStateException("浏览器运行环境未安装，请由管理员运行安装脚本；请求不会自动下载依赖");
                }
                ProcessBuilder builder = new ProcessBuilder(runtime.resolve("bin/node").toString(),
                        runtime.resolve("worker.mjs").toString());
                builder.directory(runtime.toFile());
                // Do not pass DocSys credentials, NODE_OPTIONS, profile paths or proxy secrets.
                Map<String, String> environment = builder.environment();
                environment.clear();
                environment.put("PATH", runtime.resolve("bin") + java.io.File.pathSeparator + "/usr/bin:/bin");
                environment.put("PLAYWRIGHT_BROWSERS_PATH", runtime.resolve("browsers").toString());
                worker = new Worker(builder.start());
                workers.put(key, worker);
            }
        }
        try {
            JSONObject result = worker.call(action, params);
            if ("screenshot".equals(action)) {
                byte[] png = Base64.getDecoder().decode(result.getString("png"));
                if (png.length < 24 || png.length > MAX_PNG_BYTES || png[0] != (byte) 137
                        || png[1] != 80 || png[2] != 78 || png[3] != 71) {
                    throw new IOException("浏览器未返回有效 PNG");
                }
                requireOwner(username, chatSessionId);
                String id = UUID.randomUUID().toString();
                synchronized (this) {
                    Path directory = artifacts.resolve(key);
                    if (Files.isSymbolicLink(artifacts) || Files.isSymbolicLink(directory)) {
                        throw new IOException("截图目录不能是符号链接");
                    }
                    Files.createDirectories(directory);
                    if (Files.getFileStore(directory).supportsFileAttributeView("posix")) {
                        Files.setPosixFilePermissions(artifacts, PosixFilePermissions.fromString("rwx------"));
                        Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString("rwx------"));
                    }
                    Path target = directory.resolve(id + ".png");
                    long createdAt = System.currentTimeMillis();
                    if (Files.getFileStore(directory).supportsFileAttributeView("posix")) {
                        Files.createFile(target, PosixFilePermissions.asFileAttribute(
                                PosixFilePermissions.fromString("rw-------")));
                    } else {
                        Files.createFile(target);
                    }
                    Files.write(target, png, StandardOpenOption.WRITE);
                    // PNGs are immutable; mtime records creation and reads never extend retention.
                    Files.setLastModifiedTime(target, FileTime.fromMillis(createdAt));
                }
                result.remove("png");
                result.put("artifactId", id);
                result.put("mime", "image/png");
                result.put("bytes", png.length);
            }
            return result;
        } catch (InterruptedException e) {
            workers.remove(key, worker);
            worker.stop();
            Thread.currentThread().interrupt();
            throw new CancellationException("浏览器操作已停止；已发送的网页操作不会撤销，请核对页面状态");
        } catch (CancellationException e) {
            workers.remove(key, worker);
            worker.stop();
            throw e;
        } catch (IOException e) {
            workers.remove(key, worker);
            worker.stop();
            throw new IOException("浏览器连接已中断；没有自动重试，请核对已执行操作的结果", e);
        }
    }

    public void cancel(String username, String chatSessionId) {
        requireOwner(username, chatSessionId);
        Worker worker;
        synchronized (workers) {
            worker = workers.remove(ownerKey(username, chatSessionId));
        }
        if (worker != null) worker.stop();
    }

    /** Call after cancel and before deleting the chat record. */
    public synchronized void purgeArtifacts(String username, String chatSessionId) throws IOException {
        requireOwner(username, chatSessionId);
        if (artifacts == null || !Files.exists(artifacts, LinkOption.NOFOLLOW_LINKS)) return;
        Path directory = artifacts.resolve(ownerKey(username, chatSessionId));
        if (Files.isSymbolicLink(artifacts) || Files.isSymbolicLink(directory)) {
            throw new IOException("截图目录不能是符号链接");
        }
        if (!Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) return;
        try (Stream<Path> files = Files.walk(directory)) {
            for (Path file : (Iterable<Path>) files.sorted(Comparator.reverseOrder())::iterator) {
                Files.deleteIfExists(file);
            }
        }
    }

    @Scheduled(fixedDelay = 3600000)
    public synchronized int sweepExpiredArtifacts() throws IOException {
        if (artifacts == null || !Files.isDirectory(artifacts, LinkOption.NOFOLLOW_LINKS)) return 0;
        long cutoff = System.currentTimeMillis() - ARTIFACT_RETENTION_MILLIS;
        int removed = 0;
        try (java.nio.file.DirectoryStream<Path> directories = Files.newDirectoryStream(artifacts)) {
            for (Path directory : directories) {
                if (!directory.getFileName().toString().matches("[0-9a-f]{64}")
                        || !Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) continue;
                try (java.nio.file.DirectoryStream<Path> files = Files.newDirectoryStream(directory)) {
                    for (Path file : files) {
                        if (file.getFileName().toString().matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\.png")
                                && Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
                                && Files.getLastModifiedTime(file, LinkOption.NOFOLLOW_LINKS).toMillis() <= cutoff
                                && Files.deleteIfExists(file)) removed++;
                    }
                }
                try {
                    Files.deleteIfExists(directory);
                } catch (DirectoryNotEmptyException retained) {
                    // Keep directories containing younger artifacts.
                }
            }
        }
        return removed;
    }

    public synchronized byte[] readArtifact(String username, String chatSessionId, String artifactId) throws IOException {
        requireOwner(username, chatSessionId);
        if (artifacts == null || artifactId == null
                || !artifactId.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")) {
            throw new java.io.FileNotFoundException("截图不存在");
        }
        Path directory = artifacts.resolve(ownerKey(username, chatSessionId));
        Path file = directory.resolve(artifactId + ".png");
        if (Files.isSymbolicLink(artifacts) || Files.isSymbolicLink(directory)
                || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
                || Files.size(file) > MAX_PNG_BYTES) {
            throw new java.io.FileNotFoundException("截图不存在");
        }
        return Files.readAllBytes(file);
    }

    private void requireOwner(String username, String chatSessionId) {
        if (username == null || username.isEmpty() || chatSessionId == null || chatSessionId.isEmpty()) {
            throw new SecurityException("浏览器操作需要已登录用户和明确的聊天会话");
        }
        SessionEntity session = sessions.findBySessionId(chatSessionId);
        if (session == null || !username.equals(session.getUsername())) {
            throw new SecurityException("聊天不存在或不属于当前用户");
        }
    }

    private static String ownerKey(String username, String chatSessionId) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(
                    (username.length() + ":" + username + chatSessionId).getBytes(StandardCharsets.UTF_8));
            StringBuilder key = new StringBuilder();
            for (byte b : digest) key.append(String.format("%02x", b & 255));
            return key.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    @Scheduled(fixedDelay = 60000)
    public void removeExitedWorkers() {
        for (Map.Entry<String, Worker> entry : workers.entrySet()) {
            Worker worker = entry.getValue();
            if (!worker.lock.tryLock()) continue;
            try {
                boolean exited = !worker.process.isAlive();
                boolean idle = !worker.lock.hasQueuedThreads()
                        && System.nanoTime() - worker.lastUsedNanos >= IDLE_TIMEOUT_NANOS;
                if ((exited || idle) && workers.remove(entry.getKey(), worker)) worker.stop();
            } finally {
                worker.lock.unlock();
            }
        }
    }

    @PreDestroy
    public void shutdown() {
        for (Worker worker : workers.values()) worker.stop();
        workers.clear();
    }

    private static final class Worker {
        final Process process;
        final BufferedWriter input;
        final BlockingQueue<String> replies = new LinkedBlockingQueue<>(2);
        final ReentrantLock lock = new ReentrantLock();
        final AtomicBoolean stopped = new AtomicBoolean();
        long lastUsedNanos = System.nanoTime();
        long sequence;

        Worker(Process process) {
            this.process = process;
            input = new BufferedWriter(new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8));
            Thread reader = new Thread(() -> {
                try (BufferedReader output = new BufferedReader(
                        new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = output.readLine()) != null) {
                        if (line.length() > 15 * 1024 * 1024 || !replies.offer(line)) break;
                    }
                } catch (IOException ignored) {
                    // The calling operation reports a closed worker.
                } finally {
                    replies.offer("");
                }
            }, "docsys-browser-output");
            reader.setDaemon(true);
            reader.start();
            Thread errors = new Thread(() -> {
                try (java.io.InputStream stream = process.getErrorStream()) {
                    byte[] buffer = new byte[4096];
                    while (stream.read(buffer) != -1) { /* Never log page content or form values. */ }
                } catch (IOException ignored) { /* Process shutdown closes the stream. */ }
            }, "docsys-browser-errors");
            errors.setDaemon(true);
            errors.start();
        }

        JSONObject call(String action, JSONObject params) throws Exception {
            lock.lockInterruptibly();
            try {
                lastUsedNanos = System.nanoTime();
                RunCancellation.checkCurrent();
                JSONObject request = new JSONObject();
                request.put("id", ++sequence);
                request.put("action", action);
                request.put("params", params);
                input.write(request.toJSONString());
                input.newLine();
                input.flush();
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(25);
                while (System.nanoTime() < deadline) {
                    RunCancellation.checkCurrent();
                    String line = replies.poll(100, TimeUnit.MILLISECONDS);
                    if (line == null) {
                        if (!process.isAlive()) throw new IOException("Worker exited");
                        continue;
                    }
                    if (line.isEmpty()) throw new IOException("Worker output closed");
                    JSONObject reply = JSON.parseObject(line);
                    if (reply.getLongValue("id") != sequence) throw new IOException("Worker reply mismatch");
                    if (!reply.getBooleanValue("success")) {
                        throw new IllegalStateException("浏览器操作失败（" + reply.getString("code")
                                + "）；没有自动重试，交互结果请读取页面核对");
                    }
                    return reply.getJSONObject("data");
                }
                throw new IOException("Worker response timed out");
            } finally {
                lastUsedNanos = System.nanoTime();
                lock.unlock();
            }
        }

        void stop() {
            if (!stopped.compareAndSet(false, true)) return;
            process.destroy();
            boolean interrupted = Thread.interrupted();
            try {
                if (!process.waitFor(5, TimeUnit.SECONDS)) process.destroyForcibly();
            } catch (InterruptedException e) {
                interrupted = true;
                process.destroyForcibly();
            } finally {
                if (interrupted) Thread.currentThread().interrupt();
            }
        }
    }
}
