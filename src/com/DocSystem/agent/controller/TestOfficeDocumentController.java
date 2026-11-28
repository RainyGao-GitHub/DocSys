package com.DocSystem.agent.controller;

import com.DocSystem.common.Path;
import com.DocSystem.common.entity.ReposAccess;
import com.DocSystem.entity.Doc;
import com.DocSystem.entity.DocAuth;
import com.DocSystem.entity.Repos;
import com.DocSystem.entity.User;
import com.DocSystem.websocket.DocData;
import com.DocSystem.websocket.RestoreAwareOfficeSocket;
import com.DocSystem.agent.core.AgentResponse;
import com.DocSystem.entity.LogEntry;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import com.DocSystem.websocket.entity.OfficeEditorLock;
import com.DocSystem.websocket.entity.OfficeUser;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Base64;
import java.util.concurrent.ConcurrentHashMap;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.servlet.http.HttpSession;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import util.ReturnAjax;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Real controller, filesystem capture and Office locks; fake permissions and converter. */
public class TestOfficeDocumentController {
    private static int checks;

    public static void main(String[] args) throws Exception {
        FakeController controller = new FakeController();
        MockMvc mvc = MockMvcBuilders.standaloneSetup(controller).build();
        MockHttpSession alice = session(101);
        try {
            permissions(mvc, controller, alice);
            repository(mvc, controller, alice);
            collaborative(mvc, controller, alice);
            failures(mvc, controller, alice);
            conversionIsolation(mvc, controller, alice);
            openEditorRound(controller, alice);
            ownSessionSave(controller, alice);
            roundConflictLeavesAllFiles(controller, alice);
            restoreRetiresBothVersions(mvc, controller, alice);
            System.out.println("TestOfficeDocumentController: " + checks + " checks passed");
        } finally {
            controller.reset();
        }
    }

    private static void restoreRetiresBothVersions(MockMvc mvc, FakeController c, MockHttpSession alice) throws Exception {
        c.reset();
        c.open();
        DocData first = c.active;
        java.nio.file.Path file = c.real.resolve("deck.pptx");
        Files.write(file, new byte[]{44});
        c.open();
        DocData second = c.active;
        try {
            failed(call(mvc, "document-state", alice, 7, "", "deck.pptx"), 409, "OFFICE_STATE_UNAVAILABLE");
            JSONArray files = JSON.parseArray("[{target:{vid:7,path:'',name:'deck.pptx'},before:'baseline',after:{repositoryVersion:'round'},snapshot:'private'}]");
            files.getJSONObject(0).put("bytes", new byte[]{42, 43});
            files.getJSONObject(0).put("duringEdits", JSON.parseArray("[{user:'peer',time:102}]"));
            org.springframework.mock.web.MockHttpServletRequest request = new org.springframework.mock.web.MockHttpServletRequest();
            request.setSession(alice);
            c.restoreHistory = false;
            c.writeRestoredBytes = true;
            com.DocSystem.agent.core.AgentResponse result = c.restoreRound(files, true, request,
                    new org.springframework.mock.web.MockHttpServletResponse());
            check(result.isSuccess(), "Forced restore succeeds with two versions: " + result.getMessage());
            check(first.isSaved && second.isSaved, "Both old versions reject delayed saves");
            check(Arrays.equals(Files.readAllBytes(file), new byte[]{42, 43}), "Restore wrote the baseline");
            for (DocData retired : Arrays.asList(first, second)) c.checkRetiredReconnect(retired);
            JSONObject state = succeeded(call(mvc, "document-state", alice, 7, "", "deck.pptx"));
            check(!state.getBooleanValue("repositoryStale") && state.getJSONObject("editing").getIntValue("editors") == 0,
                    "Document state accepts the restored version");
        } finally {
            c.remove(first);
        }
    }

    private static void openEditorRound(FakeController c, MockHttpSession alice) throws Exception {
        c.reset();
        c.open();
        byte[] repository = Files.readAllBytes(c.real.resolve("deck.pptx"));
        c.roundChange(0, "101", "owner", 100);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setSession(alice);
        JSONObject before = recordRound(c, request, "before", null);
        check(Arrays.equals(before.getBytes("snapshotBase64"), "converted-pptx".getBytes(StandardCharsets.UTF_8)),
                "Round before uses the live snapshot");
        c.roundChange(1, "ai:worker", "AI", 101);
        c.roundChange(2, "102", "finance", 102);
        JSONObject after = recordRound(c, request, "after", before.getJSONObject("position"));
        check(!c.active.isSaved && Arrays.equals(repository, Files.readAllBytes(c.real.resolve("deck.pptx"))),
                "Recording both positions leaves the editor open and the repository untouched");
        c.roundChange(3, "103", "shipping", 103);
        AgentResponse reply = c.restoreRound(restorePlan(before, after), false, request, new MockHttpServletResponse());
        check("CONFLICT".equals(reply.getErrorCode()), "In-round peer and subsequent edits conflict");
        JSONArray edits = ((JSONObject) reply.getData()).getJSONArray("conflicts").getJSONObject(0).getJSONArray("laterEdits");
        check(edits.size() == 2 && isEdit(edits.getJSONObject(0), "finance", 102)
                && isEdit(edits.getJSONObject(1), "shipping", 103),
                "Only the in-round peer and subsequent edits are listed: " + edits);
    }

