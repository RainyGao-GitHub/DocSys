package com.DocSystem.agent.office;

import com.DocSystem.agent.browser.BrowserRuntime;
import com.DocSystem.agent.client.DocSysClient;
import com.DocSystem.agent.run.AgentRunService;
import com.DocSystem.agent.run.RunCancellation;
import com.DocSystem.agent.session.SessionEntity;
import com.DocSystem.agent.session.SessionService;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;

/** Offline service tests using injected processes and a monotonic idle clock. */
public class TestOfficeCoEditLifecycle {
    private static int checks;
    private static final byte[] PNG = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jRZkAAAAASUVORK5CYII=");

    public static void main(String[] args) throws Exception {
        testProtocolAndAuthorization();
        testReadOnlyWorker();
        testSpreadsheetAndPresentation();
        testBaseUrlIsolation();
        testExclusivityAndLimit();
        testIdleChatHandoff();
        testRoundRecordsBeforeClosingWorker();
        testRoundTrackFailureKeepsWorker();
        testSpreadsheetUndoRecord();
        testConcurrentOpen();
        testCancelWhileSaving();
        testCancelDuringWrite();
        testCancelDuringAuthorization();
        testRunCancellation();
        testIdleAndShutdown();
        testBrokenReplies();
        testUnresponsiveCommand();
        testArtifacts();
        System.out.println("TestOfficeCoEditLifecycle: " + checks
                + " checks passed; no Node, browser or subprocess launched");
    }

    private static void testRoundRecordsBeforeClosingWorker() throws Exception {
        try (Fixture f = new Fixture()) {
            AgentRunService runs = new AgentRunService();
            java.lang.reflect.Field sessions = AgentRunService.class.getDeclaredField("sessions");
            sessions.setAccessible(true);
            sessions.set(runs, f.sessions);
            AgentRunService.Run run = runs.start("chat-a", "alice", "Update the dispatch report");
            JSONObject args = target("report.docx");
            f.execute("chat-a", "read", args);
            FakeProcess worker = f.started.get(0);
            f.client.roundVersion = action -> {
                check(worker.isAlive() && worker.eofSignals.get() == 0, "round positions are recorded with the worker attached");
                boolean flushed = worker.requests.stream().anyMatch(r -> "flush".equals(r.getString("action")));
                check(flushed == "after".equals(action), "the after position includes the worker's flushed increments");
                return "before".equals(action) ? JSON.parseObject("{position:{key:'12',changesIndex:1},reference:{docId:55,dockey:'12',changesIndex:1},version:'before'}")
                        : JSON.parseObject("{position:{key:'12',changesIndex:2},changed:true,duringEdits:[]}");
            };
            worker.overrides.put("exec", JSON.parseObject(
                    "{success:true,data:{acknowledged:true,undo:{kind:'word-undo-v1',restores:[{label:'正文'}],inverses:[],blockers:[]}}}"));
            args.put("ops", JSON.parseArray("[{op:'set_paragraph_text'}]"));
            runs.attachWorker(run);
            try {
                check(f.execute("chat-a", "exec", args).getBooleanValue("success"), "the existing worker edits after the before snapshot");
                f.service.finishRound(run);
            } finally { runs.detachWorker(run); }
            JSONObject saved = f.service.roundToRestore("alice", "chat-a", run.id).getJSONArray("files").getJSONObject(0);
            check(saved.getLongValue("docId") == 55 && "12".equals(saved.getString("dockey"))
                    && saved.getIntValue("changesIndex") == 1,
                    "the round records the before reference instead of private bytes");
            check(saved.getJSONObject("after").getIntValue("changesIndex") == 2,
                    "the round compares the final journal position");
            check(saved.getJSONArray("undoBatches").size() == 1 && saved.getJSONArray("undoBatches").getJSONObject(0)
                    .getJSONArray("restores").getJSONObject(0).getString("label").equals("正文"),
                    "each exec receipt's undo payload is appended to the round file");
        }
    }

    /** A pre-dispatch baseline failure reports its own code, keeps the worker and dispatches nothing. */
    private static void testRoundTrackFailureKeepsWorker() throws Exception {
        try (Fixture f = new Fixture()) {
            AgentRunService runs = new AgentRunService();
            java.lang.reflect.Field sessions = AgentRunService.class.getDeclaredField("sessions");
            sessions.setAccessible(true);
            sessions.set(runs, f.sessions);
            AgentRunService.Run run = runs.start("chat-a", "alice", "Improve the memo");
            JSONObject args = target("memo.docx");
            f.execute("chat-a", "read", args);
            FakeProcess worker = f.started.get(0);
            f.client.roundVersion = action -> {
                throw new IllegalStateException("round-version unavailable");
            };
            args.put("ops", JSON.parseArray("[{op:'set_paragraph_text'}]"));
            runs.attachWorker(run);
            try {
                JSONObject reply = f.execute("chat-a", "exec", args);
                check(!reply.getBooleanValue("success") && "OFFICE_ROUND_TRACK_FAILED".equals(reply.getString("code")),
                        "a pre-dispatch baseline failure reports its own code: " + reply.getString("code"));
                check(reply.getString("message") != null && reply.getString("message").contains("round-version unavailable"),
                        "the envelope carries the underlying reason: " + reply.getString("message"));
                check(worker.isAlive() && worker.eofSignals.get() == 0 && worker.killSignals.get() == 0,
                        "the worker is neither stopped nor killed by a baseline failure");
                check(worker.requests.stream().noneMatch(request -> "exec".equals(request.getString("action"))),
                        "no edit is dispatched when the baseline cannot be recorded");
                f.client.roundVersion = action -> JSON.parseObject(
                        "{position:{key:'9',changesIndex:0},reference:{docId:9,dockey:'9',changesIndex:0}}");
                check(f.execute("chat-a", "exec", args).getBooleanValue("success"),
                        "the same worker completes the edit once the baseline is recordable");
            } finally { runs.detachWorker(run); }
        }
    }

