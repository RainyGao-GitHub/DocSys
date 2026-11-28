package com.DocSystem.agent.browser;

import com.alibaba.fastjson.JSONObject;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Comparator;
import java.util.stream.Stream;

/** Readiness checks use fake binaries and never start a browser or subprocess. */
public class TestBrowserReadiness {
    private static int checks;

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("docsys-browser-readiness-");
        BrowserService unconfigured = new BrowserService(null, "", "");
        check(!unconfigured.readiness().getBooleanValue("ready"), "empty runtime is not ready");
        BrowserService browser = new BrowserService(null, root.toString(), "");
        try {
            check(!browser.readiness().getBooleanValue("ready"), "empty directory is not ready");
            Files.write(root.resolve("worker.jar"), "Not a jar; must never run.".getBytes(StandardCharsets.UTF_8));
            check(!browser.readiness().getBooleanValue("ready"), "missing Playwright jars are reported");
            Files.createDirectories(root.resolve("lib"));
            for (String jar : new String[]{"playwright.jar", "driver.jar", "gson.jar"}) {
                Files.write(root.resolve("lib").resolve(jar), new byte[0]);
            }
            check(!browser.readiness().getBooleanValue("ready"), "missing driver is reported");
            Path dependency = root.resolve("driver/package");
            Files.createDirectories(dependency);
            Files.write(dependency.resolve("cli.js"), "throw new Error('must never run');".getBytes(StandardCharsets.UTF_8));
            Path node = root.resolve("driver/node");
            Files.write(node, "This is intentionally not an executable binary.".getBytes(StandardCharsets.UTF_8));
            check(!browser.readiness().getBooleanValue("ready"), "driver Node must be executable");
            check(node.toFile().setExecutable(true), "fake driver Node executable flag set");
            Files.createDirectories(root.resolve("browsers"));
            check(!browser.readiness().getBooleanValue("ready"), "missing browser manifest is reported");
            Files.write(dependency.resolve("browsers.json"), "not-json".getBytes(StandardCharsets.UTF_8));
            check(!browser.readiness().getBooleanValue("ready"), "invalid manifest does not make health throw");
            Files.write(dependency.resolve("browsers.json"), "{\"browsers\":[]}".getBytes(StandardCharsets.UTF_8));
            check(!browser.readiness().getBooleanValue("ready"), "headless descriptor is required");
            Files.write(dependency.resolve("browsers.json"),
                    "{\"browsers\":[{\"name\":\"chromium-headless-shell\",\"revision\":\"1254\"}]}".getBytes(StandardCharsets.UTF_8));
            check(!browser.readiness().getBooleanValue("ready"), "browser binary is required");
            Path binary = root.resolve("browsers/chromium_headless_shell-1254/chrome-headless-shell-mac-arm64/chrome-headless-shell");
            Files.createDirectories(binary.getParent());
            Files.write(binary, "This is also intentionally not a runnable binary.".getBytes(StandardCharsets.UTF_8));
            check(!browser.readiness().getBooleanValue("ready"), "Chromium must be executable");
            check(binary.toFile().setExecutable(true), "fake Chromium executable flag set");
            JSONObject ready = browser.readiness();
            check(ready.getBooleanValue("ready"), "readiness only checks files, never executes fake binaries");
            check(ready.size() == 2 && ready.containsKey("reason"), "response has only ready and reason");
            check(!ready.toJSONString().contains(root.toString()), "ready response omits private paths");
            Files.write(dependency.resolve("browsers.json"),
                    "{\"browsers\":[{\"name\":\"chromium-headless-shell\",\"revision\":\"1255\"}]}".getBytes(StandardCharsets.UTF_8));
            JSONObject missing = browser.readiness();
            check(!missing.getBooleanValue("ready"), "old browser revision does not satisfy installed package");
            check(!missing.toJSONString().contains(root.toString()), "failure response omits private paths");
            if (args.length > 0) {
                BrowserService installed = new BrowserService(null, Paths.get(args[0]).toString(), "");
                JSONObject state = installed.readiness();
                check(state.getBooleanValue("ready"), "installed runtime files are ready without launch");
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

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        checks++;
    }
}