    private static void ownSessionSave(FakeController c, MockHttpSession alice) throws Exception {
        c.reset();
        c.open();
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setSession(alice);
        MockHttpServletResponse response = new MockHttpServletResponse();
        JSONObject before = recordRound(c, request, "before", null);
        c.roundChange(0, "ai:worker", "AI", 101);
        JSONObject after = recordRound(c, request, "after", before.getJSONObject("position"));
        c.normalSave(after.getJSONObject("position"));
        check(Boolean.TRUE.equals(c.editorCurrent(7, "", "deck.pptx", c.active.dockey, request, response).getData()),
                "Normal save does not mark the editor stale");
        // A separate repository commit conflicts even if the bytes still match the Office export.
        c.history = Arrays.asList(commit("102", "peer"), c.history.get(0));
        AgentResponse conflict = c.restoreRound(restorePlan(before, after), false, request, response);
        check("CONFLICT".equals(conflict.getErrorCode()), "An independent repository commit is a conflict");
        JSONArray edits = ((JSONObject) conflict.getData()).getJSONArray("conflicts").getJSONObject(0).getJSONArray("laterEdits");
        check(edits.size() == 1 && isEdit(edits.getJSONObject(0), "peer", 102), "The session's own commit is omitted: " + edits);
        c.history = c.history.subList(1, 2);
        c.writeRestoredBytes = true;
        AgentResponse restored = c.restoreRound(restorePlan(before, after), false, request, response);
        check(restored.isSuccess(), "The normal save of the same journal is not a conflict: " + restored.getMessage());
        check(Arrays.equals(Files.readAllBytes(c.real.resolve("deck.pptx")), before.getBytes("snapshotBase64")),
                "Undo restores the private snapshot");
        check(Boolean.FALSE.equals(c.editorCurrent(7, "", "deck.pptx", c.active.dockey, request, response).getData()),
                "Restore retires the old editor");
        c.history = java.util.Collections.emptyList();
        Files.delete(c.cache.getParent().resolve("history.txt"));
    }

    private static JSONObject recordRound(FakeController c, MockHttpServletRequest request, String action, JSONObject start) throws Exception {
        AgentResponse reply = c.roundVersion(7, "", "deck.pptx", action, JSON.toJSONString(start),
                "['ai:worker']", request, new MockHttpServletResponse());
        check(reply.isSuccess(), "Can record " + action + " without saving the editor: " + reply.getMessage());
        return (JSONObject) reply.getData();
    }

    private static JSONArray restorePlan(JSONObject before, JSONObject after) {
        JSONArray files = JSON.parseArray("[{target:{vid:7,path:'',name:'deck.pptx'},snapshot:'private'}]");
        JSONObject file = files.getJSONObject(0);
        file.put("before", before.getString("version"));
        file.put("bytes", before.getBytes("snapshotBase64"));
        file.put("after", after.getJSONObject("position"));
        file.put("duringEdits", after.getJSONArray("duringEdits"));
        return files;
    }

    private static LogEntry commit(String id, String user) {
        LogEntry log = new LogEntry();
        log.setCommitId(id);
        log.setCommitUser(user);
        log.setCommitTime(Long.parseLong(id));
        return log;
    }

    private static boolean isEdit(JSONObject edit, String user, long time) {
        return user.equals(edit.getString("user")) && time == edit.getLongValue("time");
    }

