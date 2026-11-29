package com.DocSystem.agent.browser;

import com.DocSystem.common.Log;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Enumeration;
import java.util.Locale;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.stream.Stream;

/**
 * Playwright runs from the web application itself: jars live in WEB-INF/lib and the worker
 * classes in WEB-INF/classes. Only the Chromium build stays outside the repository; it resolves
 * through -Ddocsys.browser.home, the installer-bundled <webapp>/WEB-INF/browsers, then the
 * per-user cache (auto-downloaded once from the pinned driver). Workers run in a child JVM so a
 * stuck browser can always be killed, and the child environment stays scrubbed of credentials.
 */
public final class BrowserRuntime {
    static final String BROWSER_WORKER = "com.DocSystem.agent.browser.worker.BrowserWorker";
    public static final String OFFICE_WORKER = "com.DocSystem.agent.browser.worker.OfficeWorker";
    private static final boolean WINDOWS = File.separatorChar == '\\';
    private static final String[] LIB_JARS = {
            "playwright-1.65.0.jar", "driver-1.65.0.jar", "driver-bundle-1.65.0.jar", "gson-2.15.0.jar"};

    private BrowserRuntime() {
    }

    static Path java() {
        return Paths.get(System.getProperty("java.home"), "bin", WINDOWS ? "java.exe" : "java");
    }

    /** State root: driver cache, browser cache and artifacts; -Ddocsys.browser.home overrides. */
    public static Path home(Path override) {
        if (override != null) return override;
        String property = System.getProperty("docsys.browser.home", "").trim();
        if (!property.isEmpty()) return Paths.get(property).toAbsolutePath().normalize();
        return Paths.get(System.getProperty("user.home"), ".docsys", "browser-home").toAbsolutePath().normalize();
    }

    /** The deployed webapp root, or null when classes are not running from WEB-INF/classes. */
    static Path webapp() {
        try {
            Path classes = Paths.get(BrowserRuntime.class.getProtectionDomain().getCodeSource()
                    .getLocation().toURI()).toAbsolutePath().normalize();
            Path webinf = classes.getParent();
            if (webinf == null || !"WEB-INF".equals(webinf.getFileName().toString())) return null;
            Path root = webinf.getParent();
            return Files.isDirectory(root.resolve("WEB-INF").resolve("lib")) ? root : null;
        } catch (Exception e) {
            return null;
        }
    }

    /** Chromium location: the installer-bundled directory first, then the per-user cache. */
    static Path browsers(Path home) {
        Path webapp = webapp();
        if (webapp != null) {
            Path bundled = webapp.resolve("WEB-INF").resolve("browsers");
            if (Files.isDirectory(bundled)) return bundled;
        }
        return home(home).resolve("browsers");
    }

    /** Worker classpath: WEB-INF/classes plus the pinned Playwright jars only; outside a
     * deployed webapp (tests, CLI harnesses) the current process classpath is reused. */
    static String workerClasspath() {
        Path webapp = webapp();
        if (webapp == null) {
            String current = System.getProperty("java.class.path", "");
            return current.isEmpty() ? null : current;
        }
        StringBuilder classpath = new StringBuilder(webapp.resolve("WEB-INF").resolve("classes").toString());
        Path lib = webapp.resolve("WEB-INF").resolve("lib");
        for (String jar : LIB_JARS) {
            Path file = lib.resolve(jar);
            if (Files.isRegularFile(file)) classpath.append(File.pathSeparator).append(file);
        }
        return classpath.toString();
    }

    /** Locates a pinned jar: WEB-INF/lib first, then entries of the current classpath. */
    private static Path locateJar(String name) {
        Path webapp = webapp();
        if (webapp != null) {
            Path bundled = webapp.resolve("WEB-INF").resolve("lib").resolve(name);
            if (Files.isRegularFile(bundled)) return bundled;
        }
        for (String entry : System.getProperty("java.class.path", "").split(File.pathSeparator)) {
            if (entry.endsWith(name)) return Paths.get(entry);
        }
        return null;
    }

