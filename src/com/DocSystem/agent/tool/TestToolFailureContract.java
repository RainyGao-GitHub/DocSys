package com.DocSystem.agent.tool;

import com.DocSystem.agent.client.DocSysClient;
import com.DocSystem.agent.permission.PermissionContext;
import com.DocSystem.agent.permission.PermissionMode;
import com.DocSystem.agent.permission.ToolRisk;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;

/** Exercise backend failures through the real factory handlers, without HTTP or storage. */
public class TestToolFailureContract {
    private static int pass;
    private static int fail;

    private static final String[][] CASES = {
            {"get_login_user", "getLoginUser", "{}"},
            {"list_repos", "getReposList", "{}"},
            {"get_repos", "getRepos", "{vid:7}"},
            {"list_docs", "getDocList", "{vid:7,path:'/notes'}"},
            {"get_doc", "getDoc", "{vid:7,path:'/notes',name:'a.txt'}"},
            {"get_doc_history", "getDocHistory", "{vid:7,path:'/notes',name:'a.txt'}"},
            {"compare_docs", "getDoc", "{vidA:7,pathA:'/notes',nameA:'a.txt',vidB:8,nameB:'b.txt'}"},
            {"search_files", "agentSearchDocs", "{vid:7,query:'{}'}"},
            {"grep_files", "grepFiles", "{vid:7,pattern:'needle'}"},
            {"get_doc_share_list", "getDocShareList", "{}"},
            {"query_backup_status", "queryBackupStatus", "{taskId:'7-task'}"},
            {"create_repos", "addRepos", "{name:'created',path:'/data/created/'}"},
            {"delete_repos", "deleteRepos", "{vid:7}"},
            {"update_repos", "updateReposInfo", "{vid:7,name:'renamed'}"},
            {"create_folder", "addDoc", "{vid:7,path:'/notes',name:'child'}"},
            {"write_file", "writeTextDoc", "{vid:7,path:'/notes',name:'a.txt',content:'body'}"},
            {"restore_doc_version", "restoreDocVersion", "{vid:7,path:'/notes',name:'a.txt',commitId:'100',expectedCurrentCommitId:'200'}"},
            {"write_office", "writeOfficeDoc", "{vid:7,path:'/notes',name:' a.docx ',spec:'{}'}"},
            {"write_note", "updateDocContent", "{vid:7,path:'/notes',name:'a.txt',content:'body'}"},
            {"delete_doc", "deleteDoc", "{vid:7,path:'/notes',name:'a.txt'}"},
            {"rename_doc", "renameDoc", "{vid:7,path:'/notes',name:'a.txt',dstName:'b.txt'}"},
            {"move_doc", "moveDoc", "{vid:7,srcPath:'/notes',srcName:'a.txt',dstPath:'/dest'}"},
            {"copy_doc", "copyDoc", "{vid:7,srcPath:'/notes',srcName:'a.txt',dstPath:'/dest'}"},
            {"create_doc_share", "addDocShare", "{vid:7,path:'/notes',name:'a.txt'}"},
            {"backup_repos", "backupRepos", "{vid:7}"}
    };

    public static void main(String[] args) {
        List<String> covered = new ArrayList<>();
        covered.add("calculate"); // Pure calculator does not call a DocSys backend.
        for (String[] c : CASES) covered.add(c[0]);
        check("all registered DocSys handlers are covered",
                DocSysToolFactory.createFullRegistry(new FakeClient()).names().equals(covered));
        testBackendResults();
        testWriteVerification();
        testRepositorySteps();
        testNoteCreation();
        testComparisons();
        testHistoryAndBackup();
        testLockRetries();
        testPermissionPaths();
        System.out.println("TestToolFailureContract: " + pass + " passed, " + fail + " failed");
        if (fail > 0) System.exit(1);
    }

