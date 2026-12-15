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
 * through -Ddocsys.browser.home, the bundled <webapp>/WEB-INF/browsers (placed there by the
 * installer packages or by an explicit install — admin console / CLI warm-up), then the
 * per-user cache (first-use auto-download there is opt-in via -Ddocsys.browser.download=true).
 * Workers run in a child JVM so a stuck browser can always be killed, and the child environment
 * stays scrubbed of credentials.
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

    /**
     * The deployed webapp root. Container class loaders do not expose usable code-source
     * locations (Tomcat reports jndi: URLs), so the root is derived from a located WEB-INF/lib
     * jar; the code source only serves as a fallback for plain JVM runs.
     */
    static Path webapp() {
        for (String jar : LIB_JARS) {
            Path located = locateJar(jar);
            if (located != null) {
                Path lib = located.getParent();
                if (lib != null && "lib".equals(String.valueOf(lib.getFileName()))) {
                    Path root = lib.getParent() == null ? null : lib.getParent().getParent();
                    if (root != null && Files.isDirectory(root.resolve("WEB-INF").resolve("classes"))) {
                        return root;
                    }
                }
            }
        }
        try {
            Path classes = Paths.get(BrowserRuntime.class.getProtectionDomain().getCodeSource()
                    .getLocation().toURI()).toAbsolutePath().normalize();
            Path webinf = classes.getParent();
            if (webinf != null && "WEB-INF".equals(webinf.getFileName().toString())) {
                Path root = webinf.getParent();
                if (Files.isDirectory(root.resolve("WEB-INF").resolve("lib"))) return root;
            }
        } catch (Exception ignored) {
        }
        return null;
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

    /** Unique classpath entry of each pinned jar, used to locate it through the class loader. */
    private static final String[] DRIVER_PLATFORMS = {"win32_x64", "linux", "linux-arm64", "mac", "mac-arm64"};

    private static String anchorOf(String jar) {
        if (jar.endsWith("playwright-1.65.0.jar")) return "com/microsoft/playwright/Playwright.class";
        if (jar.endsWith("driver-1.65.0.jar")) return "driver/package/browsers.json";
        if (jar.endsWith("gson-2.15.0.jar")) return "com/google/gson/Gson.class";
        return null; // driver-bundle: platform entries probed separately
    }

    /** Locates a pinned jar via class-loader resource anchors, then the current classpath. */
    private static Path locateJar(String name) {
        ClassLoader loader = BrowserRuntime.class.getClassLoader();
        if (name.endsWith("driver-bundle-1.65.0.jar")) {
            for (String platform : DRIVER_PLATFORMS) {
                Path jar = jarOfResource(loader.getResource("driver/" + platform + "/node.exe"));
                if (jar != null && jar.getFileName().toString().equals(name)) return jar;
            }
        } else {
            Path jar = jarOfResource(loader.getResource(anchorOf(name)));
            if (jar != null && jar.getFileName().toString().equals(name)) return jar;
        }
        for (String entry : System.getProperty("java.class.path", "").split(File.pathSeparator)) {
            if (entry.endsWith(name)) return Paths.get(entry);
        }
        return null;
    }

    /** Extracts the jar file path from a jar:file:...!/entry resource URL. */
    private static Path jarOfResource(java.net.URL resource) {
        if (resource == null || !"jar".equals(resource.getProtocol())) return null;
        try {
            String spec = resource.getFile();
            int end = spec == null ? -1 : spec.indexOf("!/");
            if (end <= 0) return null;
            return Paths.get(new java.net.URI(spec.substring(0, end))).toAbsolutePath().normalize();
        } catch (Exception unreadable) {
            return null;
        }
    }

    /** Null when the webapp can start a worker, otherwise the reason it cannot. */
    public static String missing(Path home) {
        if (!Files.isExecutable(java())) return "Java 可执行文件缺失或不可执行";
        String classpath = workerClasspath();
        if (classpath == null) return "非标准部署：无法定位 WEB-INF/classes";
        for (String jar : LIB_JARS) {
            if (locateJar(jar) == null) return "Playwright 依赖未安装：" + jar;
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
        Path revisionDirectory = browsers(home).resolve("chromium_headless_shell-" + revision);
        if (!WINDOWS) restoreExecutableBits(revisionDirectory);
        if (!chromiumExecutablePresent(revisionDirectory)) {
            return "Chromium 可执行文件缺失或不可执行";
        }
        return null;
    }

    /** Pinned chromium-headless-shell revision from the classpath driver jar, null if unreadable. */
    public static String chromiumRevision() {
        return pinnedRevision();
    }

    /** 管理台状态展示用：当前 Chromium 解析位置（bundled=WEB-INF/browsers 捆绑层，cache=用户级缓存）。 */
    public static String chromiumLocation(Path home) {
        Path resolved = browsers(home);
        Path webapp = webapp();
        if (webapp != null && resolved.equals(webapp.resolve("WEB-INF").resolve("browsers"))) {
            return "bundled";
        }
        return "cache";
    }

    /** Revision directory contains a chrome-headless-shell executable within depth 2. */
    private static boolean chromiumExecutablePresent(Path revisionDirectory) {
        if (!Files.isDirectory(revisionDirectory)) return false;
        try (Stream<Path> files = Files.walk(revisionDirectory, 2)) {
            return files.anyMatch(file ->
                    ("chrome-headless-shell".equals(file.getFileName().toString())
                            || "chrome-headless-shell.exe".equals(file.getFileName().toString()))
                            && Files.isRegularFile(file) && Files.isExecutable(file));
        } catch (IOException e) {
            return false;
        }
    }

    /** A Chromium shipped inside a war (official install war) lands without Unix exec bits:
     * war-upgrade extraction (BaseController.extractAllForZipFile) and Tomcat's war expansion
     * write files through plain streams that ignore the zip's external attributes. Installer
     * archives carry the bit and extractBrowsersZip already restores it by name for uploaded
     * zips — this is the same restore-by-name for the bundled directory, so the guard above
     * does not send an actually-installed Chromium back to online reinstall. No-op on Windows
     * and once fixed per file. */
    private static void restoreExecutableBits(Path revisionDirectory) {
        if (!Files.isDirectory(revisionDirectory)) return;
        try (Stream<Path> files = Files.walk(revisionDirectory, 2)) {
            files.filter(file -> "chrome-headless-shell".equals(String.valueOf(file.getFileName())))
                    .filter(file -> Files.isRegularFile(file) && !Files.isExecutable(file))
                    .forEach(file -> file.toFile().setExecutable(true, false));
        } catch (IOException e) {
            Log.debug("BrowserRuntime restoreExecutableBits() failed: " + e);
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
     * First-use auto-download of the pinned headless Chromium into the per-user cache. Never
     * touches a bundled WEB-INF/browsers directory and never runs when
     * -Ddocsys.browser.download=false — the default, because private deployments may have no
     * outbound network and installer packages ship the matching Chromium anyway; deployments
     * that want first-use auto-install must opt in with -Ddocsys.browser.download=true.
     * Returns null on success, otherwise the reason.
     */
    public static synchronized String installChromium(Path home) {
        if ("false".equalsIgnoreCase(System.getProperty("docsys.browser.download", "false").trim())) {
            return "Chromium 未安装且自动下载默认关闭（可用 -Ddocsys.browser.download=true 开启，或在管理后台在线安装）";
        }
        Path root = home(home);
        Path target = root.resolve("browsers");
        if (!browsers(home).equals(target)) return "已捆绑浏览器目录，跳过自动下载";
        Log.info("BrowserRuntime: 首次使用，正在下载 Chromium（约 100MB，仅此一次）…");
        return downloadChromium(root, target, null);
    }

    /**
     * Explicit operator install (admin console "online install", dev.py install-browser):
     * downloads into the bundled <webapp>/WEB-INF/browsers so every user of this deployment
     * shares it — the same location installer packages place it in. The CLI fills a staging
     * directory BESIDE the destination and each finished build is renamed into place, so a
     * partial download never becomes visible and — worse — never leaves an empty bundled
     * directory behind, which would shadow the per-user cache in {@link #browsers(Path)}.
     * Being an explicit action it ignores -Ddocsys.browser.download; without a locatable
     * webapp (CLI harnesses) the download lands in the per-user cache instead.
     */
    public static synchronized String installChromiumBundled(Path home,
            java.util.function.Consumer<String> progress) {
        Path root = home(home);
        Path webapp = webapp();
        if (webapp == null) {
            return downloadChromium(root, root.resolve("browsers"), progress);
        }
        Path webInf = webapp.resolve("WEB-INF");
        Path bundled = webInf.resolve("browsers");
        String revision = pinnedRevision();
        if (revision != null && chromiumExecutablePresent(bundled.resolve("chromium_headless_shell-" + revision))) {
            return null; // the bundled build already satisfies the pinned revision
        }
        Path staging;
        try {
            Files.createDirectories(webInf);
            staging = Files.createTempDirectory(webInf, "browsers.part-");
        } catch (Exception failure) {
            Log.debug("BrowserRuntime installChromiumBundled() staging failed: " + failure);
            return "无法创建安装暂存目录：" + failure.getMessage();
        }
        try {
            String error = downloadChromium(root, staging, progress);
            if (error != null) return error;
            adoptStagedBrowsers(staging, bundled);
            Log.info("BrowserRuntime: Chromium 已装入捆绑目录：" + bundled);
            return null;
        } catch (Exception failure) {
            Log.debug("BrowserRuntime installChromiumBundled() failed: " + failure);
            return "Chromium 装入捆绑目录失败：" + failure.getMessage();
        } finally {
            deleteRecursively(staging); // empty after the renames; leftovers after a failure
        }
    }

    /**
     * Manual install from an uploaded zip (admin console "upload install"): the zip holds the
     * browsers directory of some platform — either its content at the root (chromium_headless_shell-*)
     * or wrapped in a single top-level "browsers/" folder. Extracted into the staging area beside
     * WEB-INF/browsers, validated against the pinned revision, then renamed into place exactly
     * like the online install. Meant for servers without outbound network access, where the
     * operator downloads the matching platform runtime locally and uploads it here.
     */
    public static synchronized String installChromiumBundledFromZip(Path home, Path zipFile,
            java.util.function.Consumer<String> progress) {
        Path webapp = webapp();
        if (webapp == null) {
            return "非标准部署：无法定位 WEB-INF（上传安装仅在部署态可用）";
        }
        String revision = pinnedRevision();
        if (revision == null) return "Playwright 浏览器清单无法读取";
        Path webInf = webapp.resolve("WEB-INF");
        Path bundled = webInf.resolve("browsers");
        if (chromiumExecutablePresent(bundled.resolve("chromium_headless_shell-" + revision))) {
            return null; // already satisfied
        }
        if (!Files.isRegularFile(zipFile)) return "上传文件不存在或不可读";
        Path staging;
        try {
            Files.createDirectories(webInf);
            staging = Files.createTempDirectory(webInf, "browsers.part-");
        } catch (Exception failure) {
            Log.debug("BrowserRuntime installChromiumBundledFromZip() staging failed: " + failure);
            return "无法创建安装暂存目录：" + failure.getMessage();
        }
        try {
            String error = extractBrowsersZip(zipFile, staging, revision, progress);
            if (error != null) return error;
            adoptStagedBrowsers(staging, bundled);
            Log.info("BrowserRuntime: Chromium 已通过上传压缩包装入捆绑目录：" + bundled);
            return null;
        } catch (Exception failure) {
            Log.debug("BrowserRuntime installChromiumBundledFromZip() failed: " + failure);
            return "Chromium 上传安装失败：" + failure.getMessage();
        } finally {
            deleteRecursively(staging);
        }
    }

    /** Moves every staged top-level entry into the bundled directory (same volume: plain renames;
     * same-name targets are replaced, so re-installs and upgrades overwrite cleanly). */
    private static void adoptStagedBrowsers(Path staging, Path bundled) throws IOException {
        Files.createDirectories(bundled);
        // Everything the CLI fetched / the zip carried moves over — chromium_headless_shell-*,
        // ffmpeg-*, winldd-* and whatever future dependencies the pinned build needs.
        try (Stream<Path> entries = Files.list(staging)) {
            for (Path entry : entries.collect(java.util.stream.Collectors.toList())) {
                Path target = bundled.resolve(String.valueOf(entry.getFileName()));
                deleteRecursively(target);
                Files.move(entry, target); // same volume as staging: a plain rename
            }
        }
    }

    /** Extracts the browsers zip into {@code staging}, validating entry names (zip-slip), the
     * optional "browsers/" wrapper, runtime noise files, and finally the pinned revision's
     * executable. Returns null on success, otherwise the reason. */
    private static String extractBrowsersZip(Path zipFile, Path staging, String revision,
            java.util.function.Consumer<String> progress) throws IOException {
        try (java.util.zip.ZipFile zip = new java.util.zip.ZipFile(zipFile.toFile())) {
            // decide once whether the zip wraps everything in a single top-level "browsers/" folder
            boolean wrapped = true;
            java.util.Enumeration<? extends java.util.zip.ZipEntry> probe = zip.entries();
            while (probe.hasMoreElements()) {
                String name = probe.nextElement().getName();
                if (!name.endsWith("/") && !name.startsWith("browsers/")) {
                    wrapped = false;
                    break;
                }
            }
            int extracted = 0;
            java.util.Enumeration<? extends java.util.zip.ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                java.util.zip.ZipEntry entry = entries.nextElement();
                String name = entry.getName().replace('\\', '/');
                String relative = wrapped ? name.substring("browsers/".length()) : name;
                if (relative.isEmpty()) {
                    // the "browsers/" wrapper entry itself maps to the staging root — skip it,
                    // or every zip packed with its folder entry (Explorer / zip -r) is rejected
                    if (entry.isDirectory()) continue;
                    return "压缩包含不安全条目：" + name;
                }
                if (relative.startsWith("/") || relative.contains("..")) {
                    return "压缩包含不安全条目：" + name;
                }
                String base = relative.substring(relative.lastIndexOf('/') + 1);
                String lower = base.toLowerCase(Locale.ROOT);
                if (lower.equals("__dirlock") || lower.equals(".ds_store") || lower.equals("desktop.ini")) {
                    continue; // downloader/runtime noise never installs
                }
                Path target = staging.resolve(relative).normalize();
                if (!target.startsWith(staging)) {
                    return "压缩包含不安全条目：" + name;
                }
                if (entry.isDirectory()) {
                    Files.createDirectories(target);
                    continue;
                }
                Files.createDirectories(target.getParent());
                try (InputStream input = zip.getInputStream(entry);
                     OutputStream output = Files.newOutputStream(target)) {
                    byte[] chunk = new byte[65536];
                    int read;
                    while ((read = input.read(chunk)) >= 0) output.write(chunk, 0, read);
                }
                extracted++;
                if (progress != null && extracted % 200 == 0) {
                    progress.accept("正在解压（已解压 " + extracted + " 个文件）...");
                }
            }
            if (!WINDOWS) {
                // zips prepared on Windows carry no Unix exec bits: restore them by name
                try (Stream<Path> files = Files.walk(staging, 3)) {
                    files.filter(file -> "chrome-headless-shell".equals(String.valueOf(file.getFileName())))
                            .forEach(file -> file.toFile().setExecutable(true, false));
                }
            }
            if (!chromiumExecutablePresent(staging.resolve("chromium_headless_shell-" + revision))) {
                return "压缩包缺少当前版本对应的 chromium_headless_shell-" + revision
                        + "（Playwright 钉死版本，需与安装包/官方下载匹配）";
            }
            if (progress != null) progress.accept("解压完成（" + extracted + " 个文件），正在装入...");
            return null;
        }
    }

    /**
     * Runs the pinned Playwright CLI to download chromium-headless-shell into {@code target}.
     * The CLI's stdout progress lines (sanitized) feed {@code progress}; stderr is drained
     * silently. Returns null on success, otherwise the reason.
     */
    private static String downloadChromium(Path root, Path target,
            java.util.function.Consumer<String> progress) {
        try {
            Path driver = ensureDriver(root);
            Path node = driver.resolve(WINDOWS ? "node.exe" : "node");
            Path cli = driver.resolve("package").resolve("cli.js");
            if (!Files.isExecutable(node) || !Files.isRegularFile(cli)) return "Playwright 驱动缺失或不可执行";
            Files.createDirectories(target);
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
            Thread outputDrain = new Thread(() -> drainWithProgress(install.getInputStream(), progress),
                    "docsys-browser-install-out");
            // stderr carries the real failure cause (DNS/TLS/HTTP errors) — keep a bounded tail
            // for the error message, otherwise admins only ever see an opaque exit code.
            final java.io.ByteArrayOutputStream errorTail = new java.io.ByteArrayOutputStream();
            Thread errorDrain = new Thread(() -> {
                try (java.io.InputStream input = install.getErrorStream()) {
                    byte[] buffer = new byte[4096];
                    int read;
                    while ((read = input.read(buffer)) >= 0) {
                        if (errorTail.size() < 8192) errorTail.write(buffer, 0, read);
                    }
                } catch (IOException ignored) {
                }
            }, "docsys-browser-install-err");
            outputDrain.setDaemon(true);
            errorDrain.setDaemon(true);
            outputDrain.start();
            errorDrain.start();
            if (!install.waitFor(15, java.util.concurrent.TimeUnit.MINUTES)) {
                install.destroyForcibly();
                return "Chromium 下载超时（15 分钟）" + errorTailSuffix(errorTail);
            }
            if (install.exitValue() != 0) {
                return "Chromium 下载失败（退出码 " + install.exitValue() + "）" + errorTailSuffix(errorTail);
            }
            Log.info("BrowserRuntime: Chromium 下载完成：" + target);
            return null;
        } catch (Exception failure) {
            Log.debug("BrowserRuntime downloadChromium() failed: " + failure);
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

    /** Readable one-line suffix from the captured stderr tail (kept to its last ~500 chars —
     * the informative part of CLI errors), for appending to failure messages. */
    private static String errorTailSuffix(java.io.ByteArrayOutputStream errorTail) {
        String text = new String(errorTail.toByteArray(), StandardCharsets.UTF_8).replace('\r', ' ');
        text = text.replaceAll("\\s+", " ").trim();
        if (text.isEmpty()) return "";
        if (text.length() > 500) text = "…" + text.substring(text.length() - 500);
        return "：" + text;
    }

    /** Drains the install CLI output and forwards its progress lines (URLs/sizes only, never
     * page content) to the consumer; \r-style updates collapse to their newest segment. */
    private static void drainWithProgress(java.io.InputStream stream,
            java.util.function.Consumer<String> progress) {
        if (progress == null) {
            drainSilently(stream);
            return;
        }
        try (java.io.BufferedReader reader = new java.io.BufferedReader(
                new java.io.InputStreamReader(stream, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                int carriage = line.lastIndexOf('\r');
                if (carriage >= 0) line = line.substring(carriage + 1);
                line = line.replaceAll("\\p{Cntrl}", "").trim();
                if (line.isEmpty()) continue;
                if (line.length() > 160) line = line.substring(0, 160) + "…";
                try {
                    progress.accept(line);
                } catch (RuntimeException ignored) {
                    // Progress reporting must never kill the drain thread.
                }
            }
        } catch (IOException ignored) {
        }
    }

    /** Warm-up entry point (dev.py install-browser): extracts the driver, then installs
     * Chromium into the bundled WEB-INF/browsers of the located webapp (fallback: user cache). */
    public static void main(String[] arguments) {
        Path root = home(null);
        try {
            System.out.println("Browser home: " + root);
            System.out.println("Driver: " + ensureDriver(root));
            if (chromiumMissing(root) == null) {
                System.out.println("Chromium already present: " + browsers(root));
                return;
            }
            String result = installChromiumBundled(root, line -> System.out.println(line));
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