    private static void roundConflictLeavesAllFiles(FakeController controller, MockHttpSession alice) throws Exception {
        controller.reset();
        java.nio.file.Path first = controller.real.resolve("first.docx"), second = controller.real.resolve("second.docx");
        Files.write(first, new byte[]{1});
        Files.write(second, new byte[]{2});
        JSONArray files = JSON.parseArray("[{target:{vid:7,path:'',name:'first.docx'},before:'90',duringEdits:[],after:{commitId:'100'}},"
                + "{target:{vid:7,path:'',name:'second.docx'},before:'90',duringEdits:[],after:{commitId:'100'}}]");
        org.springframework.mock.web.MockHttpServletRequest request = new org.springframework.mock.web.MockHttpServletRequest();
        request.setSession(alice);
        controller.restoreHistory = true;
        for (Object value : files) {
            JSONObject saved = (JSONObject) value;
            String name = saved.getJSONObject("target").getString("name");
            AgentResponse before = controller.roundVersion(7, "", name, "before", "{}", "[]", request, new MockHttpServletResponse());
            JSONObject position = ((JSONObject) before.getData()).getJSONObject("position");
            position.put("commitId", "100");
            saved.put("after", position);
        }
        com.DocSystem.agent.core.AgentResponse reply = controller.restoreRound(files, false, request,
                new org.springframework.mock.web.MockHttpServletResponse());
        check("CONFLICT".equals(reply.getErrorCode()), "Later edit conflicts with the entire round: " + reply.getMessage());
        JSONObject conflict = ((JSONObject) reply.getData()).getJSONArray("conflicts").getJSONObject(0);
        check("second.docx".equals(conflict.getJSONObject("target").getString("name"))
                && "peer".equals(conflict.getJSONArray("laterEdits").getJSONObject(0).getString("user")), "Conflict identifies the later editor");
        check(Arrays.equals(Files.readAllBytes(first), new byte[]{1}) && Arrays.equals(Files.readAllBytes(second), new byte[]{2}),
                "No file can change when another file in the round has a conflict");
    }

    private static void permissions(MockMvc mvc, FakeController c, MockHttpSession alice) throws Exception {
        for (String endpoint : new String[]{"snapshot", "document-state"}) {
            int before = c.accessCalls;
            failed(call(mvc, endpoint, null, 7, "", "deck.pptx"), 401, "NOT_LOGIN");
            MockHttpSession wrong = new MockHttpSession();
            wrong.setAttribute("login_user", "PRIVATE_USER");
            failed(call(mvc, endpoint, wrong, 7, "", "deck.pptx"), 401, "NOT_LOGIN");
            check(c.accessCalls == before, "authentication precedes document access");
            failed(call(mvc, endpoint, session(202), 7, "", "deck.pptx"), 403, "NO_PERMISSION");
            c.denyAccess = true;
            failed(call(mvc, endpoint, alice, 7, "", "deck.pptx"), 403, "NO_PERMISSION");
            c.denyAccess = false;
            c.read = false;
            failed(call(mvc, endpoint, alice, 7, "", "deck.pptx"), 403, "NO_PERMISSION");
            c.read = true;
            c.download = false;
            if ("snapshot".equals(endpoint)) failed(call(mvc, endpoint, alice, 7, "", "deck.pptx"), 403, "NO_PERMISSION");
            else check(call(mvc, endpoint, alice, 7, "", "deck.pptx").getResponse().getStatus() == 200,
                    "document state only requires access");
            c.download = true;
            c.hidden = false;
            failed(call(mvc, endpoint, alice, 7, "", "deck.pptx"), 403, "NO_PERMISSION");
            c.hidden = true;
            c.password = false;
            failed(call(mvc, endpoint, alice, 7, "", "deck.pptx"), 403, "NO_PERMISSION");
            c.password = true;
            failed(call(mvc, endpoint, alice, 8, "", "deck.pptx"), 404, "REPOS_NOT_FOUND");
            failed(call(mvc, endpoint, alice, 7, "", "missing.pptx"), 404, "DOC_NOT_FOUND");
        }
        for (String path : new String[]{"../", "/", "a/../../", "https://evil/", "C:\\", "a//b/", "a/./", "%2e%2e/", "a\u0000/"}) {
            failed(call(mvc, "snapshot", alice, 7, path, "deck.pptx"), 400, "INVALID_PARAM");
        }
        for (String name : new String[]{"../deck.pptx", "https://evil.pptx", "a\\deck.pptx", "deck.txt"}) {
            failed(call(mvc, "snapshot", alice, 7, "", name), 400, "INVALID_PARAM");
        }
        java.nio.file.Path secret = Files.createTempFile("private-office-", ".pptx");
        Files.write(secret, "PRIVATE_SECRET".getBytes(StandardCharsets.UTF_8));
        Files.createSymbolicLink(c.real.resolve("alias.pptx"), secret);
        failed(call(mvc, "snapshot", alice, 7, "", "alias.pptx"), 403, "NO_PERMISSION");
        Files.delete(c.real.resolve("alias.pptx"));
        Files.delete(secret);
        check(c.conversions == 0, "denied requests never reach conversion");
        check(mvc.perform(get("/agent/office/snapshot")).andReturn().getResponse().getStatus() == 405,
                "snapshot is POST only");
    }

