package com.DocSystem.agent.controller;

import com.DocSystem.agent.core.AgentResponse;
import com.DocSystem.agent.entity.AuditLogEntity;
import com.DocSystem.agent.permission.PermissionMode;
import com.DocSystem.agent.permission.PermissionStore;
import com.DocSystem.agent.session.ConversationHistoryService;
import com.DocSystem.agent.session.SessionEntity;
import com.DocSystem.agent.session.SessionMessageEntity;
import com.DocSystem.agent.session.SessionRepository;
import com.DocSystem.agent.session.SessionService;
import com.DocSystem.entity.User;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.servlet.http.HttpSession;

/** Exercises controller authorization before any model, filesystem or business call. */
public class TestSessionAuthorization {
    private static int passed;
    private static int failed;

    public static void main(String[] args) throws Exception {
        Repo repo = new Repo();
        repo.sessions.put("alice-chat", new SessionEntity("alice-chat", "alice", null));
        repo.sessions.put("bob-chat", new SessionEntity("bob-chat", "bob", null));
        repo.sessions.put("reused-http", new SessionEntity("reused-http", "bob", null));
        SessionService sessions = new SessionService();
        sessions.setRepository(repo);
        History history = new History();
        PermissionStore permissions = new PermissionStore();
        permissions.setSessionService(sessions);
        AgentController controller = new AgentController();
        inject(controller, "sessionService", sessions);
        inject(controller, "conversationHistoryService", history);
        inject(controller, "permissionStore", permissions);
        HttpServletRequest alice = request("alice", "alice-http");
        HttpServletRequest anonymous = request(null, "anon-http");

        denied("foreign history", controller.getSessionMessages("bob-chat", alice));
        denied("foreign delete", controller.deleteSession("bob-chat", alice));
        denied("missing history", controller.getSessionMessages("missing", alice));
        denied("case mismatch", controller.getSessionMessages("ALICE-CHAT", alice));
        denied("padded session id", controller.getSessionMessages(" alice-chat ", alice));
        denied("anonymous history", controller.getSessionMessages("alice-chat", anonymous));
        denied("reused HTTP id does not change owner", controller.getSessionMessages("reused-http",
                request("alice", "reused-http")));
        check("denials never read or delete messages", history.reads == 0 && history.deletes == 0);
        check("own history", controller.getSessionMessages("alice-chat", alice).isSuccess());
        check("own history was read", history.reads == 1);

        denied("foreign permission read", controller.getPermission("bob-chat", alice));
        denied("foreign mode", controller.setPermissionMode("allowAll", "bob-chat", alice));
        denied("foreign clear rules", controller.clearPermissionRules("bob-chat", alice));
        denied("foreign add rule", controller.addPermissionRule("tool", "delete_doc", null, null,
                "bob-chat", alice));
        denied("anonymous mode", controller.setPermissionMode("allowAll", "alice-chat", anonymous));
        check("foreign metadata unchanged", repo.sessions.get("bob-chat").getMetadata() == null);
        check("own mode", controller.setPermissionMode("auto", "alice-chat", alice).isSuccess());
        check("own mode stored", permissions.getMode("alice-chat") == PermissionMode.AUTO);
        check("own rule", controller.addPermissionRule("tool", "write_file", null, null,
                "alice-chat", alice).isSuccess());
        check("own rule stored", permissions.getRules("alice-chat").size() == 1);
        check("default HTTP session mode", controller.setPermissionMode("auto", null, alice).isSuccess());
        check("default session has authenticated owner", "alice".equals(repo.sessions.get("alice-http").getUsername()));
        check("default session mode actually stored", permissions.getMode("alice-http") == PermissionMode.AUTO);
        sessions.updateTitleIfEmpty("alice-chat", "First title");
        check("title keeps permission mode", permissions.getMode("alice-chat") == PermissionMode.AUTO);
        check("title keeps permission rules", permissions.getRules("alice-chat").size() == 1);
        check("title persisted", "First title".equals(SessionService.titleFromMetadata(
                repo.sessions.get("alice-chat").getMetadata())));
        boolean missingTitleRejected = false;
        try { sessions.updateTitleIfEmpty("missing", "title"); }
        catch (IllegalArgumentException expected) { missingTitleRejected = true; }
        check("history cannot create ownerless sessions", missingTitleRejected && !repo.sessions.containsKey("missing"));
        boolean ownerChangeRejected = false;
        try { sessions.save(new SessionEntity("bob-chat", "alice", "alice-http")); }
        catch (IllegalArgumentException expected) { ownerChangeRejected = true; }
        check("save cannot take another session", ownerChangeRejected);

        AgentController.ExecuteRequest execute = new AgentController.ExecuteRequest();
        execute.setSessionId("bob-chat");
        execute.setCommand("write a document");
        denied("foreign execute", controller.execute(execute, alice));
        AgentController.ExecuteSmartRequest smart = new AgentController.ExecuteSmartRequest();
        smart.setSessionId("bob-chat"); smart.setCommand("write a document");
        denied("foreign smart execute", controller.executeSmart(smart, alice));
        int[] httpStatus = {200};
        controller.streamPost(execute, alice, response(httpStatus));
        check("foreign stream returns 403 before starting a worker", httpStatus[0] == 403);
        httpStatus[0] = 200;
        controller.stream("read", "bob-chat", null, alice, response(httpStatus));
        check("foreign legacy stream returns 403", httpStatus[0] == 403);
        httpStatus[0] = 200;
        controller.streamPost(execute, anonymous, response(httpStatus));
        check("anonymous stream returns 401", httpStatus[0] == 401);
        denied("foreign pending confirmations", controller.getPendingConfirmations("bob-chat", alice));
        PendingAudit audit = new PendingAudit();
        inject(controller, "auditLogService", audit);
        audit.entry = new AuditLogEntity().withUserId("bob").withSessionId("alice-http")
                .withOperation("write_file").withConfirmToken("test-token");
        Map<String, String> approval = new HashMap<>();
        approval.put("confirmToken", "test-token"); approval.put("action", "approve");
        check("HTTP id cannot override confirmation owner", !controller.confirmOperation(approval, alice).isSuccess());
        check("foreign confirmation was not approved", audit.approvals == 0);
        AgentResponse pending = controller.getPendingConfirmations("alice-chat", alice);
        check("pending list filters another user's entry", ((Map<?, ?>) pending.getData()).get("count").equals(0));
        audit.entry = audit.entry.withUserId("alice").withSessionId("alice-chat");
        check("own confirmation approved", controller.confirmOperation(approval, alice).isSuccess()
                && audit.approvals == 1);

        denied("foreign attachment upload", controller.uploadAttachment(null, "bob-chat", alice));
        denied("foreign attachment list", controller.listAttachments("bob-chat", alice));
        AgentController.AttachmentDeleteRequest deletion = new AgentController.AttachmentDeleteRequest();
        deletion.setSessionId("bob-chat"); deletion.setId("probe.txt");
        denied("foreign attachment delete", controller.deleteAttachment(deletion, alice));
        denied("foreign legacy attachment delete", controller.deleteAttachmentByQuery("probe.txt", "bob-chat", alice));
        AgentController.AttachmentImportRequest upload = new AgentController.AttachmentImportRequest();
        upload.setSessionId("bob-chat"); upload.setReposId(1); upload.setId("probe.txt");
        denied("foreign attachment import", controller.importAttachment(upload, alice));
        check("foreign requests never reached history/model/business work", history.reads == 1 && history.deletes == 0);
        check("own deletion", controller.deleteSession("alice-chat", alice).isSuccess());
        check("only own history deleted", history.deletes == 1 && "alice-chat".equals(history.deletedSession));

        System.out.println("TestSessionAuthorization: " + passed + " passed, " + failed + " failed");
        if (failed != 0) System.exit(1);
    }