    /** Null when the webapp can start a worker, otherwise the reason it cannot. */
    public static String missing(Path home) {
        if (!Files.isExecutable(java())) return "Java 可执行文件缺失或不可执行";
        String classpath = workerClasspath();
        if (classpath == null) return "非标准部署：无法定位 WEB-INF/classes";
        for (String jar : LIB_JARS) {
            if (!classpath.contains(jar)) return "Playwright 依赖未安装：" + jar;
        }
        try {
            Class.forName("com.microsoft.playwright.Playwright");
        } catch (Throwable unavailable) {
            return "Playwright 依赖不可加载";
        }
        return null;
    }
    /** Filesystem-only check of the pinned Chromium revision; launches nothing. */
    public static String chromiumMissing(Path home) {
        String revision = pinnedRevision();
        if (revision == null) return "Playwright 浏览器清单无法读取";
        Path directory = browsers(home).resolve("chromium_headless_shell-" + revision);
        if (!Files.isDirectory(directory)) return "Chromium 可执行文件缺失或不可执行";
        try (Stream<Path> files = Files.walk(directory, 2)) {
            boolean found = files.anyMatch(file ->
                    ("chrome-headless-shell".equals(file.getFileName().toString())
                            || "chrome-headless-shell.exe".equals(file.getFileName().toString()))
                            && Files.isRegularFile(file) && Files.isExecutable(file));
            return found ? null : "Chromium 可执行文件缺失或不可执行";
        } catch (IOException e) {
            return "Playwright 浏览器清单或文件无法读取";
        }
    }

    /** chromium-headless-shell revision pinned by the driver jar on the classpath. */
    private static String pinnedRevision() {
        try (InputStream resource = BrowserRuntime.class.getResourceAsStream("/driver/package/browsers.json")) {
            if (resource == null) return null;
            String json = new String(readAll(resource), StandardCharsets.UTF_8);
            com.alibaba.fastjson.JSONArray browsers = com.alibaba.fastjson.JSON.parseObject(json)
                    .getJSONArray("browsers");
            for (int i = 0; browsers != null && i < browsers.size(); i++) {
                com.alibaba.fastjson.JSONObject browser = browsers.getJSONObject(i);
                if (browser != null && "chromium-headless-shell".equals(browser.getString("name"))) {
                    String revision = browser.getString("revision");
                    if (revision != null && revision.matches("[0-9]+")) return revision;
                }
            }
        } catch (Exception unreadable) {
            Log.debug("BrowserRuntime pinnedRevision() failed: " + unreadable);
        }
        return null;
    }

    private static byte[] readAll(InputStream input) throws IOException {
        java.io.ByteArrayOutputStream buffer = new java.io.ByteArrayOutputStream();
        byte[] chunk = new byte[8192];
        int read;
        while ((read = input.read(chunk)) >= 0) buffer.write(chunk, 0, read);
        return buffer.toByteArray();
    }

    /**
     * Extracts the pinned Playwright driver (platform node + package JS) from the classpath jars
     * into <home>/driver once; every later call reuses it. Playwright then runs with an explicit
     * -Dplaywright.cli.dir, so nothing is ever extracted to a temp directory at request time.
     */
    static synchronized Path ensureDriver(Path home) throws IOException {
        Path root = home(home);
        Path driver = root.resolve("driver");
        Path node = driver.resolve(WINDOWS ? "node.exe" : "node");
        Path marker = driver.resolve(".extracted");
        String tag = LIB_JARS[1] + "|" + LIB_JARS[2] + "|" + FileSystems.getDefault().toString();
        if (Files.isRegularFile(marker) && Files.isExecutable(node)
                && Files.isRegularFile(driver.resolve("package").resolve("cli.js"))
                && new String(Files.readAllBytes(marker), StandardCharsets.UTF_8).equals(tag)) {
            return driver;
        }
        Files.createDirectories(root);
        Path staging = Files.createTempDirectory(root, "driver.part-");
        try {
            Path bundle = locateJar(LIB_JARS[2]);
            Path driverJar = locateJar(LIB_JARS[1]);
            if (bundle == null || driverJar == null) throw new IOException("Playwright 驱动 jar 未安装");
            extractJar(bundle, "driver/" + driverPlatform() + "/", staging);
            extractJar(driverJar, "driver/package/", staging.resolve("package"));
            Path stagedNode = staging.resolve(node.getFileName());
            if (!Files.isRegularFile(stagedNode)) throw new IOException("Playwright 驱动缺少当前平台的 node");
            if (!WINDOWS) {
                stagedNode.toFile().setExecutable(true, false);
            }
            deleteRecursively(driver);
            moveRecursively(staging, driver);
        } finally {
            deleteRecursively(staging);
        }
        Files.write(marker, tag.getBytes(StandardCharsets.UTF_8));
        return driver;
    }