    private static void testSpreadsheetUndoRecord() throws Exception {
        try (Fixture f = new Fixture()) {
            AgentRunService runs = new AgentRunService();
            java.lang.reflect.Field sessions = AgentRunService.class.getDeclaredField("sessions");
            sessions.setAccessible(true);
            sessions.set(runs, f.sessions);
            AgentRunService.Run run = runs.start("chat-b", "alice", "Sort the budget sheet");
            JSONObject args = target("budget.xlsx");
            f.execute("chat-b", "read", args);
            FakeProcess worker = f.started.get(0);
            f.client.roundVersion = action -> "before".equals(action)
                    ? JSON.parseObject("{position:{key:'31',changesIndex:1},reference:{docId:77,dockey:'31',changesIndex:1},version:'before'}")
                    : JSON.parseObject("{position:{key:'31',changesIndex:2},changed:true,duringEdits:[]}");
            worker.overrides.put("exec", JSON.parseObject(
                    "{success:true,data:{acknowledged:true,undo:{kind:'spreadsheet-undo-v1',restores:[{locationKey:'c:3:B2'}],inverses:[],blockers:[]}}}"));
            args.put("ops", JSON.parseArray("[{op:'set_range_values'}]"));
            runs.attachWorker(run);
            try {
                check(f.execute("chat-b", "exec", args).getBooleanValue("success"), "the spreadsheet worker applies the edit");
                f.service.finishRound(run);
            } finally { runs.detachWorker(run); }
            JSONObject saved = f.service.roundToRestore("alice", "chat-b", run.id).getJSONArray("files").getJSONObject(0);
            check(saved.getJSONArray("undoBatches").size() == 1 && "spreadsheet-undo-v1"
                    .equals(saved.getJSONArray("undoBatches").getJSONObject(0).getString("kind")),
                    "spreadsheet exec receipts append undo batches to the round file");
            JSONObject summary = OfficeUndoRecords.fileSummary(saved);
            check(summary.getBooleanValue("undoable") && summary.getIntValue("batches") == 1,
                    "an excel round with spreadsheet undo batches is undoable");
        }
    }

    private static void testIdleChatHandoff() throws Exception {
        try (Fixture f = new Fixture()) {
            java.util.Set<String> idle = ConcurrentHashMap.newKeySet();
            com.DocSystem.agent.run.AgentRunService runs = new com.DocSystem.agent.run.AgentRunService() {
                @Override public boolean handoffOfficeIfIdle(String chat, String username, java.util.function.Supplier<Boolean> action) {
                    return idle.contains(chat) && action.get();
                }
            };
            java.lang.reflect.Field field = OfficeCoEditService.class.getDeclaredField("runs");
            field.setAccessible(true); field.set(f.service, runs);
            JSONObject target = target("handoff.xlsx");
            f.execute("chat-a", "read", target);
            FakeProcess process = f.started.get(0);
            check("DOCUMENT_BUSY".equals(f.execute("chat-b", "read", target).getString("code")),
                    "an active chat retains its editor");
            idle.add("chat-a");
            check("DOCUMENT_BUSY".equals(f.service.execute("bob", "chat-c", f.client, "read", target).getString("code")),
                    "idle handoff never crosses users");
            check("DOCUMENT_BUSY".equals(f.execute("chat-b", "close", target).getString("code")),
                    "another chat cannot close an idle editor");
            JSONObject edit = JSON.parseObject(target.toJSONString()); edit.put("ops", new JSONArray());
            check("DOCUMENT_BUSY".equals(f.execute("chat-b", "exec", edit).getString("code")),
                    "a write cannot take ownership without a current read");
            f.client.denied = true;
            check("NO_PERMISSION".equals(f.execute("chat-b", "read", target).getString("code")) && process.isAlive(),
                    "handoff authorizes the new caller before changing ownership");
            f.client.denied = false;
            process.holdAction = "read"; process.written = new CountDownLatch(1);
            Future<JSONObject> activeRead = f.executor.submit(() -> f.execute("chat-a", "read", target));
            check(process.written.await(2, TimeUnit.SECONDS), "old chat is inside a read");
            check("DOCUMENT_BUSY".equals(f.execute("chat-b", "read", target).getString("code")),
                    "idle run status cannot interrupt an in-flight Office call");
            process.holdAction = null; process.respond(); activeRead.get(2, TimeUnit.SECONDS);
            check(f.execute("chat-b", "read", target).getBooleanValue("success"), "same user can read immediately after old chat is idle");
            check(f.started.size() == 1 && process.isAlive() && process.eofSignals.get() == 0
                    && process.requests.stream().filter(r -> "open".equals(r.getString("action"))).count() == 1,
                    "handoff preserves the live editor without closing or reopening");
            check(f.execute("chat-b", "exec", edit).getBooleanValue("success"), "new chat can edit its observed document");
            f.service.cancel("alice", "chat-a");
            check(process.isAlive(), "cancelling the former chat cannot close the new owner's editor");
            check("DOCUMENT_BUSY".equals(f.execute("chat-a", "read", target).getString("code")),
                    "former chat cannot retake an active new chat");
            idle.add("chat-b");
            check(f.execute("chat-a", "read", target).getBooleanValue("success"),
                    "original chat can reclaim an idle document");
            process.completeOnEof = false;
            Future<?> close = f.executor.submit(() -> f.service.cancel("alice", "chat-a"));
            check(process.terminated.await(1, TimeUnit.SECONDS), "old editor is saving on close");
            check("DOCUMENT_BUSY".equals(f.execute("chat-b", "read", target).getString("code")),
                    "even idle chats cannot transfer a saving or closing worker");
            process.finish(); close.get(2, TimeUnit.SECONDS);
        }
    }

    private static void testReadOnlyWorker() throws Exception {
        try (Fixture f = new Fixture()) {
            f.client.readOnly = true;
            JSONObject target = target("readonly.docx");
            check(f.execute("chat-a", "read", target).getBooleanValue("success")
                    && f.started.get(0).requests.get(0).getJSONObject("params").containsKey("viewLink"),
                    "read access opens a view worker");
            target.put("ops", new JSONArray());
            check("NO_EDIT_PERMISSION".equals(f.execute("chat-a", "exec", target).getString("code"))
                    && f.started.get(0).requests.size() == 2, "read-only edit never reaches the worker");
        }
    }