    private static void testBackendResults() {
        for (String[] c : CASES) {
            JSONObject missingStatus = failure("NO_PERMISSION");
            missingStatus.remove("status");
            JSONObject unknownStatus = failure("NO_PERMISSION");
            unknownStatus.put("status", "error");
            Object[] responses = {failure("NO_PERMISSION"), unknownStatus, missingStatus, null,
                    new IOException("transport unavailable")};
            String[] labels = {"business failure", "unknown status", "missing status",
                    "null response", "transport failure"};
            for (int i = 0; i < responses.length; i++) {
                FakeClient client = primaryClient(c, responses[i]);
                ToolResult result = execute(client, c);
                if ("restore_doc_version".equals(c[0]) && i < 3) {
                    check(c[0] + ": " + labels[i], !result.success && "NO_PERMISSION".equals(result.data)
                            && result.error.contains("NO_PERMISSION"));
                } else failed(c[0] + ": " + labels[i], result, i < 3 ? "NO_PERMISSION"
                        : i == 4 ? "transport unavailable" : "empty response");
                check(c[0] + ": no retry after " + labels[i], client.count(c[1]) == 1);
                if ("write_file".equals(c[0])) {
                    check("failed write never performs readback", client.count("getDoc") == 0 && result.verification == null);
                }
            }
            JSONObject response = success(c[1]);
            response.put("msgInfo", "Failure report: rejected, denied, error");
            FakeClient client = primaryClient(c, response);
            ToolResult result = execute(client, c);
            succeeded(c[0] + ": success follows status", result);
            check(c[0] + ": success keeps its receipt", expectedSummary(c[0], response).equals(result.summary));
            if ("write_file".equals(c[0])) {
                check("successful write has exact readback verification", result.verification != null
                        && "VERIFIED".equals(result.verification.getString("status"))
                        && "GET_DOC_EXACT".equals(result.verification.getString("evidence"))
                        && client.calls.equals(Arrays.asList("writeTextDoc", "getDoc")));
            }
            if (AgentProductLink.isProductTool(c[0])) {
                check(c[0] + ": success carries a product", result.data instanceof AgentProductLink.Product);
                if (result.data instanceof AgentProductLink.Product) {
                    AgentProductLink.Product product = (AgentProductLink.Product) result.data;
                    if ("compare_docs".equals(c[0])) {
                        check("file comparison keeps both locators", "compare".equals(product.action)
                                && product.pair.getJSONObject("left").getInteger("vid") == 7
                                && "notes/".equals(product.pair.getJSONObject("left").getString("path"))
                                && product.pair.getJSONObject("right").getInteger("vid") == 8);
                    } else {
                        check(c[0] + ": product keeps locator and action", Integer.valueOf(7).equals(product.vid)
                                && "notes/".equals(product.path) && Long.valueOf(41).equals(product.docId)
                                && ("write_file".equals(c[0]) ? "a.txt" : "a.docx").equals(product.name)
                                && "new".equals(product.action));
                    }
                }
            } else {
                if ("restore_doc_version".equals(c[0])) {
                    check("restore receipt names all three versions", response.getJSONObject("data").equals(result.data));
                } else check(c[0] + ": success has no product", result.data == null);
            }
        }
    }

    private static void testWriteVerification() {
        Object[] readbacks = {failure("DOC_NOT_FOUND"), failure("NO_PERMISSION"),
                json("{status:'ok',data:{vid:7,path:'notes/',name:'a.txt',type:1,docText:'different'}}"),
                json("{status:'ok',data:{type:1,docText:'body'}}"), null, new IOException("PRIVATE_READBACK_ERROR")};
        for (Object readback : readbacks) {
            FakeClient client = new FakeClient();
            client.reply("writeTextDoc", success("writeTextDoc"));
            client.reply("getDoc", readback);
            ToolResult result = execute(client, caseOf("write_file"));
            check("readback failure preserves acknowledged write and product", result.success && result.error == null
                    && result.data instanceof AgentProductLink.Product && result.verification != null
                    && result.verification.getBooleanValue("writeAcknowledged")
                    && "UNVERIFIED".equals(result.verification.getString("status")));
            check("unverified write performs one write followed by one read without retry",
                    client.calls.equals(Arrays.asList("writeTextDoc", "getDoc")));
            check("model result warns against rewriting and omits private read errors",
                    result.toString().contains("不要重复写入") && !result.toString().contains("PRIVATE_READBACK_ERROR"));
        }
        for (String tool : new String[]{"write_office"}) {
            String[] c = caseOf(tool);
            for (boolean verified : new boolean[]{true, false}) {
                JSONObject response = success(c[1]);
                JSONObject proof = json("{writeAcknowledged:true,evidence:'SERVER_BINARY_READBACK'}");
                proof.put("status", verified ? "VERIFIED" : "UNVERIFIED");
                proof.put("reason", verified ? "EXACT_BINARY_MATCH" : "PERSISTED_BYTES_NOT_CONFIRMED");
                response.getJSONObject("data").put("verification", proof);
                FakeClient client = primaryClient(c, response);
                ToolResult result = execute(client, c);
                check(tool + " preserves successful execution with server verification " + verified,
                        result.success && result.data instanceof AgentProductLink.Product && proof.equals(result.verification));
                check(tool + " does not add a client read or repeat a completed write", client.calls.equals(Arrays.asList(c[1])));
            }
        }
    }