    private static void repository(MockMvc mvc, FakeController c, MockHttpSession alice) throws Exception {
        for (String format : new String[]{"pptx", "docx", "xlsx"}) {
            String name = "deck." + format;
            Files.write(c.real.resolve(name), ("repository-" + format).getBytes(StandardCharsets.UTF_8));
            JSONObject snapshot = succeeded(call(mvc, "snapshot", alice, 7, "", name));
            check("REPOSITORY_CURRENT".equals(snapshot.getString("status"))
                    && "REPOSITORY_FILE".equals(snapshot.getString("source"))
                    && snapshot.getBooleanValue("repositoryUpdated") && !snapshot.getBooleanValue("repositoryStale"),
                    "materialized file is explicitly the repository source");
            check(Arrays.equals(bytes(snapshot), Files.readAllBytes(c.real.resolve(name))), "repository bytes preserved");
            check(snapshot.getIntValue("changesIndex") == 0, "repository snapshot starts its current key at offset zero");
            check(format.equals(snapshot.getString("format")), "format returned explicitly");
            JSONObject state = succeeded(call(mvc, "document-state", alice, 7, "", name));
            check(!state.containsKey("snapshotBase64") && !state.containsKey("sha256"), "state does not contain file bytes");
        }
        Files.createDirectories(c.real.resolve("notes"));
        Files.write(c.real.resolve("notes/nested.pptx"), new byte[]{1, 2, 3});
        succeeded(call(mvc, "snapshot", alice, 7, "notes", "nested.pptx"));
        check(c.conversions == 0, "closed materialized file needs no converter");
    }

    private static void collaborative(MockMvc mvc, FakeController c, MockHttpSession alice) throws Exception {
        c.open();
        c.journal(0, 0, true, new String[]{"change-A", "change-B"});
        c.journal(1, 2, false, new String[]{"change-C"});
        c.journal(2, 3, true, new String[]{"change-D", "change-E"});
        JSONObject state = succeeded(call(mvc, "document-state", alice, 7, "", "deck.pptx"));
        check(state.getIntValue("changesIndex") == 5, "completed offset counts changes, not journal files");
        check("COLLABORATIVE_SAVED".equals(state.getString("status")) && state.getBooleanValue("repositoryStale"),
                "saved increments are distinguished from the old repository file");
        check(state.getJSONObject("editing").getIntValue("participants") == 1
                && state.getJSONObject("editing").getIntValue("editors") == 1, "editing counts reported");
        byte[] repositoryBefore = Files.readAllBytes(c.real.resolve("deck.pptx"));
        JSONObject snapshot = succeeded(call(mvc, "snapshot", alice, 7, "", "deck.pptx"));
        check(snapshot.getIntValue("changesIndex") == 5 && snapshot.getString("documentKey").equals(c.active.dockey),
                "snapshot identifies exact key and completed offset");
        check("COLLABORATIVE_SNAPSHOT".equals(snapshot.getString("source"))
                && !snapshot.getBooleanValue("repositoryUpdated"), "snapshot does not claim a repository update");
        check(new String(bytes(snapshot), StandardCharsets.UTF_8).startsWith("converted-"), "snapshot uses conversion output");
        check(Arrays.equals(repositoryBefore, Files.readAllBytes(c.real.resolve("deck.pptx"))), "repository is never replaced");
        check(!c.active.isSaved && !c.participant.isClosed, "snapshot leaves session and participants open");
        check(!Files.exists(c.lastTemporary), "request-private conversion directory cleaned");
        check(c.privateInputs && c.lockReleased, "converter consumes isolated frozen inputs after capture lock release");

        c.journal(3, 5, false, new String[]{"incomplete-change"});
        state = succeeded(call(mvc, "document-state", alice, 7, "", "deck.pptx"));
        check("COLLABORATIVE_PENDING".equals(state.getString("status")) && state.getIntValue("changesIndex") == 5,
                "incomplete trailing save cannot advance completed watermark");
        failed(call(mvc, "snapshot", alice, 7, "", "deck.pptx"), 409, "OFFICE_SAVE_INCOMPLETE");
        c.removeJournal(3);

        OfficeEditorLock saving = new OfficeEditorLock();
        saving.expireAt = System.currentTimeMillis() - 1;
        c.active.locksMap.put("save", saving);
        for (String endpoint : new String[]{"snapshot", "document-state"}) {
            failed(call(mvc, endpoint, alice, 7, "", "deck.pptx"), 409, "OFFICE_SAVING");
        }
        c.active.locksMap.remove("save");
        check(c.active.locksMap.isEmpty(), "snapshot never acquires, clears or steals the writer's save lock");
        String lockName = "docData.syncLock" + c.active.dockey;
        check(c.lockOfficeEditBasic(c.active, null, c.active.syncLock, "fixture writer", lockName,
                60000, 0, 1), "fixture holds the same lock used by writers");
        failed(call(mvc, "snapshot", alice, 7, "", "deck.pptx"), 409, "OFFICE_BUSY");
        check(c.writerLocked(lockName), "failed capture does not release another writer's lock");
        c.releaseWriter(lockName);
        c.active.isSaved = true;
        snapshot = succeeded(call(mvc, "snapshot", alice, 7, "", "deck.pptx"));
        check("REPOSITORY_FILE".equals(snapshot.getString("source")), "materialized session uses original file");
        check(Arrays.equals(repositoryBefore, bytes(snapshot)), "saved session reads authorized repository bytes");
        c.reset();
    }