    private static void testProtocolAndAuthorization() throws Exception {
        try (Fixture f = new Fixture()) {
            JSONObject target = target("document.DOCX");
            target.put("path", "drafts//./review");
            JSONObject first = f.execute("chat-a", "read", target);
            check(first.getBooleanValue("success") && first.getLongValue("id") == 2
                    && first.getJSONObject("data").getBooleanValue("acknowledged"), "first action preserves its successful envelope");
            FakeProcess process = f.started.get(0);
            check(process.requests.size() == 2, "first read sends exactly open and read");
            JSONObject open = process.requests.get(0).getJSONObject("params");
            check(open.keySet().equals(new java.util.HashSet<>(Arrays.asList("baseUrl", "reposId", "path", "name", "ticket"))),
                    "open sends only documented fields, without cookies");
            check("drafts/review/".equals(open.getString("path")) && "drafts/review/".equals(f.client.paths.get(0)),
                    "worker and authorization use the same normalized path");
            check(open.getIntValue("reposId") == 1 && "test-ticket-1".equals(open.getString("ticket")), "open receives the fresh ticket");
            check(process.requests.get(1).getJSONObject("params").isEmpty(), "read has empty params");
            String expectedJava = Paths.get(System.getProperty("java.home"), "bin",
                    System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("win") ? "java.exe" : "java").toString();
            check(f.command.get(0).equals(expectedJava)
                    && f.command.contains("-Dplaywright.cli.dir=" + f.root.resolve("driver"))
                    && f.command.contains("-Dfile.encoding=UTF-8")
                    && f.command.get(f.command.size() - 1).equals(BrowserRuntime.OFFICE_WORKER),
                    "factory receives the service JVM, bundled driver and Office worker class");
            check(f.directory.equals(f.root.toFile()) && f.environment.size() == 3
                    && f.environment.containsKey("PATH") && f.environment.containsKey("PLAYWRIGHT_BROWSERS_PATH")
                    && "1".equals(f.environment.get("PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD")),
                    "worker has a clean, explicit environment that never downloads");

            RunCancellation completed = new RunCancellation();
            completed.bind();
            try { f.execute("chat-a", "read", target); }
            finally { completed.unbind(); }
            check(process.isAlive() && process.eofSignals.get() == 0, "normal run unbind leaves the live editor open");
            check(f.client.calls.get() == 2 && process.requests.size() == 3, "reused action revalidates without opening again");
            check(process.requests.get(2).getJSONObject("params").isEmpty(), "new validation ticket is never sent to an existing worker");

            JSONObject edit = JSON.parseObject(target.toJSONString());
            JSONArray ops = JSON.parseArray("[{\"op\":\"replace_text\",\"paragraph\":0,\"expectedText\":\"old\",\"find\":\"old\",\"replace\":\"new\"}]");
            edit.put("ops", ops);
            f.execute("chat-a", "exec", edit);
            JSONObject params = process.requests.get(3).getJSONObject("params");
            check(params.size() == 1 && params.get("ops") instanceof JSONArray && ops.equals(params.get("ops")), "exec forwards the actual ops array unchanged");

            JSONObject conflict = JSON.parseObject("{\"success\":false,\"code\":\"CONFLICT_OR_BUSY\",\"message\":\"段落已变化\",\"data\":{\"results\":[{\"index\":0,\"status\":\"conflict\"}]}}");
            process.overrides.put("exec", conflict);
            JSONObject failed = f.execute("chat-a", "exec", edit);
            check("CONFLICT_OR_BUSY".equals(failed.getString("code")) && !failed.getBooleanValue("success")
                    && failed.getJSONObject("data").equals(conflict.getJSONObject("data")), "operation failure retains its code, message and conflict receipt");
            check(process.requests.size() == 5 && process.isAlive(), "conflict is never retried or treated as a broken process");
            JSONObject partial = JSON.parseObject("{\"complete\":false,\"results\":[{\"index\":0,\"status\":\"applied\"},{\"index\":1,\"status\":\"conflict\"}]}");
            JSONObject partialReply = new JSONObject();
            partialReply.put("success", true);
            partialReply.put("data", partial);
            process.overrides.put("exec", partialReply);
            check(f.execute("chat-a", "exec", edit).getJSONObject("data").equals(partial), "successful transport preserves partial operation receipts");
            JSONObject alias = target("document.DOCX"); alias.put("path", "drafts/review/");
            check("DOCUMENT_BUSY".equals(f.execute("chat-b", "read", alias).getString("code")),
                    "normalized path aliases share the same document reservation");

            int before = f.client.calls.get();
            for (String path : Arrays.asList("../", "drafts/../", "/absolute/", "drafts\\", "C:/", "bad\npath/")) {
                JSONObject invalid = target("document.docx"); invalid.put("path", path);
                expect(IllegalArgumentException.class, () -> f.execute("chat-a", "read", invalid), "reject unsafe repository path");
            }
            for (String name : Arrays.asList("../document.docx", "folder/document.docx", "folder\\document.docx", "document.txt", "bad\u0000.docx")) {
                expect(IllegalArgumentException.class, () -> f.execute("chat-a", "read", target(name)), "reject unsafe or unsupported file name");
            }
            check(OfficeFormat.READ_ONLY_CODE.equals(f.execute("chat-a", "read", target("document.xls")).getString("code")),
                    "Legacy reads never open an editing worker");
            JSONObject stringOps = target("document.docx"); stringOps.put("ops", "[]");
            expect(IllegalArgumentException.class, () -> f.execute("chat-a", "exec", stringOps), "reject stringified ops");
            expect(SecurityException.class, () -> f.service.execute("bob", "chat-a", f.client, "read", target), "check chat ownership before authorization");
            check(f.client.calls.get() == before, "invalid paths and wrong owners never reach authorization");

            f.client.denied = true;
            JSONObject denied = f.execute("chat-a", "read", target);
            check("NO_PERMISSION".equals(denied.getString("code")) && !process.isAlive(), "revoked permission closes an existing editor without another operation");
            check(process.requests.size() == 6, "revocation sends no further worker request");
        }
    }

    private static void testSpreadsheetAndPresentation() throws Exception {
        try (Fixture f = new Fixture()) {
            JSONObject sheet = target("data.XLSX"); sheet.put("sheet", "Data"); sheet.put("range", "B2:D20");
            f.execute("chat-a", "read", sheet);
            FakeProcess cells = f.started.get(0);
            check("data.XLSX".equals(cells.requests.get(0).getJSONObject("params").getString("name")),
                    "spreadsheet filename reaches ticket-backed open");
            JSONObject selected = cells.requests.get(1).getJSONObject("params");
            check(selected.size() == 2 && "Data".equals(selected.getString("sheet")) && "B2:D20".equals(selected.getString("range")),
                    "spreadsheet read forwards its explicit worksheet and range");
            JSONObject slides = target("slides.pptx");
            f.execute("chat-a", "read", slides);
            check(f.started.size() == 2 && f.started.get(1).requests.get(1).getJSONObject("params").isEmpty(),
                    "presentations use the same worker lifecycle without spreadsheet selectors");
            check("DOCUMENT_BUSY".equals(f.execute("chat-b", "read", sheet).getString("code")),
                    "spreadsheet sharing obeys the same chat ownership restriction");
            f.client.denied = true;
            check("NO_PERMISSION".equals(f.execute("chat-a", "read", slides).getString("code")) && !f.started.get(1).isAlive(),
                    "revoked presentation permission closes its AI collaborator");
        }
    }