    private static void testRepositorySteps() {
        FakeClient client = new FakeClient();
        client.reply("getReposList", failure("NO_PERMISSION"));
        failed("create stops when duplicate lookup fails", execute(client, caseOf("create_repos")), "NO_PERMISSION");
        check("failed duplicate lookup prevents creation", client.count("addRepos") == 0);

        client = new FakeClient();
        client.reply("getReposList", success("getReposList"));
        client.reply("addRepos", success("addRepos"));
        client.reply("getReposList", failure("NO_PERMISSION"));
        ToolResult lookup = execute(client, caseOf("create_repos"));
        failed("create propagates ID lookup failure", lookup, "NO_PERMISSION");
        check("post-create failure reports the completed write", lookup.error != null
                && lookup.error.contains("Repository was created") && client.count("addRepos") == 1);

        client = new FakeClient();
        client.reply("getReposList", json("{status:'ok',data:[{id:7,name:'created',path:'/data/created/'}]}"));
        failed("duplicate repository remains rejected", execute(client, caseOf("create_repos")), "REPOS_EXISTS");
        check("duplicate repository is never written", client.count("addRepos") == 0);

        client = new FakeClient();
        client.reply("getRepos", failure("NO_PERMISSION"));
        failed("delete propagates label lookup failure", execute(client, caseOf("delete_repos")), "NO_PERMISSION");
        check("failed label lookup prevents deletion", client.count("deleteRepos") == 0);

        client = new FakeClient();
        client.reply("getRepos", json("{status:'ok',data:{}}"));
        client.reply("getReposList", failure("NO_PERMISSION"));
        failed("delete propagates list label failure", execute(client, caseOf("delete_repos")), "NO_PERMISSION");
        check("failed list label lookup prevents deletion", client.count("deleteRepos") == 0);

        JSONObject args = json("{vid:7,path:'/data/moved/'}");
        client = new FakeClient();
        client.reply("getRepos", failure("NO_PERMISSION"));
        failed("update propagates old-path lookup failure", registry(client).execute("update_repos", args), "NO_PERMISSION");
        check("failed old-path lookup prevents update", client.count("updateReposInfo") == 0);
        client = new FakeClient();
        client.reply("getRepos", success("getRepos"));
        client.reply("updateReposInfo", success("updateReposInfo"));
        ToolResult updated = registry(client).execute("update_repos", args);
        succeeded("repository path update", updated);
        check("repository path update keeps migration notice", DocSysToolFactory.formatReposUpdated(
                success("updateReposInfo"), 7, null, null, "/data/moved/", "/data/original/").equals(updated.summary));
    }

    private static void testNoteCreation() {
        for (boolean created : new boolean[]{false, true}) {
            FakeClient client = new FakeClient();
            client.reply("updateDocContent", failure("DOC_NOT_FOUND"));
            JSONObject response = created ? success("addDoc") : failure("NO_PERMISSION");
            client.reply("addDoc", response);
            ToolResult result = execute(client, caseOf("write_note"));
            if (created) {
                succeeded("missing document note is created by error code", result);
                check("created note keeps receipt and has no product", result.data == null
                        && DocSysToolFactory.writeReceipt(response, "新建文档并写入备注",
                        DocSysToolFactory.docTargetText(7, "notes/", "a.txt") + "（备注 4 字符）").equals(result.summary));
            } else {
                failed("note creation failure is propagated", result, "NO_PERMISSION");
            }
            check("note creation keeps virtual content arguments", client.noteType == null
                    && Integer.valueOf(1).equals(client.addType) && "body".equals(client.addContent));
        }
        for (String code : new String[]{"NO_PERMISSION", null}) {
            FakeClient client = new FakeClient();
            JSONObject response = failure(code);
            response.put("msgInfo", "不存在");
            client.reply("updateDocContent", response);
            failed("note does not infer missing document from prose: " + code,
                    execute(client, caseOf("write_note")), code);
            check("note prose never triggers creation: " + code, client.count("addDoc") == 0);
        }
    }

