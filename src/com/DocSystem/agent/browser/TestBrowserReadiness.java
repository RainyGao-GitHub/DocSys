package com.DocSystem.agent.browser;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Comparator;
import java.util.stream.Stream;

/** Readiness checks use fake binaries and never start a browser or subprocess. */
public class TestBrowserReadiness {
    private static int checks;
    private static final boolean WINDOWS = File.separatorChar == '\\';

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("docsys-browser-readiness-");
        Path empty = Files.createTempDirectory("docsys-browser-empty-");
        try {
            check(!new BrowserService(null, empty.toString(), "").readiness().getBooleanValue("ready"),
                    "missing Chromium is reported");
        } finally {
            Files.deleteIfExists(empty);
        }
        BrowserService browser = new BrowserService(null, root.toString(), "");
        try {
            check(!browser.readiness().getBooleanValue("ready"), "empty browser home is not ready");
            String revision = pinnedRevision();
            check(revision != null, "driver jar pins a chromium-headless-shell revision");
            String binaryName = WINDOWS ? "chrome-headless-shell.exe" : "chrome-headless-shell";
            Path binary = root.resolve("browsers").resolve("chromium_headless_shell-" + revision)
                    .resolve(binaryName);
            Files.createDirectories(binary.getParent());
            Files.write(binary, "This is intentionally not a runnable binary.".getBytes(StandardCharsets.UTF_8));
            if (!WINDOWS) check(!browser.readiness().getBooleanValue("ready"), "Chromium must be executable");
            check(binary.toFile().setExecutable(true) || WINDOWS, "fake Chromium executable flag set");
            JSONObject ready = browser.readiness();
            check(ready.getBooleanValue("ready"), "readiness only checks files, never executes fake binaries");
            check(ready.size() == 2 && ready.containsKey("reason"), "response has only ready and reason");
            check(!ready.toJSONString().contains(root.toString()), "ready response omits private paths");
            Files.delete(binary);
            Path wrongRevision = root.resolve("browsers").resolve("chromium_headless_shell-000000");
            Files.createDirectories(wrongRevision);
            Files.write(wrongRevision.resolve(binaryName), new byte[0]);
            JSONObject missing = browser.readiness();
            check(!missing.getBooleanValue("ready"), "other revisions do not satisfy the pinned driver");
            check(!missing.toJSONString().contains(root.toString()), "failure response omits private paths");
            if (args.length > 0) {
                BrowserService installed = new BrowserService(null, Paths.get(args[0]).toString(), "");
                JSONObject state = installed.readiness();
                check(state.getBooleanValue("ready"), "installed browser files are ready without launch");
                check(!state.toJSONString().contains(args[0]), "installed readiness omits deployment path");
                System.out.println("Installed readiness: " + state.toJSONString());
            }
            System.out.println("TestBrowserReadiness: " + checks + " checks passed; no browser launched");
        } finally {
            try (Stream<Path> files = Files.walk(root)) {
                for (Path path : (Iterable<Path>) files.sorted(Comparator.reverseOrder())::iterator) {
                    Files.delete(path);
                }
            }
        }
    }

    private static String pinnedRevision() throws Exception {
        try (java.io.InputStream resource = TestBrowserReadiness.class.getResourceAsStream("/driver/package/browsers.json")) {
            if (resource == null) return null;
            String json = new String(readAll(resource), StandardCharsets.UTF_8);
            JSONArray browsers = JSONObject.parseObject(json).getJSONArray("browsers");
            for (int i = 0; browsers != null && i < browsers.size(); i++) {
                JSONObject browser = browsers.getJSONObject(i);
                if (browser != null && "chromium-headless-shell".equals(browser.getString("name"))) {
                    return browser.getString("revision");
                }
            }
        }
        return null;
    }

    private static byte[] readAll(java.io.InputStream input) throws Exception {
        java.io.ByteArrayOutputStream buffer = new java.io.ByteArrayOutputStream();
        byte[] chunk = new byte[8192];
        int read;
        while ((read = input.read(chunk)) >= 0) buffer.write(chunk, 0, read);
        return buffer.toByteArray();
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        checks++;
    }
}