    private static void testUnresponsiveCommand() throws Exception {
        try (Fixture f = new Fixture()) {
            f.execute("chat-a", "read", target("timeout.docx"));
            FakeProcess process = f.started.get(0);
            process.overrides.put("exec", JSON.parseObject("{\"success\":false,\"code\":\"COMMAND_TIMEOUT\"}"));
            JSONObject args = target("timeout.docx"); args.put("ops", new JSONArray());
            JSONObject reply = f.execute("chat-a", "exec", args);
            check(!reply.getBooleanValue("success") && "COMMAND_TIMEOUT".equals(reply.getString("code")),
                    "an unresponsive command retains its uncertain failure receipt");
            check(!process.isAlive() && process.eofSignals.get() == 1 && process.requests.size() == 3,
                    "an unresponsive editor closes normally without retrying the command");
        }
    }

    private static void testBaseUrlIsolation() throws Exception {
        try (Fixture f = new Fixture()) {
            JSONObject args = target("same.docx");
            FakeClient first = new FakeClient("HTTP://LOCALHOST:80/DocSystem//");
            f.service.execute("alice", "chat-a", first, "read", args);
            check("http://localhost/DocSystem".equals(f.started.get(0).requests.get(0).getJSONObject("params").getString("baseUrl")),
                    "open receives a normalized scheme, host, default port and trailing slash");
            FakeClient alias = new FakeClient("http://localhost/DocSystem");
            check("DOCUMENT_BUSY".equals(f.service.execute("alice", "chat-b", alias, "read", args).getString("code")),
                    "equivalent base URLs reserve the same document across chats");
            f.service.execute("alice", "chat-a", alias, "read", args);
            check(f.started.size() == 1 && alias.calls.get() == 2, "base URL aliases reuse one worker and still revalidate");

            for (String baseUrl : Arrays.asList("http://localhost:81/DocSystem", "http://localhost/Another", "https://LOCALHOST:443/DocSystem/")) {
                JSONObject reply = f.service.execute("alice", "chat-b", new FakeClient(baseUrl), "read", args);
                check(reply.getBooleanValue("success"), "different ports, contexts and schemes isolate repository IDs");
            }
            check(f.started.size() == 4, "one document name can be distinct in four application bases");
            check("WORKER_LIMIT".equals(f.execute("chat-b", "read", args).getString("code")), "global limit spans application bases");
            f.service.execute("alice", "chat-a", alias, "close", args);
            check(!f.started.get(0).isAlive() && f.started.get(1).isAlive() && f.started.get(3).isAlive(),
                    "close targets only the normalized application base");
            f.service.cancel("alice", "chat-b");
            check(!f.started.get(1).isAlive() && !f.started.get(2).isAlive() && !f.started.get(3).isAlive(),
                    "chat cancellation closes its workers across application bases");

            f.service.execute("alice", "chat-a", new FakeClient("http://[::1]:80/"), "read", args);
            check("http://[::1]".equals(f.started.get(4).requests.get(0).getJSONObject("params").getString("baseUrl")),
                    "IPv6 loopback is accepted and normalized");
            for (String baseUrl : Arrays.asList("https://example.com/DocSystem", "file:///DocSystem", "//localhost/DocSystem",
                    "http://user:password@localhost/DocSystem", "http://localhost/DocSystem?x=1", "http://localhost/DocSystem#x",
                    "http://localhost/Doc%53ystem", "http://localhost/../DocSystem", "http://localhost:65536/DocSystem",
                    "http://localhost/DocSystem\\bad")) {
                FakeClient invalid = new FakeClient(baseUrl);
                expect(IllegalArgumentException.class, () -> f.service.execute("alice", "chat-a", invalid, "read", args),
                        "reject invalid application URLs before authorization or worker creation");
                check(invalid.calls.get() == 0 && f.started.size() == 5, "invalid URLs cause no authorization or worker side effects");
            }
        }
    }

    private static void testExclusivityAndLimit() throws Exception {
        try (Fixture f = new Fixture()) {
            f.execute("chat-a", "read", target("same.docx"));
            FakeProcess first = f.started.get(0);
            check("DOCUMENT_BUSY".equals(f.execute("chat-b", "read", target("same.docx")).getString("code")),
                    "another chat of the same user cannot take the document");
            check("DOCUMENT_BUSY".equals(f.service.execute("bob", "chat-c", f.client, "close", target("same.docx")).getString("code")),
                    "another user cannot close the document");
            check(first.isAlive() && first.eofSignals.get() == 0 && f.started.size() == 1, "rejected access preserves the current worker");
            for (String name : Arrays.asList("two.docx", "three.docx", "four.docx")) f.execute("chat-b", "read", target(name));
            check(f.started.size() == 4, "four documents can be active globally");
            check("WORKER_LIMIT".equals(f.service.execute("bob", "chat-c", f.client, "read", target("five.docx")).getString("code")),
                    "fifth worker is refused across users and chats");
            check(f.execute("chat-a", "read", target("same.docx")).getJSONObject("data").getBooleanValue("acknowledged"), "existing worker is usable at capacity");
            check(f.execute("chat-a", "close", target("same.docx")).getJSONObject("data").getBooleanValue("closed"), "close returns a successful envelope");
            check(!first.isAlive() && "close".equals(first.requests.get(3).getString("action"))
                    && first.requests.get(3).getJSONObject("params").isEmpty(), "explicit close uses the close protocol");
            f.service.execute("bob", "chat-c", f.client, "read", target("same.docx"));
            check(f.started.size() == 5, "a different chat can acquire the document after actual exit");
            f.service.cancel("alice", "chat-b");
            check(!f.started.get(1).isAlive() && !f.started.get(2).isAlive() && !f.started.get(3).isAlive()
                    && f.started.get(4).isAlive(), "cancel closes every document of one chat and preserves another owner");
            int started = f.started.size();
            int calls = f.client.calls.get();
            check(f.execute("chat-a", "close", target("absent.docx")).getJSONObject("data").getBooleanValue("closed")
                    && f.started.size() == started && f.client.calls.get() == calls + 1, "closing an absent worker still authorizes and never starts a process");
        }
    }

    private static void testConcurrentOpen() throws Exception {
        try (Fixture f = new Fixture()) {
            FakeProcess process = new FakeProcess();
            process.holdAction = "open";
            f.next = process;
            Future<JSONObject> first = f.executor.submit(() -> f.execute("chat-a", "read", target("same.docx")));
            check(process.written.await(2, TimeUnit.SECONDS), "first open is pending");
            check("DOCUMENT_BUSY".equals(f.execute("chat-b", "read", target("same.docx")).getString("code")), "pending open reserves the document");
            Future<JSONObject> second = f.executor.submit(() -> f.execute("chat-a", "read", target("same.docx")));
            check(f.client.awaitCalls(3), "same-chat second operation has revalidated");
            process.holdAction = null;
            process.respond();
            check(first.get(2, TimeUnit.SECONDS).getJSONObject("data").getBooleanValue("acknowledged")
                    && second.get(2, TimeUnit.SECONDS).getJSONObject("data").getBooleanValue("acknowledged"), "same-chat concurrent actions share the page");
            check(f.started.size() == 1 && process.requests.size() == 3
                    && "open".equals(process.requests.get(0).getString("action")), "open and following actions are serialized without duplicate opens");
        }
    }