    private static void testComparisons() {
        FakeClient client = new FakeClient();
        client.reply("getDoc", success("getDoc"));
        client.reply("getDoc", failure("NO_PERMISSION"));
        failed("right comparison lookup failure", execute(client, caseOf("compare_docs")), "NO_PERMISSION");

        for (int side = 0; side < 2; side++) {
            client = directories();
            if (side == 1) client.reply("getDocList", json("{status:'ok',data:[]}"));
            client.reply("getDocList", failure("NO_PERMISSION"));
            failed("directory list failure on side " + side, execute(client, caseOf("compare_docs")), "NO_PERMISSION");
        }
        client = directories();
        client.reply("getDocList", json("{status:'ok',data:[{type:2,path:'notes/a.txt/',name:'sub'}]}"));
        client.reply("getDocList", failure("NO_PERMISSION"));
        failed("nested directory list failure", execute(client, caseOf("compare_docs")), "NO_PERMISSION");
        client = directories();
        client.reply("getDocList", new IOException("tree unavailable"));
        failed("directory transport failure", execute(client, caseOf("compare_docs")), "tree unavailable");

        for (int side = 0; side < 2; side++) {
            client = matchingFiles();
            if (side == 1) client.reply("getDoc", success("getDoc"));
            client.reply("getDoc", failure("NO_PERMISSION"));
            failed("directory content failure on side " + side, execute(client, caseOf("compare_docs")), "NO_PERMISSION");
        }
        client = matchingFiles();
        client.reply("getDoc", success("getDoc"));
        client.reply("getDoc", json("{status:'ok',data:{type:1,docText:'different'}}"));
        ToolResult result = execute(client, caseOf("compare_docs"));
        succeeded("directory content comparison", result);
        check("directory comparison keeps its product", result.data instanceof AgentProductLink.Product
                && "dir".equals(((AgentProductLink.Product) result.data).pair.getJSONObject("left").getString("kind")));
        client = directories();
        client.reply("getDocList", json("{status:'ok',data:[]}"));
        client.reply("getDocList", json("{status:'ok',data:[]}"));
        succeeded("empty directory comparison", execute(client, caseOf("compare_docs")));
    }

    private static void testHistoryAndBackup() {
        FakeClient client = new FakeClient();
        client.reply("getDocRevision", failure("DOC_NOT_FOUND"));
        JSONObject args = json("{vid:7,path:'/notes',name:'a.txt',commitId:'revision',offset:2,maxChars:4}");
        failed("historical read failure", registry(client).execute("get_doc", args), "DOC_NOT_FOUND");
        client = new FakeClient();
        JSONObject response = success("getDoc");
        client.reply("getDocRevision", response);
        ToolResult result = registry(client).execute("get_doc", args);
        succeeded("historical read success", result);
        check("historical read keeps revision and pagination", "revision".equals(client.revision)
                && DocSysToolFactory.formatDocContent(response, 7, "notes/", "a.txt", 2, 4, "revision").equals(result.summary));
        client = new FakeClient();
        client.reply("getDoc", json("{status:'ok',data:{type:1,size:0,docText:''}}"));
        succeeded("empty text remains successful", execute(client, caseOf("get_doc")));
        client = new FakeClient();
        client.reply("getDoc", json("{status:'ok',data:{type:1,size:64}}"));
        succeeded("binary metadata remains successful", execute(client, caseOf("get_doc")));
        for (String tool : new String[]{"backup_repos", "query_backup_status"}) {
            String[] c = caseOf(tool);
            response = json("{status:'ok',data:{id:'7-task',status:2,info:'failed'}}");
            result = execute(primaryClient(c, response), c);
            succeeded(tool + " reports nested task failure successfully", result);
            check(tool + " preserves task status", DocSysToolFactory.formatBackupTask(
                    response, "query_backup_status".equals(tool) ? "7-task" : null).equals(result.summary));
        }
    }