    private static void denied(String label, AgentResponse response) {
        check(label, !response.isSuccess() && ("NO_PERMISSION".equals(response.getErrorCode())
                || "NOT_LOGIN".equals(response.getErrorCode())));
    }

    private static void check(String label, boolean value) {
        if (value) passed++; else failed++;
        System.out.println((value ? "[PASS] " : "[FAIL] ") + label);
    }

    private static void inject(Object object, String field, Object value) throws Exception {
        Field f = object.getClass().getDeclaredField(field); f.setAccessible(true); f.set(object, value);
    }

    private static HttpServletRequest request(String username, String httpId) {
        User user = new User(); user.setName(username); user.setId(1); user.setType(0);
        HttpSession session = (HttpSession) Proxy.newProxyInstance(HttpSession.class.getClassLoader(),
                new Class<?>[]{HttpSession.class}, (p, method, args) -> {
                    if ("getId".equals(method.getName())) return httpId;
                    if ("getAttribute".equals(method.getName())) return username == null ? null : user;
                    return defaultValue(method.getReturnType());
                });
        return (HttpServletRequest) Proxy.newProxyInstance(HttpServletRequest.class.getClassLoader(),
                new Class<?>[]{HttpServletRequest.class}, (p, method, args) -> {
                    if ("getSession".equals(method.getName())) return session;
                    if ("getRemoteAddr".equals(method.getName())) return "127.0.0.1";
                    return defaultValue(method.getReturnType());
                });
    }

    private static HttpServletResponse response(int[] status) {
        return (HttpServletResponse) Proxy.newProxyInstance(HttpServletResponse.class.getClassLoader(),
                new Class<?>[]{HttpServletResponse.class}, (p, method, args) -> {
                    if ("setStatus".equals(method.getName())) status[0] = (Integer) args[0];
                    return defaultValue(method.getReturnType());
                });
    }

    private static Object defaultValue(Class<?> type) {
        if (type == boolean.class) return false;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        return null;
    }

    private static class History extends ConversationHistoryService {
        int reads;
        int deletes;
        String deletedSession;
        @Override public List<SessionMessageEntity> getHistory(String sessionId) {
            reads++; return Collections.emptyList();
        }
        @Override public void deleteSession(String sessionId) { deletes++; deletedSession = sessionId; }
    }

    private static class PendingAudit extends AuditLogService {
        AuditLogEntity entry;
        int approvals;
        @Override public AuditLogEntity getPendingEntry(String token) { return entry; }
        @Override public boolean approve(String token, String message) { approvals++; return true; }
        @Override public List<AuditLogEntity> findPendingBySessionId(String sessionId, int limit) {
            return Collections.singletonList(entry);
        }
    }

    private static class Repo implements SessionRepository {
        final Map<String, SessionEntity> sessions = new HashMap<>();
        @Override public SessionEntity selectBySessionId(String id) { return sessions.get(id); }
        @Override public List<SessionEntity> selectByUsername(String user) {
            List<SessionEntity> result = new ArrayList<>();
            for (SessionEntity s : sessions.values()) if (user.equals(s.getUsername())) result.add(s);
            return result;
        }
        @Override public int insert(SessionEntity s) { sessions.put(s.getSessionId(), s); return 1; }
        @Override public int updateLastActive(String id, LocalDateTime time) { return 1; }
        @Override public int updateMetadata(String id, String metadata) {
            sessions.get(id).setMetadata(metadata); return 1;
        }
        @Override public int deleteBySessionId(String id) { sessions.remove(id); return 1; }
        @Override public int deleteInactiveBefore(LocalDateTime cutoff) { return 0; }
        @Override public long count() { return sessions.size(); }
    }
}
