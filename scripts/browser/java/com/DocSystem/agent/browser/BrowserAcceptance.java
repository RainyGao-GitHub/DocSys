package com.DocSystem.agent.browser;

import com.DocSystem.agent.controller.BrowserArtifactController;
import com.DocSystem.agent.permission.PermissionContext;
import com.DocSystem.agent.permission.PermissionMode;
import com.DocSystem.agent.permission.ToolRisk;
import com.DocSystem.agent.run.RunCancellation;
import com.DocSystem.agent.session.SessionEntity;
import com.DocSystem.agent.session.SessionService;
import com.DocSystem.agent.tool.BrowserToolFactory;
import com.DocSystem.agent.tool.ToolDefinition;
import com.DocSystem.agent.tool.ToolRegistry;
import com.DocSystem.agent.tool.ToolResult;
import com.DocSystem.entity.User;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.sun.net.httpserver.HttpServer;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import javax.imageio.ImageIO;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** Real Chromium acceptance against a loopback-only controlled website. */
public class BrowserAcceptance {
    private static int checks;

    public static void main(String[] args) throws Exception {
        Path runtime = Paths.get(args[0]).toAbsolutePath();
        Path evidence = Paths.get(args[1]).toAbsolutePath();
        Files.createDirectories(evidence);
        Map<String, SessionEntity> owned = new HashMap<>();
        owned.put("chat-a", new SessionEntity("chat-a", "alice", null));
        owned.put("chat-b", new SessionEntity("chat-b", "alice", null));
        owned.put("chat-c", new SessionEntity("chat-c", "bob", null));
        SessionService sessions = new SessionService() {
            @Override public SessionEntity findBySessionId(String id) { return owned.get(id); }
        };
        BrowserService browser = new BrowserService(sessions, runtime.toString(), evidence.resolve("artifacts").toString());
        AtomicInteger visits = new AtomicInteger();
        AtomicInteger submits = new AtomicInteger();
        CountDownLatch slowEntered = new CountDownLatch(1);
        CountDownLatch slowRelease = new CountDownLatch(1);
        ExecutorService executor = Executors.newCachedThreadPool();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(executor);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            if ("/slow".equals(path)) {
                slowEntered.countDown();
                try { slowRelease.await(20, TimeUnit.SECONDS); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            }
            if ("/submit".equals(path)) submits.incrementAndGet();
            if ("/".equals(path)) visits.incrementAndGet();
            String body = "<!doctype html><html lang='en'><head><meta charset='utf-8'><title>R13 LOCAL</title></head>"
                    + "<body style='font:24px sans-serif;padding:40px;background:#eef5ff'><h1>R13 LOCAL BROWSER</h1>"
                    + "<p id='stored'></p><label for='message'>Message</label><input id='message' name='message'>"
                    + "<button id='save'>Save locally</button><button id='submit'>Submit</button>"
                    + "<button id='delayed' disabled>Delayed submit</button><p id='receipt'>Ready</p>"
                    + "<a href='file:///etc/hosts'>Local file</a>"
                    + "<script>function show(){document.querySelector('#stored').textContent='Stored: '+"
                    + "(localStorage.getItem('r13')||'EMPTY')+' Cookie: '+(document.cookie||'EMPTY');}show();"
                    + "document.querySelector('#save').onclick=()=>{localStorage.setItem('r13',document.querySelector('#message').value);"
                    + "document.cookie='r13='+document.querySelector('#message').value;show();};"
                    + "document.querySelector('#submit').onclick=async()=>{await fetch('/submit',{method:'POST',body:document.querySelector('#message').value});"
                    + "document.querySelector('#receipt').textContent='Submitted '+document.querySelector('#message').value;};"
                    + "document.querySelector('#delayed').onclick=()=>fetch('/submit',{method:'POST'});</script></body></html>";
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            try {
                exchange.getResponseHeaders().set("Content-Type", "text/html;charset=UTF-8");
                exchange.sendResponseHeaders(200, bytes.length);
                try (OutputStream stream = exchange.getResponseBody()) { stream.write(bytes); }
            } finally { exchange.close(); }
        });
        server.start();
        String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
        AtomicBoolean allow = new AtomicBoolean(false);
        AtomicInteger confirmations = new AtomicInteger();
        ToolRegistry a = registry(browser, "alice", "chat-a", allow, confirmations);
        ToolRegistry b = registry(browser, "alice", "chat-b", allow, confirmations);
        ToolRegistry c = registry(browser, "bob", "chat-c", allow, confirmations);
        try {
            for (ToolDefinition tool : a.list()) {
                boolean interactive = Arrays.asList("browser_open", "browser_click", "browser_fill").contains(tool.name);
                check(tool.needsConfirm == interactive && tool.isWrite == interactive, "tool permission flags: " + tool.name);
                if (interactive) check(tool.riskClass == ToolRisk.ABSOLUTE, "interactive tools use the existing absolute policy");
            }
            a.setPermissionContext(new PermissionContext(PermissionMode.ALLOW_ALL, null));
            ToolResult denied = a.execute("browser_open", object("url", url));
            check(denied.rejectedByUser && visits.get() == 0 && confirmations.get() == 1,
                    "rejected confirmation prevents actual navigation even in allow-all mode");
            check(!a.execute("browser_read", new JSONObject()).success, "read before open is an explicit failure");
            allow.set(true);
            ToolResult opened = success(a, "browser_open", object("url", url));
            check(((JSONObject) opened.data).getString("title").equals("R13 LOCAL"), "real browser loads fixture title");
            Files.write(evidence.resolve("browser.json"), JSON.toJSONBytes(opened.data));
            ToolResult read = success(a, "browser_read", new JSONObject());
            check(read.summary.contains("R13 LOCAL BROWSER") && read.summary.contains("Stored: EMPTY Cookie: EMPTY"),
                    "DOM text reflects the real page");
            check(read.summary.contains("textbox") && read.summary.contains("Message") && read.summary.contains("button"),
                    "ARIA snapshot exposes accessible elements");
            success(a, "browser_fill", object("label", "Message", "value", "R13-ALICE"));
            success(a, "browser_click", object("role", "button", "name", "Save locally"));
            check(success(a, "browser_read", new JSONObject()).summary.contains("Stored: R13-ALICE Cookie: r13=R13-ALICE"),
                    "fill and click really update localStorage and cookies");
            allow.set(false);
            check(a.execute("browser_click", object("role", "button", "name", "Submit")).rejectedByUser,
                    "submit rejection propagates through ToolRegistry");
            check(submits.get() == 0, "rejected submit never reaches the server");
            allow.set(true);
            success(a, "browser_click", object("role", "button", "name", "Submit"));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (submits.get() == 0 && System.nanoTime() < deadline) Thread.sleep(10);
            check(submits.get() == 1, "confirmed click produces exactly one real HTTP submission");
            ToolResult receipt = a.execute("browser_read", new JSONObject());
            while (receipt.success && !receipt.summary.contains("Submitted R13-ALICE")
                    && System.nanoTime() < deadline) {
                Thread.sleep(20);
                receipt = a.execute("browser_read", new JSONObject());
            }
            check(receipt.success && receipt.summary.contains("Submitted R13-ALICE"),
                    "read-back confirms the asynchronous website receipt without resubmitting");

            success(b, "browser_open", object("url", url));
            success(c, "browser_open", object("url", url));
            check(success(b, "browser_read", new JSONObject()).summary.contains("Stored: EMPTY Cookie: EMPTY"),
                    "two chats of one user do not share cookies or storage");
            check(success(c, "browser_read", new JSONObject()).summary.contains("Stored: EMPTY Cookie: EMPTY"),
                    "two users do not share cookies or storage");
            check(success(a, "browser_read", new JSONObject()).summary.contains("R13-ALICE"), "first chat retains its own state");
            ToolRegistry forged = registry(browser, "bob", "chat-a", allow, confirmations);
            check(!forged.execute("browser_read", new JSONObject()).success, "service independently rejects another user's chat");
            check(!a.execute("browser_open", object("url", "file:///etc/hosts")).success, "file URLs are rejected");
            check(!a.execute("browser_open", object("url", "javascript:alert(1)")).success, "JavaScript URLs are rejected");
            check(!a.execute("browser_click", object("role", "link", "name", "Local file")).success,
                    "click cannot navigate to a file URL");
            check(!a.execute("browser_read", object("script", "process.exit(1)")).success,
                    "arbitrary scripts are not a tool operation");
            check(!a.execute("browser_open", object("url", url, "profile", "/tmp/profile")).success,
                    "profile injection is rejected");
            check(!a.execute("browser_open", object("url", url, "cdp", "http://127.0.0.1:9222")).success,
                    "CDP connection injection is rejected");
            check(!a.execute("browser_fill", object("selector", "input >> xpath=//body", "value", "x")).success,
                    "CSS locators cannot switch selector engines");
            check(!a.execute("browser_fill", object("selector", "input", "label", "Message", "value", "x")).success,
                    "ambiguous locator forms are rejected");

            int beforeRead = confirmations.get();
            ToolResult screenshot = success(a, "browser_screenshot", new JSONObject());
            check(confirmations.get() == beforeRead, "screenshot is a read operation without confirmation");
            JSONObject data = (JSONObject) screenshot.data;
            String id = data.getString("artifactId");
            byte[] png = browser.readArtifact("alice", "chat-a", id);
            BufferedImage image = ImageIO.read(new ByteArrayInputStream(png));
            check(image != null && image.getWidth() == 1280 && image.getHeight() == 800, "real PNG decodes at expected dimensions");
            Files.write(evidence.resolve("local-page.png"), png);
            check(data.getString("url").startsWith("/DocSystem/agent/browser/artifacts/chat-a/"),
                    "tool returns an authenticated application URL");
            MockMvc mvc = MockMvcBuilders.standaloneSetup(new BrowserArtifactController(browser)).build();
            String artifactPath = "/agent/browser/artifacts/chat-a/" + id;
            check(mvc.perform(MockMvcRequestBuilders.get(artifactPath)).andReturn().getResponse().getStatus() == 401,
                    "artifact controller rejects anonymous reads");
            check(mvc.perform(MockMvcRequestBuilders.get(artifactPath).session(session("bob")))
                    .andReturn().getResponse().getStatus() == 403, "artifact controller rejects another owner");
            MockHttpServletResponse ok = mvc.perform(MockMvcRequestBuilders.get(artifactPath).session(session("alice")))
                    .andReturn().getResponse();
            check(ok.getStatus() == 200 && Arrays.equals(png, ok.getContentAsByteArray()), "owner receives the exact PNG bytes");
            check("private, no-store".equals(ok.getHeader("Cache-Control")) && "nosniff".equals(ok.getHeader("X-Content-Type-Options")),
                    "artifact response has private cache and content-type boundaries");
            check(mvc.perform(MockMvcRequestBuilders.get("/agent/browser/artifacts/chat-b/" + id).session(session("alice")))
                    .andReturn().getResponse().getStatus() == 404, "artifact IDs cannot cross chats of the same user");
            try {
                browser.readArtifact("alice", "chat-a", "../worker.mjs");
                throw new AssertionError("path traversal accepted");
            } catch (java.io.FileNotFoundException expected) { check(true, "artifact path traversal rejected"); }
            owned.remove("chat-a");
            check(mvc.perform(MockMvcRequestBuilders.get(artifactPath).session(session("alice")))
                    .andReturn().getResponse().getStatus() == 403, "deleted chats no longer authorize retained artifacts");
            owned.put("chat-a", new SessionEntity("chat-a", "alice", null));

            RunCancellation blockedClick = new RunCancellation();
            CountDownLatch clicking = new CountDownLatch(1);
            Future<Boolean> clickCancelled = executor.submit(() -> {
                blockedClick.bind();
                try {
                    clicking.countDown();
                    b.execute("browser_click", object("role", "button", "name", "Delayed submit"));
                    return false;
                } catch (CancellationException expected) {
                    return true;
                } finally { blockedClick.unbind(); }
            });
            check(clicking.await(5, TimeUnit.SECONDS), "delayed click entered the real tool pipeline");
            Thread.sleep(200);
            blockedClick.cancel();
            check(clickCancelled.get(8, TimeUnit.SECONDS), "cancellation interrupts a waiting browser click");
            check(submits.get() == 1, "cancelled click did not submit a form");
            check(success(a, "browser_read", new JSONObject()).summary.contains("R13-ALICE"),
                    "click cancellation does not close another chat");
            success(b, "browser_open", object("url", url));

            RunCancellation cancellation = new RunCancellation();
            Future<Boolean> cancelled = executor.submit(() -> {
                cancellation.bind();
                try {
                    a.execute("browser_open", object("url", url + "slow"));
                    return false;
                } catch (CancellationException expected) {
                    return true;
                } finally { cancellation.unbind(); }
            });
            check(slowEntered.await(10, TimeUnit.SECONDS), "real navigation reached the controlled slow endpoint");
            cancellation.cancel();
            check(cancelled.get(8, TimeUnit.SECONDS), "run cancellation stops an in-flight browser action");
            check(!a.execute("browser_read", new JSONObject()).success, "cancelled chat has no usable old context");
            check(success(b, "browser_read", new JSONObject()).summary.contains("R13 LOCAL"), "cancelling one chat leaves another usable");
            slowRelease.countDown();
            success(a, "browser_open", object("url", url));
            check(success(a, "browser_read", new JSONObject()).summary.contains("Stored: EMPTY Cookie: EMPTY"),
                    "open after cancellation creates a fresh context");
            browser.cancel("alice", "chat-a");
            check(!a.execute("browser_read", new JSONObject()).success, "explicit idle cancellation closes only the selected chat");
            check(success(c, "browser_read", new JSONObject()).summary.contains("R13 LOCAL"),
                    "explicit idle cancellation preserves another user's browser");
            success(a, "browser_open", object("url", url));
            success(a, "browser_close", new JSONObject());
            check(!a.execute("browser_read", new JSONObject()).success, "close actually disposes the chat browser");
            success(a, "browser_open", object("url", url));
            check(success(a, "browser_read", new JSONObject()).summary.contains("Stored: EMPTY Cookie: EMPTY"),
                    "open after close creates a fresh context");
            check(submits.get() == 1, "no operation is silently replayed during cancellation or reopen");
            browser.cancel("alice", "chat-a");
            browser.purgeArtifacts("alice", "chat-a");
            check(mvc.perform(MockMvcRequestBuilders.get(artifactPath).session(session("alice")))
                    .andReturn().getResponse().getStatus() == 404, "purged real screenshot is no longer served");
            check(success(c, "browser_read", new JSONObject()).summary.contains("R13 LOCAL"),
                    "purging one chat preserves another user's live browser");
            JSONObject report = new JSONObject(true);
            report.put("checksPassed", checks);
            report.put("realBrowser", true);
            report.put("fixtureUrl", url);
            report.put("submissions", submits.get());
            report.put("confirmedOperations", confirmations.get());
            report.put("screenshot", "local-page.png");
            Files.write(evidence.resolve("result.json"), JSON.toJSONBytes(report));
            System.out.println("BrowserAcceptance: " + checks + " checks passed; real Chromium, loopback fixture, submissions=" + submits.get());
        } finally {
            browser.shutdown();
            slowRelease.countDown();
            server.stop(0);
            executor.shutdownNow();
        }
    }

    private static ToolRegistry registry(BrowserService browser, String user, String chat,
            AtomicBoolean allow, AtomicInteger confirmations) {
        ToolRegistry registry = new ToolRegistry();
        registry.registerAll(BrowserToolFactory.createTools(user, chat, browser, "/DocSystem"));
        registry.setConfirmGate((name, args) -> { confirmations.incrementAndGet(); return allow.get(); });
        return registry;
    }

    private static MockHttpSession session(String name) {
        User user = new User();
        user.setName(name);
        MockHttpSession session = new MockHttpSession();
        session.setAttribute("login_user", user);
        return session;
    }

    private static JSONObject object(String... pairs) {
        JSONObject object = new JSONObject();
        for (int i = 0; i < pairs.length; i += 2) object.put(pairs[i], pairs[i + 1]);
        return object;
    }

    private static ToolResult success(ToolRegistry registry, String name, JSONObject params) {
        ToolResult result = registry.execute(name, params);
        check(result.success, name + " succeeds: " + result.error);
        return result;
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        checks++;
    }
}