    private static void testLockRetries() {
        for (String tool : new String[]{"create_folder", "write_file", "write_office",
                "write_note", "delete_doc", "rename_doc", "move_doc", "copy_doc"}) {
            String[] c = caseOf(tool);
            FakeClient client = new FakeClient();
            client.reply(c[1], shortForceLock());
            client.reply(c[1], success(c[1]));
            if ("write_file".equals(tool)) client.reply("getDoc", writtenText());
            ToolResult result = execute(client, c);
            succeeded(tool + " recovers after lock retry", result);
            check(tool + " retries exactly once", client.count(c[1]) == 2);
        }
        for (String type : new String[]{"COEDIT", "VCOEDIT", "UNKNOWN", "FORCE"}) {
            FakeClient lockedClient = new FakeClient();
            JSONObject locked = failure("DOC_LOCKED");
            locked.put("lockType", type);
            locked.put("lockRemainingMs", 4000);
            lockedClient.reply("writeTextDoc", locked);
            ToolResult result = execute(lockedClient, caseOf("write_file"));
            failed(type + " remains a failure", result, "DOC_LOCKED");
            check(type + " never retries", lockedClient.count("writeTextDoc") == 1);
            if (type.contains("COEDIT")) check("coedit guidance joins the active editor",
                    result.error.contains("office_read/office_edit") && result.error.contains("不自动重试"));
        }
        FakeClient client = new FakeClient();
        for (int i = 0; i < 6; i++) client.reply("writeTextDoc", shortForceLock());
        failed("exhausted lock retry has no product", execute(client, caseOf("write_file")), "DOC_LOCKED");
        check("lock retry limit remains six calls", client.count("writeTextDoc") == 6);
        check("exhausted write retries never perform readback", client.count("getDoc") == 0);
        client = new FakeClient();
        JSONObject busy = failure("SYSTEM_BUSY");
        busy.put("msgInfo", "请稍后重试");
        client.reply("writeTextDoc", busy);
        failed("non-lock error is never retried by prose", execute(client, caseOf("write_file")), "SYSTEM_BUSY");
        check("non-lock failure has one call", client.count("writeTextDoc") == 1);
    }

    private static JSONObject shortForceLock() {
        JSONObject locked = failure("DOC_LOCKED");
        locked.put("lockType", "FORCE");
        locked.put("lockRemainingMs", 1);
        return locked;
    }

    private static void testPermissionPaths() {
        for (String[] c : CASES) {
            FakeClient client = new FakeClient();
            ToolRegistry registry = registry(client);
            if (!registry.find(c[0]).isWrite) continue;
            registry.setConfirmGate((name, args) -> false);
            // Delete preview is read-only and still runs before the existing confirmation gate.
            if ("delete_doc".equals(c[0])) client.reply("getDoc", success("getDoc"));
            ToolResult result = registry.execute(c[0], json(c[2]));
            check(c[0] + " preserves user rejection", !result.success && result.rejectedByUser
                    && result.data == null && client.count(c[1]) == 0);
            client = new FakeClient();
            registry = registry(client);
            PermissionContext context = new PermissionContext(PermissionMode.PLAN, null);
            registry.setPermissionContext(context);
            final int[] gateCalls = {0};
            registry.setConfirmGate((name, args) -> { gateCalls[0]++; return false; });
            result = registry.execute(c[0], json(c[2]));
            boolean absolute = context.riskOf(registry.find(c[0]), json(c[2])) == ToolRisk.ABSOLUTE;
            check(c[0] + " preserves plan permission behavior", !result.success
                    && result.rejectedByUser == absolute && gateCalls[0] == (absolute ? 1 : 0)
                    && result.data == null && client.calls.isEmpty());
        }
        FakeClient client = new FakeClient();
        client.reply("writeTextDoc", success("writeTextDoc"));
        client.reply("getDoc", writtenText());
        ToolRegistry registry = registry(client);
        registry.setPermissionContext(new PermissionContext(PermissionMode.AUTO, null));
        registry.setConfirmGate((name, args) -> { throw new AssertionError("Auto write requested confirmation"); });
        succeeded("auto permission still executes writes", registry.execute("write_file", json(caseOf("write_file")[2])));
        client = primaryClient(caseOf("write_file"), failure("NO_PERMISSION"));
        registry = registry(client);
        final ToolResult[] observed = {null};
        registry.setExecutionListener((definition, args, result, cost) -> observed[0] = result);
        ToolResult result = registry.execute("write_file", json(caseOf("write_file")[2]));
        check("execution listener receives the failed result", observed[0] == result && !result.success && result.data == null);
    }

    private static FakeClient directories() {
        FakeClient client = new FakeClient();
        client.reply("getDoc", json("{status:'ok',data:{type:2}}"));
        client.reply("getDoc", json("{status:'ok',data:{type:2}}"));
        return client;
    }

    private static FakeClient matchingFiles() {
        FakeClient client = directories();
        client.reply("getDocList", json("{status:'ok',data:[{type:1,path:'notes/a.txt/',name:'same.txt',size:4}]}"));
        client.reply("getDocList", json("{status:'ok',data:[{type:1,path:'b.txt/',name:'same.txt',size:4}]}"));
        return client;
    }

