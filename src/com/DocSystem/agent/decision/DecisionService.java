package com.DocSystem.agent.decision;

import com.DocSystem.agent.session.SessionEntity;
import com.DocSystem.agent.session.SessionService;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.alibaba.fastjson.parser.Feature;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.Objects;
import java.util.UUID;

/** Stores questions and first answers in the existing owner-scoped session record. */
@Service
public class DecisionService {
    private static final String META_KEY = "businessDecisions";
    private final SessionService sessions;

    @Autowired
    public DecisionService(SessionService sessions) {
        this.sessions = sessions;
    }

    public synchronized JSONArray list(String sessionId, String username) {
        return load(requireOwner(sessionId, username));
    }

    public JSONArray forTask(String sessionId, String username, String taskId) {
        JSONArray result = new JSONArray();
        for (Object value : list(sessionId, username)) {
            JSONObject card = (JSONObject) value;
            if (card.getString("taskId").equals(taskId)) result.add(card);
        }
        return result;
    }

    public String taskIdForRun(String sessionId, String username, String runId) {
        String raw = SessionService.metaValueOf(requireOwner(sessionId, username).getMetadata(), "agentRun");
        JSONObject run = raw == null ? null : JSON.parseObject(raw, Feature.DisableSpecialKeyDetect);
        if (run == null || !runId.equals(run.getString("id"))) {
            throw new IllegalStateException("未取得当前任务的持久状态");
        }
        String taskId = run.getString("decisionTaskId");
        return taskId == null ? runId : taskId;
    }

    synchronized JSONObject create(String sessionId, String username, String runId, String taskId, JSONObject request) {
        if (!taskId.equals(taskIdForRun(sessionId, username, runId))) {
            throw new IllegalStateException("当前任务已变更，未创建决策卡片");
        }
        JSONArray cards = load(requireOwner(sessionId, username));
        for (Object value : cards) {
            JSONObject card = (JSONObject) value;
            if (taskId.equals(card.getString("taskId"))
                    && Objects.equals(card.get("question"), request.get("question"))
                    && Objects.equals(card.get("targets"), request.get("targets"))) {
                return card;
            }
        }
        JSONObject card = new JSONObject(request);
        card.put("decisionId", UUID.randomUUID().toString());
        card.put("taskId", taskId);
        card.put("runId", runId);
        card.put("createdAt", System.currentTimeMillis());
        card.put("status", "pending");
        cards.add(card);
        save(sessionId, cards);
        return card;
    }

    public synchronized JSONObject answer(String sessionId, String username, String decisionId, String answer) {
        JSONArray cards = load(requireOwner(sessionId, username));
        if (answer == null || answer.trim().isEmpty() || answer.trim().length() > 2000) {
            throw new IllegalArgumentException("请填写决策答案（最多 2000 字符）");
        }
        String text = answer.trim();
        for (Object value : cards) {
            JSONObject card = (JSONObject) value;
            if (!card.getString("decisionId").equals(decisionId)) continue;
            if ("answered".equals(card.getString("status"))) {
                if (text.equals(card.getString("answer"))) return card;
                throw new IllegalStateException("此业务问题已经回答，原答案已保留");
            }
            card.put("status", "answered");
            card.put("answer", text);
            card.put("answeredBy", username);
            card.put("answeredAt", System.currentTimeMillis());
            save(sessionId, cards);
            return card;
        }
        throw new IllegalArgumentException("该会话没有此业务问题");
    }

    private SessionEntity requireOwner(String sessionId, String username) {
        SessionEntity session = sessionId == null || sessionId.isEmpty() ? null : sessions.findBySessionId(sessionId);
        if (session == null || username == null || !username.equals(session.getUsername())) {
            throw new SecurityException("会话不存在或不属于当前用户");
        }
        return session;
    }

    private static JSONArray load(SessionEntity session) {
        String raw = SessionService.metaValueOf(session.getMetadata(), META_KEY);
        return raw == null ? new JSONArray() : JSON.parseObject(raw, JSONArray.class, Feature.DisableSpecialKeyDetect);
    }

    private void save(String sessionId, JSONArray cards) {
        if (!sessions.putMetaJson(sessionId, META_KEY, cards)) {
            throw new IllegalStateException("业务决策保存未确认，请刷新会话核对后再操作");
        }
    }
}