    private static void testCancelWhileSaving() throws Exception {
        try (Fixture f = new Fixture()) {
            f.execute("chat-a", "read", target("saving.docx"));
            FakeProcess process = f.started.get(0);
            process.completeOnEof = false;
            process.holdAction = "exec";
            process.written = new CountDownLatch(1);
            JSONObject edit = target("saving.docx"); edit.put("ops", new JSONArray());
            Future<?> call = f.executor.submit(() -> {
                expect(CancellationException.class, () -> f.execute("chat-a", "exec", edit), "in-flight operation observes chat cancellation");
                return null;
            });
            check(process.written.await(2, TimeUnit.SECONDS), "operation is waiting for its worker reply");
            Future<?> cancel = f.executor.submit(() -> f.service.cancel("alice", "chat-a"));
            check(process.terminated.await(1, TimeUnit.SECONDS), "cancel sends EOF without waiting for the operation lock");
            check(process.isAlive() && !cancel.isDone(), "graceful stop waits while the worker saves");
            check("DOCUMENT_BUSY".equals(f.execute("chat-b", "read", target("saving.docx")).getString("code")), "another chat is blocked while EOF save is active");
            check("WORKER_CLOSING".equals(f.execute("chat-a", "read", target("saving.docx")).getString("code")), "cancelled chat cannot reuse the closing page");
            for (String name : Arrays.asList("two.docx", "three.docx", "four.docx")) f.execute("chat-b", "read", target(name));
            check("WORKER_LIMIT".equals(f.execute("chat-b", "read", target("five.docx")).getString("code")), "saving process still consumes its global slot");
            process.finish();
            cancel.get(2, TimeUnit.SECONDS);
            call.get(2, TimeUnit.SECONDS);
            check(process.eofSignals.get() == 1 && process.killSignals.get() == 0, "concurrent stop paths send EOF once and allow graceful exit");
            f.execute("chat-b", "read", target("saving.docx"));
            check(f.started.size() == 5, "actual process exit releases the document and slot");
        }

        try (Fixture f = new Fixture()) {
            FakeProcess process = new FakeProcess();
            process.completeOnEof = false;
            process.completeOnKill = false;
            process.expireGrace = true;
            f.next = process;
            f.execute("chat-a", "read", target("slow-exit.docx"));
            f.service.cancel("alice", "chat-a");
            check(process.killSignals.get() == 1 && process.isAlive(), "expired grace requests force stop without assuming process exit");
            check("DOCUMENT_BUSY".equals(f.execute("chat-b", "read", target("slow-exit.docx")).getString("code")), "force-stop request retains document reservation until actual exit");
            process.finish();
            f.service.removeExitedWorkers();
            f.execute("chat-b", "read", target("slow-exit.docx"));
            check(f.started.size() == 2, "sweep releases the slot once the forced worker actually exits");
        }

        try (Fixture f = new Fixture()) {
            FakeProcess process = new FakeProcess();
            process.completeOnEof = false;
            process.completeOnKill = false;
            process.expireGrace = true;
            f.next = process;
            f.execute("chat-a", "read", target("closing.docx"));
            JSONObject reply = f.execute("chat-a", "close", target("closing.docx"));
            check(!reply.getBooleanValue("success") && "WORKER_CLOSE_TIMEOUT".equals(reply.getString("code"))
                    && reply.getJSONObject("data").getBooleanValue("closed"),
                    "close acknowledgement cannot report successful shutdown while the process remains alive");
            check("DOCUMENT_BUSY".equals(f.execute("chat-b", "read", target("closing.docx")).getString("code")),
                    "explicit close also retains its reservation until actual process exit");
        }
    }

    private static void testCancelDuringWrite() throws Exception {
        try (Fixture f = new Fixture()) {
            f.execute("chat-a", "read", target("writing.docx"));
            FakeProcess process = f.started.get(0);
            process.failWriteAction = "exec";
            process.written = new CountDownLatch(1);
            JSONObject edit = target("writing.docx"); edit.put("ops", new JSONArray());
            Future<?> waiting = f.executor.submit(() -> {
                expect(CancellationException.class, () -> f.execute("chat-a", "exec", edit),
                        "pipe failure during cancellation remains a cancellation result");
                return null;
            });
            check(process.written.await(2, TimeUnit.SECONDS), "operation is writing to the worker pipe");
            f.service.cancel("alice", "chat-a");
            waiting.get(2, TimeUnit.SECONDS);
            check(!process.isAlive() && process.eofSignals.get() == 1 && process.requests.size() == 3,
                    "cancelled pipe write closes gracefully without retry");
        }
    }

    private static void testCancelDuringAuthorization() throws Exception {
        try (Fixture f = new Fixture()) {
            f.client.authorizationGate = new CountDownLatch(1);
            Future<?> waiting = f.executor.submit(() -> {
                expect(CancellationException.class, () -> f.execute("chat-a", "read", target("pending.docx")), "cancel also covers authorization before process creation");
                return null;
            });
            check(f.client.authorizationEntered.await(2, TimeUnit.SECONDS), "authorization is pending before any worker exists");
            f.service.cancel("alice", "chat-a");
            f.client.authorizationGate.countDown();
            waiting.get(2, TimeUnit.SECONDS);
            check(f.started.isEmpty(), "a cancelled authorization cannot later create a worker");
            f.client.authorizationGate = null;
            check(f.execute("chat-a", "read", target("pending.docx")).getJSONObject("data").getBooleanValue("acknowledged"), "a later independent call is allowed after cancellation");
        }
    }

    private static void testRunCancellation() throws Exception {
        try (Fixture f = new Fixture()) {
            f.execute("chat-a", "read", target("run.docx"));
            FakeProcess process = f.started.get(0);
            process.holdAction = "read";
            process.written = new CountDownLatch(1);
            RunCancellation cancellation = new RunCancellation();
            Future<?> waiting = f.executor.submit(() -> {
                cancellation.bind();
                try { expect(CancellationException.class, () -> f.execute("chat-a", "read", target("run.docx")), "polling observes RunCancellation"); }
                finally { cancellation.unbind(); }
                return null;
            });
            check(process.written.await(2, TimeUnit.SECONDS), "run operation is waiting for a response");
            cancellation.cancel();
            waiting.get(2, TimeUnit.SECONDS);
            check(!process.isAlive() && process.eofSignals.get() == 1 && process.killSignals.get() == 0,
                    "run cancellation closes through EOF instead of registered force-kill");
        }
    }