    private static void failures(MockMvc mvc, FakeController c, MockHttpSession alice) throws Exception {
        c.open();
        c.journal(0, 0, true, new String[]{"change-A"});
        c.conversionFailure = true;
        int before = c.conversions;
        failed(call(mvc, "snapshot", alice, 7, "", "deck.pptx"), 502, "OFFICE_CONVERSION_FAILED");
        check(c.conversions == before + 1 && !Files.exists(c.lastTemporary), "conversion failure cannot retry another format or leak staging files");
        c.conversionFailure = false;
        c.revokeDuringConversion = true;
        failed(call(mvc, "snapshot", alice, 7, "", "deck.pptx"), 403, "NO_PERMISSION");
        check(!Files.exists(c.lastTemporary), "permission revoked during conversion discloses no bytes and clears staging");
        c.revokeDuringConversion = false;
        c.download = true;
        c.emptyOutput = true;
        failed(call(mvc, "snapshot", alice, 7, "", "deck.pptx"), 502, "OFFICE_CONVERSION_FAILED");
        c.emptyOutput = false;
        c.active.changesIndex = 2;
        failed(call(mvc, "snapshot", alice, 7, "", "deck.pptx"), 409, "OFFICE_CHANGES_INVALID");
        c.active.changesIndex = 1;
        JSONObject fragment = JSON.parseObject(new String(Files.readAllBytes(c.org.resolve("0.orgChangesInfo")), StandardCharsets.UTF_8));
        fragment.put("isStart", false);
        Files.write(c.org.resolve("0.orgChangesInfo"), JSON.toJSONBytes(fragment));
        failed(call(mvc, "snapshot", alice, 7, "", "deck.pptx"), 409, "OFFICE_CHANGES_INVALID");
        c.journal(0, 0, true, new String[]{"change-A"});
        fragment = JSON.parseObject(new String(Files.readAllBytes(c.org.resolve("0.orgChangesInfo")), StandardCharsets.UTF_8));
        fragment.remove("isEnd");
        Files.write(c.org.resolve("0.orgChangesInfo"), JSON.toJSONBytes(fragment));
        failed(call(mvc, "snapshot", alice, 7, "", "deck.pptx"), 409, "OFFICE_CHANGES_INVALID");
        c.journal(0, 0, true, new String[]{"change-A"});
        Files.write(c.org.resolve("1.orgChanges"), JSON.toJSONBytes(new String[]{"orphan"}));
        failed(call(mvc, "snapshot", alice, 7, "", "deck.pptx"), 409, "OFFICE_CHANGES_INVALID");
        Files.delete(c.org.resolve("1.orgChanges"));
        Files.write(c.org.resolve("changesIndex"), "20".getBytes(StandardCharsets.UTF_8));
        failed(call(mvc, "snapshot", alice, 7, "", "deck.pptx"), 409, "OFFICE_CHANGES_INVALID");
        Files.write(c.org.resolve("changesIndex"), "1".getBytes(StandardCharsets.UTF_8));
        JSONObject metadata = JSON.parseObject(new String(Files.readAllBytes(c.org.resolve("0.orgChangesInfo")), StandardCharsets.UTF_8));
        metadata.put("docId", "FOREIGN_DOCUMENT");
        Files.write(c.org.resolve("0.orgChangesInfo"), JSON.toJSONBytes(metadata));
        failed(call(mvc, "snapshot", alice, 7, "", "deck.pptx"), 409, "OFFICE_CHANGES_INVALID");
        c.journal(0, 0, true, new String[]{"change-A"});
        c.active.doc.setVid(8);
        failed(call(mvc, "snapshot", alice, 7, "", "deck.pptx"), 409, "OFFICE_DOCUMENT_MISMATCH");
        c.active.doc.setVid(7);
        c.unpublish();
        failed(call(mvc, "snapshot", alice, 7, "", "deck.pptx"), 409, "OFFICE_STATE_UNAVAILABLE");
        c.reset();
    }

