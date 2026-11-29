package com.DocSystem.agent.office;

import com.DocSystem.websocket.office.FileConverter.FileConverter;
import com.DocSystem.websocket.office.FileConverter.NExtractTools.InputParams;
import com.DocSystem.websocket.office.common.CommonBase;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;

/** Runs the pinned legacy converter outside the servlet heap, using frozen private inputs. */
public final class OfficeSnapshotConversion {
    static final int MEMORY_EXIT = 73;
    static final int CONVERSION_EXIT = 74;
    static final int OUTPUT_EXIT = 75;
    // HTTP snapshot conversion gets 45s; the separate local verification worker has its own 60s budget.
    static final long TIMEOUT_MILLIS = 45000;

    private OfficeSnapshotConversion() { }

    public static final class Failure extends IOException {
        public final String code;
        Failure(String code, String message) { super(message); this.code = code; }
    }

    public static void convert(String key, Path temporary, String format, int from, int to, String officeEditorPath)
            throws Failure {
        try {
            ProcessBuilder builder = new ProcessBuilder(javaCommand(), "-Xmx512m", "-XX:MaxMetaspaceSize=128m",
                    "-XX:MaxDirectMemorySize=64m", "-Djava.awt.headless=true", "-Dfile.encoding=UTF-8",
                    "-Djava.io.tmpdir=" + temporary.toAbsolutePath(), "-cp", classpath(),
                    OfficeSnapshotConversion.class.getName(), key, temporary.toAbsolutePath().toString(), format,
                    String.valueOf(from), String.valueOf(to),
                    Paths.get(officeEditorPath, "server/FileConverter/bin").toAbsolutePath().toString());
            run(builder, temporary, temporary.resolve("snapshot." + format), TIMEOUT_MILLIS);
        } catch (Failure e) {
            throw e;
        } catch (Exception e) {
            throw new Failure("OFFICE_CONVERSION_PROCESS_FAILED",
                    "无法启动独立快照转换进程: " + e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    static String javaCommand() {
        boolean windows = File.separatorChar == '\\';
        return Paths.get(System.getProperty("java.home"), "bin", windows ? "java.exe" : "java").toString();
    }

    static String classpath() throws Exception {
        // Container class loaders report jndi: code-source URLs; locate WEB-INF via a jar anchor instead.
        Path engineLibraries = libOfResource(Class.forName("com.DocSystem.websocket.office.FileConverter.FileConverter")
                .getClassLoader().getResource("com/DocSystem/websocket/office/FileConverter/FileConverter.class"));
        Path libraries = libOfResource(OfficeSnapshotConversion.class.getClassLoader()
                .getResource("com/microsoft/playwright/Playwright.class"));
        if (libraries == null) libraries = engineLibraries;
        Path classes = libraries == null ? null : libraries.getParent() == null ? null
                : libraries.getParent().getParent().resolve("classes");
        if (classes == null || engineLibraries == null) {
            Path fallback = Paths.get(OfficeSnapshotConversion.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            classes = fallback;
            libraries = fallback.getParent().resolve("lib");
            engineLibraries = Paths.get(FileConverter.class.getProtectionDomain().getCodeSource().getLocation().toURI()).getParent();
        }
        String cp = classes + File.pathSeparator + libraries.resolve("*");
        if (!libraries.equals(engineLibraries)) cp += File.pathSeparator + engineLibraries.resolve("*");
        return cp;
    }

    /** Extracts the WEB-INF/lib directory from a jar:file:...!/entry resource URL. */
    private static Path libOfResource(java.net.URL resource) {
        if (resource == null || !"jar".equals(resource.getProtocol())) return null;
        try {
            String spec = resource.getFile();
            int end = spec == null ? -1 : spec.indexOf("!/");
            if (end <= 0) return null;
            return Paths.get(new java.net.URI(spec.substring(0, end))).toAbsolutePath().normalize().getParent();
        } catch (Exception unreadable) {
            return null;
        }
    }

    static void run(ProcessBuilder builder, Path temporary, Path output, long timeoutMillis) throws Failure {
        Process child = null;
        Path log = temporary.resolve("snapshot-conversion.log");
        try {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            for (String key : Arrays.asList("JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS", "JDK_JAVA_OPTIONS", "CLASSPATH"))
                builder.environment().remove(key);
            builder.directory(temporary.toFile()).redirectErrorStream(true).redirectOutput(log.toFile());
            child = builder.start();
            if (!child.waitFor(timeoutMillis, TimeUnit.MILLISECONDS))
                throw new Failure("OFFICE_CONVERSION_TIMEOUT", "独立快照转换超过 45 秒上限");
            int exit = child.exitValue();
            if (exit == MEMORY_EXIT)
                throw new Failure("OFFICE_CONVERSION_MEMORY_LIMIT", "独立快照转换超过 512 MiB 堆内存或 JVM 内存上限");
            if (exit != 0)
                throw new Failure("OFFICE_CONVERSION_PROCESS_FAILED", "独立快照转换进程失败，退出码 " + exit);
            if (!Files.isRegularFile(output) || Files.size(output) == 0)
                throw new Failure("OFFICE_CONVERSION_INVALID_OUTPUT", "独立快照转换未生成有效文件");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Failure("OFFICE_CONVERSION_CANCELLED", "独立快照转换已取消");
        } catch (IOException e) {
            if (e instanceof Failure) throw (Failure) e;
            throw new Failure("OFFICE_CONVERSION_PROCESS_FAILED", "独立快照转换进程无法执行");
        } finally {
            if (child != null && child.isAlive()) {
                child.destroyForcibly();
                boolean interrupted = Thread.interrupted();
                try { child.waitFor(5, TimeUnit.SECONDS); }
                catch (InterruptedException e) { interrupted = true; }
                finally { if (interrupted) Thread.currentThread().interrupt(); }
            }
        }
    }

    public static void main(String[] args) {
        try {
            Path temporary = Paths.get(args[1]);
            InputParams params = new InputParams();
            params.m_sKey = args[0];
            params.m_sFileFrom = temporary.resolve("data/Editor.bin").toString();
            params.m_sFileTo = temporary.resolve("snapshot." + args[2]).toString();
            params.m_nFormatFrom = Integer.valueOf(args[3]);
            params.m_nFormatTo = Integer.valueOf(args[4]);
            params.m_bFromChanges = true;
            params.m_sFontDir = args[5] + File.separator;
            params.m_sAllFontsPath = params.m_sFontDir + "AllFonts.js";
            params.checkFileFormat = false;
            int result = FileConverter.convert(params);
            if (!CommonBase.SUCCEEDED_X2T(result)) Runtime.getRuntime().halt(CONVERSION_EXIT);
            if (!Files.isRegularFile(Paths.get(params.m_sFileTo)) || Files.size(Paths.get(params.m_sFileTo)) == 0)
                Runtime.getRuntime().halt(OUTPUT_EXIT);
            Runtime.getRuntime().halt(0);
        } catch (OutOfMemoryError e) {
            Runtime.getRuntime().halt(MEMORY_EXIT);
        } catch (Throwable e) {
            Runtime.getRuntime().halt(CONVERSION_EXIT);
        }
    }
}