    /** Copies matching jar entries below the given prefix; rejects unsafe entry names. */
    private static void extractJar(Path jar, String prefix, Path destination) throws IOException {
        try (JarFile archive = new JarFile(jar.toFile())) {
            Enumeration<JarEntry> entries = archive.entries();
            while (entries.hasMoreElements()) {
                JarEntry entry = entries.nextElement();
                if (entry.isDirectory() || !entry.getName().startsWith(prefix)) continue;
                String relative = entry.getName().substring(prefix.length());
                if (relative.isEmpty() || relative.startsWith("/")
                        || relative.contains("..")) throw new IOException("不安全的驱动条目：" + entry.getName());
                Path target = destination.resolve(relative).normalize();
                if (!target.startsWith(destination)) throw new IOException("不安全的驱动条目：" + entry.getName());
                Files.createDirectories(target.getParent());
                try (InputStream input = archive.getInputStream(entry);
                     OutputStream output = Files.newOutputStream(target)) {
                    byte[] chunk = new byte[65536];
                    int read;
                    while ((read = input.read(chunk)) >= 0) output.write(chunk, 0, read);
                }
            }
        }
    }

    private static String driverPlatform() {
        String machine = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        boolean arm = machine.contains("aarch64") || machine.contains("arm64");
        String system = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (system.contains("win")) return "win32_x64";
        if (system.contains("mac")) return arm ? "mac-arm64" : "mac";
        return arm ? "linux-arm64" : "linux";
    }

    private static void deleteRecursively(Path directory) {
        if (!Files.exists(directory)) return;
        try (Stream<Path> files = Files.walk(directory)) {
            files.sorted((a, b) -> b.getNameCount() - a.getNameCount()).forEach(file -> {
                try {
                    Files.deleteIfExists(file);
                } catch (IOException ignored) {
                }
            });
        } catch (IOException ignored) {
        }
    }

    private static void moveRecursively(Path from, Path to) throws IOException {
        Files.createDirectories(to.getParent());
        Files.move(from, to);
    }