    private static void conversionIsolation(MockMvc mvc, FakeController c, MockHttpSession alice) throws Exception {
        c.open();
        c.journal(0, 0, true, new String[]{"change-A"});
        c.conversionEntered = new java.util.concurrent.CountDownLatch(1);
        c.releaseConversion = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicReference<Throwable> error = new java.util.concurrent.atomic.AtomicReference<>();
        Thread first = new Thread(() -> {
            try { succeeded(call(mvc, "snapshot", alice, 7, "", "deck.pptx")); }
            catch (Throwable e) { error.set(e); }
        });
        try {
            first.start();
            check(c.conversionEntered.await(5, java.util.concurrent.TimeUnit.SECONDS), "first request enters conversion");
            int before = c.conversions;
            failed(call(mvc, "snapshot", alice, 7, "", "deck.pptx"), 409, "OFFICE_CONVERSION_BUSY");
            check(c.conversions == before, "busy request cannot spawn another conversion");
        } finally {
            c.releaseConversion.countDown(); first.join(5000);
            c.conversionEntered = null; c.releaseConversion = null;
        }
        check(!first.isAlive() && error.get() == null, "first conversion completes and releases capacity: " + error.get());
        c.realConversion = true;
        failed(call(mvc, "snapshot", alice, 7, "", "deck.pptx"), 502, "OFFICE_CONVERSION_PROCESS_FAILED");
        c.realConversion = false;
        succeeded(call(mvc, "snapshot", alice, 7, "", "deck.pptx"));
        check(!Files.exists(c.lastTemporary), "conversion capacity and temporary cleanup survive process failure");
        c.reset();
    }

    private static MvcResult call(MockMvc mvc, String endpoint, MockHttpSession session, int vid, String path, String name) throws Exception {
        MockHttpServletRequestBuilder request = post("/agent/office/" + endpoint)
                .contentType("application/x-www-form-urlencoded").param("vid", String.valueOf(vid)).param("path", path).param("name", name);
        if (session != null) request.session(session);
        return mvc.perform(request).andReturn();
    }

    private static JSONObject succeeded(MvcResult result) throws Exception {
        check(result.getResponse().getStatus() == 200, "success HTTP status: " + result.getResponse().getContentAsString());
        JSONObject response = JSON.parseObject(result.getResponse().getContentAsString());
        check(response.getBooleanValue("success"), "AgentResponse success envelope");
        check("private, no-store".equals(result.getResponse().getHeader("Cache-Control")), "response is never cached");
        JSONObject data = response.getJSONObject("data");
        if (data.containsKey("snapshotBase64")) bytes(data);
        return data;
    }

    private static void failed(MvcResult result, int status, String code) throws Exception {
        JSONObject body = JSON.parseObject(result.getResponse().getContentAsString());
        check(result.getResponse().getStatus() == status, "expected " + status + ": " + body);
        check(!body.getBooleanValue("success") && code.equals(body.getString("errorCode")), "error code " + code + ": " + body);
        check(body.get("data") == null && !body.toJSONString().contains("PRIVATE") && !body.toJSONString().contains("snapshotBase64"),
                "failure returns no private payload or stale repository fallback");
    }

    private static byte[] bytes(JSONObject data) throws Exception {
        byte[] bytes = Base64.getDecoder().decode(data.getString("snapshotBase64"));
        check(bytes.length == data.getIntValue("bytes"), "byte count matches payload");
        StringBuilder sha = new StringBuilder();
        for (byte b : MessageDigest.getInstance("SHA-256").digest(bytes)) sha.append(String.format("%02x", b & 255));
        check(sha.toString().equals(data.getString("sha256")), "SHA-256 matches payload");
        return bytes;
    }

    private static MockHttpSession session(int id) {
        User user = new User();
        user.setId(id);
        user.setName("user-" + id);
        MockHttpSession session = new MockHttpSession();
        session.setAttribute("login_user", user);
        return session;
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        checks++;
    }

    private static class FakeController extends OfficeDocumentController {
        final Repos repos = new Repos();
        final java.nio.file.Path root;
        final java.nio.file.Path real;
        boolean denyAccess, conversionFailure, emptyOutput, revokeDuringConversion;
        boolean read = true, download = true, hidden = true, password = true;
        int accessCalls, conversions;
        DocData active;
        OfficeUser participant;
        java.nio.file.Path org, cache, lastTemporary;
        boolean privateInputs, lockReleased;
        boolean realConversion;
        boolean restoreHistory, writeRestoredBytes;
        java.util.List<LogEntry> history = java.util.Collections.emptyList();
        java.util.concurrent.CountDownLatch conversionEntered, releaseConversion;

        FakeController() throws IOException {
            root = Files.createTempDirectory("office-controller-fixture-");
            real = Files.createDirectories(root.resolve("7/data/rdata"));
            repos.setId(7);
            repos.setPath(root + File.separator);
            repos.setType(1);
            repos.isBusy = false;
            Files.write(real.resolve("deck.pptx"), "repository-pptx".getBytes(StandardCharsets.UTF_8));
        }

