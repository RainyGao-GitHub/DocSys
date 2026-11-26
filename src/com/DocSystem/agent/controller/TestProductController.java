package com.DocSystem.agent.controller;

import com.DocSystem.agent.client.DocSysClient;
import com.DocSystem.common.ErrorCode;
import com.DocSystem.entity.User;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import java.io.IOException;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.servlet.http.Cookie;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockServletContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Real HTTP controller with fake per-request clients; never contacts a DocSys backend. */
public class TestProductController {
    private static final String ROUTE = "/agent/products/resolve";
    private static int checks;

    public static void main(String[] args) throws Exception {
        FakeClient client = new FakeClient();
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new ProductController(client)).build();
        authentication(mvc, client);
        invalidLocators(mvc, client);
        successfulResolution(mvc, client);
        backendFailures(mvc, client);
        invalidResponses(mvc, client);
        requestIsolation(mvc, client);
        System.out.println("TestProductController: " + checks + " passed, 0 failed");
    }

    private static void authentication(MockMvc mvc, FakeClient client) throws Exception {
        MockHttpSession wrongType = new MockHttpSession();
        wrongType.setAttribute("login_user", "alice");
        for (MockHttpSession session : new MockHttpSession[]{null, new MockHttpSession(), wrongType,
                session("missing-name", null), session("blank-name", "  ")}) {
            int copies = client.clients.size();
            MvcResult result = mvc.perform(post(ROUTE).contentType(MediaType.APPLICATION_JSON)
                    .content(locator(7, "notes/", "a.txt").toJSONString())
                    .session(session == null ? new MockHttpSession() : session)
                    .header("X-User", "alice").header("X-API-Key", "synthetic-key"))
                    .andReturn();
            failed(result, 401, ErrorCode.NOT_LOGIN);
            check(client.clients.size() == copies, "unauthenticated request never creates a backend client");
        }
        MvcResult anonymous = mvc.perform(post(ROUTE).contentType(MediaType.APPLICATION_JSON)
                .content(locator(7, "", "a.txt").toJSONString())).andReturn();
        failed(anonymous, 401, ErrorCode.NOT_LOGIN);
        check(anonymous.getRequest().getSession(false) == null, "resolver does not create an anonymous session");
        MvcResult method = mvc.perform(get(ROUTE).session(session("method", "alice"))).andReturn();
        check(method.getResponse().getStatus() == 405, "resolver accepts POST only");
    }

    private static void invalidLocators(MockMvc mvc, FakeClient client) throws Exception {
        MockHttpSession session = session("invalid", "alice");
        List<JSONObject> bodies = new ArrayList<>();
        for (String missing : new String[]{"vid", "path", "name"}) {
            JSONObject body = locator(7, "notes/", "a.txt");
            body.remove(missing);
            bodies.add(body);
        }
        for (Object vid : new Object[]{null, 0, -1, "7", 7.5, 7.0, true, 2147483648L, new JSONObject()}) {
            JSONObject body = locator(7, "notes/", "a.txt");
            body.put("vid", vid);
            bodies.add(body);
        }
        for (Object path : new Object[]{null, 7, true, Arrays.asList("notes"), "../", "safe/../",
                "safe//..//folder", "..\\other", "notes\\sub", "a\n", "a\u0000b"}) {
            JSONObject body = locator(7, "", "a.txt");
            body.put("path", path);
            bodies.add(body);
        }
        for (Object name : new Object[]{null, 7, true, new JSONObject(), "", "  ", ".", "..", "sub/a.txt",
                "/a.txt", "a.txt/", "sub\\a.txt", "a\r.txt", "a\u007f.txt"}) {
            JSONObject body = locator(7, "", "a.txt");
            body.put("name", name);
            bodies.add(body);
        }
        for (String extra : new String[]{"docId", "sessionId", "username", "commitId", "url", "pair"}) {
            JSONObject body = locator(7, "", "a.txt");
            body.put(extra, "synthetic-forged-value");
            bodies.add(body);
        }
        int before = client.clients.size();
        for (JSONObject body : bodies) failed(call(mvc, session, body.toJSONString()), 400, ErrorCode.INVALID_PARAM);
        for (String raw : new String[]{"", "null", "[]", "{broken", "7"}) {
            failed(call(mvc, session, raw), 400, ErrorCode.INVALID_PARAM);
        }
        check(client.clients.size() == before, "all invalid coordinates and bodies fail before any backend call");
    }

    private static void successfulResolution(MockMvc mvc, FakeClient client) throws Exception {
        MockHttpSession session = session("alice-http", "alice");
        client.payload = success(7, "notes/sub/", "report.docx", 1, 41L);
        String original = JSON.toJSONString(client.payload);
        MvcResult response = mvc.perform(post(ROUTE).session(session).contentType(MediaType.APPLICATION_JSON)
                .content(locator(7, " /notes//./sub/ ", "report.docx").toJSONString())
                .cookie(new Cookie("JSESSIONID", "forged-cookie"))
                .header("X-User", "mallory").param("sessionId", "other-chat").param("docId", "99")).andReturn();
        JSONObject body = succeeded(response);
        check(body.getJSONObject("data").equals(JSON.parseObject("{vid:7,path:'notes/sub/',name:'report.docx',docId:41}")),
                "success returns only validated locator and current ID");
        RequestClient request = client.last();
        check(request.vid == 7 && request.docId == null && "notes/sub/".equals(request.path)
                && "report.docx".equals(request.name) && request.calls == 1,
                "lookup uses exactly one current getDoc with null stale ID");
        check("JSESSIONID=alice-http".equals(request.cookie) && "alice".equals(request.username),
                "request client receives the authenticated session cookie and current login user");
        check(original.equals(JSON.toJSONString(client.payload)), "resolver does not mutate the backend response");
        check(!body.toJSONString().contains("PRIVATE"), "text, drafts, internal paths, metadata and messages never leak");
        check("JSESSIONID=template-only".equals(cookie(client)), "per-request authentication does not overwrite template cookie");

        for (String path : new String[]{"", "/", "//./"}) {
            client.payload = success(7, "", " root file.txt ", 1, null);
            JSONObject data = succeeded(call(mvc, session, locator(7, path, " root file.txt ").toJSONString())).getJSONObject("data");
            check("".equals(data.getString("path")) && " root file.txt ".equals(data.getString("name")) && !data.containsKey("docId"),
                    "root paths normalize without guessing names or IDs");
        }
        client.payload = success(7, "资料/", "目录", 2, 88L);
        JSONObject directory = succeeded(call(mvc, session, locator(7, "/资料", "目录").toJSONString())).getJSONObject("data");
        check("目录".equals(directory.getString("name")) && directory.getLongValue("docId") == 88,
                "directory compare sides can be resolved by their exact coordinates");
        client.payload = success(7, "literal/", "file?x=1#part.txt", 1, null);
        JSONObject literal = succeeded(call(mvc, session, locator(7, "literal/", "file?x=1#part.txt").toJSONString())).getJSONObject("data");
        check("file?x=1#part.txt".equals(literal.getString("name")), "JSON names are literal path components, not URLs");
    }

    private static void backendFailures(MockMvc mvc, FakeClient client) throws Exception {
        MockHttpSession session = session("failure", "alice");
        String input = locator(7, "notes/", "a.txt").toJSONString();
        for (String code : new String[]{ErrorCode.DOC_NOT_FOUND, ErrorCode.NO_PERMISSION, ErrorCode.NOT_LOGIN,
                ErrorCode.REPOS_NOT_FOUND, ErrorCode.SYSTEM_BUSY, ErrorCode.INVALID_PARAM, "CUSTOM_BACKEND_CODE"}) {
            client.payload = JSON.parseObject("{status:'fail',msgInfo:'PRIVATE_BACKEND_TEXT',debugLog:'PRIVATE_DEBUG',"
                    + "data:{docText:'PRIVATE_BODY',path:'elsewhere/'},dataEx:{url:'PRIVATE_URL'}}");
            client.payload.put("errorCode", code);
            int copies = client.clients.size();
            JSONObject response = failed(call(mvc, session, input), 200, code);
            check(client.clients.size() == copies + 1 && client.last().calls == 1, "backend failure is not retried or searched: " + code);
            if (ErrorCode.DOC_NOT_FOUND.equals(code)) {
                check(response.getString("message").contains("已移动或删除") && response.getString("message").contains("搜索"),
                        "missing historical link explicitly asks the user to search");
            } else {
                check(!response.getString("message").contains("已移动或删除"), "other failures are never mislabeled as moved or deleted");
            }
        }
        client.payload = JSON.parseObject("{status:'fail',msgInfo:'不存在 PRIVATE_PATH'}");
        JSONObject missingCode = failed(call(mvc, session, input), 200, ErrorCode.INTERNAL);
        check(!missingCode.getString("message").contains("已移动或删除"), "missing error code is not inferred from backend prose");
        client.payload = null;
        failed(call(mvc, session, input), 502, ErrorCode.INTERNAL);
        client.throwGet = true;
        failed(call(mvc, session, input), 502, ErrorCode.INTERNAL);
        check(client.last().calls == 1, "network failure has a single backend attempt");
        client.throwGet = false;
        client.throwCopy = true;
        failed(call(mvc, session, input), 502, ErrorCode.INTERNAL);
        client.throwCopy = false;
    }

    private static void invalidResponses(MockMvc mvc, FakeClient client) throws Exception {
        MockHttpSession session = session("invalid-response", "alice");
        String input = locator(7, "notes/", "a.txt").toJSONString();
        for (Object data : new Object[]{null, "PRIVATE_TEXT", Arrays.asList("PRIVATE_TEXT"), new JSONObject()}) {
            client.payload = new JSONObject();
            client.payload.put("status", "ok");
            client.payload.put("data", data);
            failed(call(mvc, session, input), 502, ErrorCode.INTERNAL);
        }
        for (String field : new String[]{"vid", "path", "name", "type", "docId"}) {
            client.payload = success(7, "notes/", "a.txt", 1, 41L);
            ((JSONObject) client.payload.get("data")).put(field, "PRIVATE_WRONG_VALUE");
            failed(call(mvc, session, input), 502, ErrorCode.INTERNAL);
        }
        for (JSONObject foreign : new JSONObject[]{success(8, "notes/", "a.txt", 1, 41L),
                success(7, "redirected/", "a.txt", 1, 41L), success(7, "notes/", "renamed.txt", 1, 41L),
                success(7, "notes/", "a.txt", 0, 41L)}) {
            client.payload = foreign;
            failed(call(mvc, session, input), 502, ErrorCode.INTERNAL);
        }
        client.payload = success(7, "notes/", "a.txt", 1, 41L);
        client.payload.remove("status");
        failed(call(mvc, session, input), 200, ErrorCode.INTERNAL);
    }

    private static void requestIsolation(MockMvc mvc, FakeClient client) throws Exception {
        client.payload = success(7, "notes/", "a.txt", 1, 41L);
        MockHttpSession alice = session("alice-concurrent", "alice");
        MockHttpSession bob = session("bob-concurrent", "bob");
        client.entered = new CountDownLatch(2);
        int before = client.clients.size();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<MvcResult> a = pool.submit(() -> call(mvc, alice, locator(7, "notes/", "a.txt").toJSONString()));
            Future<MvcResult> b = pool.submit(() -> call(mvc, bob, locator(7, "notes/", "a.txt").toJSONString()));
            MvcResult ar = a.get(10, TimeUnit.SECONDS);
            MvcResult br = b.get(10, TimeUnit.SECONDS);
            succeeded(ar);
            succeeded(br);
        } finally {
            pool.shutdownNow();
            pool.awaitTermination(5, TimeUnit.SECONDS);
            client.entered = null;
        }
        check(client.clients.size() == before + 2 && client.clients.get(before) != client.clients.get(before + 1),
                "overlapping requests use separate client instances");
        for (int i = before; i < client.clients.size(); i++) {
            RequestClient request = client.clients.get(i);
            check(("alice".equals(request.username) && "JSESSIONID=alice-concurrent".equals(request.cookie))
                    || ("bob".equals(request.username) && "JSESSIONID=bob-concurrent".equals(request.cookie)),
                    "concurrent request cannot inherit another user's backend cookie");
        }
        int copies = client.clients.size();
        alice.removeAttribute("login_user");
        failed(call(mvc, alice, locator(7, "notes/", "a.txt").toJSONString()), 401, ErrorCode.NOT_LOGIN);
        check(client.clients.size() == copies, "logout prevents reuse of an earlier authenticated client");
        check("JSESSIONID=template-only".equals(cookie(client)), "shared template remains unchanged after concurrent requests");
    }

    private static JSONObject success(int vid, String path, String name, int type, Long id) {
        JSONObject doc = locator(vid, path, name);
        doc.put("type", type);
        if (id != null) doc.put("docId", id);
        for (String field : new String[]{"docText", "tmpDocText", "content", "tmpContent", "localRootPath",
                "localVRootPath", "reposPath", "password", "checkSum"}) doc.put(field, "PRIVATE_" + field);
        JSONObject result = new JSONObject();
        result.put("status", "ok");
        result.put("data", doc);
        result.put("msgInfo", "PRIVATE_MESSAGE");
        result.put("debugLog", "PRIVATE_DEBUG");
        result.put("dataEx", JSON.parseObject("{download:'PRIVATE_URL'}"));
        return result;
    }

    private static JSONObject locator(int vid, String path, String name) {
        JSONObject body = new JSONObject();
        body.put("vid", vid);
        body.put("path", path);
        body.put("name", name);
        return body;
    }

    private static MockHttpSession session(String id, String name) {
        MockHttpSession session = new MockHttpSession(new MockServletContext(), id);
        User user = new User();
        user.setId(1);
        user.setName(name);
        session.setAttribute("login_user", user);
        return session;
    }

    private static MvcResult call(MockMvc mvc, MockHttpSession session, String body) throws Exception {
        MockHttpServletRequestBuilder request = post(ROUTE).contentType(MediaType.APPLICATION_JSON).content(body);
        if (session != null) request.session(session);
        return mvc.perform(request).andReturn();
    }

    private static JSONObject succeeded(MvcResult result) throws Exception {
        check(result.getResponse().getStatus() == 200, "successful resolution returns HTTP 200");
        JSONObject body = JSON.parseObject(result.getResponse().getContentAsString());
        check(body.getBooleanValue("success") && body.get("errorCode") == null, "successful result has no error code");
        JSONObject data = body.getJSONObject("data");
        check(data != null && new HashSet<>(Arrays.asList("vid", "path", "name", "docId")).containsAll(data.keySet())
                && data.keySet().containsAll(Arrays.asList("vid", "path", "name")), "success data has only public locator fields");
        check("private, no-store".equals(result.getResponse().getHeader("Cache-Control")), "resolution is never cached");
        return body;
    }

    private static JSONObject failed(MvcResult result, int status, String code) throws Exception {
        check(result.getResponse().getStatus() == status, "failure HTTP status: expected " + status + ", got " + result.getResponse().getStatus());
        JSONObject body = JSON.parseObject(result.getResponse().getContentAsString());
        check(!body.getBooleanValue("success") && code.equals(body.getString("errorCode")), "failure preserves error code " + code);
        check(body.get("data") == null && body.get("dataEx") == null && !body.toJSONString().contains("PRIVATE")
                && !body.toJSONString().contains("JSESSIONID"), "failure has no target, private payload or cookie");
        check("private, no-store".equals(result.getResponse().getHeader("Cache-Control")), "failed resolution is never cached");
        return body;
    }

    private static String cookie(DocSysClient client) throws Exception {
        Field field = DocSysClient.class.getDeclaredField("sessionCookie");
        field.setAccessible(true);
        return (String) field.get(client);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        checks++;
    }

    private static class FakeClient extends DocSysClient {
        final List<RequestClient> clients = Collections.synchronizedList(new ArrayList<>());
        Map<String, Object> payload;
        boolean throwGet;
        boolean throwCopy;
        volatile CountDownLatch entered;

        FakeClient() {
            super("http://127.0.0.1:1");
            setSessionCookie("JSESSIONID=template-only");
        }

        @Override
        public DocSysClient copy() {
            if (throwCopy) throw new IllegalStateException("PRIVATE_CLIENT_CONFIGURATION");
            RequestClient request = new RequestClient(this);
            clients.add(request);
            return request;
        }

        @Override
        public Map<String, Object> getDoc(Integer vid, Long docId, String path, String name) {
            throw new AssertionError("Shared client must never access a document");
        }

        RequestClient last() { return clients.get(clients.size() - 1); }
    }

    private static class RequestClient extends DocSysClient {
        final FakeClient template;
        Integer vid;
        Long docId;
        String path, name, cookie, username;
        int calls;

        RequestClient(FakeClient template) {
            super("http://127.0.0.1:1");
            this.template = template;
        }

        @Override
        public Map<String, Object> getDoc(Integer vid, Long docId, String path, String name) throws Exception {
            this.vid = vid;
            this.docId = docId;
            this.path = path;
            this.name = name;
            calls++;
            CountDownLatch entered = template.entered;
            if (entered != null) {
                entered.countDown();
                if (!entered.await(5, TimeUnit.SECONDS)) throw new AssertionError("Requests did not overlap");
            }
            cookie = cookie(this);
            username = getCurrentUsername();
            if (template.throwGet) throw new IOException("PRIVATE_NETWORK_DETAILS JSESSIONID=PRIVATE_COOKIE");
            return template.payload;
        }
    }
}