    /**
     * Auto-downloads the pinned headless Chromium into the per-user cache. Never touches a
     * bundled WEB-INF/browsers directory and never runs when -Ddocsys.browser.download=false;
     * returns null on success, otherwise the reason.
     */
    public static synchronized String installChromium(Path home) {
        if ("false".equalsIgnoreCase(System.getProperty("docsys.browser.download", "true").trim())) {
            return "Chromium 未安装且自动下载已被禁用";
        }
        Path root = home(home);
        Path target = root.resolve("browsers");
        if (!browsers(home).equals(target)) return "已捆绑浏览器目录，跳过自动下载";
        try {
            Path driver = ensureDriver(root);
            Path node = driver.resolve(WINDOWS ? "node.exe" : "node");
            Path cli = driver.resolve("package").resolve("cli.js");
            if (!Files.isExecutable(node) || !Files.isRegularFile(cli)) return "Playwright 驱动缺失或不可执行";
            Files.createDirectories(target);
            Log.info("BrowserRuntime: 首次使用，正在下载 Chromium（约 100MB，仅此一次）…");
            ProcessBuilder builder = new ProcessBuilder(node.toString(), cli.toString(),
                    "install", "chromium", "--only-shell");
            builder.directory(root.toFile());
            Map<String, String> environment = builder.environment();
            String systemRoot = environment.get("SystemRoot");
            environment.clear();
            environment.put("PATH", WINDOWS ? (systemRoot == null ? "" : systemRoot + "\\System32") : "/usr/bin:/bin");
            if (systemRoot != null) environment.put("SystemRoot", systemRoot);
            environment.put("PLAYWRIGHT_BROWSERS_PATH", target.toString());
            // Playwright 官方 CDN 在部分网络不可达；可用 -Ddocsys.browser.downloadHost 指定镜像
            String downloadHost = System.getProperty("docsys.browser.downloadHost", "").trim();
            if (!downloadHost.isEmpty()) environment.put("PLAYWRIGHT_DOWNLOAD_HOST", downloadHost);
            Process install = builder.start();
            // Both pipes must be drained or the CLI blocks once a pipe buffer fills.
            Thread outputDrain = new Thread(() -> drainSilently(install.getInputStream()), "docsys-browser-install-out");
            Thread errorDrain = new Thread(() -> drainSilently(install.getErrorStream()), "docsys-browser-install-err");
            outputDrain.setDaemon(true);
            errorDrain.setDaemon(true);
            outputDrain.start();
            errorDrain.start();
            if (!install.waitFor(15, java.util.concurrent.TimeUnit.MINUTES)) {
                install.destroyForcibly();
                return "Chromium 下载超时";
            }
            if (install.exitValue() != 0) return "Chromium 下载失败（退出码 " + install.exitValue() + "）";
            Log.info("BrowserRuntime: Chromium 下载完成：" + target);
            return null;
        } catch (Exception failure) {
            Log.debug("BrowserRuntime installChromium() failed: " + failure);
            return "Chromium 下载失败：" + failure.getMessage();
        }
    }

    private static void drainSilently(java.io.InputStream stream) {
        try (java.io.InputStream input = stream) {
            byte[] buffer = new byte[4096];
            while (input.read(buffer) != -1) { /* keep the pipe drained; never log page content */ }
        } catch (IOException ignored) {
        }
    }

    /** Warm-up entry point: extracts the driver and downloads Chromium into the browser home. */
    public static void main(String[] arguments) {
        Path root = home(null);
        try {
            System.out.println("Browser home: " + root);
            System.out.println("Driver: " + ensureDriver(root));
            if (chromiumMissing(root) == null) {
                System.out.println("Chromium already present: " + browsers(root));
                return;
            }
            String result = installChromium(root);
            System.out.println(result == null ? "Chromium installed: " + browsers(root) : result);
            if (result != null) System.exit(1);
        } catch (Exception failure) {
            System.err.println("BrowserRuntime warm-up failed: " + failure);
            System.exit(1);
        }
    }

    /** A worker process builder with a scrubbed environment; requests never download anything. */
    public static ProcessBuilder worker(Path home, String mainClass) throws IOException {
        Path root = home(home);
        String classpath = workerClasspath();
        if (classpath == null) throw new IOException("非标准部署：无法定位 WEB-INF/classes");
        ProcessBuilder builder = new ProcessBuilder(java().toString(),
                "-Xmx256m", "-XX:+UseSerialGC", "-XX:TieredStopAtLevel=1", "-Djava.awt.headless=true",
                // Playwright for Java talks to its driver in the platform charset (GBK on Chinese Windows).
                "-Dfile.encoding=UTF-8",
                "-Dplaywright.cli.dir=" + ensureDriver(root),
                "-cp", classpath, mainClass);
        builder.directory(root.toFile());
        // Do not pass DocSys credentials, JAVA_TOOL_OPTIONS, NODE_OPTIONS, profile paths or proxy secrets.
        Map<String, String> environment = builder.environment();
        String systemRoot = environment.get("SystemRoot");
        environment.clear();
        environment.put("PATH", WINDOWS ? (systemRoot == null ? "" : systemRoot + "\\System32") : "/usr/bin:/bin");
        if (systemRoot != null) environment.put("SystemRoot", systemRoot);
        environment.put("PLAYWRIGHT_BROWSERS_PATH", browsers(root).toString());
        environment.put("PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD", "1");
        return builder;
    }
}
