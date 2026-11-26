package com.DocSystem.agent.controller;

import com.DocSystem.agent.memory.UserMemoryEntity;
import com.DocSystem.agent.repository.UserMemoryRepository;
import com.DocSystem.entity.User;
import com.alibaba.fastjson.JSON;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.log4j.AppenderSkeleton;
import org.apache.log4j.Level;
import org.apache.log4j.Logger;
import org.apache.log4j.spi.LoggingEvent;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/** Real memory controller with fake repository; verifies identity, writes and error privacy. */
public class TestUserMemoryController {
    private static int checks;
    private static final String BASE = "/agent/api/memory";

    public static void main(String[] args) throws Exception {
        MemoryRepository repository = new MemoryRepository();
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new UserMemoryController(repository)).build();
        MockHttpSession alice = session("alice", 0), bob = session("bob", 0), admin = session("admin", 2);
        MockHttpSession wrongType = new MockHttpSession(); wrongType.setAttribute("login_user", "alice");
        for (MockHttpSession invalid : new MockHttpSession[] {null, new MockHttpSession(), wrongType, session(null, 2), session(" ", 2)}) {
            int before = repository.calls;
            request(mvc, get(BASE).param("username", "alice"), invalid, 401);
            request(mvc, get(BASE + "/user.preference"), invalid, 401);
            request(mvc, put(BASE + "/user.preference").contentType(MediaType.APPLICATION_JSON).content("{\"value\":\"PRIVATE_BODY\"}"), invalid, 401);
            request(mvc, delete(BASE + "/user.preference"), invalid, 401);
            check(repository.calls == before, "anonymous requests never access the memory repository");
        }
        request(mvc, put(BASE + "/user.preference").contentType(MediaType.APPLICATION_JSON).content("{\"value\":\"alice-value\"}"), alice, 200);
        request(mvc, put(BASE + "/user.preference").contentType(MediaType.APPLICATION_JSON).content("{\"value\":\"bob-value\"}"), bob, 200);
        check("alice-value".equals(JSON.parseObject(request(mvc, get(BASE + "/user.preference"), alice, 200)).getString("value")),
                "dotted memory keys retain their full path variable");
        for (MockHttpSession other : new MockHttpSession[] {bob, admin}) {
            request(mvc, get(BASE + "/alice-only").param("userId", "alice").header("X-User", "alice"), other, 404);
            request(mvc, delete(BASE + "/alice-only").param("username", "alice"), other, 404);
        }
        request(mvc, put(BASE + "/alice-only").contentType(MediaType.APPLICATION_JSON).content("{\"value\":\"PRIVATE_ALICE\"}"), alice, 200);
        check(!request(mvc, get(BASE).param("username", "alice"), bob, 200).contains("PRIVATE_ALICE"), "list never switches to a claimed username");
        request(mvc, get(BASE + "/alice-only"), bob, 404);
        request(mvc, get(BASE + "/alice-only"), admin, 404);
        request(mvc, put(BASE + "/user.preference").contentType(MediaType.APPLICATION_JSON)
                .content("{\"value\":\"forged\",\"username\":\"alice\"}"), bob, 400);
        request(mvc, put(BASE + "/user.preference").param("username", "alice").contentType(MediaType.APPLICATION_JSON)
                .content("{\"value\":\"bob-new\"}"), bob, 200);
        check("alice-value".equals(repository.selectByKey("alice", "user.preference").getMemValue()), "request identity fields cannot overwrite another user's memory");
        request(mvc, delete(BASE + "/user.preference").param("username", "alice"), bob, 200);
        check(repository.selectByKey("bob", "user.preference") == null && repository.selectByKey("alice", "user.preference") != null,
                "delete uses current username in the repository predicate");
        request(mvc, put(BASE + "/user.preference").contentType(MediaType.APPLICATION_JSON).content("{\"value\":\"\"}"), alice, 200);
        check("".equals(repository.selectByKey("alice", "user.preference").getMemValue()), "empty text is a valid explicit memory value");
        request(mvc, put(BASE + "/user.preference").contentType(MediaType.APPLICATION_JSON).content("{\"value\":null}"), alice, 400);
        request(mvc, get(BASE + "/" + String.join("", java.util.Collections.nCopies(129, "x"))), alice, 400);