    private static void testIdleAndShutdown() throws Exception {
        try (Fixture f = new Fixture()) {
            f.execute("chat-a", "read", target("idle.docx"));
            FakeProcess idle = f.started.get(0);
            f.clock.addAndGet(TimeUnit.SECONDS.toNanos(119));
            f.service.removeExitedWorkers();
            check(idle.isAlive(), "119-second idle editor is retained");
            f.clock.addAndGet(TimeUnit.SECONDS.toNanos(1));
            f.service.removeExitedWorkers();
            check(!idle.isAlive() && idle.eofSignals.get() == 1, "120-second idle editor closes gracefully");

            f.execute("chat-a", "read", target("busy.docx"));
            FakeProcess busy = f.started.get(1);
            busy.holdAction = "read";
            busy.written = new CountDownLatch(1);
            Future<JSONObject> waiting = f.executor.submit(() -> f.execute("chat-a", "read", target("busy.docx")));
            check(busy.written.await(2, TimeUnit.SECONDS), "busy worker is waiting in an actual service call");
            f.clock.addAndGet(TimeUnit.SECONDS.toNanos(200));
            long started = System.nanoTime();
            f.service.removeExitedWorkers();
            check(System.nanoTime() - started < TimeUnit.SECONDS.toNanos(1) && busy.isAlive(), "sweep skips an in-flight action without waiting on its lock");
            busy.holdAction = null;
            busy.respond();
            waiting.get(2, TimeUnit.SECONDS);
            f.service.removeExitedWorkers();
            check(busy.isAlive(), "action completion starts a new idle interval");
            f.clock.addAndGet(TimeUnit.SECONDS.toNanos(119));
            f.service.removeExitedWorkers();
            check(busy.isAlive(), "recently completed action survives until its own idle deadline");
            f.clock.addAndGet(TimeUnit.SECONDS.toNanos(1));
            f.service.removeExitedWorkers();
            check(!busy.isAlive(), "completed action closes at the new 120-second deadline");

            f.execute("chat-a", "read", target("crashed.docx"));
            f.started.get(2).finish();
            f.service.removeExitedWorkers();
            f.execute("chat-b", "read", target("crashed.docx"));
            f.execute("chat-a", "read", target("shutdown.docx"));
            f.service.shutdown();
            check(!f.started.get(3).isAlive() && !f.started.get(4).isAlive(), "shutdown stops workers belonging to all chats");
            check("SERVICE_STOPPED".equals(f.execute("chat-a", "read", target("new.docx")).getString("code")), "shutdown rejects new process creation");
        }
    }

    private static void testBrokenReplies() throws Exception {
        try (Fixture f = new Fixture()) {
            f.execute("chat-a", "read", target("broken.docx"));
            FakeProcess process = f.started.get(0);
            process.rawReply = "{bad-json";
            expect(IOException.class, () -> f.execute("chat-a", "read", target("broken.docx")), "malformed reply breaks the connection explicitly");
            check(process.requests.size() == 3 && !process.isAlive() && f.started.size() == 1, "broken reply closes the page and never retries the action");
            f.execute("chat-b", "read", target("broken.docx"));
            check(f.started.size() == 2, "a later explicit read can open after the broken worker exits");
            FakeProcess mismatch = f.started.get(1);
            mismatch.rawReply = "{\"id\":999,\"success\":true,\"data\":{}}";
            expect(IOException.class, () -> f.execute("chat-b", "read", target("broken.docx")), "mismatched request IDs never become operation results");
        }
    }

