package com.DocSystem.agent.browser;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Installed browser runtime (scripts/browser/install.py): Playwright for Java jars, the bundled
 * Playwright driver, Chromium and the DocSys worker jar. Workers run in a child JVM so a stuck
 * browser can always be killed and Playwright's dependencies stay off the web application classpath.
 */
public final class BrowserRuntime {
    static final String BROWSER_WORKER = "com.DocSystem.agent.browser.worker.BrowserWorker";
    public static final String OFFICE_WORKER = "com.DocSystem.agent.browser.worker.OfficeWorker";
    private static final boolean WINDOWS = File.separatorChar == '\\';
    private static final String[] JARS = {"playwright.jar", "driver.jar", "gson.jar"};

    private BrowserRuntime() {
    }

    static Path java() {
        return Paths.get(System.getProperty("java.home"), "bin", WINDOWS ? "java.exe" : "java");
    }

    static Path node(Path runtime) {
        return runtime.resolve("driver").resolve(WINDOWS ? "node.exe" : "node");
    }

    /** Null when the runtime can start a worker, otherwise the reason it cannot. */
    public static String missing(Path runtime) {
        if (runtime == null) return "未配置浏览器运行环境";
        if (!Files.isExecutable(java())) return "Java 可执行文件缺失或不可执行";
        if (!Files.isRegularFile(runtime.resolve("worker.jar"))) return "浏览器 worker 文件缺失";
        for (String jar : JARS) {
            if (!Files.isRegularFile(runtime.resolve("lib").resolve(jar))) return "Playwright 依赖未安装";
        }
        Path node = node(runtime);
        if (!Files.isRegularFile(node) || !Files.isExecutable(node)
                || !Files.isRegularFile(runtime.resolve("driver/package/cli.js"))) {
            return "Playwright 驱动缺失或不可执行";
        }
        if (!Files.isDirectory(runtime.resolve("browsers"))) return "Chromium 可执行文件缺失或不可执行";
        return null;
    }

    /** Filesystem-only check of the pinned Chromium revision; launches nothing. */
    static String chromiumMissing(Path runtime) {
        String revision = null;
        try {
            JSONObject manifest = JSON.parseObject(new String(Files.readAllBytes(
                    runtime.resolve("driver/package/browsers.json")), StandardCharsets.UTF_8));
            JSONArray browsers = manifest == null ? null : manifest.getJSONArray("browsers");
            for (int i = 0; browsers != null && i < browsers.size(); i++) {
                JSONObject browser = browsers.getJSONObject(i);
                if (browser != null && "chromium-headless-shell".equals(browser.getString("name"))) {
                    revision = browser.getString("revision");
                }
            }
        } catch (IOException | com.alibaba.fastjson.JSONException e) {
            return "Playwright 浏览器清单或文件无法读取";
        }
        if (revision == null || !revision.matches("[0-9]+")) return "Playwright 浏览器清单无效";
        Path directory = runtime.resolve("browsers/chromium_headless_shell-" + revision);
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

    /** A worker process builder with a scrubbed environment; requests never download anything. */
    public static ProcessBuilder worker(Path runtime, String mainClass) {
        StringBuilder classpath = new StringBuilder(runtime.resolve("worker.jar").toString());
        for (String jar : JARS) classpath.append(File.pathSeparator).append(runtime.resolve("lib").resolve(jar));
        ProcessBuilder builder = new ProcessBuilder(java().toString(),
                "-Xmx256m", "-XX:+UseSerialGC", "-XX:TieredStopAtLevel=1", "-Djava.awt.headless=true",
                // Playwright for Java talks to its driver in the platform charset (GBK on Chinese Windows).
                "-Dfile.encoding=UTF-8",
                "-Dplaywright.cli.dir=" + runtime.resolve("driver"),
                "-cp", classpath.toString(), mainClass);
        builder.directory(runtime.toFile());
        // Do not pass DocSys credentials, JAVA_TOOL_OPTIONS, NODE_OPTIONS, profile paths or proxy secrets.
        Map<String, String> environment = builder.environment();
        String systemRoot = environment.get("SystemRoot");
        environment.clear();
        environment.put("PATH", WINDOWS ? (systemRoot == null ? "" : systemRoot + "\\System32") : "/usr/bin:/bin");
        if (systemRoot != null) environment.put("SystemRoot", systemRoot);
        environment.put("PLAYWRIGHT_BROWSERS_PATH", runtime.resolve("browsers").toString());
        environment.put("PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD", "1");
        return builder;
    }
}