    private static FakeClient primaryClient(String[] c, Object response) {
        FakeClient client = new FakeClient();
        if ("create_repos".equals(c[0])) client.reply("getReposList", success("getReposList"));
        if ("delete_repos".equals(c[0])) client.reply("getRepos", success("getRepos"));
        client.reply(c[1], response);
        if (response instanceof Map && "ok".equals(((Map<?, ?>) response).get("status"))) {
            if ("write_file".equals(c[0])) client.reply("getDoc", writtenText());
            if ("create_repos".equals(c[0])) {
                client.reply("getReposList", json("{status:'ok',data:[{id:9,name:'created',path:'/data/created/'}]}"));
            }
            if ("compare_docs".equals(c[0])) client.reply("getDoc", success("getDoc"));
        }
        return client;
    }

    private static JSONObject writtenText() {
        return json("{status:'ok',data:{vid:7,path:'notes/',name:'a.txt',type:1,size:4,docText:'body'}}");
    }

    private static ToolRegistry registry(FakeClient client) {
        ToolRegistry registry = DocSysToolFactory.createFullRegistry(client);
        registry.setPermissionContext(new PermissionContext(PermissionMode.MANUAL, null));
        registry.setConfirmGate((name, args) -> true);
        return registry;
    }

    private static ToolResult execute(FakeClient client, String[] c) {
        if ("delete_doc".equals(c[0])) client.reply("getDoc", success("getDoc"));
        return registry(client).execute(c[0], json(c[2]));
    }

    private static String[] caseOf(String tool) {
        for (String[] c : CASES) if (tool.equals(c[0])) return c;
        throw new AssertionError("Missing tool case: " + tool);
    }

    private static JSONObject json(String text) {
        return JSON.parseObject(text);
    }

    private static JSONObject failure(String code) {
        JSONObject response = json("{status:'fail',msgInfo:'Accepted',data:{docId:41,size:64,type:1}}");
        if (code != null) response.put("errorCode", code);
        return response;
    }

    private static JSONObject success(String method) {
        if (Arrays.asList("getReposList", "getDocList", "getDocHistory", "agentSearchDocs",
                "grepFiles", "getDocShareList").contains(method)) return json("{status:'ok',data:[]}");
        if ("getLoginUser".equals(method)) return json("{status:'ok',data:{id:3,name:'tester',type:0}}");
        if ("getRepos".equals(method)) return json("{status:'ok',data:{id:7,name:'original',path:'/data/original/'}}");
        if ("addDocShare".equals(method)) return json("{status:'ok',data:{id:11,shareLink:'/share/11'}}");
        if ("backupRepos".equals(method) || "queryBackupStatus".equals(method)) {
            return json("{status:'ok',data:{id:'7-task',status:1,targetName:'backup.zip'}}");
        }
        if ("writeOfficeDoc".equals(method)) {
            return json("{status:'ok',data:{reposId:7,path:'notes/',name:'a.docx',type:1,docId:41,size:64,ext:'docx',spec:{}}}");
        }
        if ("restoreDocVersion".equals(method)) {
            return json("{status:'ok',data:{restoredCommitId:'100',previousCommitId:'200',newCommitId:'300'}}");
        }
        return json("{status:'ok',data:{type:1,docId:41,size:64,origSize:32,docText:'body text',"
                + "ops:['append_paragraph'],textAfter:'body'}}");
    }