        @Override protected ReposAccess checkAndGetAccessInfo(Integer shareId, HttpSession session,
                HttpServletRequest request, HttpServletResponse response, Integer vid, String path, String name,
                boolean force, ReturnAjax result) {
            accessCalls++;
            check(shareId == null && force, "no share or remote URL authorization route");
            if (denyAccess) return null;
            ReposAccess access = new ReposAccess();
            access.setAccessUser((User) session.getAttribute("login_user"));
            return access;
        }

        @Override public Repos getReposEx(Integer vid) { return Integer.valueOf(7).equals(vid) ? repos : null; }

        @Override protected boolean writeFileRestoreVersion(Repos repos, Doc doc, byte[] bytes,
                com.DocSystem.common.ActionContext context, ReturnAjax result) {
            check(writeRestoredBytes, "Unexpected restore write");
            try { Files.write(real.resolve(doc.getName()), bytes); }
            catch (IOException error) { throw new AssertionError(error); }
            return true;
        }

        void remove(DocData data) { gDocDataMap.remove(data.dockey); }

        void checkRetiredReconnect(DocData data) {
            remove(data);
            com.DocSystem.websocket.RestoreAwareOfficeSocket socket = new com.DocSystem.websocket.RestoreAwareOfficeSocket() {
                @Override protected void sendFileErrorAuth(org.springframework.web.socket.WebSocketSession session,
                        String key, com.DocSystem.websocket.entity.OfficeEditorData editor, String message, Integer code) {
                    check(key.equals(data.dockey), "The retired editor cannot authenticate after cleanup");
                }
            };
            int before = checks;
            socket.auth(null, new JSONObject(), data.dockey, null);
            check(checks == before + 1, "Authentication refused the retired version");
        }

        @Override protected void saveDoc(String key, DocData data) {
            throw new AssertionError("Round recording must never call saveDoc");
        }

        void roundChange(int index, String id, String user, long time) throws IOException {
            journal(index, index, true, new String[]{user + " increment"});
            java.nio.file.Path record = org.resolve(index + ".orgChangesInfo");
            JSONObject edit = JSON.parseObject(new String(Files.readAllBytes(record), StandardCharsets.UTF_8));
            edit.put("useridoriginal", id); edit.put("userName", user); edit.put("time", time);
            Files.write(record, JSON.toJSONBytes(edit));
        }

        void normalSave(JSONObject position) throws IOException {
            Files.write(cache.getParent().resolve("history.txt"),
                    (new String(Files.readAllBytes(org.resolve("0.orgChangesInfo")), StandardCharsets.UTF_8) + ",")
                            .getBytes(StandardCharsets.UTF_8));
            Files.write(real.resolve("deck.pptx"), new byte[]{43});
            JSONObject receipt = new JSONObject();
            receipt.put("previousVersion", position.getString("repositoryVersion"));
            receipt.put("version", RestoreAwareOfficeSocket.fileVersion(fsGetDoc(repos, active.doc)));
            receipt.put("changesIndex", active.changesIndex);
            receipt.put("commitId", "101");
            Files.write(RestoreAwareOfficeSocket.sessionSaveReceipt(active.doc, active.dockey), JSON.toJSONBytes(receipt));
            active.isSaved = true;
            history = java.util.Collections.singletonList(commit("101", "AI"));
        }

        @Override protected DocAuth getUserDocAuthWithMask(Repos repos, Integer userId, Doc doc, DocAuth mask) {
            DocAuth auth = new DocAuth();
            auth.setAccess(read && userId == 101 ? 1 : 0);
            auth.setDownloadEn(download ? 1 : 0);
            auth.setEditEn(1);
            return auth;
        }

        @Override protected java.util.List<com.DocSystem.entity.LogEntry> getCommitHistoryEx(Repos repos, Doc doc,
                int max, String end, int type) {
            if (!restoreHistory) return history;
            com.DocSystem.entity.LogEntry ai = new com.DocSystem.entity.LogEntry();
            ai.setCommitId("100");
            if ("first.docx".equals(doc.getName())) return Arrays.asList(ai);
            com.DocSystem.entity.LogEntry peer = new com.DocSystem.entity.LogEntry();
            peer.setCommitId("101"); peer.setCommitUser("peer"); peer.setCommitTime(101L);
            return Arrays.asList(peer, ai);
        }

        @Override protected boolean checkHiddenFileAccess(Repos repos, Doc doc, ReturnAjax result) { return hidden; }
        @Override protected boolean checkUserAccessPwd(Repos repos, Doc doc, HttpSession session, ReturnAjax result) { return password; }

