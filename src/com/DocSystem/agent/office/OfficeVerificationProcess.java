package com.DocSystem.agent.office;

import com.DocSystem.agent.run.RunCancellation;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.alibaba.fastjson.serializer.SerializerFeature;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Arrays;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/** Bounds parser memory independently of Tomcat and preserves the original snapshot. */
final class OfficeVerificationProcess {
    static final Semaphore CAPACITY = new Semaphore(1, true);
    private static final long TIMEOUT_MILLIS = 60000;
    private static final int MAX_RESULT_BYTES = 4 * 1024 * 1024;
    private static final int MAX_OBSERVATION_BYTES = 16 * 1024 * 1024;

    private OfficeVerificationProcess() { }

    static boolean acquireCapacity(long timeoutMillis) {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        try {
            do {
                RunCancellation.checkCurrent();
                long remaining = Math.max(0, deadline - System.nanoTime());
                if (CAPACITY.tryAcquire(Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(100)), TimeUnit.NANOSECONDS)) {
                    try {
                        RunCancellation.checkCurrent();
                        if (Thread.currentThread().isInterrupted())
                            throw new CancellationException("文档核验等待已停止，已完成的编辑保留");
                        return true;
                    } catch (CancellationException cancelled) {
                        CAPACITY.release();
                        throw cancelled;
                    }
                }
                RunCancellation.checkCurrent();
            } while (System.nanoTime() < deadline);
            return false;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new CancellationException("文档核验等待已停止，已完成的编辑保留");
        }
    }

    static final class Failure extends IOException {
        final String code;
        Failure(String code, String message) { super(message); this.code = code; }
    }

    static JSONObject verify(String format, JSONObject observation, byte[] snapshot) throws Exception {
        return verify(format, observation, snapshot, null);
    }

    static JSONObject verify(String format, JSONObject observation, byte[] snapshot, JSONArray edits) throws Exception {
        if (edits != null) {
            observation = new JSONObject(new java.util.LinkedHashMap<>(observation));
            observation.put("roundEdits", edits);
        }
        Path classes = Paths.get(OfficeVerificationProcess.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        Path runtime = classes.getParent().resolve("office-verifier");
        if (!Files.isRegularFile(runtime.resolve("classes/com/DocSystem/agent/office/OfficeVerificationWorker.class")))
            throw new Failure("VERIFIER_UNAVAILABLE", "独立文档核验运行时尚未安装");
        String classpath = runtime.resolve("classes") + File.pathSeparator + runtime.resolve("lib/*");
        String java = Paths.get(System.getProperty("java.home"), "bin", "java").toString();
        return run(new ProcessBuilder(java, "-Xmx512m", "-XX:MaxMetaspaceSize=128m",
                "-XX:MaxDirectMemorySize=64m", "-Djava.awt.headless=true", "-Dfile.encoding=UTF-8",
                "-cp", classpath, OfficeVerificationWorker.class.getName()), format, observation, snapshot, TIMEOUT_MILLIS);
    }

    static JSONObject run(ProcessBuilder builder, String format, JSONObject observation, byte[] snapshot, long timeoutMillis) throws Exception {
        RunCancellation.checkCurrent();
        if (snapshot.length > 64 * 1024 * 1024)
            throw new Failure("SNAPSHOT_TOO_LARGE", "文档快照超过 64 MiB 核验上限");
        byte[] observed = JSON.toJSONBytes(observation, SerializerFeature.WriteMapNullValue);
        if (observed.length > MAX_OBSERVATION_BYTES)
            throw new Failure("OBSERVATION_TOO_LARGE", "文档观察数据超过 16 MiB 核验上限");
        Path directory = Files.createTempDirectory("docsys-office-verify-");
        Process child = null;
        RunCancellation cancellation = RunCancellation.current();
        try {
            if (directory.getFileSystem().supportedFileAttributeViews().contains("posix"))
                Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString("rwx------"));
            Path input = directory.resolve("observation.json"), source = directory.resolve("snapshot." + format);
            Path result = directory.resolve("result.json"), log = directory.resolve("worker.log");
            Files.write(input, observed); Files.write(source, snapshot);
            builder.command().addAll(Arrays.asList(format, input.toString(), source.toString(), result.toString()));
            for (String key : Arrays.asList("JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS", "JDK_JAVA_OPTIONS", "CLASSPATH"))
                builder.environment().remove(key);
            builder.directory(directory.toFile()).redirectErrorStream(true).redirectOutput(log.toFile());
            child = builder.start();
            if (cancellation != null) cancellation.register(child);
            long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
            while (!child.waitFor(100, TimeUnit.MILLISECONDS)) {
                RunCancellation.checkCurrent();
                if (System.nanoTime() >= deadline)
                    throw new Failure("VERIFICATION_TIMEOUT", "独立文档核验超过时间上限；已完成的编辑保留");
                if (Files.size(log) > 65536 || Files.exists(result) && Files.size(result) > MAX_RESULT_BYTES)
                    throw new Failure("VERIFIER_OUTPUT_LIMIT", "独立文档核验输出超过上限；未取得核验结论");
            }
            RunCancellation.checkCurrent();
            if (child.exitValue() == 73)
                throw new Failure("VERIFICATION_MEMORY_LIMIT", "独立文档核验超过 512 MiB 堆内存上限；已完成的编辑保留");
            if (child.exitValue() != 0)
                throw new Failure("VERIFIER_PROCESS_FAILED", "独立文档核验进程异常退出；已完成的编辑保留");
            if (!Files.isRegularFile(result) || Files.size(result) > MAX_RESULT_BYTES)
                throw new Failure("VERIFIER_INVALID_RESULT", "独立文档核验没有返回有效结果");
            JSONObject reply = JSON.parseObject(new String(Files.readAllBytes(result), StandardCharsets.UTF_8));
            if (reply == null || !reply.getBooleanValue("success"))
                throw new Failure(reply != null && "VERIFIER_RUNTIME_INVALID".equals(reply.getString("code"))
                        ? "VERIFIER_RUNTIME_INVALID" : "SNAPSHOT_PARSE_FAILED", "文档快照解析失败；未取得核验结论");
            JSONObject verification = reply.getJSONObject("verification");
            if (verification == null || !Arrays.asList("VERIFIED", "MISMATCH", "INCOMPLETE").contains(verification.getString("status")))
                throw new Failure("VERIFIER_INVALID_RESULT", "独立文档核验没有返回有效结论");
            return verification;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new CancellationException("文档核验已停止，已完成的编辑保留");
        } finally {
            if (child != null) {
                if (child.isAlive()) child.destroyForcibly();
                if (cancellation != null) cancellation.unregister(child);
                boolean interrupted = Thread.interrupted();
                try { child.waitFor(5, TimeUnit.SECONDS); }
                catch (InterruptedException stop) { interrupted = true; }
                finally { if (interrupted) Thread.currentThread().interrupt(); }
            }
            try (java.nio.file.DirectoryStream<Path> files = Files.newDirectoryStream(directory)) {
                for (Path file : files) Files.deleteIfExists(file);
            }
            Files.deleteIfExists(directory);
        }
    }
}