    private static String expectedSummary(String tool, Map<String, Object> response) {
        String target = DocSysToolFactory.docTargetText(7, "notes/", "a.txt");
        switch (tool) {
            case "get_login_user": return DocSysToolFactory.formatLoginUser(response);
            case "list_repos": return DocSysToolFactory.formatReposPage(response, null, null);
            case "get_repos": return DocSysToolFactory.formatOneRepos(response);
            case "list_docs": return DocSysToolFactory.formatDocListPage(response, 7, "notes/", null, null, null);
            case "get_doc": return DocSysToolFactory.formatDocContent(response, 7, "notes/", "a.txt", null, null);
            case "get_doc_history": return DocSysToolFactory.fmt(response);
            case "compare_docs": return DocSysToolFactory.compareTextSummary(target, "body text",
                    DocSysToolFactory.docTargetText(8, "", "b.txt"), "body text");
            case "search_files": return DocSysToolFactory.formatSearchPage(response, 7, null, "{}", null, null, 20);
            case "grep_files": return DocSysToolFactory.formatGrepPage(response, "needle", null, null, null, 20);
            case "get_doc_share_list": return DocSysToolFactory.formatSharePage(response, null, null, null, null);
            case "query_backup_status": return DocSysToolFactory.formatBackupTask(response, "7-task");
            case "create_repos": return DocSysToolFactory.formatReposCreated(response, "created", "/data/created/", 9);
            case "delete_repos": return DocSysToolFactory.formatReposDeleted(response, 7, "original", "/data/original/");
            case "update_repos": return DocSysToolFactory.formatReposUpdated(response, 7, "renamed", null, null, null);
            case "create_folder": return DocSysToolFactory.writeReceipt(response, "创建目录",
                    DocSysToolFactory.docTargetText(7, "notes/", "child/"),
                    "下一步：用 list_docs(vid=7, path=\"notes/child/\") 看它里面的内容。");
            case "write_file": return DocSysToolFactory.writeReceipt(response, "写入文件",
                    target + "（64B）", "回执不包含正文；要核对内容请用 get_doc 读回。");
            case "restore_doc_version": return DocSysToolFactory.writeReceipt(response, "恢复文件", target,
                    "已恢复到版本 100，新版本 300。如需撤销本次恢复，可恢复到版本 200。");
            case "write_office": return DocSysToolFactory.writeReceipt(response, "新建 Office 文件",
                    DocSysToolFactory.docTargetText(7, "notes/", "a.docx") + "（64B）",
                    "回执不含正文；用 get_doc 核对文本。DOCX 排版需 office_read 和 office_screenshot 按页检查，文本核对不代表视觉通过。");
            case "write_note": return DocSysToolFactory.writeReceipt(response, "更新备注", target + "（备注 4 字符）");
            case "delete_doc": return DocSysToolFactory.writeReceipt(response, "删除", target,
                    "该对象的 docId 已失效，不要再引用；如需确认请用 list_docs 看当前目录。");
            case "rename_doc": return DocSysToolFactory.writeReceipt(response, "重命名", "a.txt → b.txt（在 path=\"notes/\" 下）");
            case "move_doc": return DocSysToolFactory.writeReceipt(response, "移动", "notes/a.txt → path=\"dest/\"（原名）");
            case "copy_doc": return DocSysToolFactory.writeReceipt(response, "复制",
                    "notes/a.txt → " + DocSysToolFactory.docTargetText(7, "dest/", "a.txt") + "（原文件仍在原处）");
            case "create_doc_share": return DocSysToolFactory.formatShareCreated(response);
            case "backup_repos": return DocSysToolFactory.formatBackupTask(response, null);
            default: throw new AssertionError("Missing success receipt: " + tool);
        }
    }

    private static void failed(String name, ToolResult result, String error) {
        check(name, !result.success && result.summary == null && result.data == null && !result.rejectedByUser
                && result.error != null && !result.error.isEmpty() && (error == null || result.error.contains(error)));
    }

    private static void succeeded(String name, ToolResult result) {
        check(name, result.success && result.error == null && !result.rejectedByUser
                && result.summary != null && !result.summary.isEmpty());
    }

    private static void check(String name, boolean condition) {
        if (condition) {
            pass++;
            System.out.println("[PASS] " + name);
        } else {
            fail++;
            System.out.println("[FAIL] " + name);
        }
    }

    private static class FakeClient extends DocSysClient {
        final Map<String, LinkedList<Object>> responses = new HashMap<>();
        final List<String> calls = new ArrayList<>();
        Integer noteType;
        Integer addType;
        String addContent;
        String revision;

        FakeClient() { super("http://127.0.0.1:1"); }

        void reply(String method, Object response) {
            responses.computeIfAbsent(method, key -> new LinkedList<>()).add(response);
        }

        int count(String method) {
            int count = 0;
            for (String call : calls) if (method.equals(call)) count++;
            return count;
        }

        @SuppressWarnings("unchecked")
        Map<String, Object> next(String method) throws Exception {
            calls.add(method);
            LinkedList<Object> queue = responses.get(method);
            if (queue == null || queue.isEmpty()) throw new AssertionError("Unexpected backend call: " + method);
            Object response = queue.removeFirst();
            if (response instanceof Exception) throw (Exception) response;
            return (Map<String, Object>) response;
        }