        repository.dropWrite = true;
        request(mvc, put(BASE + "/user.preference").contentType(MediaType.APPLICATION_JSON).content("{\"value\":\"not-saved\"}"), alice, 500);
        request(mvc, delete(BASE + "/user.preference"), alice, 500);
        repository.dropWrite = false;
        StringBuilder logs = new StringBuilder();
        AppenderSkeleton capture = new AppenderSkeleton() {
            protected void append(LoggingEvent event) { logs.append(event.getRenderedMessage()); }
            public void close() {}
            public boolean requiresLayout() { return false; }
        };
        Logger root = Logger.getRootLogger(); Level original = root.getLevel(); root.setLevel(Level.INFO); root.addAppender(capture);
        try {
            repository.fail = true;
            for (MockHttpServletRequestBuilder operation : new MockHttpServletRequestBuilder[] {
                    get(BASE), get(BASE + "/PRIVATE_KEY"), delete(BASE + "/PRIVATE_KEY"),
                    put(BASE + "/PRIVATE_KEY").contentType(MediaType.APPLICATION_JSON).content("{\"value\":\"PRIVATE_BODY\"}")}) {
                String body = request(mvc, operation, alice, 500);
                check(!body.contains("PRIVATE"), "database exception text is absent from HTTP errors");
            }
            check(!logs.toString().contains("PRIVATE"), "memory keys, bodies and exception parameters are not logged");
        } finally { root.removeAppender(capture); root.setLevel(original); }
        repository.fail = false;
        request(mvc, delete(BASE + "/user.preference"), alice, 200);
        request(mvc, get(BASE + "/user.preference"), alice, 404);
        System.out.println("TestUserMemoryController: " + checks + " checks passed");
    }

    private static MockHttpSession session(String name, int type) {
        User user = new User(); user.setName(name); user.setType(type);
        MockHttpSession session = new MockHttpSession(); session.setAttribute("login_user", user); return session;
    }
    private static String request(MockMvc mvc, MockHttpServletRequestBuilder request, MockHttpSession session, int expected) throws Exception {
        if (session != null) request.session(session);
        MvcResult result = mvc.perform(request).andReturn();
        check(result.getResponse().getStatus() == expected, result.getRequest().getMethod() + " expected " + expected + " got " + result.getResponse().getStatus());
        if (session == null) check(result.getRequest().getSession(false) == null, "authentication does not create a session");
        return result.getResponse().getContentAsString();
    }
    private static void check(boolean condition, String message) { if (!condition) throw new AssertionError(message); checks++; }

    private static class MemoryRepository implements UserMemoryRepository {
        final Map<String, UserMemoryEntity> rows = new LinkedHashMap<>();
        int calls; boolean dropWrite, fail;
        private void called() { calls++; if (fail) throw new IllegalStateException("PRIVATE_DATABASE_PARAMETERS"); }
        public int insert(String username, String key, String value) { return update(username, key, value); }
        public int update(String username, String key, String value) {
            called(); if (!dropWrite) rows.put(username + "/" + key, new UserMemoryEntity(username, key, value)); return 0;
        }
        public List<UserMemoryEntity> selectByUsername(String username) {
            called(); List<UserMemoryEntity> result = new ArrayList<>();
            for (UserMemoryEntity value : rows.values()) if (username.equals(value.getUsername())) result.add(value);
            return result;
        }
        public UserMemoryEntity selectByKey(String username, String key) { called(); return rows.get(username + "/" + key); }
        public int deleteByKey(String username, String key) { called(); if (!dropWrite) rows.remove(username + "/" + key); return 0; }
    }
}
