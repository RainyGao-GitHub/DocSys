package com.DocSystem.agent.office;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

public class TestOfficeSnapshotConversion {
    public static void main(String[] args) throws Exception {
        failure("memory", "OFFICE_CONVERSION_MEMORY_LIMIT");
        failure("crash", "OFFICE_CONVERSION_PROCESS_FAILED");
        failure("missing", "OFFICE_CONVERSION_INVALID_OUTPUT");
        failure("sleep", "OFFICE_CONVERSION_TIMEOUT");
        cancellation();
        Path temporary = Files.createTempDirectory("snapshot-success-");
        try {
            OfficeSnapshotConversion.run(builder("success", temporary), temporary, temporary.resolve("snapshot.pptx"), 5000);
            require(Files.size(temporary.resolve("snapshot.pptx")) == 3, "Successful worker output preserved");
        } finally { clean(temporary); }
        String cp = OfficeSnapshotConversion.classpath();
        Path engine = Paths.get(com.DocSystem.websocket.office.FileConverter.FileConverter.class
                .getProtectionDomain().getCodeSource().getLocation().toURI());
        require(cp.contains(engine.getParent().resolve("*").toString()), "Engine CodeSource supplies legacy dependencies");
        if (args.length == 3) realCopy(Paths.get(args[0]), args[1], args[2]);
        System.out.println("TestOfficeSnapshotConversion: exit, timeout, interruption, cleanup, success and classpath passed");
    }

    private static ProcessBuilder builder(String mode, Path temporary) throws Exception {
        Path classes = Paths.get(TestOfficeSnapshotConversion.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        ProcessBuilder builder = new ProcessBuilder(OfficeSnapshotConversion.javaCommand(), "-Xmx32m", "-cp", classes.toString(),
                FaultWorker.class.getName(), mode, temporary.toString());
        builder.environment().put("JAVA_TOOL_OPTIONS", "invalid_private_option");
        return builder;
    }

    private static void failure(String mode, String code) throws Exception {
        Path temporary = Files.createTempDirectory("snapshot-failure-");
        try {
            try {
                OfficeSnapshotConversion.run(builder(mode, temporary), temporary, temporary.resolve("snapshot.pptx"),
                        "sleep".equals(mode) ? 500 : 5000);
                throw new AssertionError("Expected " + code);
            } catch (OfficeSnapshotConversion.Failure e) {
                require(code.equals(e.code), "Expected " + code + ", received " + e.code);
                require(!e.getMessage().contains(temporary.toString()), "No private paths in failure message");
            }
            Thread.sleep(700);
            require(!Files.exists(temporary.resolve("escaped")), "Timed out worker must be killed before returning");
        } finally { clean(temporary); }
    }

    private static void cancellation() throws Exception {
        Path temporary = Files.createTempDirectory("snapshot-cancel-");
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread thread = new Thread(() -> {
            try {
                OfficeSnapshotConversion.run(builder("sleep", temporary), temporary, temporary.resolve("snapshot.pptx"), 10000);
                failure.set(new AssertionError("Interruption must fail conversion"));
            } catch (OfficeSnapshotConversion.Failure e) {
                if (!"OFFICE_CONVERSION_CANCELLED".equals(e.code) || !Thread.currentThread().isInterrupted()) failure.set(e);
            } catch (Throwable e) { failure.set(e); }
        });
        try {
            thread.start();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (!Files.exists(temporary.resolve("started")) && thread.isAlive() && System.nanoTime() < deadline) Thread.sleep(10);
            require(Files.exists(temporary.resolve("started")), "Worker starts before interruption");
            thread.interrupt(); thread.join(5000);
            require(!thread.isAlive() && failure.get() == null, "Cancellation returns promptly with interrupt preserved: " + failure.get());
            Thread.sleep(700);
            require(!Files.exists(temporary.resolve("escaped")), "Cancelled worker cannot keep writing");
        } finally { thread.interrupt(); thread.join(5000); clean(temporary); }
    }

    // Optional manual acceptance always copies the historical fixture; the engine never sees its source path.
    private static void realCopy(Path source, String format, String editor) throws Exception {
        Path temporary = Files.createTempDirectory("snapshot-real-copy-");
        java.util.Map<Path, byte[]> hashes = new java.util.HashMap<>();
        try {
            try (java.util.stream.Stream<Path> paths = Files.walk(source.resolve("data"))) {
                for (Path file : (Iterable<Path>) paths::iterator) {
                    Path target = temporary.resolve(source.relativize(file));
                    if (Files.isDirectory(file)) Files.createDirectories(target);
                    else {
                        hashes.put(file, java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));
                        Files.copy(file, target);
                    }
                }
            }
            int from, to;
            switch (format) {
                case "pptx": from = 8195; to = 129; break;
                case "docx": from = 8193; to = 65; break;
                case "xlsx": from = 8194; to = 257; break;
                default: throw new IllegalArgumentException(format);
            }
            long start = System.nanoTime();
            OfficeSnapshotConversion.convert("snapshot-test", temporary, format, from, to, editor);
            try (java.util.zip.ZipFile zip = new java.util.zip.ZipFile(temporary.resolve("snapshot." + format).toFile())) {
                require(zip.getEntry("[Content_Types].xml") != null, "Real snapshot is OOXML");
                String part = "pptx".equals(format) ? "ppt/presentation.xml" : "xlsx".equals(format) ? "xl/workbook.xml" : "word/document.xml";
                require(zip.getEntry(part) != null, "Real snapshot contains its document part");
            }
            for (java.util.Map.Entry<Path, byte[]> hash : hashes.entrySet())
                require(Arrays.equals(hash.getValue(), java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(hash.getKey()))),
                        "Historical input unchanged");
            System.out.println("Real fixed-engine " + format + " conversion passed: bytes=" + Files.size(temporary.resolve("snapshot." + format))
                    + ", elapsedMs=" + TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) + ", heap=512m, inputsUnchanged=true");
        } finally { clean(temporary); }
    }

    private static void clean(Path root) throws Exception {
        try (java.util.stream.Stream<Path> paths = Files.walk(root)) {
            for (Path path : (Iterable<Path>) paths.sorted(java.util.Comparator.reverseOrder())::iterator) Files.delete(path);
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    public static class FaultWorker {
        public static void main(String[] args) throws Exception {
            Path directory = Paths.get(args[1]);
            switch (args[0]) {
                case "memory": Runtime.getRuntime().halt(73); break;
                case "crash": Runtime.getRuntime().halt(23); break;
                case "sleep":
                    Files.write(directory.resolve("started"), new byte[]{1});
                    Thread.sleep(1100);
                    Files.write(directory.resolve("escaped"), new byte[]{1});
                    Thread.sleep(10000); break;
                case "success": Files.write(directory.resolve("snapshot.pptx"), new byte[]{1, 2, 3}); break;
                default: break;
            }
        }
    }
}
