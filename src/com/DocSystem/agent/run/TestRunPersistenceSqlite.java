package com.DocSystem.agent.run;

import com.DocSystem.agent.entity.LocalDateTimeTypeHandler;
import com.DocSystem.agent.session.ContinuationStore;
import com.DocSystem.agent.session.SessionRepository;
import com.DocSystem.agent.session.SessionService;
import com.DocSystem.agent.session.ConversationHistoryService;
import com.DocSystem.agent.session.SessionMessageEntity;
import com.DocSystem.agent.session.SessionMessageRepository;
import com.DocSystem.agent.core.AgentResponse;
import com.alibaba.fastjson.JSONObject;
import com.alibaba.fastjson.JSON;
import java.io.FileInputStream;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.time.LocalDateTime;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.datasource.unpooled.UnpooledDataSource;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactory;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;

/** A separate SQLite file verifies the real mapper survives a service/database reconnection. */
public class TestRunPersistenceSqlite {
    public static void main(String[] args) throws Exception {
        Path db = Files.createTempFile("docsys-run-persistence-", ".sqlite");
        try {
            UnpooledDataSource dataSource = new UnpooledDataSource("org.sqlite.JDBC", "jdbc:sqlite:" + db, null);
            try (Connection connection = dataSource.getConnection(); Statement sql = connection.createStatement()) {
                sql.execute("CREATE TABLE agent_sessions (id INTEGER PRIMARY KEY AUTOINCREMENT, session_id TEXT UNIQUE,"
                        + "username TEXT, jsessionid TEXT, tenant_id TEXT, created_at TEXT, last_active TEXT, expires_at TEXT, metadata TEXT)");
                sql.execute("CREATE TABLE agent_session_messages (id INTEGER PRIMARY KEY AUTOINCREMENT,"
                        + "session_id TEXT, role TEXT, content TEXT, seq INTEGER, created_at TEXT)");
                if (!connection.getAutoCommit()) connection.commit();
            }
            Configuration config = new Configuration(new Environment("test", new JdbcTransactionFactory(), dataSource));
            config.getTypeHandlerRegistry().register(LocalDateTime.class, LocalDateTimeTypeHandler.class);
            config.addMapper(SessionRepository.class);
            config.addMapper(SessionMessageRepository.class);
            try (FileInputStream source = new FileInputStream("src/mapper/SessionRepositoryMapper.xml")) {
                new XMLMapperBuilder(source, config, "SessionRepositoryMapper.xml", config.getSqlFragments()).parse();
            }
            try (FileInputStream source = new FileInputStream("src/mapper/SessionMessageRepositoryMapper.xml")) {
                new XMLMapperBuilder(source, config, "SessionMessageRepositoryMapper.xml", config.getSqlFragments()).parse();
            }
            SqlSessionFactory factory = new SqlSessionFactoryBuilder().build(config);
            String runId;
            SqlSession sql = factory.openSession(true);
            try {
                SessionService sessions = new SessionService(); sessions.setRepository(sql.getMapper(SessionRepository.class));
                sessions.createSession("chat", "alice", "Persistent task");
                sessions.putMetaJson("chat", "permissionMode", "manual");
                AgentRunService service = service(sessions);
                AgentRunService.Run run = service.start("chat", "alice", "Write report"); runId = run.id;
                service.setAutoLearn(run, false);
                JSONObject event = new JSONObject(); event.put("type", "tool_call"); event.put("name", "write_file");
                JSONObject arguments = new JSONObject(); arguments.put("vid", 1); arguments.put("name", "report.txt");
                event.put("arguments", arguments); service.event(run, event);
                if (!"running".equals(service.snapshot("chat", "alice").getString("status"))) throw new AssertionError("Not running");
            } finally { sql.close(); }
            sql = factory.openSession(true);
            try {
                SessionService sessions = new SessionService(); sessions.setRepository(sql.getMapper(SessionRepository.class));
                AgentRunService restarted = service(sessions);
                JSONObject state = restarted.snapshot("chat", "alice");
                if (!runId.equals(state.getString("id")) || !"interrupted".equals(state.getString("status"))) {
                    throw new AssertionError("Run identity/status not recovered");
                }
                if (!"unknown".equals(state.getJSONArray("steps").getJSONObject(0).getString("status"))) {
                    throw new AssertionError("Unconfirmed action must remain unknown");
                }
                if (!"manual".equals(sessions.getMetaValue("chat", "permissionMode"))) throw new AssertionError("Permission lost");
                if (!restarted.continuationContext("chat", "alice").contains("report.txt")) throw new AssertionError("Target lost");
                try { restarted.snapshot("chat", "bob"); throw new AssertionError("Cross-user database access"); }
                catch (IllegalArgumentException expected) { }
                if (state.getBooleanValue("autoLearn")) throw new AssertionError("Auto-learn flag lost");

                ConversationHistoryService history = new ConversationHistoryService();
                Field messages = ConversationHistoryService.class.getDeclaredField("messageRepository");
                messages.setAccessible(true); messages.set(history, sql.getMapper(SessionMessageRepository.class));
                Field historySessions = ConversationHistoryService.class.getDeclaredField("sessionService");
                historySessions.setAccessible(true); historySessions.set(history, sessions);
                AgentRunService.Run completed = restarted.start("chat", "alice", "Finish after review");
                restarted.attachWorker(completed);
                try {
                    history.saveExchange("chat", "Finish after review", "FINAL_SQLITE_ANSWER", null,
                            "{\"v\":1,\"steps\":[{\"kind\":\"text\",\"text\":\"progress\"}]}");
                    restarted.finish(completed, AgentResponse.ok("FINAL_SQLITE_ANSWER"));
                } finally { restarted.detachWorker(completed); }
                runId = completed.id;
            } finally { sql.close(); }
            sql = factory.openSession(true);
            try {
                SessionService sessions = new SessionService(); sessions.setRepository(sql.getMapper(SessionRepository.class));
                JSONObject state = service(sessions).snapshot("chat", "alice");
                if (!"completed".equals(state.getString("status")) || !"FINAL_SQLITE_ANSWER".equals(state.getString("answer"))) {
                    throw new AssertionError("Completed state changed on reconnection");
                }
                java.util.List<SessionMessageEntity> rows = sql.getMapper(SessionMessageRepository.class)
                        .selectBySessionIdOrderBySeq("chat");
                JSONObject process = com.alibaba.fastjson.JSON.parseObject(rows.get(1).getContent());
                if (!"process".equals(rows.get(1).getRole()) || !runId.equals(process.getString("runId"))
                        || process.getJSONArray("steps").size() != 1) throw new AssertionError("History run link lost");
                if (!"FINAL_SQLITE_ANSWER".equals(rows.get(2).getContent())) throw new AssertionError("History answer lost");
            } finally { sql.close(); }
            testOfficeState(factory);
            System.out.println("TestRunPersistenceSqlite: mapper persistence, restart, completion and history identity passed");
        } finally {
            Files.deleteIfExists(db);
        }
    }