    private static void testArtifacts() throws Exception {
        try (Fixture f = new Fixture()) {
            check(f.service.sweepExpiredArtifacts() == 0, "missing screenshot root is a no-op");
            f.service.purgeArtifacts("alice", "chat-a");
            check(!Files.exists(f.root.resolve("office-artifacts")), "purging absent screenshots creates no directory");
            JSONObject target = target("screen.docx"); target.put("page", 2);
            JSONObject screenshot = f.execute("chat-a", "screenshot", target).getJSONObject("data");
            check(f.started.get(0).requests.get(1).getJSONObject("params").getIntValue("page") == 2,
                    "screenshot forwards the requested document page");
            String id = screenshot.getString("artifactId");
            check(id != null && !screenshot.containsKey("png") && "image/png".equals(screenshot.getString("mime"))
                    && screenshot.getIntValue("bytes") == PNG.length, "screenshot returns private artifact metadata instead of base64");
            check(Arrays.equals(PNG, f.service.readArtifact("alice", "chat-a", id)), "owner reads the validated PNG");
            Path file = findArtifact(f.root, id);
            Path directory = file.getParent();
            check(directory.getFileName().toString().matches("[0-9a-f]{64}"), "artifact owner directory is hashed");
            if (Files.getFileStore(file).supportsFileAttributeView("posix")) {
                check(Files.getPosixFilePermissions(file).equals(PosixFilePermissions.fromString("rw-------"))
                        && Files.getPosixFilePermissions(directory).equals(PosixFilePermissions.fromString("rwx------"))
                        && Files.getPosixFilePermissions(directory.getParent()).equals(PosixFilePermissions.fromString("rwx------")),
                        "screenshots and directories have private permissions");
            }
            FileTime created = Files.getLastModifiedTime(file);
            f.service.readArtifact("alice", "chat-a", id);
            check(created.equals(Files.getLastModifiedTime(file)), "reads never extend artifact retention");
            Files.setLastModifiedTime(file, FileTime.fromMillis(System.currentTimeMillis() - TimeUnit.DAYS.toMillis(7)
                    + TimeUnit.MINUTES.toMillis(1)));
            FileTime nearExpiry = Files.getLastModifiedTime(file);
            check(Arrays.equals(PNG, f.service.readArtifact("alice", "chat-a", id)),
                    "artifact remains readable just before seven days on the actual wall clock");
            check(nearExpiry.equals(Files.getLastModifiedTime(file)), "near-expiry reads do not reset the retention clock");
            Files.setLastModifiedTime(file, FileTime.fromMillis(System.currentTimeMillis() - TimeUnit.DAYS.toMillis(7)));
            FileTime expiresNow = Files.getLastModifiedTime(file);
            expect(FileNotFoundException.class, () -> f.service.readArtifact("alice", "chat-a", id),
                    "artifact is inaccessible at seven days without waiting for a sweep");
            check(Files.exists(file) && expiresNow.equals(Files.getLastModifiedTime(file)),
                    "expired reads leave the file and mtime for scheduled reaping");
            Files.setLastModifiedTime(file, created);
            expect(SecurityException.class, () -> f.service.readArtifact("bob", "chat-a", id), "wrong user cannot read screenshots");
            expect(FileNotFoundException.class, () -> f.service.readArtifact("alice", "chat-b", id), "same user cannot read another chat's screenshot");
            expect(FileNotFoundException.class, () -> f.service.readArtifact("alice", "chat-a", "../" + id), "artifact traversal is rejected");
            expect(SecurityException.class, () -> f.service.purgeArtifacts("bob", "chat-a"), "wrong owner cannot purge screenshots");

            JSONObject other = f.execute("chat-b", "screenshot", target("other.docx")).getJSONObject("data");
            Path otherFile = findArtifact(f.root, other.getString("artifactId"));
            Path expired = directory.resolve(UUID.randomUUID() + ".png");
            Files.write(expired, PNG);
            Files.setLastModifiedTime(expired, FileTime.fromMillis(System.currentTimeMillis() - TimeUnit.DAYS.toMillis(8)));
            expect(FileNotFoundException.class, () -> f.service.readArtifact("alice", "chat-a",
                    expired.getFileName().toString().replace(".png", "")),
                    "overdue PNG is inaccessible before scheduled cleanup");
            check(Files.exists(expired), "overdue PNG remains available to the retention sweep");
            Path unrelated = directory.resolve("notes.txt");
            Files.write(unrelated, new byte[] {1});
            Files.setLastModifiedTime(unrelated, Files.getLastModifiedTime(expired));
            Path outside = f.root.resolve("outside.png"); Files.write(outside, PNG);
            Files.setLastModifiedTime(outside, Files.getLastModifiedTime(expired));
            Path link = directory.resolve(UUID.randomUUID() + ".png"), linkedDirectory = null;
            boolean symlinks = false;
            try {
                Files.createSymbolicLink(link, outside);
                linkedDirectory = directory.getParent().resolve(String.join("", Collections.nCopies(64, "f")));
                Files.createSymbolicLink(linkedDirectory, f.root.resolve("bin"));
                symlinks = true;
            } catch (java.nio.file.FileSystemException privilege) {
                // Windows without the symlink privilege cannot plant the fixtures; skip the link checks.
                System.out.println("[SKIP] symlink retention checks require symlink privilege");
            }
            check(f.service.sweepExpiredArtifacts() == 1 && !Files.exists(expired), "retention sweep removes only PNG files older than seven days");
            check(Files.exists(file) && Files.exists(otherFile) && Files.exists(unrelated) && Files.exists(outside)
                    && (!symlinks || Files.isSymbolicLink(link) && Files.isSymbolicLink(linkedDirectory)), "retention preserves younger files, unrelated files and symlink targets");
            if (symlinks) {
                expect(FileNotFoundException.class, () -> f.service.readArtifact("alice", "chat-a", link.getFileName().toString().replace(".png", "")),
                        "artifact reads never follow symlinks");
            }
            f.service.purgeArtifacts("alice", "chat-a");
            check(!Files.exists(directory) && Files.exists(otherFile) && Files.exists(outside), "purge deletes one chat and preserves other chats and symlink targets");
            f.owned.remove("chat-b");
            expect(SecurityException.class, () -> f.service.readArtifact("alice", "chat-b", other.getString("artifactId")), "deleted chat loses screenshot access");
            expect(SecurityException.class, () -> f.service.purgeArtifacts("alice", "chat-b"), "purge requires a surviving owned chat record");

            FakeProcess process = f.started.get(0);
            JSONObject bad = new JSONObject(); bad.put("success", true);
            JSONObject data = new JSONObject(); data.put("png", "not-base64"); bad.put("data", data);
            process.overrides.put("screenshot", bad);
            expect(IOException.class, () -> f.execute("chat-a", "screenshot", target("screen.docx")), "invalid base64 screenshots fail before storage");
            check(!process.isAlive(), "invalid screenshot response closes the worker");
        }
    }

    private static JSONObject target(String name) {
        JSONObject args = new JSONObject(); args.put("vid", 1); args.put("path", ""); args.put("name", name); return args;
    }

    private static Path findArtifact(Path root, String id) throws IOException {
        try (Stream<Path> files = Files.walk(root.resolve("office-artifacts"))) {
            return files.filter(path -> (id + ".png").equals(path.getFileName().toString())).findFirst()
                    .orElseThrow(() -> new AssertionError("artifact not stored"));
        }
    }