        @Override public Map<String, Object> getLoginUser() throws Exception { return next("getLoginUser"); }
        @Override public Map<String, Object> getReposList() throws Exception { return next("getReposList"); }
        @Override public Map<String, Object> getRepos(Integer vid) throws Exception { return next("getRepos"); }
        @Override public Map<String, Object> deleteRepos(Integer vid) throws Exception { return next("deleteRepos"); }
        @Override public Map<String, Object> getDocShareList() throws Exception { return next("getDocShareList"); }
        @Override public Map<String, Object> queryBackupStatus(String taskId) throws Exception { return next("queryBackupStatus"); }
        @Override public Map<String, Object> backupRepos(Integer vid, String path) throws Exception { return next("backupRepos"); }
        @Override public Map<String, Object> getDocList(Integer vid, Long docId, Long pid, String path) throws Exception {
            return next("getDocList");
        }
        @Override public Map<String, Object> getDoc(Integer vid, Long docId, String path, String name) throws Exception {
            return next("getDoc");
        }
        @Override public Map<String, Object> getDoc(Integer vid, Long docId, String path, String name, String commitId) throws Exception {
            revision = commitId;
            return next("getDocRevision");
        }
        @Override public Map<String, Object> getDocHistory(Integer vid, Long docId, String path, String name,
                Integer level, Integer type, Integer maxLogNum, String commitId) throws Exception { return next("getDocHistory"); }
        @Override public Map<String, Object> agentSearchDocs(Integer vid, String query, String path,
                Integer maxResults, Boolean withSnippet) throws Exception { return next("agentSearchDocs"); }
        @Override public Map<String, Object> grepFiles(Integer vid, String pattern, String path,
                Integer maxResults) throws Exception { return next("grepFiles"); }
        @Override public Map<String, Object> writeTextDoc(Integer vid, String path, String name,
                String content, String commitMsg) throws Exception { return next("writeTextDoc"); }
        @Override public Map<String, Object> restoreDocVersion(Integer vid, String path, String name,
                String commitId, String expected) throws Exception { return next("restoreDocVersion"); }
        @Override public Map<String, Object> writeOfficeDoc(Integer vid, String path, String name,
                String spec, String commitMsg) throws Exception { return next("writeOfficeDoc"); }
        @Override public Map<String, Object> updateDocContent(Integer vid, Long docId, String path, String name,
                String content, Integer docType, String commitMsg) throws Exception {
            noteType = docType;
            return next("updateDocContent");
        }
        @Override public Map<String, Object> addDoc(Integer vid, Long pid, String path, String name,
                Integer type, Integer level, String content, String commitMsg) throws Exception {
            addType = type;
            addContent = content;
            return next("addDoc");
        }
        @Override public Map<String, Object> deleteDoc(Integer vid, Long docId, Long pid, String path, String name,
                Integer type, String commitMsg) throws Exception { return next("deleteDoc"); }
        @Override public Map<String, Object> renameDoc(Integer vid, Long docId, Long pid, String path, String name,
                Integer type, String dstName, String commitMsg) throws Exception { return next("renameDoc"); }
        @Override public Map<String, Object> moveDoc(Integer vid, Long docId, Long srcPid, String srcPath, String srcName,
                Integer srcLevel, Long dstPid, String dstPath, String dstName, Integer dstLevel, Integer type,
                String commitMsg) throws Exception { return next("moveDoc"); }
        @Override public Map<String, Object> copyDoc(Integer vid, Long docId, Long srcPid, String srcPath, String srcName,
                Integer srcLevel, Long dstPid, String dstPath, String dstName, Integer dstLevel, Integer type,
                String commitMsg) throws Exception { return next("copyDoc"); }
        @Override public Map<String, Object> addDocShare(Integer vid, String path, String name, String sharePwd,
                Long shareHours) throws Exception { return next("addDocShare"); }
        @Override public Map<String, Object> addRepos(String name, String info, Integer type, String path,
                String realDocPath, Integer verCtrl, Integer isRemote, String localSvnPath, String svnPath, String svnUser,
                String svnPwd, String remoteStorage, String textSearch, String recycleBin, Integer encryptType,
                String autoSyncup, String autoBackup) throws Exception { return next("addRepos"); }
        @Override public Map<String, Object> updateReposInfo(Integer vid, String name, String info, Integer type, String path,
                String realDocPath, Integer verCtrl, Integer isRemote, String localSvnPath, String svnPath, String svnUser,
                String svnPwd, String textSearch, String recycleBin, Integer encryptType, String autoSyncup,
                String autoBackup) throws Exception { return next("updateReposInfo"); }
    }
}