        @Override protected boolean convertSnapshot(String key, java.nio.file.Path temporary, String format) {
            conversions++;
            lastTemporary = temporary;
            if (conversionEntered != null) {
                conversionEntered.countDown();
                try {
                    if (!releaseConversion.await(5, java.util.concurrent.TimeUnit.SECONDS)) throw new AssertionError("Conversion test timed out");
                } catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException(e); }
            }
            if (realConversion) return super.convertSnapshot(key, temporary, format);
            try {
                privateInputs = !temporary.startsWith(root) && Files.exists(temporary.resolve("data/Editor.bin"))
                        && Files.exists(temporary.resolve("data/media/image.png"))
                        && Files.exists(temporary.resolve("data/changes/changes0.json"));
                lockReleased = getOfficeEditLock("docData.syncLock" + key).state == 0;
                check(Arrays.equals(Files.readAllBytes(temporary.resolve("data/Editor.bin")),
                        Files.readAllBytes(cache.resolve("data/Editor.bin"))), "frozen Editor.bin copied exactly");
                check(Arrays.equals(Files.readAllBytes(temporary.resolve("data/changes/changes0.json")),
                        Files.readAllBytes(org.resolve("0.orgChanges"))), "inherited generator uses captured completed journal");
                if (conversionFailure) return false;
                if (revokeDuringConversion) download = false;
                if (!emptyOutput) Files.write(temporary.resolve("snapshot." + format), ("converted-" + format).getBytes(StandardCharsets.UTF_8));
                return true;
            } catch (IOException e) { throw new IllegalStateException(e); }
        }

        void open() throws Exception {
            Doc doc = buildBasicDoc(7, null, null, Path.getReposPath(repos), "", "deck.pptx", null, 1,
                    true, Path.getReposRealPath(repos), Path.getReposVirtualPath(repos), null, null);
            doc = fsGetDoc(repos, doc);
            active = new DocData();
            active.doc = doc;
            active.repos = repos;
            active.dockey = buildOfficeEditorKey(doc);
            active.isOriginDoc = true;
            active.syncLock = new Object();
            active.locksMap = new ConcurrentHashMap<>();
            active.editUsersMap = new ConcurrentHashMap<>();
            participant = new OfficeUser();
            participant.id = "ai:user-101";
            participant.username = "AI participant";
            ConcurrentHashMap<String, OfficeUser> participants = new ConcurrentHashMap<>();
            participants.put(participant.id, participant);
            java.lang.reflect.Field field = DocData.class.getDeclaredField("participants");
            field.setAccessible(true);
            field.set(active, participants);
            cache = new File(Path.getOfficeEditPath(active.dockey, doc)).toPath();
            org = Files.createDirectories(cache.resolve("orgChanges"));
            Files.createDirectories(cache.resolve("data/media"));
            Files.write(cache.resolve("data/Editor.bin"), "editor-state".getBytes(StandardCharsets.UTF_8));
            Files.write(cache.resolve("data/media/image.png"), new byte[]{1, 2});
            gDocDataMap.put(active.dockey, active);
        }

        void journal(int file, int start, boolean end, String[] changes) throws IOException {
            JSONObject info = new JSONObject();
            info.put("docId", active.dockey);
            info.put("orgChangeIndex", file);
            info.put("startIndex", start);
            info.put("size", changes.length);
            info.put("isEnd", end);
            boolean startSave = file == 0 || JSON.parseObject(new String(
                    Files.readAllBytes(org.resolve((file - 1) + ".orgChangesInfo")), StandardCharsets.UTF_8)).getBooleanValue("isEnd");
            info.put("isStart", startSave);
            Files.write(org.resolve(file + ".orgChangesInfo"), JSON.toJSONBytes(info));
            Files.write(org.resolve(file + ".orgChanges"), JSON.toJSONBytes(changes));
            if (end) Files.write(org.resolve("changesIndex"), String.valueOf(start + changes.length).getBytes(StandardCharsets.UTF_8));
            active.changesIndex = start + changes.length;
        }

        void removeJournal(int file) throws IOException {
            Files.delete(org.resolve(file + ".orgChanges"));
            Files.delete(org.resolve(file + ".orgChangesInfo"));
            active.changesIndex = Integer.parseInt(new String(Files.readAllBytes(org.resolve("changesIndex")), StandardCharsets.UTF_8));
        }

        void unpublish() { gDocDataMap.remove(active.dockey); }
        boolean writerLocked(String name) { return getOfficeEditLock(name).state == 1; }
        void releaseWriter(String name) { unlockOfficeEdit(active, null, name); }

        void reset() throws IOException {
            if (active == null) return;
            unpublish();
            try (java.util.stream.Stream<java.nio.file.Path> files = Files.walk(cache)) {
                java.nio.file.Path[] paths = files.sorted(java.util.Comparator.reverseOrder()).toArray(java.nio.file.Path[]::new);
                for (java.nio.file.Path path : paths) Files.delete(path);
            }
            active = null;
        }
    }
}