    private static synchronized void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        checks++;
    }

    @FunctionalInterface
    private interface CheckedAction { void run() throws Exception; }

    private static void expect(Class<? extends Exception> type, CheckedAction action, String message) throws Exception {
        try { action.run(); }
        catch (Exception e) {
            if (!type.isInstance(e)) throw e;
            check(true, message); return;
        }
        throw new AssertionError(message);
    }

    private static final class Fixture implements AutoCloseable {
        final Path root = Files.createTempDirectory("docsys-office-lifecycle-");
        final Map<String, SessionEntity> owned = new ConcurrentHashMap<>();
        final FakeClient client = new FakeClient();
        final List<FakeProcess> started = new CopyOnWriteArrayList<>();
        final AtomicLong clock = new AtomicLong(TimeUnit.SECONDS.toNanos(1000));
        final ExecutorService executor = Executors.newCachedThreadPool();
        final OfficeCoEditService service;
        final SessionService sessions;
        volatile FakeProcess next;
        volatile List<String> command;
        volatile Map<String, String> environment;
        volatile java.io.File directory;

        Fixture() throws IOException {
            owned.put("chat-a", new SessionEntity("chat-a", "alice", null));
            owned.put("chat-b", new SessionEntity("chat-b", "alice", null));
            owned.put("chat-c", new SessionEntity("chat-c", "bob", null));
            Files.createDirectories(root.resolve("lib"));
            Files.createDirectories(root.resolve("driver/package"));
            Files.write(root.resolve("driver/node"), "Fake binary; must never execute.".getBytes(StandardCharsets.UTF_8));
            if (!root.resolve("driver/node").toFile().setExecutable(true)) throw new IOException("Cannot mark fake driver executable");
            Files.write(root.resolve("driver/package/cli.js"), new byte[0]);
            Files.write(root.resolve("worker.jar"), new byte[0]);
            for (String jar : new String[]{"playwright.jar", "driver.jar", "gson.jar"}) Files.write(root.resolve("lib").resolve(jar), new byte[0]);
            Files.createDirectories(root.resolve("browsers"));
            sessions = new SessionService() {
                @Override public SessionEntity findBySessionId(String id) { return owned.get(id); }
                @Override public synchronized boolean putMetaJson(String id, String key, Object value) {
                    SessionEntity session = owned.get(id);
                    JSONObject metadata = session.getMetadata() == null ? new JSONObject() : JSON.parseObject(session.getMetadata());
                    metadata.put(key, value);
                    session.setMetadata(metadata.toJSONString());
                    return true;
                }
            };
            service = new OfficeCoEditService(sessions, root.toString(), builder -> {
                command = new ArrayList<>(builder.command()); environment = new HashMap<>(builder.environment()); directory = builder.directory();
                FakeProcess process = next == null ? new FakeProcess() : next;
                next = null; started.add(process); return process;
            }, clock::get);
        }

        JSONObject execute(String chat, String action, JSONObject args) throws Exception {
            return service.execute("alice", chat, client, action, args);
        }

        @Override public void close() throws Exception {
            if (client.authorizationGate != null) client.authorizationGate.countDown();
            for (FakeProcess process : started) process.finish();
            service.shutdown();
            executor.shutdownNow();
            if (!executor.awaitTermination(2, TimeUnit.SECONDS)) throw new AssertionError("test executor did not stop");
            try (Stream<Path> files = Files.walk(root)) {
                for (Path path : (Iterable<Path>) files.sorted(Comparator.reverseOrder())::iterator) Files.deleteIfExists(path);
            }
        }
    }

    private static final class FakeClient extends DocSysClient {
        final AtomicInteger calls = new AtomicInteger();
        final List<String> paths = new CopyOnWriteArrayList<>();
        final CountDownLatch authorizationEntered = new CountDownLatch(1);
        volatile CountDownLatch authorizationGate;
        volatile boolean denied, readOnly;
        java.util.function.Function<String, JSONObject> roundVersion;

        FakeClient() { this("http://127.0.0.1:1/DocSystem"); }
        FakeClient(String baseUrl) { super(baseUrl); }

        @Override public Map<String, Object> officeRoundVersion(JSONObject target, String action, JSONObject before) {
            JSONObject response = new JSONObject();
            response.put("success", true);
            response.put("data", roundVersion.apply(action));
            return response;
        }

        @Override public JSONObject getOfficeAccess(Integer vid, String path, String name) throws Exception {
            calls.incrementAndGet(); paths.add(path);
            authorizationEntered.countDown();
            CountDownLatch gate = authorizationGate;
            if (gate != null && !gate.await(2, TimeUnit.SECONDS)) throw new AssertionError("authorization gate timed out");
            return denied ? JSON.parseObject("{success:false,errorCode:'NO_PERMISSION'}")
                    : JSON.parseObject("{success:true,data:{editable:" + !readOnly + "}}");
        }

        @Override public Map<String, Object> getAIOfficeTicket(Integer vid, String path, String name) {
            return JSON.parseObject("{status:'ok',data:{ticket:'test-ticket-1'}}");
        }

        @Override public JSONObject getOfficeViewLink(Integer vid, String path, String name) {
            return JSON.parseObject("{status:'ok',data:{editEn:0}}");
        }

        boolean awaitCalls(int expected) throws InterruptedException {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (calls.get() < expected && System.nanoTime() < deadline) Thread.sleep(5);
            return calls.get() >= expected;
        }
    }

    private static final class FakeProcess extends Process {
        final PipedInputStream output = new PipedInputStream(16384);
        final PipedOutputStream response = new PipedOutputStream(output);
        final List<JSONObject> requests = new CopyOnWriteArrayList<>();
        final Map<String, JSONObject> overrides = new ConcurrentHashMap<>();
        final CountDownLatch terminated = new CountDownLatch(1);
        final AtomicInteger eofSignals = new AtomicInteger();
        final AtomicInteger killSignals = new AtomicInteger();
        volatile CountDownLatch written = new CountDownLatch(1);
        volatile boolean alive = true;
        volatile boolean completeOnEof = true;
        volatile boolean completeOnKill = true;
        volatile boolean expireGrace;
        volatile String holdAction;
        volatile String failWriteAction;
        volatile String rawReply;
        volatile JSONObject lastRequest;
        final OutputStream input = new ByteArrayOutputStream() {
            @Override public void close() {
                eofSignals.incrementAndGet(); terminated.countDown();
                if (completeOnEof) finish();
            }
            @Override public synchronized void flush() throws IOException {
                String line = toString("UTF-8").trim();
                if (line.isEmpty()) return;
                reset();
                lastRequest = JSON.parseObject(line);
                requests.add(lastRequest);
                String action = lastRequest.getString("action");
                if (action.equals(failWriteAction)) {
                    written.countDown();
                    try {
                        if (!terminated.await(2, TimeUnit.SECONDS)) throw new AssertionError("write cancellation timed out");
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    throw new IOException("Pipe closed on EOF");
                }
                if (!action.equals(holdAction)) respond();
                written.countDown();
            }
        };

        FakeProcess() throws IOException { }

        synchronized void respond() throws IOException {
            String line = rawReply;
            if (line == null) {
                String action = lastRequest.getString("action");
                JSONObject reply = overrides.get(action);
                reply = reply == null ? new JSONObject() : JSON.parseObject(JSON.toJSONString(reply,
                        com.alibaba.fastjson.serializer.SerializerFeature.WriteMapNullValue));
                reply.put("id", lastRequest.get("id"));
                if (!reply.containsKey("success")) {
                    reply.put("success", true);
                    JSONObject data = new JSONObject();
                    data.put("acknowledged", true);
                    if ("close".equals(action)) data.put("closed", true);
                    if ("screenshot".equals(action)) data.put("png", Base64.getEncoder().encodeToString(PNG));
                    reply.put("data", data);
                }
                line = JSON.toJSONString(reply, com.alibaba.fastjson.serializer.SerializerFeature.WriteMapNullValue);
            }
            response.write((line + "\n").getBytes(StandardCharsets.UTF_8));
            response.flush();
        }

        synchronized void finish() {
            if (!alive) return;
            alive = false;
            try { response.close(); } catch (IOException ignored) { }
            notifyAll();
        }

        @Override public OutputStream getOutputStream() { return input; }
        @Override public InputStream getInputStream() { return output; }
        @Override public InputStream getErrorStream() { return new ByteArrayInputStream(new byte[0]); }
        @Override public synchronized int waitFor() throws InterruptedException {
            while (alive) wait();
            return 0;
        }
        @Override public synchronized boolean waitFor(long timeout, TimeUnit unit) throws InterruptedException {
            if (expireGrace) return !alive;
            long deadline = System.nanoTime() + unit.toNanos(timeout);
            while (alive) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) return false;
                TimeUnit.NANOSECONDS.timedWait(this, remaining);
            }
            return true;
        }
        @Override public int exitValue() {
            if (alive) throw new IllegalThreadStateException();
            return 0;
        }
        @Override public boolean isAlive() { return alive; }
        @Override public void destroy() {
            throw new AssertionError("Normal shutdown must preserve worker transport pipes");
        }
        @Override public Process destroyForcibly() {
            killSignals.incrementAndGet();
            if (completeOnKill) finish();
            return this;
        }
    }
}