    private static void testOfficeState(SqlSessionFactory factory) throws Exception {
        JSONObject arguments = JSON.parseObject("{vid:1,path:'',name:'deck.pptx',ops:[{op:'delete_slide',slideId:'cover',expected:'cover-v1'}]}");
        JSONObject before = JSON.parseObject("{full:true,slides:[{id:'cover',expected:'cover-v1',shapes:[]},"
                + "{id:'body',expected:'body-v1',shapes:[]}],capabilities:{delete_slide:true}}");
        JSONObject after = JSON.parseObject("{full:true,slides:[{id:'body',expected:'body-v1',shapes:[]}]}");
        String stepId;
        SqlSession sql;
        sql = factory.openSession(true);
        try {
            SessionService sessions = new SessionService(); sessions.setRepository(sql.getMapper(SessionRepository.class));
            sessions.createSession("ppt", "alice", "Delete cover");
            AgentRunService service = service(sessions);
            AgentRunService.Run run = service.start("ppt", "alice", "Delete cover");
            run.registry = new com.DocSystem.agent.tool.ToolRegistry();
            run.registry.register(com.DocSystem.agent.tool.ToolDefinition.builder("office_edit", "Edit",
                    args -> { throw new AssertionError("Must not replay"); }).isWrite(true).build());
            service.event(run, event("tool_call", "name", "office_read", "arguments", arguments));
            service.event(run, event("tool_result", "success", true, "data", before));
            service.event(run, event("tool_call", "name", "office_edit", "arguments", arguments));
            JSONObject state = service.snapshot("ppt", "alice");
            stepId = state.getJSONArray("steps").getJSONObject(1).getString("id");
            String raw = sessions.findBySessionId("ppt").getMetadata();
            if (raw.contains("\"$ref\"")) throw new AssertionError("Persisted state must be self-contained");
            String api = state.toJSONString();
            if (api.contains("\"$ref\"")) throw new AssertionError("API snapshot must be self-contained");
            JSONObject pending = JSON.parseObject(api).getJSONObject("checkpoint").getJSONArray("pending").getJSONObject(0);
            if (!"delete_slide".equals(pending.getJSONArray("operations").getJSONObject(0).getString("op"))) throw new AssertionError("Pending operation lost");
            if (!state.getJSONObject("checkpoint").getJSONArray("documents").getJSONObject(0)
                    .getJSONObject("capabilities").getBooleanValue("delete_slide")) throw new AssertionError("Capabilities lost");
            // Simulate the legacy shared graph persisted by Fastjson, then reconnect.
            JSONObject legacy = JSON.parseObject(raw);
            JSONObject persistedRun = legacy.getJSONObject("agentRun");
            JSONObject op = persistedRun.getJSONObject("checkpoint").getJSONArray("pending").getJSONObject(0)
                    .getJSONArray("operations").getJSONObject(0);
            persistedRun.getJSONArray("steps").getJSONObject(1).getJSONObject("arguments").getJSONArray("ops").set(0, op);
            String legacyRaw = legacy.toJSONString();
            if (!legacyRaw.contains("\"$ref\"")) throw new AssertionError("Probe did not reproduce reference encoding");
            sql.getMapper(SessionRepository.class).updateMetadata("ppt", legacyRaw);
        } finally { sql.close(); }
        sql = factory.openSession(true);
        try {
            SessionService sessions = new SessionService(); sessions.setRepository(sql.getMapper(SessionRepository.class));
            AgentRunService service = service(sessions); JSONObject state = service.snapshot("ppt", "alice");
            JSONObject edit = state.getJSONArray("steps").getJSONObject(1);
            if (!"unknown".equals(edit.getString("status")) || !stepId.equals(edit.getString("id"))
                    || !"delete_slide".equals(edit.getJSONObject("arguments").getJSONArray("ops").getJSONObject(0).getString("op"))) {
                throw new AssertionError("Legacy ref/restart lost operation or identity");
            }
            if (state.toJSONString().contains("\"$ref\"")) throw new AssertionError("Restart snapshot leaked references");
            AgentRunService.Run run = service.start("ppt", "alice", "继续");
            service.event(run, event("tool_call", "name", "office_read", "arguments", arguments));
            service.event(run, event("tool_result", "success", true, "data", after));
            service.finish(run, AgentResponse.ok("Deleted"));
        } finally { sql.close(); }
        sql = factory.openSession(true);
        try {
            SessionService sessions = new SessionService(); sessions.setRepository(sql.getMapper(SessionRepository.class));
            JSONObject state = service(sessions).snapshot("ppt", "alice");
            JSONObject inherited = state.getJSONArray("inheritedWriteReceipts").getJSONObject(0);
            if (!"completed".equals(state.getString("status")) || !AgentRunService.isRecoveredOfficeWrite(inherited)
                    || !stepId.equals(inherited.getString("id")) || inherited.getJSONObject("beforeSnapshot") == null) {
                throw new AssertionError("Deletion recovery did not survive second reconnection");
            }
        } finally { sql.close(); }
        System.out.println("Office SQLite: legacy refs, self-contained JSON, unknown deletion, checkpoints and reconnections passed");
    }

    private static JSONObject event(String type, Object... pairs) {
        JSONObject result = new JSONObject(); result.put("type", type);
        for (int i = 0; i < pairs.length; i += 2) result.put((String) pairs[i], pairs[i + 1]);
        return result;
    }

    private static AgentRunService service(SessionService sessions) throws Exception {
        ContinuationStore continuation = new ContinuationStore(); continuation.setSessionService(sessions);
        AgentRunService service = new AgentRunService();
        Field sessionField = AgentRunService.class.getDeclaredField("sessions"); sessionField.setAccessible(true); sessionField.set(service, sessions);
        Field continuationField = AgentRunService.class.getDeclaredField("continuations"); continuationField.setAccessible(true); continuationField.set(service, continuation);
        return service;
    }
}
