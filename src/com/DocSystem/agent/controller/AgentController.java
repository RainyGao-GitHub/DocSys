package com.DocSystem.agent.controller;

import com.DocSystem.agent.client.DocSysClient;
import com.DocSystem.agent.config.EnvConfig;
import com.DocSystem.agent.controller.AuditLogService;
import com.DocSystem.agent.entity.AuditLogEntity;
import com.DocSystem.agent.core.AgentContext;
import com.DocSystem.agent.core.AgentResponse;
import com.DocSystem.agent.focus.AgentFocusSupport;
import com.DocSystem.agent.learning.service.CollaborativeFilteringService;
import com.DocSystem.agent.learning.service.BehaviorTrackingService;
import com.DocSystem.agent.learning.service.SkillMetadataService;
import com.DocSystem.agent.learning.entity.SkillMetadata;
import com.DocSystem.agent.llm.LLMService;
import com.DocSystem.agent.monitoring.AgentMetrics;
import com.DocSystem.agent.monitoring.RateLimitService;
import com.DocSystem.agent.orchestrator.MainAgent;
import com.DocSystem.agent.session.SessionService;
import com.DocSystem.agent.skill.Skill;
import com.DocSystem.agent.skill.SkillManager;
import com.DocSystem.agent.skill.EnhancedSkillManager;
import com.DocSystem.entity.User;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.util.Collections;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * Agent REST API - provides CLI-like interface over HTTP
 */
@RestController
@RequestMapping("/agent")
public class AgentController {
    
    private static final Logger log = LoggerFactory.getLogger(AgentController.class);
    
    @Autowired
    private MainAgent mainAgent;

    @Autowired
    private DocSysClient docSysClient;
    
    // Learning services
    @Autowired
    private CollaborativeFilteringService learningService;

    @Autowired
    private BehaviorTrackingService behaviorTrackingService;

    @Autowired(required = false)
    private LLMService llmService;

    @Autowired(required = false)
    private com.DocSystem.agent.llm.UserLlmModelService userLlmModelService;

    @Autowired
    private AgentMetrics agentMetrics;

    @Autowired(required = false)
    private RateLimitService rateLimitService;

    @Autowired
    private SessionService sessionService;

    @Autowired(required = false)
    private com.DocSystem.agent.session.ConversationHistoryService conversationHistoryService;

    @Autowired(required = false)
    private AuditLogService auditLogService;

    @Autowired(required = false)
    private SkillMetadataService skillMetadataService;

    @Autowired
    private com.DocSystem.agent.skill.SkillCatalogService skillCatalog;

    @Autowired
    private com.DocSystem.agent.skill.SkillInstallService skillInstaller;

    /** T8.6 管理员提示词配置服务 */
    @Autowired(required = false)
    private com.DocSystem.agent.config.AgentConfigService agentConfigService;
    @Autowired(required = false)
    private com.DocSystem.agent.config.AgentInitService agentInitService;

    /** AI接入设置：系统级 LLM 模型列表（agent_config.llm_models 为权威源，运行期镜像写 docSys.ini） */
    @Autowired(required = false)
    private com.DocSystem.agent.config.AgentLlmConfigStore agentLlmConfigStore;

    /** 全局大模型开关与免费额度下调的存储（system_setting，见参数清单 §二） */
    @Autowired(required = false)
    private com.DocSystem.service.SystemSettingService systemSettingService;

    /** P1：会话级权限模式与规则（未装配 → 模式接口返回默认值/报错） */
    @Autowired(required = false)
    private com.DocSystem.agent.permission.PermissionStore permissionStore;

    @Autowired
    private com.DocSystem.agent.run.AgentRunService agentRunService;
    @Autowired(required = false)
    private com.DocSystem.agent.browser.BrowserService browserService;
    @Autowired(required = false)
    private com.DocSystem.agent.office.OfficeCoEditService officeCoEditService;

    private final ThreadLocal<com.DocSystem.agent.run.AgentRunService.Run> currentRun = new ThreadLocal<>();
    private final ThreadLocal<java.util.List<com.DocSystem.agent.attachment.AgentAttachmentSupport.Item>> currentAttachments = new ThreadLocal<>();
    private final ThreadLocal<User> currentRunUser = new ThreadLocal<>();
    private final ThreadLocal<String> currentContextPath = new ThreadLocal<>();

    // Streaming executor — exposed to DocSysAgentApplication for graceful shutdown
    private final ExecutorService streamingExecutor = Executors.newCachedThreadPool();

    @Autowired
    private com.DocSystem.agent.DocSysAgentApplication docSysAgentApplication;

    @javax.annotation.PostConstruct
    public void registerExecutorForShutdown() {
        if (docSysAgentApplication != null) {
            docSysAgentApplication.setStreamingExecutor(streamingExecutor);
        }
    }

    // Per-jsessionid DocSysClient 池 - 避免单例 cookie 覆盖问题。
    // 认证已由共享 HttpSession 负责，这里仅按 JSESSIONID 缓存用于 HTTP 直通的 DocSysClient。
    private final ConcurrentHashMap<String, DocSysClient> sessionClients = new ConcurrentHashMap<>();

    @Value("${agent.sse-timeout:300}")
    private long sseTimeoutSeconds;

    @Value("${docsys.api-key:}")
    private String appApiKey;

    @Value("${agent.widget-url:}")
    private String agentWidgetUrl;

    @Value("${agent.widget-key:}")
    private String agentWidgetKey;

    /** ToolUseLoop 灰度开关（与 MainAgent 一致；SSE 路径据此决定是否走工具推理 + 确认推送） */
    @Value("${agent.tool-loop.enabled:true}")
    private boolean toolLoopEnabled;

    @Autowired
    private EnvConfig envConfig;

    /**
     * 获取或创建 per-jsessionid DocSysClient。
     * 每个 JSESSIONID 有独立的 DocSysClient 实例（携带 Cookie: JSESSIONID=xxx），
     * 用于 DocSystem `.do` 业务接口的 HTTP 直通，避免单例 cookie 覆盖。
     */
    private DocSysClient getSessionClient(String jsessionid) {
        String raw = stripJsessionidPrefix(jsessionid);
        if (raw == null || raw.isEmpty()) {
            // 没有 JSESSIONID —— 返回一个无 cookie 的一次性 client
            return docSysClient.copy();
        }
        return sessionClients.compute(raw, (key, existing) -> {
            if (existing != null) {
                existing.setSessionCookie("JSESSIONID=" + key);
                return existing;
            }
            DocSysClient client = docSysClient.copy();
            client.setSessionCookie("JSESSIONID=" + key);
            return client;
        });
    }

    /**
     * 移除前缀 "JSESSIONID=" 避免重复
     */
    private String stripJsessionidPrefix(String jsessionid) {
        if (jsessionid != null && jsessionid.startsWith("JSESSIONID=")) {
            return jsessionid.substring("JSESSIONID=".length());
        }
        return jsessionid;
    }

    /**
     * 清理 per-jsessionid DocSysClient 缓存
     */
    public void removeSession(String jsessionid) {
        sessionClients.remove(stripJsessionidPrefix(jsessionid));
        agentMetrics.sessionClosed();
    }

    /**
     * Current DocSystem-logged-in user from the shared HttpSession, or null.
     * 认证由 DocSystem 负责：agent 与 DocSystem 同源同上下文，浏览器自动带上同一个
     * JSESSIONID，因此 request.getSession() 就是 DocSystem 的会话。
     */
    private User currentUser(HttpServletRequest request) {
        if (request == null) return null;
        javax.servlet.http.HttpSession session = request.getSession(false);
        if (session != null) {
            Object u = session.getAttribute("login_user");
            if (u instanceof User) return (User) u;
        }
        //个人版本地文件编辑（免登录）：请求带authCode时以localFileUser身份访问
        //（ApiAuthInterceptor已对合法authCode放行；此处返回其绑定的访问用户）
        return com.DocSystem.common.BaseFunction.getUserForLocalFileEditAuthCode(request.getParameter("authCode"));
    }

    private AgentResponse sessionAccessError(String sessionId, HttpServletRequest request) {
        User user = currentUser(request);
        if (user == null || user.getName() == null) {
            return AgentResponse.error("NOT_LOGGED_IN", "NOT_LOGIN");
        }
        String sid = sessionId == null || sessionId.isEmpty() ? currentHttpSessionId(request) : sessionId;
        if (!isOwnedSessionId(sid, user, request)) {
            return AgentResponse.error("会话不存在或不属于当前用户", "NO_PERMISSION");
        }
        return null;
    }
    /**
     * Execute request DTO - 使用 JSON body 传递参数
     *
     * 优势:
     * - 无 URL 长度限制（支持长命令）
     * - 完美处理中文、特殊字符
     * - 可传递结构化参数
     * - 符合 REST 最佳实践
     */
    public static class ExecuteRequest {
        private String command;
        private String sessionId;
        private String jsessionid;
        private String cookie;  // Cookie header 也可通过 body 传递
        private String modelId;  // 用户选择的模型 selector（sys:idx 或 user:id），null=默认
        /** P1：「/」本轮操作 id（白名单见 AgentFocusSupport.operationIds()，可含 skill:<id>），null=未选 */
        private String operation;
        /** P1：「@」本轮关注对象（仓库/目录/文件），结构见 AgentFocusSupport.FocusItem */
        private List<AgentFocusSupport.FocusItem> focus;
        /** P2：本轮附件（上传的临时文件；只传 id/name，服务端按会话目录校验存在性） */
        private List<AttachmentRef> attachments;
        private List<Map<String, Object>> officeSelections;
        private String resumeRunId;
        private Boolean autoLearn;

        public List<Map<String, Object>> getOfficeSelections() { return officeSelections; }
        public void setOfficeSelections(List<Map<String, Object>> officeSelections) { this.officeSelections = officeSelections; }
        public String getResumeRunId() { return resumeRunId; }
        public void setResumeRunId(String resumeRunId) { this.resumeRunId = resumeRunId; }

        public Boolean getAutoLearn() { return autoLearn; }
        public void setAutoLearn(Boolean autoLearn) { this.autoLearn = autoLearn; }

        public ExecuteRequest() {}

        public String getCommand() { return command; }
        public void setCommand(String command) { this.command = command; }

        public String getSessionId() { return sessionId; }
        public void setSessionId(String sessionId) { this.sessionId = sessionId; }

        public String getJsessionid() { return jsessionid; }
        public void setJsessionid(String jsessionid) { this.jsessionid = jsessionid; }

        public String getCookie() { return cookie; }
        public void setCookie(String cookie) { this.cookie = cookie; }

        public String getModelId() { return modelId; }
        public void setModelId(String modelId) { this.modelId = modelId; }

        public String getOperation() { return operation; }
        public void setOperation(String operation) { this.operation = operation; }

        public List<AgentFocusSupport.FocusItem> getFocus() { return focus; }
        public void setFocus(List<AgentFocusSupport.FocusItem> focus) { this.focus = focus; }

        public List<AttachmentRef> getAttachments() { return attachments; }
        public void setAttachments(List<AttachmentRef> attachments) { this.attachments = attachments; }
    }

    /**
     * Process agent command.
     *
     * 认证：直接读取共享 HttpSession 中 DocSystem 写入的 login_user。
     * 不再由 agent 自己管理登录/会话。
     */
    @PostMapping("/execute")
    public AgentResponse execute(
            @RequestBody ExecuteRequest request,
            HttpServletRequest servletRequest) {

        String command = request.getCommand();

        log.info("Execute called - command length: {}", command != null ? command.length() : 0);

        String requestId = java.util.UUID.randomUUID().toString();
        MDC.put("requestId", requestId);

        try {
            // ===== 认证：来自共享 HttpSession 的当前用户 =====
            User user = currentUser(servletRequest);
            if (user == null) {
                return AgentResponse.error("NOT_LOGGED_IN");
            }
            AgentResponse accessError = sessionAccessError(request.getSessionId(), servletRequest);
            if (accessError != null) return accessError;
            String username = user.getName();
            String historySessionId = request.getSessionId() == null || request.getSessionId().isEmpty()
                    ? currentHttpSessionId(servletRequest) : request.getSessionId();
            if (sessionService.findBySessionId(historySessionId) == null) {
                sessionService.createSession(historySessionId, username, null);
            }
            // 供 DocSysClient HTTP 直通使用的 JSESSIONID（即 DocSystem 会话 id）
            String jsessionid = servletRequest.getSession().getId();
            // 解析用户选定的模型（在请求线程内解析）；null=使用系统默认
            com.DocSystem.agent.llm.ResolvedLlmConfig resolvedLlm;
            try {
                resolvedLlm = userLlmModelService == null ? null : userLlmModelService.resolve(request.getModelId(), username);
            } catch (IllegalArgumentException invalid) {
                return AgentResponse.error(invalid.getMessage(), "INVALID_MODEL");
            }
            //全局模型：额度前置校验（软限额，超限文案含充值引导）+ 用量计量
            if (resolvedLlm != null && resolvedLlm.globalKey != null) {
                String quotaError = checkGlobalQuota(username, resolvedLlm.globalKey);
                if (quotaError != null) {
                    return AgentResponse.error(quotaError, "GLOBAL_QUOTA_EXCEEDED");
                }
            }
            com.DocSystem.agent.llm.LLMUsageMeter.Totals meter =
                    (resolvedLlm != null && resolvedLlm.globalKey != null)
                            ? com.DocSystem.agent.llm.LLMUsageMeter.begin() : null;
            AgentResponse resp;
            try {
                resp = runCommand(command, username, jsessionid, resolvedLlm);
            } finally {
                settleGlobalUsage(meter, username, resolvedLlm);
            }
            // T5.2a 会话历史持久化（/execute 路径）
            if (conversationHistoryService != null) {
                conversationHistoryService.saveExchange(
                        historySessionId, command, resp.getMessage());
            }
            return resp;
        } finally {
            MDC.remove("requestId");
            MDC.remove("sessionId");
            MDC.remove("userId");
        }
    }

    /**
     * 执行核心逻辑（认证之后）。username/jsessionid 必须在请求线程内解析好，
     * 以便 SSE 等后台线程也能安全调用（不依赖已回收的 request）。
     *
     * <p><b>LEGACY-FALLBACK（R3-4）</b>：本方法是走 {@code MainAgent.process()}（旧编排）
     * 的入口，只在 ToolUseLoop 失败/关闭时被调用（见 SSE 分支与 /agent/execute）。
     * 主路径是 {@code runToolLoopWithSse}/{@code runToolUseLoopStreaming}。
     */
    private AgentResponse runCommand(String command, String username, String jsessionid) {
        return runCommand(command, username, jsessionid, null);
    }

    /**
     * 执行核心逻辑（带模型选择）。
     * @param resolvedLlm 用户选定的模型配置，null=使用系统默认
     */
    private AgentResponse runCommand(String command, String username, String jsessionid,
                                      com.DocSystem.agent.llm.ResolvedLlmConfig resolvedLlm) {
        try {
            log.info("Authenticated as: {}", username);

            // Set MDC context for structured logging
            MDC.put("sessionId", jsessionid);
            MDC.put("userId", username);

            // Build session info for MainAgent (jsessionid 作为有效 sessionId)
            SessionInfo info = new SessionInfo(username, jsessionid, jsessionid);

            // Get context
            AgentContext context = getContext(username, jsessionid);

            // Execute via MainAgent (传入 per-jsessionid client + resolvedLlm)
            log.info("Calling mainAgent.process...");
            DocSysClient execClient = getSessionClient(jsessionid);
            long execStart = System.currentTimeMillis();
            AgentResponse response = mainAgent.process(command, context, info, execClient, resolvedLlm);
            long duration = System.currentTimeMillis() - execStart;
            // Extract intent from command for metrics
            String intent = extractIntent(command);
            agentMetrics.recordExecution(intent, duration, response.isSuccess());
            sessionService.touch(jsessionid);
            log.info("MainAgent response: success={}, message={}", response.isSuccess(), response.getMessage());
            return response;

        } catch (Exception e) {
            log.error("Execution failed", e);
            return AgentResponse.error("Execution failed: " + e.getMessage());
        }
    }

    /**
     * 在 SSE 路径运行 ToolUseLoop（写操作确认事件经 emitter 推送前端）。
     *
     * @return 成功 → AgentResponse；失败/异常 → null（调用方回退旧路径）
     */
    private AgentResponse runToolLoopWithSse(String command, String username, String jsessionid,
                                              String sessionId,
                                              com.DocSystem.agent.llm.ResolvedLlmConfig resolvedLlm,
                                              SseEmitter emitter) {
        try {
            AgentContext context = getContext(username, jsessionid);
            DocSysClient execClient = getSessionClient(jsessionid);
            SessionInfo info = new SessionInfo(username, jsessionid, jsessionid);
            // P2：附件工具按「对话会话 id」找临时附件（与 /agent/attachment 上传路径一致）
            info.agentSessionId = sessionId;
            info.attachments = currentAttachments.get();

            // SSE 确认推送器：写工具需要确认时推 confirm 事件给前端
            com.DocSystem.agent.tool.ConfirmEventSink sink = (toolName, token, msg) -> {
                try {
                    emitter.send(SseEmitter.event()
                        .data("{\"type\":\"confirm\",\"confirmToken\":\"" + token +
                              "\",\"operation\":\"" + toolName +
                              "\",\"message\":" + escapeJson(msg) + "}", MediaType.TEXT_PLAIN));
                    log.info("SSE confirm pushed: tool={}, confirmToken={}", toolName,
                            com.DocSystem.agent.tool.AuditWriteConfirmGate.maskToken(token));
                } catch (Exception e) {
                    log.warn("SSE confirm push failed for tool '{}': {}", toolName, e.getMessage());
                }
            };

            return mainAgent.runToolUseLoop(command, context, execClient, resolvedLlm, info, sink, sessionId);
        } catch (Exception e) {
            log.error("runToolLoopWithSse failed", e);
            return null;
        }
    }

    /** 流式工具推理的产物：响应 + 全程累积的 reasoning（T7.3 持久化用）+ 过程时间线 JSON（S2 持久化用） */
    private static class StreamingLoopOutcome {
        final AgentResponse response;
        final String reasoning;
        final String processStepsJson;
        final com.alibaba.fastjson.JSONArray reviewEvidence;
        StreamingLoopOutcome(AgentResponse response, String reasoning, String processStepsJson, com.alibaba.fastjson.JSONArray reviewEvidence) {
            this.response = response;
            this.reasoning = reasoning != null ? reasoning : "";
            this.processStepsJson = processStepsJson;
            this.reviewEvidence = reviewEvidence;
        }
    }

    /**
     * S2：流式过程时间线累积器 —— 与前端 processSteps 完全同构（reasoning 分段 / 中间文本 / 工具步），
     * 序列化为 {@code {"v":1,"steps":[...]}} 落 role='process' 行，回放时前端按序重建交错展示。
     * 语义与前端时间线一致：正文只在 onToolCall 时收步（剥 <tool_call> XML）；循环结束时尾随正文不收步
     * （那是最终回答，已由 assistant 行落库，避免回放重复）；onRetry 全清。
     */
    private static final class ProcessTimeline {
        private static final java.util.regex.Pattern TOOL_CALL_XML =
                java.util.regex.Pattern.compile("<tool_call>[\\s\\S]*?</tool_call>",
                        java.util.regex.Pattern.CASE_INSENSITIVE);
        private final java.util.List<com.alibaba.fastjson.JSONObject> steps = new java.util.ArrayList<>();
        private final StringBuilder reasonBuf = new StringBuilder();
        private final StringBuilder textBuf = new StringBuilder();

        void onReasoning(String chunk) {
            if (chunk != null && !chunk.isEmpty()) {
                reasonBuf.append(chunk);
            }
        }

        void onText(String chunk) {
            if (chunk == null || chunk.isEmpty()) {
                return;
            }
            flushReasoning();
            textBuf.append(chunk);
        }

        void onToolCall(String name, String argsJson) {
            flushReasoning();
            flushText();
            com.alibaba.fastjson.JSONObject tc = new com.alibaba.fastjson.JSONObject();
            tc.put("name", name != null ? name : "");
            tc.put("args", argsJson != null ? truncateForCard(argsJson, 4000) : null);
            tc.put("status", "running");
            tc.put("summary", "");
            tc.put("error", "");
            com.alibaba.fastjson.JSONObject step = new com.alibaba.fastjson.JSONObject();
            step.put("kind", "tool");
            step.put("tc", tc);
            steps.add(step);
        }

        /** 回填最后一个同名 running 工具步（与前端 tool_result 回填规则一致） */
        void onToolResult(String name, boolean success, String summary, String error, String approval, boolean steered) {
            for (int i = steps.size() - 1; i >= 0; i--) {
                if (!"tool".equals(steps.get(i).getString("kind"))) {
                    continue;
                }
                com.alibaba.fastjson.JSONObject tc = steps.get(i).getJSONObject("tc");
                if (tc != null && "running".equals(tc.getString("status"))
                        && java.util.Objects.equals(tc.getString("name"), name)) {
                    tc.put("status", steered ? "not_executed" : (success ? "success" : "failed"));
                    tc.put("summary", summary != null ? summary : "");
                    tc.put("error", error != null ? error : "");
                    tc.put("approval", approval != null ? approval : "");
                    return;
                }
            }
        }

        void onRetry() {
            steps.clear();
            reasonBuf.setLength(0);
            textBuf.setLength(0);
        }

        /** 循环结束：收尾最后一段 reasoning（展示用）；尾随正文丢弃（= 最终回答，assistant 行已有） */
        String finish() {
            flushReasoning();
            textBuf.setLength(0);
            if (steps.isEmpty()) {
                return null;
            }
            com.alibaba.fastjson.JSONObject wrapper = new com.alibaba.fastjson.JSONObject();
            wrapper.put("v", 1);
            wrapper.put("steps", steps);
            return wrapper.toJSONString();
        }

        private void flushReasoning() {
            if (reasonBuf.length() > 0) {
                com.alibaba.fastjson.JSONObject step = new com.alibaba.fastjson.JSONObject();
                step.put("kind", "reasoning");
                step.put("text", reasonBuf.toString());
                steps.add(step);
                reasonBuf.setLength(0);
            }
        }

        private void flushText() {
            if (textBuf.length() > 0) {
                String stripped = TOOL_CALL_XML.matcher(textBuf.toString()).replaceAll("");
                if (!stripped.trim().isEmpty()) {
                    com.alibaba.fastjson.JSONObject step = new com.alibaba.fastjson.JSONObject();
                    step.put("kind", "text");
                    step.put("text", stripped);
                    steps.add(step);
                }
                textBuf.setLength(0);
            }
        }
    }

    /** SSE 安全推送（吞异常，避免流中断） */
    private void sendSse(SseEmitter emitter, String json) {
        com.DocSystem.agent.run.AgentRunService.Run run = currentRun.get();
        if (run != null) {
            JSONObject event = JSON.parseObject(json);
            event.put("runId", run.id);
            if ("done".equals(event.getString("type")) || "cancelled".equals(event.getString("type"))) {
                event.put("inputs", agentRunService.inputs(run));
            }
            agentRunService.event(run, event);
            json = JSON.toJSONString(event, com.alibaba.fastjson.serializer.SerializerFeature.WriteMapNullValue);
        }
        try {
            emitter.send(SseEmitter.event().data(json, MediaType.TEXT_PLAIN));
        } catch (Exception e) {
            log.warn("SSE send failed: {}", e.getMessage());
        }
    }

    /** 截断工具卡片展示文本（结果摘要过长时） */
    private static String truncateForCard(String s, int maxLen) {
        if (s == null) return "";
        if (s.length() <= maxLen) return s;
        return s.substring(0, maxLen) + "…";
    }

    /**
     * 在 SSE 路径流式运行 ToolUseLoop（T7.1.3/T7.1.4）：
     * 推理过程实时推送（reasoning/text/tool_call/tool_result/retry），
     * 写操作确认事件（{@code type=confirm}）保持；全程累积 reasoning 供持久化。
     *
     * @return 产物（response + reasoning）；失败/异常 → null（调用方回退旧路径）
     */
    private StreamingLoopOutcome runToolLoopStreamingWithSse(String command, String username, String jsessionid,
                                                             String sessionId,
                                                             com.DocSystem.agent.llm.ResolvedLlmConfig resolvedLlm,
                                                             SseEmitter emitter) {
        try {
            AgentContext context = getContext(username, jsessionid);
            context.getAttributes().put("resolvedLlm", resolvedLlm);
            DocSysClient execClient = getSessionClient(jsessionid);
            SessionInfo info = new SessionInfo(username, jsessionid, jsessionid);
            // P2：附件工具按「对话会话 id」找临时附件（context.getSessionId() 是 jsessionid，会看不到刚上传的附件）
            info.agentSessionId = sessionId;
            info.attachments = currentAttachments.get();
            info.noticeSink = notice -> sendSse(emitter, "{\"type\":\"notice\",\"message\":" + escapeJson(notice) + "}");
            info.eventSink = event -> sendSse(emitter, event.toJSONString());
            info.user = currentRunUser.get();
            info.contextPath = currentContextPath.get();

            final StringBuilder reasoningAccum = new StringBuilder();
            final ProcessTimeline processTimeline = new ProcessTimeline();
            final com.alibaba.fastjson.JSONArray reviewEvidence = new com.alibaba.fastjson.JSONArray();

            // SSE 确认推送器：写工具需要确认时推 confirm 事件给前端
            // P2：带 args 的重载附带「作用域授权」所需的结构化信息（vid/path/风险），
            // 前端据此在"自动"档给出"该工具/该目录/该仓库 + 批准并记住"
            com.DocSystem.agent.tool.ConfirmEventSink sink = new com.DocSystem.agent.tool.ConfirmEventSink() {
                @Override
                public void onConfirmRequired(String toolName, String token, String msg) {
                    sendConfirm(toolName, token, msg, null);
                }

                @Override
                public void onConfirmRequired(String toolName, String token, String msg,
                                              com.alibaba.fastjson.JSONObject args) {
                    sendConfirm(toolName, token, msg, args);
                }

                private void sendConfirm(String toolName, String token, String msg,
                                         com.alibaba.fastjson.JSONObject args) {
                    String sid = null;
                    Integer vid = null;
                    String path = null, name = null;
                    if (args != null) {
                        sid = args.getString("sessionId");
                        vid = args.getInteger("vid");
                        path = args.getString("path");
                        name = args.getString("name");
                    }
                    // P2：风险类别取自本次判定痕迹（PermissionTrace 在 ToolRegistry 判定时写入）。
                    // ⚠️ 不能用 ToolRegistry.getInstance().find() 反查——注册表是**每请求构建**的，
                    // 单例里没有这些工具，反查得到 null 会一律按 fail-safe 判成 absolute（E2E 暴露）。
                    String risk = riskFromTrace(com.DocSystem.agent.permission.PermissionTrace.last());
                    boolean outsideSelection = args != null && args.getBooleanValue(
                            com.DocSystem.agent.office.OfficeTaskScope.OUTSIDE_SELECTION_CONFIRMATION);
                    if (outsideSelection) risk = "absolute";
                    // scopes 与前端 buildConfirmScopes 一致（2026-10-10 D9 起 dir/repo 都按工具授权，
                    // 另给"该目录内所有写操作"= dirAll）；前端目前自己算选项，这里只为契约完整。
                    // dirs：调用涉及的**目录类参数**——移动/复制用 srcPath/dstPath，其余写工具用 path。
                    // 前端据此给出"本目录内不再询问"（单靠 path 会让 move_doc/copy_doc 没有目录选项，
                    // 且 PermissionRule 也匹配不到它们的目录授权）。
                    StringBuilder sb = new StringBuilder();
                    sb.append("{\"type\":\"confirm\",\"confirmToken\":\"").append(token)
                      .append("\",\"operation\":\"").append(toolName)
                      .append("\",\"message\":").append(escapeJson(msg))
                      .append(",\"sessionId\":").append(escapeJson(sessionId))
                      .append(",\"scopes\":").append(outsideSelection ? "[]" : "[\"file\",\"tool\",\"dir\",\"dirAll\",\"repo\"]")
                      .append(",\"absoluteConfirmation\":").append(outsideSelection ? "true" : "false")
                      .append(",\"risk\":").append(escapeJson(risk))
                      .append(",\"vid\":").append(vid == null ? "null" : String.valueOf(vid))
                      .append(",\"path\":").append(escapeJson(path))
                      .append(",\"name\":").append(escapeJson(name))
                      .append(",\"dirs\":").append(dirArrayJson(args))
                      .append("}");
                    sendSse(emitter, sb.toString());
                    log.info("SSE confirm pushed: tool={}, confirmToken={}, vid={}, path={}, risk={}",
                            toolName, com.DocSystem.agent.tool.AuditWriteConfirmGate.maskToken(token),
                            vid, path, risk);
                }
            };

            // 流式事件推送器：reasoning/text/tool_call/tool_result/retry
            com.DocSystem.agent.orchestrator.ToolUseLoop.StreamSink streamSink =
                    new com.DocSystem.agent.orchestrator.ToolUseLoop.StreamSink() {
                        @Override
                        public void onReasoning(String chunk) {
                            reasoningAccum.append(chunk);
                            processTimeline.onReasoning(chunk);
                            sendSse(emitter, "{\"type\":\"reasoning\",\"content\":" + escapeJson(chunk) + "}");
                        }
                        @Override
                        public void onText(String chunk) {
                            processTimeline.onText(chunk);
                            sendSse(emitter, "{\"type\":\"text\",\"content\":" + escapeJson(chunk) + "}");
                        }
                        @Override
                        public void onToolCall(com.DocSystem.agent.tool.ToolCall call) {
                            String args = call.arguments != null ? call.arguments.toJSONString() : "{}";
                            processTimeline.onToolCall(call.name, args);
                            sendSse(emitter, "{\"type\":\"tool_call\",\"name\":" + escapeJson(call.name) +
                                    ",\"arguments\":" + args + "}");
                        }
                        @Override
                        public void onToolResult(com.DocSystem.agent.tool.ToolCall call,
                                                 com.DocSystem.agent.tool.ToolResult result) {
                            if (!(result.data instanceof JSONObject) || !((JSONObject) result.data).getBooleanValue("steered")) {
                                reviewEvidence.add(com.DocSystem.agent.run.TaskCompletionReview.evidence(call, result));
                            }
                            String summary = truncateForCard(
                                    result.success
                                            ? (result.summary != null ? result.summary : "")
                                            : (result.error != null ? result.error : "执行失败"),
                                    300);
                            String err = result.success ? null
                                    : (result.error != null ? truncateForCard(result.error, 200) : "执行失败");
                            String approval = com.DocSystem.agent.permission.PermissionTrace.approvalLabel(
                                    com.DocSystem.agent.permission.PermissionTrace.last());
                            processTimeline.onToolResult(call.name, result.success, summary, err, approval,
                                    result.data instanceof JSONObject && ((JSONObject) result.data).getBooleanValue("steered"));
                            sendSse(emitter, "{\"type\":\"tool_result\",\"name\":" + escapeJson(call.name) +
                                    ",\"success\":" + result.success +
                                    ",\"rejectedByUser\":" + result.rejectedByUser +
                                    ",\"summary\":" + escapeJson(summary) +
                                    ",\"approval\":" + escapeJson(approval) +
                                    ",\"data\":" + JSON.toJSONString(result.data, com.alibaba.fastjson.serializer.SerializerFeature.WriteMapNullValue) +
                                    ",\"verification\":" + JSON.toJSONString(result.verification, com.alibaba.fastjson.serializer.SerializerFeature.WriteMapNullValue) +
                                    ",\"error\":" + (err != null ? escapeJson(err) : "null") + "}");
                        }
                        @Override
                        public void onRetry() {
                            processTimeline.onRetry();
                            sendSse(emitter, "{\"type\":\"retry\"}");
                        }
                        @Override
                        public void onNotice(String message) {
                            sendSse(emitter, "{\"type\":\"notice\",\"message\":" + escapeJson(message) + "}");
                        }
                        @Override
                        public void onReady() {
                            sendSse(emitter, "{\"type\":\"ready\",\"steerable\":true}");
                        }
                        @Override
                        public void onSteering(com.alibaba.fastjson.JSONArray inputs) {
                            processTimeline.flushReasoning();
                            processTimeline.flushText();
                            sendSse(emitter, "{\"type\":\"steering\",\"inputs\":" + inputs.toJSONString() + "}");
                        }
                    };

            AgentResponse resp = mainAgent.runToolUseLoopStreaming(
                    command, context, execClient, resolvedLlm, info, sink, sessionId, streamSink);
            return new StreamingLoopOutcome(resp, reasoningAccum.toString(), processTimeline.finish(), reviewEvidence);
        } catch (Exception e) {
            com.DocSystem.agent.run.RunCancellation.checkCurrent();
            log.error("runToolLoopStreamingWithSse failed", e);
            return null;
        }
    }

    /**
     * Smart execute request DTO - 支持 CLI 优先 + 可视化备选
     */
    public static class ExecuteSmartRequest {
        private String command;
        private String mode = "auto";  // cli/visual/auto
        private String sessionId;
        private boolean visualFallback = false;
        private String jsessionid;
        private String cookie;

        public ExecuteSmartRequest() {}

        public String getCommand() { return command; }
        public void setCommand(String command) { this.command = command; }

        public String getMode() { return mode; }
        public void setMode(String mode) { this.mode = mode; }

        public String getSessionId() { return sessionId; }
        public void setSessionId(String sessionId) { this.sessionId = sessionId; }

        public boolean isVisualFallback() { return visualFallback; }
        public void setVisualFallback(boolean visualFallback) { this.visualFallback = visualFallback; }

        public String getJsessionid() { return jsessionid; }
        public void setJsessionid(String jsessionid) { this.jsessionid = jsessionid; }

        public String getCookie() { return cookie; }
        public void setCookie(String cookie) { this.cookie = cookie; }
    }

    /**
     * Get current logged-in user info from the shared DocSystem session.
     */
    @GetMapping("/session")
    public AgentResponse getSession(HttpServletRequest request) {
        User user = currentUser(request);
        if (user == null) {
            return AgentResponse.error("NOT_LOGGED_IN");
        }
        Map<String, Object> data = new HashMap<>();
        data.put("userId", user.getId());
        data.put("username", user.getName());
        data.put("realName", user.getRealName());
        data.put("sessionId", request.getSession().getId());
        return AgentResponse.ok(data);
    }

    // ==================== 会话历史持久化（T5.2a：续接入口） ====================

    /**
     * 列出当前用户的会话（按最近活跃倒序，含标题/消息数）。
     * GET /agent/sessions
     */
    @GetMapping("/sessions")
    public AgentResponse listSessions(HttpServletRequest request) {
        User user = currentUser(request);
        if (user == null) {
            return AgentResponse.error("NOT_LOGGED_IN");
        }
        String username = user.getName();
        List<Map<String, Object>> result = new ArrayList<>();
        java.util.List<com.DocSystem.agent.session.SessionEntity> sessions =
                sessionService.listByUsername(username);
        if (sessions != null) {
            for (com.DocSystem.agent.session.SessionEntity s : sessions) {
                Map<String, Object> item = new HashMap<>();
                item.put("sessionId", s.getSessionId());
                String title = com.DocSystem.agent.session.SessionService.titleFromMetadata(s.getMetadata());
                item.put("title", title != null ? title : "新会话");
                item.put("lastActive", s.getLastActive() != null ? s.getLastActive().toString() : null);
                item.put("document", com.DocSystem.agent.session.SessionService.metaValueOf(s.getMetadata(), "document"));
                item.put("messageCount", conversationHistoryService != null
                        ? conversationHistoryService.countBySessionId(s.getSessionId()) : 0);
                result.add(item);
            }
        }
        // 按 lastActive 倒序
        result.sort((a, b) -> {
            String ta = (String) a.get("lastActive");
            String tb = (String) b.get("lastActive");
            if (ta == null) return 1;
            if (tb == null) return -1;
            return tb.compareTo(ta);
        });
        return AgentResponse.ok(result);
    }

    /**
     * 创建新会话。
     * POST /agent/sessions   body: { "title": "..." }
     * @return { "sessionId": "..." }
     */
    @PostMapping("/sessions")
    public AgentResponse createSession(@RequestBody(required = false) Map<String, String> body,
                                        HttpServletRequest request) {
        User user = currentUser(request);
        if (user == null) {
            return AgentResponse.error("NOT_LOGGED_IN");
        }
        String sessionId = java.util.UUID.randomUUID().toString();
        String title = body != null ? body.get("title") : null;
        com.DocSystem.agent.session.SessionEntity session =
                sessionService.createSession(sessionId, user.getName(), title);
        // A session opened from a document's panel belongs to that document ("vid:folder/name").
        String document = body != null ? body.get("document") : null;
        if (document != null && document.matches("[1-9][0-9]{0,9}:[^\\u0000-\\u001f]{1,1024}")) {
            sessionService.putMetaJson(sessionId, "document", document);
        }
        Map<String, Object> data = new HashMap<>();
        data.put("sessionId", session.getSessionId());
        data.put("document", document);
        data.put("title", title != null ? title : "新会话");
        return AgentResponse.ok(data);
    }

    /**
     * 取会话历史消息（seq 升序）。
     * GET /agent/sessions/{sessionId}/messages
     */
    @GetMapping("/sessions/{sessionId}/messages")
    public AgentResponse getSessionMessages(@PathVariable("sessionId") String sessionId,
                                             HttpServletRequest request) {
        AgentResponse accessError = sessionAccessError(sessionId, request);
        if (accessError != null) return accessError;
        User user = currentUser(request);
        if (user == null) {
            return AgentResponse.error("NOT_LOGGED_IN");
        }
        if (conversationHistoryService == null) {
            return AgentResponse.error("ConversationHistoryService not available");
        }
        List<Map<String, Object>> messages = new ArrayList<>();
        String historyRunId = null;
        JSONArray historyOfficeChanges = null;
        String historyStatus = null;
        Map<String, Object> historyRequest = null;
        for (com.DocSystem.agent.session.SessionMessageEntity m :
                conversationHistoryService.getHistory(sessionId)) {
            Map<String, Object> item = new HashMap<>();
            item.put("role", m.getRole());
            String content = m.getContent();
            if ("user".equals(m.getRole())) {
                historyRunId = null;
                if (historyRequest == null) historyRequest = item;
            }
            if ("process".equals(m.getRole())) {
                historyRunId = null;
                historyOfficeChanges = null;
                historyStatus = null;
                try {
                    JSONObject process = JSON.parseObject(content);
                    if (process != null) {
                        historyRunId = process.getString("runId");
                        historyOfficeChanges = process.getJSONArray("officeChanges");
                        historyStatus = process.getString("runStatus");
                        if (historyRequest != null && process.get("officeSelections") instanceof JSONArray)
                            historyRequest.put("officeSelections", process.get("officeSelections"));
                    }
                } catch (RuntimeException ignored) {
                    // Legacy malformed process rows have no reliable run identity.
                }
            }
            if ("assistant".equals(m.getRole())) {
                if (historyRunId != null) item.put("runId", historyRunId);
                if (historyOfficeChanges != null) item.put("officeChanges", historyOfficeChanges);
                if (historyStatus != null) item.put("runStatus", historyStatus);
                historyRunId = null;
                historyOfficeChanges = null;
                historyStatus = null;
                historyRequest = null;
            }
            // P1：关注对象/操作以注入块形式存在用户消息里，读取时反解回结构化字段 + 剥离原文，
            // 这样刷新/换设备后历史仍是「用户原文 + 对象 chips」，且不新增表字段。
            if ("user".equals(m.getRole())
                    && com.DocSystem.agent.focus.AgentFocusSupport.hasInjectedBlock(content)) {
                List<com.DocSystem.agent.focus.AgentFocusSupport.FocusItem> focus =
                        com.DocSystem.agent.focus.AgentFocusSupport.parseInjectedBlock(content);
                if (!focus.isEmpty()) {
                    item.put("focus", focus);
                }
                String op = com.DocSystem.agent.focus.AgentFocusSupport.parseInjectedOperation(content);
                if (op != null) {
                    Map<String, Object> opInfo = new HashMap<String, Object>();
                    opInfo.put("id", op);
                    opInfo.put("label", AgentFocusSupport.operationShortLabel(op));
                    item.put("operation", opInfo);
                }
                content = com.DocSystem.agent.focus.AgentFocusSupport.stripInjectedBlock(content);
            }
            item.put("content", content);
            item.put("seq", m.getSeq());
            item.put("createdAt", m.getCreatedAt() != null ? m.getCreatedAt().toString() : null);
            messages.add(item);
        }
        return AgentResponse.ok(messages);
    }

    /**
     * 删除会话及其消息。
     * DELETE /agent/sessions/{sessionId}
     */
    @DeleteMapping("/sessions/{sessionId}")
    public AgentResponse deleteSession(@PathVariable("sessionId") String sessionId,
                                        HttpServletRequest request) {
        AgentResponse accessError = sessionAccessError(sessionId, request);
        if (accessError != null) return accessError;
        if (agentRunService != null && agentRunService.hasActive(sessionId)) {
            return AgentResponse.error("请先停止该会话的任务，再删除会话", "RUN_ACTIVE");
        }
        User user = currentUser(request);
        if (user == null) {
            return AgentResponse.error("NOT_LOGGED_IN");
        }
        if (conversationHistoryService == null) {
            return AgentResponse.error("ConversationHistoryService not available");
        }
        if (browserService != null) {
            browserService.cancel(user.getName(), sessionId);
            try { browserService.purgeArtifacts(user.getName(), sessionId); }
            catch (java.io.IOException failure) { return AgentResponse.error("截图清理失败，未删除会话，请重试"); }
        }
        if (officeCoEditService != null) {
            officeCoEditService.cancel(user.getName(), sessionId);
            try { officeCoEditService.purgeArtifacts(user.getName(), sessionId); }
            catch (java.io.IOException failure) { return AgentResponse.error("Office 截图清理失败，未删除会话，请重试"); }
        }
        conversationHistoryService.deleteSession(sessionId);
        // P2：会话删除时同步清空该会话的附件临时目录（临时文件不该残留到 7 天 sweep；删失败不影响会话删除结果）
        purgeSessionAttachments(user.getName(), sessionId);
        return AgentResponse.ok("会话已删除");
    }

    @GetMapping("/sessions/{sessionId}/run")
    public AgentResponse getRun(@PathVariable("sessionId") String sessionId, HttpServletRequest request) {
        AgentResponse accessError = sessionAccessError(sessionId, request);
        if (accessError != null) return accessError;
        return AgentResponse.ok((Object) agentRunService.snapshot(sessionId, currentUser(request).getName()));
    }

    @PostMapping("/sessions/{sessionId}/run/cancel")
    public AgentResponse cancelRun(@PathVariable("sessionId") String sessionId,
            @RequestBody Map<String, String> body, HttpServletRequest request) {
        AgentResponse accessError = sessionAccessError(sessionId, request);
        if (accessError != null) return accessError;
        try {
            JSONObject cancelled = agentRunService.cancel(sessionId, currentUser(request).getName(), body.get("runId"));
            if (browserService != null) browserService.cancel(currentUser(request).getName(), sessionId);
            if (officeCoEditService != null) officeCoEditService.cancel(currentUser(request).getName(), sessionId);
            return AgentResponse.ok(cancelled);
        } catch (IllegalArgumentException changed) {
            return AgentResponse.error(changed.getMessage(), "RUN_CHANGED");
        }
    }

    @PostMapping("/sessions/{sessionId}/run/input")
    public AgentResponse submitRunInput(@PathVariable("sessionId") String sessionId,
            @RequestBody Map<String, String> body, HttpServletRequest request) {
        AgentResponse accessError = sessionAccessError(sessionId, request);
        if (accessError != null) return accessError;
        if (!toolLoopEnabled) return AgentResponse.error("当前执行模式不支持运行中追加消息", "INPUT_UNAVAILABLE");
        if (body == null) return AgentResponse.error("缺少消息", "INVALID_INPUT");
        try {
            return AgentResponse.ok((Object) agentRunService.submitInput(sessionId, currentUser(request).getName(),
                    body.get("runId"), body.get("inputId"), body.get("mode"), body.get("text")));
        } catch (IllegalArgumentException invalid) {
            return AgentResponse.error(invalid.getMessage(), "RUN_INPUT_INVALID");
        } catch (IllegalStateException unavailable) {
            return AgentResponse.error(unavailable.getMessage(), "INPUT_UNAVAILABLE");
        }
    }

    @GetMapping("/sessions/{sessionId}/office/undo")
    public AgentResponse officeUndoRounds(@PathVariable("sessionId") String sessionId, HttpServletRequest request) {
        AgentResponse denied = sessionAccessError(sessionId, request);
        if (denied != null) return denied;
        try { return AgentResponse.ok(officeCoEditService.undoRounds(currentUser(request).getName(), sessionId)); }
        catch (Exception failure) { return AgentResponse.error("无法读取本轮撤销状态"); }
    }

    @PostMapping("/sessions/{sessionId}/office/undo/{runId}")
    public AgentResponse undoOfficeRound(@PathVariable("sessionId") String sessionId,
            @PathVariable("runId") String runId, @RequestParam(value = "force", defaultValue = "false") boolean force,
            HttpServletRequest request, HttpServletResponse response) {
        AgentResponse denied = sessionAccessError(sessionId, request);
        if (denied != null) return denied;
        String username = currentUser(request).getName();
        try {
            return agentRunService.whileIdle(sessionId, username, () -> {
                try {
                    JSONObject round = officeCoEditService.roundToRestore(username, sessionId, runId);
                    if (round == null) return AgentResponse.error("本轮没有可恢复的 Office 文件", "UNDO_NOT_FOUND");
                    if ("undone".equals(round.getString("status"))) {
                        return AgentResponse.error("本轮文件已恢复", "ALREADY_RESTORED");
                    }
                    if (!"ready".equals(round.getString("status"))) {
                        return AgentResponse.error("本轮文件版本未确认，请先核对文档", "UNDO_UNKNOWN");
                    }
                    JSONObject envelope = officeCoEditService.undoRound(username, sessionId, runId, force,
                            getSessionClient(request.getSession().getId()));
                    AgentResponse result = envelope.getBooleanValue("success")
                            ? AgentResponse.ok(envelope.getJSONObject("data"))
                            : AgentResponse.error(envelope.getString("message"), envelope.getString("code"));
                    JSONObject envelopeData = envelope.getJSONObject("data");
                    if (envelopeData != null) result = result.withData(envelopeData);
                    if (result.isSuccess()) {
                        officeCoEditService.markRoundRestored(sessionId, runId, "undone");
                        agentRunService.markOfficeRoundUndone(sessionId, username, runId);
                    } else if ("RESTORE_NOT_VERIFIED".equals(result.getErrorCode())) {
                        officeCoEditService.markRoundRestored(sessionId, runId, "unknown");
                    }
                    if (auditLogService != null) {
                        Map<String, String> params = new HashMap<>();
                        params.put("runId", runId); params.put("force", Boolean.toString(force));
                        try {
                            auditLogService.record(username, sessionId, "office_undo", params, request.getRemoteAddr(), runId,
                                    result.isSuccess(), result.getMessage());
                        } catch (RuntimeException failure) {
                            log.warn("Could not record Office restore audit", failure);
                        }
                    }
                    return result;
                } catch (Exception failure) {
                    log.warn("Office round restore did not complete", failure);
                    return AgentResponse.error("恢复未取得完整回执，请先核对文档", "RESTORE_NOT_VERIFIED");
                }
            });
        } catch (IllegalStateException busy) { return AgentResponse.error(busy.getMessage(), "RUN_ACTIVE"); }
    }

    @GetMapping("/office/artifacts/{chatSessionId}/{artifactId}")
    public void officeArtifact(@PathVariable("chatSessionId") String chatSessionId,
            @PathVariable("artifactId") String artifactId,
            HttpServletRequest request, HttpServletResponse response) throws java.io.IOException {
        response.setHeader("Cache-Control", "private, no-store");
        response.setHeader("X-Content-Type-Options", "nosniff");
        User user = currentUser(request);
        if (user == null) { response.sendError(401); return; }
        if (sessionAccessError(chatSessionId, request) != null) { response.sendError(403); return; }
        if (officeCoEditService == null || !artifactId.matches("[A-Za-z0-9_-]+")) { response.sendError(404); return; }
        try {
            byte[] png = officeCoEditService.readArtifact(user.getName(), chatSessionId, artifactId);
            response.setContentType("image/png");
            response.setContentLength(png.length);
            response.setHeader("Content-Disposition", "inline; filename=\"office-" + artifactId + ".png\"");
            response.getOutputStream().write(png);
        } catch (SecurityException denied) {
            response.sendError(403);
        } catch (java.io.FileNotFoundException missing) {
            response.sendError(404);
        }
    }

    /**
     * P2：清空某用户某会话的附件临时目录（best-effort）。
     * 注意：只删当前用户自己的目录（会话 id 虽然是 UUID，但不以“能删他人文件”为前提）。
     */
    private void purgeSessionAttachments(String userId, String sessionId) {
        try {
            java.io.File dir = com.DocSystem.agent.attachment.AgentAttachmentSupport.sessionDir(
                    userId, attachSessionKey(sessionId), false);
            if (!dir.isDirectory()) {
                return;
            }
            int files = com.DocSystem.agent.attachment.AgentAttachmentSupport.listItems(dir).size();
            boolean ok = com.DocSystem.agent.attachment.AgentAttachmentSupport.deleteRecursively(dir);
            log.info("session deleted: attachments purged, user={}, session={}, files={}, ok={}",
                    userId, sessionId, files, ok);
        } catch (Exception e) {
            log.warn("purge session attachments failed: user={}, session={}, err={}",
                    userId, sessionId, e.getMessage());
        }
    }

    // ==================== LLM 模型列表 / 用户自定义模型 CRUD ====================

    // ==================== T8.6 管理员提示词配置 ====================

    /** 提示词配置请求体（override/suffix 均可空 → 清空对应项） */
    public static class SystemPromptConfigRequest {
        private String override;
        private String suffix;
        public String getOverride() { return override; }
        public void setOverride(String override) { this.override = override; }
        public String getSuffix() { return suffix; }
        public void setSuffix(String suffix) { this.suffix = suffix; }
    }

    /** 当前登录用户是否系统管理员（DocSystem 惯例：type >= 1 为管理员） */
    private boolean isSystemAdmin(User user) {
        return user != null && user.getType() != null && user.getType() >= 1;
    }

    /**
     * 读取提示词配置（管理员）：override（整体覆盖）+ suffix（附加）+ 默认 prompt 预览。
     */
    @GetMapping("/config/system-prompt")
    public AgentResponse getSystemPromptConfig(HttpServletRequest servletRequest) {
        User user = currentUser(servletRequest);
        if (user == null) {
            return AgentResponse.error("NOT_LOGGED_IN");
        }
        if (!isSystemAdmin(user)) {
            return AgentResponse.error("仅管理员可查看提示词配置");
        }
        if (agentConfigService == null) {
            return AgentResponse.error("提示词配置服务不可用");
        }
        try {
            java.util.Map<String, Object> data = new java.util.HashMap<>();
            String override = agentConfigService.getGlobal(
                    com.DocSystem.agent.config.AgentConfigService.KEY_SYSTEM_PROMPT_OVERRIDE);
            String suffix = agentConfigService.getGlobal(
                    com.DocSystem.agent.config.AgentConfigService.KEY_SYSTEM_PROMPT_SUFFIX);
            data.put("override", override != null ? override : "");
            data.put("suffix", suffix != null ? suffix : "");
            // 默认 prompt 预览（当前管理员可见工具）
            try {
                DocSysClient client = getSessionClient(servletRequest.getSession().getId());
                com.DocSystem.agent.tool.ToolRegistry reg =
                        com.DocSystem.agent.tool.DocSysToolFactory.createFullRegistry(client);
                data.put("defaultPrompt", com.DocSystem.agent.tool.ToolPromptBuilder
                        .buildSystemPrompt(reg.listForUser(true)));
            } catch (Exception e) {
                data.put("defaultPrompt", "（预览生成失败: " + e.getMessage() + "）");
            }
            return AgentResponse.ok("Success").withData(data);
        } catch (Exception e) {
            log.error("getSystemPromptConfig failed", e);
            return AgentResponse.error("读取提示词配置失败: " + e.getMessage());
        }
    }

    /**
     * 保存提示词配置（管理员）：override（整体覆盖）+ suffix（附加）。
     * 二者均可空字符串 → 清空对应项（恢复默认 prompt）。
     */
    @PostMapping("/config/system-prompt")
    public AgentResponse saveSystemPromptConfig(@RequestBody(required = false) SystemPromptConfigRequest req,
                                                HttpServletRequest servletRequest) {
        User user = currentUser(servletRequest);
        if (user == null) {
            return AgentResponse.error("NOT_LOGGED_IN");
        }
        if (!isSystemAdmin(user)) {
            return AgentResponse.error("仅管理员可配置提示词");
        }
        if (agentConfigService == null) {
            return AgentResponse.error("提示词配置服务不可用");
        }
        try {
            String override = (req != null && req.getOverride() != null) ? req.getOverride() : "";
            String suffix = (req != null && req.getSuffix() != null) ? req.getSuffix() : "";
            boolean overrideSaved = agentConfigService.setGlobal(
                    com.DocSystem.agent.config.AgentConfigService.KEY_SYSTEM_PROMPT_OVERRIDE, override);
            boolean suffixSaved = agentConfigService.setGlobal(
                    com.DocSystem.agent.config.AgentConfigService.KEY_SYSTEM_PROMPT_SUFFIX, suffix);
            if (!overrideSaved || !suffixSaved) {
                return AgentResponse.error("提示词配置未全部保存，请重新加载后核对", "INTERNAL");
            }
            return AgentResponse.ok("提示词配置已保存");
        } catch (Exception e) {
            log.error("saveSystemPromptConfig failed", e);
            return AgentResponse.error("保存提示词配置失败: " + e.getMessage());
        }
    }

    // ==================== 系统级 LLM 模型（智能体设置 → AI接入设置）====================

    /**
     * 读取系统级模型列表（仅管理员）。apiKey 只回掩码（明文不出后端）。
     * 存储：{@code agent_config(global, llm_models)}（权威源）；首次会自动从运行期配置串播种。
     */
    @GetMapping("/config/llm-models")
    public AgentResponse getSystemLlmModels(HttpServletRequest servletRequest) {
        User user = currentUser(servletRequest);
        if (user == null) {
            return AgentResponse.error("NOT_LOGGED_IN");
        }
        if (!isSystemAdmin(user)) {
            return AgentResponse.error("仅管理员可配置AI接入");
        }
        if (agentLlmConfigStore == null) {
            return AgentResponse.error("AI接入配置服务不可用");
        }
        try {
            return AgentResponse.ok("Success").withData(buildSystemLlmData(agentLlmConfigStore.load()));
        } catch (Exception e) {
            log.error("getSystemLlmModels failed", e);
            return AgentResponse.error("读取AI接入配置失败: " + e.getMessage());
        }
    }

    /**
     * 保存系统级模型列表（仅管理员）。
     *
     * <p>Body: <code>{ "models": [ {id?, name, modelName, endpoint, apiKey?, enabled, settings?}, ... ] }</code>；
     * apiKey 留空或只回掩码值 = 沿用原来那条的 key（前端不回传明文）。</p>
     */
    @PostMapping("/config/llm-models")
    public AgentResponse saveSystemLlmModels(@RequestBody(required = false) Map<String, Object> body,
                                             HttpServletRequest servletRequest) {
        User user = currentUser(servletRequest);
        if (user == null) {
            return AgentResponse.error("NOT_LOGGED_IN");
        }
        if (!isSystemAdmin(user)) {
            return AgentResponse.error("仅管理员可配置AI接入");
        }
        if (agentLlmConfigStore == null) {
            return AgentResponse.error("AI接入配置服务不可用");
        }
        try {
            List<com.DocSystem.agent.config.AgentLlmConfigStore.LlmModel> models = parseLlmModels(body);
            if (models == null) {
                return AgentResponse.error("参数格式错误：缺少 models 数组");
            }
            //GET 只回掩码，编辑保存时前端会原样带回掩码值：按 id 回填已保存的明文，避免掩码覆盖真实 Key
            fillApiKeyFromStored(models);

            String error = agentLlmConfigStore.validate(models);
            if (error != null) {
                return AgentResponse.error(error);
            }
            if (!agentLlmConfigStore.save(models)) {
                return AgentResponse.error("保存AI接入配置失败（配置存储不可用）");
            }
            return AgentResponse.ok("AI接入配置已保存")
                    .withData(buildSystemLlmData(agentLlmConfigStore.load()));
        } catch (Exception e) {
            log.error("saveSystemLlmModels failed", e);
            return AgentResponse.error("保存AI接入配置失败: " + e.getMessage());
        }
    }

    // ==================== 智能体总开关（AI 图标显示）====================

    /**
     * 智能体总开关查询（<b>免登录</b>：AI 图标显示依赖此接口，仅返回布尔开关无敏感信息；
     * 个人版本地文件编辑等免登录场景也要能取到）。存储：system_setting(agent.enabled)，未配置默认启用。
     */
    @GetMapping("/config/agent-enabled")
    public AgentResponse getAgentEnabled() {
        boolean enabled = true;
        if (systemSettingService != null) {
            String value = systemSettingService.getValue("agent.enabled");
            enabled = value == null || !"0".equals(value);
        }
        com.alibaba.fastjson.JSONObject data = new com.alibaba.fastjson.JSONObject();
        data.put("enabled", enabled);
        return AgentResponse.ok("Success").withData(data);
    }

    /** 智能体总开关保存（仅管理员；关闭后所有页面的 AI 图标不再显示） */
    @PostMapping("/config/agent-enabled")
    public AgentResponse setAgentEnabled(@RequestBody Map<String, Object> body, HttpServletRequest request) {
        User user = currentUser(request);
        if (user == null) {
            return AgentResponse.error("NOT_LOGGED_IN");
        }
        if (!isSystemAdmin(user)) {
            return AgentResponse.error("仅管理员可配置智能体开关");
        }
        if (systemSettingService == null) {
            return AgentResponse.error("系统参数服务不可用");
        }
        try {
            if (body != null && body.containsKey("enabled")) {
                boolean enabled = Boolean.TRUE.equals(body.get("enabled")) || "true".equals(body.get("enabled"));
                systemSettingService.set("agent.enabled", enabled ? "1" : "0", "智能体总开关（控制AI图标显示）");
            }
            return getAgentEnabled();
        } catch (Exception e) {
            log.error("setAgentEnabled failed", e);
            return AgentResponse.error("保存失败: " + e.getMessage());
        }
    }

    /** 返回给前端的模型列表（apiKey 掩码）+ 运行期镜像串 */
    private com.alibaba.fastjson.JSONObject buildSystemLlmData(
            List<com.DocSystem.agent.config.AgentLlmConfigStore.LlmModel> models) {
        List<com.alibaba.fastjson.JSONObject> list = new ArrayList<>();
        if (models != null) {
            for (com.DocSystem.agent.config.AgentLlmConfigStore.LlmModel m : models) {
                if (m == null) {
                    continue;
                }
                com.alibaba.fastjson.JSONObject one = new com.alibaba.fastjson.JSONObject();
                one.put("id", m.getId());
                one.put("name", m.getName());
                one.put("modelName", m.getModelName());
                one.put("endpoint", m.getEndpoint());
                //apiKey 只回掩码；保存/测试遇到留空或掩码值时按 id 回填原值（fillApiKeyFromStored）
                one.put("apiKey", com.DocSystem.agent.config.AgentLlmConfigStore.maskApiKey(m.getApiKey()));
                one.put("enabled", m.isEnabled());
                one.put("settings", m.getSettings() == null
                        ? new com.alibaba.fastjson.JSONObject() : m.getSettings());
                list.add(one);
            }
        }
        com.alibaba.fastjson.JSONObject data = new com.alibaba.fastjson.JSONObject();
        data.put("models", list);
        data.put("legacy", agentLlmConfigStore.toMaskedLegacyString(models));
        data.put("maxModels", com.DocSystem.agent.config.AgentLlmConfigStore.MAX_MODELS);
        return data;
    }

    /** 解析 body.models（fastjson 转换，容忍缺省字段） */
    private List<com.DocSystem.agent.config.AgentLlmConfigStore.LlmModel> parseLlmModels(Map<String, Object> body) {
        if (body == null || body.get("models") == null) {
            return null;
        }
        try {
            return JSON.parseArray(JSON.toJSONString(body.get("models")),
                    com.DocSystem.agent.config.AgentLlmConfigStore.LlmModel.class);
        } catch (Exception e) {
            log.warn("parseLlmModels failed: {}", e.getMessage());
            return null;
        }
    }

    /** apiKey 为空/掩码值 → 按 id 回填已保存的明文 key（GET 只回掩码后，编辑保存回环依赖此回填） */
    private void fillApiKeyFromStored(List<com.DocSystem.agent.config.AgentLlmConfigStore.LlmModel> models) {
        if (models == null || models.isEmpty() || agentLlmConfigStore == null) {
            return;
        }
        boolean needStored = false;
        for (com.DocSystem.agent.config.AgentLlmConfigStore.LlmModel m : models) {
            if (m == null) {
                continue;
            }
            String key = m.getApiKey() == null ? "" : m.getApiKey().trim();
            if (key.isEmpty() || key.indexOf("****") >= 0) {
                needStored = true;
                break;
            }
        }
        if (!needStored) {
            return;
        }

        Map<String, String> storedKeys = new HashMap<>();
        List<com.DocSystem.agent.config.AgentLlmConfigStore.LlmModel> stored = agentLlmConfigStore.load();
        if (stored != null) {
            for (com.DocSystem.agent.config.AgentLlmConfigStore.LlmModel s : stored) {
                if (s != null && s.getId() != null) {
                    storedKeys.put(s.getId(), s.getApiKey());
                }
            }
        }
        for (com.DocSystem.agent.config.AgentLlmConfigStore.LlmModel m : models) {
            if (m == null) {
                continue;
            }
            String key = m.getApiKey() == null ? "" : m.getApiKey().trim();
            if (!key.isEmpty() && key.indexOf("****") < 0) {
                continue;    //前端传了明文，直接用
            }
            String old = storedKeys.get(m.getId());
            m.setApiKey(old == null ? "" : old);
        }
    }

    /**
     * 单个模型「测试连接」（仅管理员）。
     *
     * <p>Body = 一个模型对象（与保存时的条目同构）；apiKey 留空/掩码 → 按 id 取已保存的 key，
     * 所以「编辑时不动密钥直接测」也能跑通。</p>
     */
    @PostMapping("/config/llm-models/test")
    public AgentResponse testSystemLlmModel(@RequestBody(required = false) Map<String, Object> body,
                                           HttpServletRequest servletRequest) {
        User user = currentUser(servletRequest);
        if (user == null) {
            return AgentResponse.error("NOT_LOGGED_IN");
        }
        if (!isSystemAdmin(user)) {
            return AgentResponse.error("仅管理员可测试AI接入");
        }
        if (agentLlmConfigStore == null) {
            return AgentResponse.error("AI接入配置服务不可用");
        }
        try {
            List<com.DocSystem.agent.config.AgentLlmConfigStore.LlmModel> models =
                    JSON.parseArray(JSON.toJSONString(java.util.Collections.singletonList(body)),
                            com.DocSystem.agent.config.AgentLlmConfigStore.LlmModel.class);
            if (models == null || models.isEmpty()) {
                return AgentResponse.error("参数格式错误：缺少模型信息");
            }
            com.DocSystem.agent.config.AgentLlmConfigStore.LlmModel model = models.get(0);
            fillApiKeyFromStored(models);
            String error = agentLlmConfigStore.validate(models);
            if (error != null) {
                return AgentResponse.error(error);
            }

            //单条渲染成运行期配置串 → 复用既有解析/测试链路（与 LLMUtil.parseLLMConfig 完全同源）
            String legacy = agentLlmConfigStore.toLegacyString(models);
            com.DocSystem.common.entity.SystemLLMConfig cfg = util.LLMUtil.getSystemLLMConfig(legacy);
            if (cfg == null || cfg.llmConfigList == null || cfg.llmConfigList.isEmpty()) {
                return AgentResponse.error("模型配置不完整，无法测试");
            }
            cfg.enabled = true;

            com.DocSystem.common.entity.LLMAccessCheckResult checkResult =
                    new com.DocSystem.common.entity.LLMAccessCheckResult();
            util.LLMUtil.llmAccessCheck(cfg, checkResult);

            boolean ok = checkResult.info != null && !checkResult.info.contains("Exception")
                    && !checkResult.info.contains("错误") && !checkResult.info.toLowerCase().contains("error");
            com.alibaba.fastjson.JSONObject data = new com.alibaba.fastjson.JSONObject();
            data.put("info", checkResult.info);
            data.put("name", model.getName());
            return ok ? AgentResponse.ok("测试成功").withData(data)
                      : AgentResponse.error("测试失败").withData(data);
        } catch (Exception e) {
            log.error("testSystemLlmModel failed", e);
            return AgentResponse.error("测试失败: " + e.getMessage());
        }
    }

    // ==================== LLM 模型列表 / 用户自定义模型 CRUD ====================

    /**
     * 列出当前用户可用的模型：系统模型（所有人可见，selector=sys:idx）+ 该用户自定义模型（selector=user:id）。
     * 不回传任何 apiKey。
     */
    @GetMapping("/models/list")
    public AgentResponse listModels(HttpServletRequest request) {
        User user = currentUser(request);
        if (user == null) {
            return AgentResponse.error("NOT_LOGGED_IN");
        }
        String userId = user.getName() != null ? user.getName() : "anonymous";

        List<Map<String, Object>> systemModels = new ArrayList<>();
        com.DocSystem.common.entity.SystemLLMConfig sysCfg = com.DocSystem.common.BaseFunction.systemLLMConfig;
        if (sysCfg != null && sysCfg.enabled && sysCfg.llmConfigList != null) {
            for (int i = 0; i < sysCfg.llmConfigList.size(); i++) {
                com.DocSystem.common.entity.LLMConfig c = sysCfg.llmConfigList.get(i);
                Map<String, Object> m = new HashMap<>();
                m.put("selector", "sys:" + i);
                m.put("name", c.name != null && !c.name.isEmpty() ? c.name : c.modelName);
                m.put("modelName", c.modelName);
                m.put("system", true);
                m.put("supportsVision", com.DocSystem.agent.llm.ResolvedLlmConfig.parseSupportsVision(c.settings));
                systemModels.add(m);
            }
        }

        List<Map<String, Object>> userModels = new ArrayList<>();
        if (userLlmModelService != null) {
            for (com.DocSystem.agent.learning.entity.UserCustomLlmModel m : userLlmModelService.listForUser(userId)) {
                Map<String, Object> mm = new HashMap<>();
                mm.put("selector", "user:" + m.getId());
                mm.put("id", m.getId());
                mm.put("name", m.getName());
                mm.put("modelName", m.getModelName());
                mm.put("endpoint", m.getEndpoint());
                mm.put("system", false);
                mm.put("supportsVision", com.DocSystem.agent.llm.ResolvedLlmConfig.parseSupportsVisionFromJson(m.getSettings()));
                //settings（temperature/maxTokens/自定义kv）无敏感信息，回传供编辑回填
                if (m.getSettings() != null && !m.getSettings().trim().isEmpty()) {
                    try {
                        mm.put("settings", JSON.parseObject(m.getSettings()));
                    } catch (Exception ignored) {
                    }
                }
                userModels.add(mm);
            }
        }

        //全局模型（官方云服务；开源构建/被禁用时为空组）。绝不回传 endpoint/apiKey
        List<Map<String, Object>> globalModels = new ArrayList<>();
        com.DocSystem.agent.llm.AgentCloudSupport cloud = com.DocSystem.agent.llm.AgentCloudSupportFactory.getInstance();
        boolean globalEnabled = cloud != null && cloud.enabled();
        if (globalEnabled) {
            for (Map<String, Object> m : cloud.listModels()) {
                Map<String, Object> mm = new HashMap<>();
                mm.put("selector", "global:" + m.get("key"));
                mm.put("key", m.get("key"));
                mm.put("name", m.get("name"));
                mm.put("modelName", m.get("modelName"));
                mm.put("system", false);
                mm.put("global", true);
                mm.put("rate", m.get("rate"));
                mm.put("supportsVision", Boolean.TRUE.equals(m.get("supportsVision")));
                globalModels.add(mm);
            }
        }

        Map<String, Object> data = new HashMap<>();
        data.put("systemModels", systemModels);
        data.put("userModels", userModels);
        data.put("globalModels", globalModels);
        data.put("globalEnabled", globalEnabled);
        //默认模型：系统模型第 1 个 > 全局模型第 1 个 > 无
        if (!systemModels.isEmpty()) {
            data.put("defaultSelector", "sys:0");
        } else if (!globalModels.isEmpty()) {
            data.put("defaultSelector", (String) globalModels.get(0).get("selector"));
        } else {
            data.put("defaultSelector", null);
        }
        //当前用户的全局模型额度概况（前端徽标/超额提示用）
        if (globalEnabled) {
            try {
                data.put("globalQuota", cloud.quotaOverview(userId));
            } catch (Exception e) {
                log.warn("quotaOverview failed: {}", e.getMessage());
            }
        }
        return AgentResponse.ok(data);
    }

    // ==================== 全局大模型（官方云服务）：状态 / 配置 / 额度 / 兑换 ====================

    /**
     * 全局模型额度前置校验（软限额）。实现缺失（开源构建）或异常时放行，不阻断对话。
     * @return null = 放行；否则为拒绝文案
     */
    private String checkGlobalQuota(String userId, String globalKey) {
        try {
            com.DocSystem.agent.llm.AgentCloudSupport cloud = com.DocSystem.agent.llm.AgentCloudSupportFactory.getInstance();
            return cloud == null ? null : cloud.checkQuota(userId, globalKey);
        } catch (Exception e) {
            log.warn("global quota check failed(allow): {}", e.getMessage());
            return null;
        }
    }

    /** 运行结束后结算全局模型用量（软限额：并发可能轻微超额） */
    private void settleGlobalUsage(com.DocSystem.agent.llm.LLMUsageMeter.Totals meter, String userId,
            com.DocSystem.agent.llm.ResolvedLlmConfig resolved) {
        if (meter == null || resolved == null || resolved.globalKey == null) {
            if (meter != null) {
                com.DocSystem.agent.llm.LLMUsageMeter.end();    //非全局模型也要清理 ThreadLocal
            }
            return;
        }
        try {
            com.DocSystem.agent.llm.LLMUsageMeter.Totals t = com.DocSystem.agent.llm.LLMUsageMeter.end();
            if (t == null) {
                return;
            }
            long tokensIn = com.DocSystem.agent.llm.LLMUsageMeter.estimateTokensIn(t);
            long tokensOut = com.DocSystem.agent.llm.LLMUsageMeter.estimateTokensOut(t);
            if (tokensIn + tokensOut <= 0) {
                tokensOut = 1;    //保底 1，防止空转不计量
            }
            com.DocSystem.agent.llm.AgentCloudSupport cloud = com.DocSystem.agent.llm.AgentCloudSupportFactory.getInstance();
            if (cloud != null) {
                cloud.recordUsage(userId, resolved.globalKey, tokensIn, tokensOut);
            }
        } catch (Exception e) {
            log.warn("global usage settle failed: {}", e.getMessage());
        }
    }

    private com.DocSystem.agent.llm.AgentCloudSupport requireCloudSupport() {
        com.DocSystem.agent.llm.AgentCloudSupport cloud = com.DocSystem.agent.llm.AgentCloudSupportFactory.getInstance();
        return (cloud == null || !cloud.enabled()) ? null : cloud;
    }

    /** 全局大模型状态（仅管理员；管理后台"AI接入设置-全局大模型"区块） */
    @GetMapping("/cloud/status")
    public AgentResponse cloudStatus(HttpServletRequest request) {
        User user = currentUser(request);
        if (user == null) {
            return AgentResponse.error("NOT_LOGGED_IN");
        }
        if (!isSystemAdmin(user)) {
            return AgentResponse.error("仅管理员可查看全局大模型状态");
        }
        com.DocSystem.agent.llm.AgentCloudSupport cloud = com.DocSystem.agent.llm.AgentCloudSupportFactory.getInstance();
        com.alibaba.fastjson.JSONObject data;
        if (cloud == null) {
            data = new com.alibaba.fastjson.JSONObject();
            data.put("supported", false);
            data.put("enabled", false);
        } else {
            data = cloud.adminStatus();
            data.put("supported", true);
        }
        return AgentResponse.ok("Success").withData(data);
    }

    /** 全局大模型开关（仅管理员；全局模型费用由用户自理，管理后台只管开关。system_setting，保存即生效） */
    @PostMapping("/cloud/config")
    public AgentResponse cloudConfig(@RequestBody Map<String, Object> body, HttpServletRequest request) {
        User user = currentUser(request);
        if (user == null) {
            return AgentResponse.error("NOT_LOGGED_IN");
        }
        if (!isSystemAdmin(user)) {
            return AgentResponse.error("仅管理员可配置全局大模型");
        }
        if (systemSettingService == null) {
            return AgentResponse.error("系统参数服务不可用");
        }
        try {
            if (body.containsKey("enabled")) {
                boolean enabled = Boolean.TRUE.equals(body.get("enabled")) || "true".equals(body.get("enabled"));
                systemSettingService.set("llm.global.enabled", enabled ? "1" : "0", "全局大模型(官方云服务)开关");
            }
            return cloudStatus(request);
        } catch (Exception e) {
            log.error("cloudConfig failed", e);
            return AgentResponse.error("保存失败: " + e.getMessage());
        }
    }

    /** 手动刷新云端模型配置（仅管理员；Key 轮换后立即生效用） */
    @PostMapping("/cloud/refresh")
    public AgentResponse cloudRefresh(HttpServletRequest request) {
        User user = currentUser(request);
        if (user == null) {
            return AgentResponse.error("NOT_LOGGED_IN");
        }
        if (!isSystemAdmin(user)) {
            return AgentResponse.error("仅管理员可刷新全局大模型配置");
        }
        com.DocSystem.agent.llm.AgentCloudSupport cloud = com.DocSystem.agent.llm.AgentCloudSupportFactory.getInstance();
        if (cloud == null) {
            return AgentResponse.error("当前版本不支持全局大模型");
        }
        return AgentResponse.ok("Success").withData(cloud.refreshNow());
    }

    /** 当前用户的全局模型额度与用量概况（先做一次在线领取同步，返回 sync 到账结果） */
    @GetMapping("/cloud/quota")
    public AgentResponse cloudQuotaSelf(HttpServletRequest request) {
        User user = currentUser(request);
        if (user == null) {
            return AgentResponse.error("NOT_LOGGED_IN");
        }
        com.DocSystem.agent.llm.AgentCloudSupport cloud = requireCloudSupport();
        if (cloud == null) {
            return AgentResponse.error("全局大模型未启用");
        }
        //在线领取已购积分（自动到账，内部 60s/用户节流）
        com.alibaba.fastjson.JSONObject sync = null;
        try {
            sync = cloud.syncEntitlements(user.getName());
        } catch (Exception e) {
            log.warn("syncEntitlements failed: {}", e.getMessage());
        }
        com.alibaba.fastjson.JSONObject data = cloud.quotaOverview(user.getName());
        if (data == null) {
            data = new com.alibaba.fastjson.JSONObject();
        }
        if (sync != null) {
            data.put("sync", sync);
        }
        return AgentResponse.ok("Success").withData(data);
    }

    /** 充值码兑换（当前用户） */
    @PostMapping("/cloud/redeem")
    public AgentResponse cloudRedeem(@RequestBody Map<String, String> body, HttpServletRequest request) {
        User user = currentUser(request);
        if (user == null) {
            return AgentResponse.error("NOT_LOGGED_IN");
        }
        com.DocSystem.agent.llm.AgentCloudSupport cloud = requireCloudSupport();
        if (cloud == null) {
            return AgentResponse.error("全局大模型未启用");
        }
        String code = body == null ? null : body.get("code");
        com.alibaba.fastjson.JSONObject result = cloud.redeem(user.getName(), code);
        boolean ok = result != null && Boolean.TRUE.equals(result.get("ok"));
        if (ok) {
            return AgentResponse.ok(result.getString("message")).withData(result);
        }
        return AgentResponse.error(result == null ? "充值失败" : result.getString("message"));
    }

    /** 新增用户自定义模型。Body: {name, modelName, endpoint, apiKey, settings?} */
    @PostMapping("/models/custom")
    public AgentResponse createCustomModel(@RequestBody Map<String, String> body, HttpServletRequest request) {
        User user = currentUser(request);
        if (user == null) return AgentResponse.error("NOT_LOGGED_IN");
        if (userLlmModelService == null) return AgentResponse.error("UserLlmModelService not available");
        String userId = user.getName() != null ? user.getName() : "anonymous";
        String name = body.get("name");
        String modelName = body.get("modelName");
        String endpoint = body.get("endpoint");
        if (name == null || name.trim().isEmpty()) return AgentResponse.error("模型名称不能为空");
        if (modelName == null || modelName.trim().isEmpty()) return AgentResponse.error("模型标识(modelName)不能为空");
        if (endpoint == null || endpoint.trim().isEmpty()) return AgentResponse.error("接口地址(endpoint)不能为空");
        String tenantId = null;
        JSONObject settings = new JSONObject();
        if (body.containsKey("settings")) {
            Object parsed;
            try {
                parsed = JSON.parse(body.get("settings"), com.alibaba.fastjson.parser.Feature.DisableSpecialKeyDetect);
            } catch (com.alibaba.fastjson.JSONException invalid) {
                return AgentResponse.error("settings 必须是合法的 JSON 对象，不能为 null 或非对象值", "INVALID_PARAM");
            }
            if (!(parsed instanceof JSONObject)) {
                return AgentResponse.error("settings 必须是合法的 JSON 对象，不能为 null 或非对象值", "INVALID_PARAM");
            }
            settings = (JSONObject) parsed;
        }
        if (body.containsKey("supportsVision")) settings.put("supportsVision", Boolean.parseBoolean(body.get("supportsVision")));
        com.DocSystem.agent.learning.entity.UserCustomLlmModel m = userLlmModelService.create(
                userId, tenantId, name.trim(), modelName.trim(), endpoint.trim(),
                body.get("apiKey"), settings.toJSONString());
        if (m == null) return AgentResponse.error("创建失败");
        Map<String, Object> data = new HashMap<>();
        data.put("id", m.getId());
        data.put("selector", "user:" + m.getId());
        return AgentResponse.ok("模型已添加").withData(data);
    }

    /** 更新用户自定义模型。Body: {name, modelName, endpoint, apiKey?, settings?}；apiKey 留空则保留原值。 */
    @PostMapping("/models/custom/{id}")
    public AgentResponse updateCustomModel(@PathVariable("id") Long id,
            @RequestBody Map<String, String> body, HttpServletRequest request) {
        User user = currentUser(request);
        if (user == null) return AgentResponse.error("NOT_LOGGED_IN");
        if (userLlmModelService == null) return AgentResponse.error("UserLlmModelService not available");
        String userId = user.getName() != null ? user.getName() : "anonymous";
        com.DocSystem.agent.learning.entity.UserCustomLlmModel existing = userLlmModelService.get(id, userId);
        if (existing == null) return AgentResponse.error("模型不存在或无权限");
        String name = body.get("name");
        String modelName = body.get("modelName");
        String endpoint = body.get("endpoint");
        if (name == null || name.trim().isEmpty()) return AgentResponse.error("模型名称不能为空", "INVALID_PARAM");
        if (modelName == null || modelName.trim().isEmpty()) return AgentResponse.error("模型标识(modelName)不能为空", "INVALID_PARAM");
        if (endpoint == null || endpoint.trim().isEmpty()) return AgentResponse.error("接口地址(endpoint)不能为空", "INVALID_PARAM");
        boolean suppliedSettings = body.containsKey("settings");
        String rawSettings = suppliedSettings ? body.get("settings") : existing.getSettings();
        String settingsError = suppliedSettings
                ? "settings 必须是合法的 JSON 对象，不能为 null 或非对象值"
                : "已保存的 settings 不是合法的 JSON 对象，请提供新的合法 settings 修复后再保存";
        JSONObject settings = new JSONObject();
        if (suppliedSettings || (rawSettings != null && !rawSettings.trim().isEmpty())) {
            Object parsed;
            try {
                parsed = JSON.parse(rawSettings, com.alibaba.fastjson.parser.Feature.DisableSpecialKeyDetect);
            } catch (com.alibaba.fastjson.JSONException invalid) {
                return AgentResponse.error(settingsError, "INVALID_PARAM");
            }
            if (!(parsed instanceof JSONObject)) return AgentResponse.error(settingsError, "INVALID_PARAM");
            settings = (JSONObject) parsed;
        }
        String updatedSettings = suppliedSettings ? settings.toJSONString() : null;
        if (body.containsKey("supportsVision")) {
            settings.put("supportsVision", Boolean.parseBoolean(body.get("supportsVision")));
            updatedSettings = settings.toJSONString();
        }
        try {
            com.DocSystem.agent.learning.entity.UserCustomLlmModel m = userLlmModelService.update(
                    id, userId, body.get("name"), body.get("modelName"), body.get("endpoint"),
                    body.get("apiKey"), updatedSettings);
            if (m == null) return AgentResponse.error("模型不存在或无权限");
            return AgentResponse.ok("模型已更新");
        } catch (IllegalArgumentException invalid) {
            return AgentResponse.error(invalid.getMessage(), "INVALID_PARAM");
        }
    }

    /** 删除用户自定义模型。 */
    @DeleteMapping("/models/custom/{id}")
    public AgentResponse deleteCustomModel(@PathVariable("id") Long id, HttpServletRequest request) {
        User user = currentUser(request);
        if (user == null) return AgentResponse.error("NOT_LOGGED_IN");
        if (userLlmModelService == null) return AgentResponse.error("UserLlmModelService not available");
        String userId = user.getName() != null ? user.getName() : "anonymous";
        boolean ok = userLlmModelService.delete(id, userId);
        return ok ? AgentResponse.ok("模型已删除") : AgentResponse.error("模型不存在或无权限");
    }

    /**
     * 批准/拒绝一个待确认的写操作。
     * POST /agent/confirm
     *
     * <p>Per D-13：SSE 确认流程 —— 前端在这里提交批准/拒绝。</p>
     *
     * <p>Body: { "confirmToken": "xxx", "action": "approve|reject" }</p>
     *
     * <p>⚠️ **授权（2026-10-10 补）**：原来只校验"token 存在"，既没校验登录、也不校验这条待确认
     * 是否属于调用者——而 confirmToken 等于"一次批准权"（日志里泄露、或被别有用心的登录用户拿到
     * 他人会话 id 后从 `/confirm/pending` 读到）。这里补两道锁：① 必须已登录；
     * ② 该待确认必须属于调用者（自己 HTTP 会话 / 自己用户名 / 自己名下的对话会话，
     * 见 {@link #ownedByCaller}）。不满足 → 拒绝（fail-safe）。</p>
     */
    @PostMapping("/confirm")
    public AgentResponse confirmOperation(@RequestBody Map<String, String> body,
                                          HttpServletRequest request) {
        String confirmToken = body.get("confirmToken");
        String action = body.get("action");  // "approve" or "reject"

        if (confirmToken == null || confirmToken.isEmpty()) {
            return AgentResponse.error("confirmToken is required");
        }
        if (action == null || action.isEmpty()) {
            return AgentResponse.error("action is required (approve or reject)");
        }
        User user = currentUser(request);
        if (user == null) {
            return AgentResponse.error("NOT_LOGGED_IN");
        }
        if (auditLogService == null) {
            return AgentResponse.error("AuditLogService not available");
        }
        AuditLogEntity entry = auditLogService.getPendingEntry(confirmToken);
        if (entry == null) {
            return AgentResponse.error("Invalid or expired confirmToken");
        }
        if (!ownedByCaller(entry, user, request)) {
            log.warn("Refuse confirm on someone else's pending operation: token={}, session={}, operator={}",
                    com.DocSystem.agent.tool.AuditWriteConfirmGate.maskToken(confirmToken),
                    com.DocSystem.agent.tool.AuditWriteConfirmGate.maskToken(entry.getSessionId()),
                    user.getName());
            return AgentResponse.error("FORBIDDEN: 该待确认不属于当前用户");
        }

        String operator = user.getName() != null ? user.getName() : "anonymous";

        // Store the result for SSE to pick up
        if ("reject".equalsIgnoreCase(action) || "cancel".equalsIgnoreCase(action)) {
            auditLogService.reject(confirmToken);
            Map<String, Object> rejectData = new HashMap<>();
            rejectData.put("confirmToken", confirmToken);
            rejectData.put("action", "rejected");
            return AgentResponse.ok("Operation cancelled").withData(rejectData);
        } else if ("approve".equalsIgnoreCase(action)) {
            // 记录**谁**批准的（原来只有 "Approved by user"，出了事无法追责）
            auditLogService.approve(confirmToken, "Approved by user: " + operator);
            Map<String, Object> approveData = new HashMap<>();
            approveData.put("confirmToken", confirmToken);
            approveData.put("action", "approved");
            return AgentResponse.ok("Operation approved").withData(approveData);
        } else {
            return AgentResponse.error("Invalid action. Use 'approve' or 'reject'");
        }
    }

    /** Recorded user identity takes precedence over a reused HTTP session id. */
    private boolean ownedByCaller(AuditLogEntity entry, User user, HttpServletRequest request) {
        if (entry == null || user == null) return false;
        String name = user.getName();
        if (name == null || name.isEmpty()) return false;
        if (entry.getUserId() != null && !entry.getUserId().isEmpty()) {
            return name.equals(entry.getUserId());
        }
        com.DocSystem.agent.session.SessionEntity session = sessionService != null
                ? sessionService.findBySessionId(entry.getSessionId()) : null;
        return session != null && name.equals(session.getUsername());
    }

    /**
     * D11：取某会话下**仍在等待用户答复**的写操作（页面重载 / 断网重连后恢复确认弹窗用）。
     *
     * <p>GET /agent/confirm/pending?sessionId=xxx → `{ items: [{confirmToken, operation, params, risk, createdAt}], count }`</p>
     *
     * <p>为什么必须有：`confirm` 事件是通过 SSE **一次性推送**的，前端此前只在内存里存一个
     * `pendingConfirm`；页面一刷新、网络一断，用户就再也看不到"要批准什么"，
     * 而服务端（按 D5/D10（裁定）默认无限等待）会一直等下去。</p>
     *
     * <p>⚠️ 参数里的 sessionId 是**对话会话 id**，而审计里存的是 **HTTP 会话 id**
     * （`MainAgent` 用 `context.getSessionId()`，即 jsessionid）——只查前者永远查不到，
     * 所以两者都查并按 token 去重。</p>
     */
    @GetMapping("/confirm/pending")
    public AgentResponse getPendingConfirmations(
            @RequestParam(value = "sessionId", required = false) String sessionId,
            HttpServletRequest request) {
        AgentResponse accessError = sessionAccessError(sessionId, request);
        if (accessError != null) return accessError;
        User user = currentUser(request);
        if (user == null) {
            return AgentResponse.error("NOT_LOGGED_IN");
        }
        if (auditLogService == null) {
            return AgentResponse.error("AuditLogService not available");
        }
        java.util.LinkedHashMap<String, AuditLogEntity> byToken =
                new java.util.LinkedHashMap<String, AuditLogEntity>();
        // ⚠️ 参数 sessionId 是调用方给的 → **必须先校验归属**，否则登录用户可拿别人的会话 id
        //    读出别人的待确认（连带拿到 token 就能替他批准）。不归属 → 忽略该参数。
        if (isOwnedSessionId(sessionId, user, request)) {
            collectPending(byToken, sessionId);
        } else if (sessionId != null && !sessionId.trim().isEmpty()) {
            log.warn("Ignore /confirm/pending sessionId not owned by caller: operator={}, session={}",
                    user.getName(),
                    com.DocSystem.agent.tool.AuditWriteConfirmGate.maskToken(sessionId));
        }
        if (sessionId == null || sessionId.isEmpty()) collectPending(byToken, currentHttpSessionId(request));
        List<Map<String, Object>> items = new ArrayList<>();
        for (AuditLogEntity e : byToken.values()) {
            if (!ownedByCaller(e, user, request)) continue;
            Map<String, Object> item = new HashMap<>();
            item.put("confirmToken", e.getConfirmToken());
            item.put("operation", e.getOperation());
            String displayParams = e.getOperationParams();
            // 风险类别：恢复出来的弹窗据此决定要不要给"放宽授权"的入口（绝对保护不给）
            com.DocSystem.agent.permission.ToolRisk risk =
                    com.DocSystem.agent.permission.ToolRiskCatalog.registered(e.getOperation());
            item.put("risk", risk != null ? risk.id : null);
            try {
                com.alibaba.fastjson.JSONObject params = com.alibaba.fastjson.JSON.parseObject(e.getOperationParams());
                if (params != null && params.getBooleanValue(
                        com.DocSystem.agent.office.OfficeTaskScope.OUTSIDE_SELECTION_CONFIRMATION)) {
                    item.put("risk", "absolute");
                    params.remove(com.DocSystem.agent.office.OfficeTaskScope.OUTSIDE_SELECTION_CONFIRMATION);
                    displayParams = params.toJSONString();
                }
            } catch (Exception ignored) {
                // Keep the ordinary risk classification for legacy audit rows.
            }
            item.put("params", displayParams);
            item.put("createdAt", e.getCreatedAt() != null ? e.getCreatedAt().toString() : null);
            items.add(item);
        }
        Map<String, Object> data = new HashMap<>();
        data.put("items", items);
        data.put("count", items.size());
        return AgentResponse.ok("OK").withData(data);
    }

    /** Persisted ownership is authoritative; only a new own HTTP session may be unregistered. */
    private boolean isOwnedSessionId(String sessionId, User user, HttpServletRequest request) {
        if (sessionId == null || sessionId.isEmpty() || user == null || user.getName() == null
                || sessionService == null) {
            return false;
        }
        com.DocSystem.agent.session.SessionEntity session = sessionService.findBySessionId(sessionId);
        if (session != null) {
            return user.getName().equals(session.getUsername());
        }
        return sessionId.equals(currentHttpSessionId(request));
    }

    /** 把某会话下仍 PENDING 的写操作并入结果（按 token 去重；上限 {@link #MAX_PENDING_CONFIRM_QUERY}） */
    private void collectPending(java.util.LinkedHashMap<String, AuditLogEntity> byToken, String sessionId) {
        if (sessionId == null || sessionId.trim().isEmpty()) {
            return;
        }
        for (AuditLogEntity e : auditLogService.findPendingBySessionId(sessionId, MAX_PENDING_CONFIRM_QUERY)) {
            if (e == null || e.getConfirmToken() == null || byToken.containsKey(e.getConfirmToken())) {
                continue;
            }
            if (byToken.size() >= MAX_PENDING_CONFIRM_QUERY) {
                return;
            }
            byToken.put(e.getConfirmToken(), e);
        }
    }

    /** 当前 HTTP 会话 id（拿不到 → null） */
    private String currentHttpSessionId(HttpServletRequest request) {
        try {
            javax.servlet.http.HttpSession session = request != null ? request.getSession(false) : null;
            return session != null ? session.getId() : null;
        } catch (Exception e) {
            return null;
        }
    }

    /** D11：单次最多返回的待确认条数（防极端情况下一次拉太多） */
    private static final int MAX_PENDING_CONFIRM_QUERY = 50;

    /**
     * Debug endpoint to check DocSysClient state.
     * Requires X-API-Key header matching DOCSYS_API_KEY.
     * Never exposes session cookie in response.
     */
    @GetMapping("/debug/client")
    public AgentResponse debugClient(
            @RequestHeader(value = "X-API-Key", required = false) String apiKeyHeader,
            @RequestHeader(value = "Authorization", required = false) String authHeader) {

        // Validate API key
        if (!validateApiKeyHeader(apiKeyHeader, authHeader)) {
            return AgentResponse.error("Unauthorized: invalid or missing X-API-Key");
        }

        Map<String, Object> debug = new HashMap<>();
        debug.put("isLoggedIn", docSysClient.isLoggedIn());
        debug.put("currentUsername", docSysClient.getCurrentUsername());
        debug.put("baseUrl", docSysClient.getBaseUrl());
        // SECURITY: Never expose sessionCookie to API clients
        return AgentResponse.ok(debug);
    }

    /**
     * Validate API key from X-API-Key header or Authorization: Bearer header.
     * Returns true if valid, false otherwise.
     */
    private boolean validateApiKeyHeader(String apiKeyHeader, String authHeader) {
        String expected = appApiKey;
        // Fall back to .env widget key if application.yml key is not set
        if ((expected == null || expected.trim().isEmpty())) {
            expected = envConfig.loadWidgetKey().orElse(null);
        }
        if (expected == null || expected.trim().isEmpty()) {
            return false;
        }
        String provided = apiKeyHeader;
        if (provided == null && authHeader != null && authHeader.startsWith("Bearer ")) {
            provided = authHeader.substring("Bearer ".length());
        }
        return expected.equals(provided);
    }

    /**
     * SSE Streaming endpoint for real-time AI responses
     * GET  /api/agent/stream?command=xxx&amp;sessionId=xxx&amp;modelId=xxx   （旧入口，兼容 ui.html / chat-widget.js）
     * POST /api/agent/stream  body: {"command":"...","sessionId":"...","modelId":"..."}（推荐入口，index.html 使用）
     *
     * Returns SSE stream:
     * - data: {"type":"start"}
     * - data: {"type":"chunk","content":"你"}
     * ...
     * - data: {"type":"done","fullContent":"..."}
     * - data: {"type":"error","message":"..."}
     *
     * ⚠️ GET 入口把整条命令放进 URL query，受 Tomcat 请求行上限约束（maxHttpHeaderSize 默认 8192 字节，
     * 本工程 Connector 未调整）：ASCII 约 7800 字、中文（encodeURIComponent 后 ×9）约 870 字即被 Tomcat 直接
     * 拒绝为 HTTP 400（实测：1000 汉字=9000 编码字符 → 400）。新前端一律用 POST 入口，无长度限制。
     */
    @GetMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(
            @RequestParam(name = "command") String commandRaw,
            @RequestParam(name = "sessionId", required = false) String sessionId,
            @RequestParam(name = "modelId", required = false) String modelId,
            HttpServletRequest request,
            HttpServletResponse response) {
        return streamInternal(decodeQueryParam(commandRaw), sessionId, modelId, request, response, null, null, null, new JSONArray(), null);
    }

    /**
     * SSE 流式端点（POST + JSON body）—— 前端推荐入口。
     * body 复用 ExecuteRequest：command / sessionId / modelId；UTF-8 由 Jackson 解码，
     * 因此不需要 GET 入口那段 ISO-8859-1 → UTF-8 修复。
     */
    @PostMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter streamPost(
            @RequestBody ExecuteRequest body,
            HttpServletRequest request,
            HttpServletResponse response) {
        if (body == null || body.getCommand() == null || body.getCommand().trim().isEmpty()) {
            return immediateSseError("EMPTY_COMMAND");
        }
        if ((!toolLoopEnabled || llmService == null) && (body.getResumeRunId() != null
                || body.getOfficeSelections() != null && !body.getOfficeSelections().isEmpty())) {
            return immediateSseError("当前 Agent 执行模式不支持 Office 选区或业务续接，本次没有执行。");
        }
        request.setAttribute("docsys.agent.autoLearn", !Boolean.FALSE.equals(body.getAutoLearn()));
        // P1：「/」操作白名单校验（非法 → 400，避免前端伪造指令语义）
        String operation = null;
        if (body.getOperation() != null && !body.getOperation().trim().isEmpty()) {
            operation = AgentFocusSupport.normalizeOperation(body.getOperation());
            if (operation == null) {
                log.warn("invalid operation from client: '{}'", body.getOperation());
                try {
                    response.setStatus(HttpServletResponse.SC_BAD_REQUEST);
                    response.setContentType("application/json;charset=UTF-8");
                    response.getWriter().write("{\"type\":\"error\",\"message\":"
                            + escapeJson("非法的操作: " + body.getOperation()) + "}");
                } catch (Exception ignored) {}
                return null;
            }
        }
        // P1：「@」关注对象形状校验 / 去重（D8）/ 上限（D6）
        // 可见性校验放在后台线程做，避免阻塞 SSE 首个字节
        AgentFocusSupport.SanitizeResult sanitized = AgentFocusSupport.sanitize(body.getFocus());
        if (sanitized.droppedTotal() > 0) {
            log.info("focus sanitize: kept={}, droppedInvalid={}, droppedOverflow={}",
                    sanitized.items.size(), sanitized.droppedInvalid, sanitized.droppedOverflow);
        }
        final JSONArray officeSelections;
        try { officeSelections = com.DocSystem.agent.office.OfficeTaskScope.parse(body.getOfficeSelections()); }
        catch (IllegalArgumentException invalid) { return immediateSseError(invalid.getMessage()); }
        return streamInternal(body.getCommand(), body.getSessionId(), body.getModelId(),
                request, response, operation, sanitized.items, body.getAttachments(), officeSelections, body.getResumeRunId());
    }

    /**
     * GET query 参数的中文修复：Tomcat 默认按 ISO-8859-1 解码 URL query（未配 URIEncoding=UTF-8），
     * 与 DocSystem 一致地重解码为 UTF-8（见 BaseFunction/DocController 的同类处理）。
     */ 
    private String decodeQueryParam(String raw) {
        if (raw == null) {
            return null;
        }
        try {
            return new String(raw.getBytes("ISO8859-1"), "UTF-8");
        } catch (java.io.UnsupportedEncodingException e) {
            return raw; // 保底：编码不支持时用原值
        }
    }

    /** P2：附件引用（前端只传 id/name；size/mime 由服务端从临时文件读） */
    public static class AttachmentRef {
        private String id;
        private String name;
        public String getId() { return id; }
        public void setId(String id) { this.id = id; }
        public String getName() { return name; }
        public void setName(String name) { this.name = name; }
    }

    /**
     * 参数校验失败时快速返回一个只发 error 事件并立即结束的 SSE
     */    private SseEmitter immediateSseError(String message) {
        SseEmitter emitter = new SseEmitter(5000L);
        try {
            emitter.send(SseEmitter.event()
                .data("{\"type\":\"error\",\"message\":" + escapeJson(message) + "}", MediaType.TEXT_PLAIN));
            emitter.complete();
        } catch (Exception ignored) {}
        return emitter;
    }

    /**
     * P1：校验「@」关注对象的可见性 —— 剔除当前用户不可见的仓库；
     * fail-open：校验过程出错时保留原对象（避免因瞬时故障丢失用户上下文）。
     * dir/file 的路径存在性由工具层兜底（不额外发请求，控制延迟）。
     */
    private List<AgentFocusSupport.FocusItem> verifyFocusItems(
            List<AgentFocusSupport.FocusItem> items, String jsessionid) {
        if (items == null || items.isEmpty()) {
            return items;
        }
        try {
            DocSysClient client = getSessionClient(jsessionid);
            Map<String, Object> resp = client.getReposList();
            if (resp == null) {
                return items;
            }
            Object data = resp.get("data");
            if (!(data instanceof List)) {
                return items;
            }
            Set<Integer> visible = new java.util.HashSet<Integer>();
            for (Object one : (List<?>) data) {
                if (!(one instanceof Map)) {
                    continue;
                }
                Object id = ((Map<?, ?>) one).get("id");
                if (id instanceof Number) {
                    visible.add(((Number) id).intValue());
                } else if (id != null) {
                    try {
                        visible.add(Integer.valueOf(String.valueOf(id)));
                    } catch (NumberFormatException ignored) {}
                }
            }
            if (visible.isEmpty()) {
                return items;   // 拿不到可见仓库列表 → fail-open
            }
            List<AgentFocusSupport.FocusItem> kept = new ArrayList<AgentFocusSupport.FocusItem>();
            for (AgentFocusSupport.FocusItem it : items) {
                if (it.hasLocalFilePath()) {
                    //个人版「我的电脑」文件：@不预拷贝（工具直读磁盘原文件），按磁盘存在性校验
                    if (new java.io.File(it.getLocalFilePath()).isFile() == false) {
                        continue;
                    }
                }
                if (it.getVid() != null && visible.contains(it.getVid())) {
                    kept.add(it);
                }
            }
            return kept;
        } catch (Exception e) {
            log.warn("verifyFocusItems failed, keep all focus items: {}", e.getMessage());
            return items;
        }
    }

    /**
     * P2：校验本轮附件 —— 只认<b>该会话临时目录里真实存在</b>的文件（前端传的 id/name 均会安全化）。
     * 不存在的条目直接丢弃（调用方据此发 notice），不报错；数量上限 {@code MAX_ATTACHMENTS}。
     */
    private List<com.DocSystem.agent.attachment.AgentAttachmentSupport.Item> verifyAttachments(
            List<AttachmentRef> refs, String userId, String sessionId) {
        List<com.DocSystem.agent.attachment.AgentAttachmentSupport.Item> out =
                new ArrayList<com.DocSystem.agent.attachment.AgentAttachmentSupport.Item>();
        if (refs == null || refs.isEmpty()) {
            return out;
        }
        java.io.File dir = com.DocSystem.agent.attachment.AgentAttachmentSupport.sessionDir(
                userId, attachSessionKey(sessionId), false);
        Set<String> seen = new java.util.HashSet<String>();
        for (AttachmentRef ref : refs) {
            if (out.size() >= com.DocSystem.agent.attachment.AgentAttachmentSupport.MAX_ATTACHMENTS) {
                break;
            }
            if (ref == null) {
                continue;
            }
            String rawId = ref.getId() != null ? ref.getId() : ref.getName();
            java.io.File f = com.DocSystem.agent.attachment.AgentAttachmentSupport.resolve(dir, rawId);
            if (f == null) {
                continue;
            }
            String safe = com.DocSystem.agent.attachment.AgentAttachmentSupport.sanitizeName(f.getName());
            if (safe == null || !seen.add(safe)) {
                continue;
            }
            out.add(new com.DocSystem.agent.attachment.AgentAttachmentSupport.Item(safe, safe, f.length()));
        }
        return out;
    }

    /** 附件会话目录键：sessionId 为空时用 default（与工具层/附件包同一规则） */
    private static String attachSessionKey(String sessionId) {
        return com.DocSystem.agent.attachment.AgentAttachmentSupport.sessionKey(sessionId);
    }

    /** 渲染附件行（注入块用；无附件时返回空列表） */
    private List<String> renderAttachmentLines(
            List<com.DocSystem.agent.attachment.AgentAttachmentSupport.Item> items) {
        List<String> lines = new ArrayList<String>();
        if (items == null || items.isEmpty()) {
            return lines;
        }
        for (com.DocSystem.agent.attachment.AgentAttachmentSupport.Item item : items) {
            lines.add(item.name + "（" + item.kind + "，" + item.size
                    + " 字节；文本可用 attachment 读取；图片是否发送见本轮附件提示）");
        }
        return lines;
    }

    /** SSE 流式的公共实现（GET / POST 共用）；command 已按各自编码方式正确解码，供后续 lambda 引用 */
    private SseEmitter streamInternal(
            final String command,
            final String requestedSessionId,
            final String modelId,
            HttpServletRequest request,
            HttpServletResponse response,
            final String operation,
            final List<AgentFocusSupport.FocusItem> focusItems,
            final List<AttachmentRef> attachmentRefs, final JSONArray officeSelections, final String resumeRunId) {

        AgentResponse accessError = sessionAccessError(requestedSessionId, request);
        if (accessError != null) {
            response.setStatus("NOT_LOGIN".equals(accessError.getErrorCode()) ? 401 : 403);
            return immediateSseError(accessError.getMessage());
        }

        // Prevent browser buffering for real-time streaming
        response.setHeader("Cache-Control", "no-cache, no-store, must-revalidate");
        response.setHeader("X-Accel-Buffering", "no");
        response.setHeader("Pragma", "no-cache");
        response.setHeader("Expires", "0");

        // SSE concurrent connection limit per IP
        String clientIp = request.getRemoteAddr();
        if (rateLimitService != null && !rateLimitService.tryAcquireSseSlot(request)) {
            log.warn("SSE concurrent limit exceeded for IP={}, max={}", clientIp, rateLimitService.getSseMaxConcurrentPerIp());
            try {
                response.setStatus(429);
                response.setContentType("application/json");
                response.getWriter().write(
                    "{\"type\":\"error\",\"message\":\"Too many concurrent SSE connections. Maximum " +
                    rateLimitService.getSseMaxConcurrentPerIp() + " per IP.\"}");
            } catch (Exception ignored) {}
            return null;
        }

        final String capturedClientIp = clientIp;

        // ===== 认证：在请求线程内解析当前用户（后台线程不能再访问 request）=====
        User user = currentUser(request);
        if (user == null) {
            SseEmitter authEmitter = new SseEmitter(5000L);
            try {
                authEmitter.send(SseEmitter.event()
                    .data("{\"type\":\"error\",\"message\":\"NOT_LOGGED_IN\"}", MediaType.TEXT_PLAIN));
                authEmitter.complete();
            } catch (Exception ignored) {}
            if (rateLimitService != null) rateLimitService.releaseSseSlot(request);
            return authEmitter;
        }
        final String capturedUsername = user.getName();
        final String applicationContextPath = request.getContextPath();
        final String capturedJsessionid = request.getSession().getId();
        final String sessionId = requestedSessionId == null || requestedSessionId.isEmpty()
                ? capturedJsessionid : requestedSessionId;
        if (sessionService.findBySessionId(sessionId) == null) {
            sessionService.createSession(sessionId, capturedUsername, null);
        }
        // 解析用户选定的模型（在请求线程内解析，后台线程仅用值）；解析器不访问 request
        final String capturedUserId = user.getName() != null ? user.getName() : "anonymous";
        final com.DocSystem.agent.llm.ResolvedLlmConfig resolvedLlm;
        try {
            resolvedLlm = userLlmModelService == null ? null : userLlmModelService.resolve(modelId, capturedUserId);
        } catch (IllegalArgumentException invalid) {
            if (rateLimitService != null) rateLimitService.releaseSseSlot(request);
            response.setStatus(400);
            return immediateSseError(invalid.getMessage());
        }
        if (resolvedLlm == null) {
            if (rateLimitService != null) rateLimitService.releaseSseSlot(request);
            return immediateSseError("未配置可用模型，请在模型设置中添加并选择模型");
        }
        //全局模型：额度前置校验（软限额，超限文案含充值引导）
        if (resolvedLlm.globalKey != null) {
            String quotaError = checkGlobalQuota(capturedUserId, resolvedLlm.globalKey);
            if (quotaError != null) {
                if (rateLimitService != null) rateLimitService.releaseSseSlot(request);
                return immediateSseError(quotaError);
            }
        }

        log.info("SSE stream: commandLength={}, user={}, ip={}", command != null ? command.length() : 0,
                capturedUsername, clientIp);

        SseEmitter emitter = new SseEmitter(sseTimeoutSeconds * 1000L); // configurable timeout

        // T8.5.2：流式请求 requestId（供 step 审计/日志串联；后台线程是独立线程，MDC 不继承，
        // 故在后台线程内 put/remove，让 [ToolUseLoop][STEP] 日志带 requestId 关联一次请求）
        final String streamRequestId = java.util.UUID.randomUUID().toString();

        final com.DocSystem.agent.run.AgentRunService.Run run;
        try {
            run = agentRunService.start(sessionId, capturedUsername, command, officeSelections, resumeRunId);
            agentRunService.setAutoLearn(run, !Boolean.FALSE.equals(request.getAttribute("docsys.agent.autoLearn")));
        } catch (RuntimeException failure) {
            if (rateLimitService != null) rateLimitService.releaseSseSlot(request);
            return immediateSseError(failure.getMessage());
        }

        streamingExecutor.execute(() -> {
            com.DocSystem.agent.run.AgentRunService.Run next = run;
            String nextCommand = command;
            String nextResume = run.resumeContext;
            com.DocSystem.agent.llm.LLMUsageMeter.Totals meter =
                    resolvedLlm.globalKey != null ? com.DocSystem.agent.llm.LLMUsageMeter.begin() : null;
            try {
                while (next != null) {
                    executeStreamRun(next, nextCommand, nextResume, sessionId, capturedUsername,
                            capturedJsessionid, capturedUserId, applicationContextPath, capturedClientIp,
                            user, resolvedLlm, emitter, streamRequestId, operation, focusItems, attachmentRefs);
                    next = agentRunService.startNext(next);
                    if (next != null) {
                        nextCommand = agentRunService.snapshot(sessionId, capturedUsername).getString("inputQuery");
                        nextResume = next.resumeContext;
                    }
                }
            } catch (RuntimeException failure) {
                log.error("Queued run could not start", failure);
                sendSse(emitter, "{\"type\":\"error\",\"message\":"
                        + escapeJson("排队任务未能启动，请核对会话状态后重试") + "}");
                emitter.completeWithError(failure);
            } finally {
                settleGlobalUsage(meter, capturedUserId, resolvedLlm);
                emitter.complete();
            }
        });

        emitter.onCompletion(() -> {
            log.debug("SSE stream completed");
            if (rateLimitService != null) rateLimitService.releaseSseSlot(request);
        });

        emitter.onTimeout(() -> {
            log.debug("SSE stream timeout");
            if (rateLimitService != null) rateLimitService.releaseSseSlot(request);
        });

        // Note: SseEmitter.onError() not available in Spring 4.x

        return emitter;
    }

    private void executeStreamRun(com.DocSystem.agent.run.AgentRunService.Run run, String command,
            String resumeContext, String sessionId, String capturedUsername, String capturedJsessionid,
            String capturedUserId, String applicationContextPath, String capturedClientIp, User user,
            com.DocSystem.agent.llm.ResolvedLlmConfig resolvedLlm, SseEmitter emitter, String streamRequestId,
            String operation, List<AgentFocusSupport.FocusItem> focusItems, List<AttachmentRef> attachmentRefs) {
        Error fatalFailure = null;
        try {
            MDC.put("requestId", streamRequestId);
            currentRun.set(run);
            currentRunUser.set(user);
            currentContextPath.set(applicationContextPath);
            log.info("SSE stream started: requestId={}", streamRequestId);
            agentRunService.attachWorker(run);
            JSONObject started = new JSONObject(true);
            started.put("type", "start"); started.put("sessionId", sessionId);
            started.put("query", command); started.put("inputs", agentRunService.inputs(run));
            started.put("sourceInputId", agentRunService.snapshot(sessionId, capturedUsername).getString("sourceInputId"));
            started.put("steerable", false);
            JSONArray officeSelections = com.DocSystem.agent.run.AgentRunService.officeSelections();
            started.put("officeSelections", officeSelections);
            sendSse(emitter, started.toJSONString());

            Map<JSONObject, Boolean> officeAccess = new java.util.LinkedHashMap<>();
            if (!officeSelections.isEmpty()) {
                try {
                    officeAccess.putAll(com.DocSystem.agent.office.OfficeTaskScope.verifyAccess(officeSelections, getSessionClient(capturedJsessionid)));
                } catch (Exception unavailable) {
                    String message = unavailable instanceof IllegalArgumentException ? unavailable.getMessage()
                            : "无法核对选区文件权限，本次没有执行，请稍后重试";
                    agentRunService.fail(run, message);
                    sendSse(emitter, "{\"type\":\"error\",\"message\":" + escapeJson(message) + "}");
                    return;
                }
            }

            // ===== P1：「@」关注对象 + 「/」操作 =====
            // 1) 可见性校验（剔除无权限/已不存在的仓库）
            // 2) 渲染「本轮关注对象/操作/约束」并注入用户消息（仅本轮有效；同时随会话历史落库，续接可用）
            String focusNotice = null;
            List<AgentFocusSupport.FocusItem> verifiedFocus = focusItems;
            if (focusItems != null && !focusItems.isEmpty()) {
                verifiedFocus = verifyFocusItems(focusItems, capturedJsessionid);
                int dropped = focusItems.size() - verifiedFocus.size();
                if (dropped > 0) {
                    focusNotice = "已忽略 " + dropped + " 个无权限或已不存在的关注对象";
                }
            }
            String userText = command;
            if (command != null && command.toLowerCase().trim().startsWith("chat ")) {
                userText = command.substring(5).trim();
            }
            // ===== P2：本轮附件（临时文件，非仓库；只认会话目录里真实存在的）=====
            List<com.DocSystem.agent.attachment.AgentAttachmentSupport.Item> attachmentItems =
                    verifyAttachments(attachmentRefs, capturedUserId, sessionId);
            String attachNotice = null;
            if (attachmentRefs != null && attachmentRefs.size() > attachmentItems.size()) {
                attachNotice = "已忽略 " + (attachmentRefs.size() - attachmentItems.size())
                        + " 个不存在或已过期的附件";
            }
            String notice = focusNotice;
            if (attachNotice != null) {
                notice = (notice == null ? "" : notice + "；") + attachNotice;
            }
            List<String> attachLines = renderAttachmentLines(attachmentItems);
            currentAttachments.set(attachmentItems);
            String focusCommand = AgentFocusSupport.buildUserMessage(userText, verifiedFocus,
                    operation, notice, attachLines);
            String historyCommand = focusCommand;
            if (resumeContext != null) {
                agentRunService.verifyInheritedText(run, getSessionClient(capturedJsessionid));
                focusCommand = agentRunService.continuationContext(run) + "\n\n" + focusCommand;
            } else {
                focusCommand += com.DocSystem.agent.office.OfficeTaskScope.prompt(officeSelections);
            }
            if (verifiedFocus != null) for (AgentFocusSupport.FocusItem focus : verifiedFocus) {
                if (!AgentFocusSupport.KIND_FILE.equals(focus.getKind())
                        || !com.DocSystem.common.FileUtil.isOffice(com.DocSystem.common.FileUtil.getFileSuffix(focus.getName()))) continue;
                JSONObject target = new JSONObject();
                target.put("vid", focus.getVid());
                target.put("path", AgentFocusSupport.normalizePath(focus.getPath()));
                target.put("name", focus.getName());
                if (officeAccess.containsKey(target)) continue;
                JSONObject reply = getSessionClient(capturedJsessionid).getOfficeAccess(focus.getVid(), target.getString("path"), focus.getName());
                if (reply.getBooleanValue("success")) officeAccess.put(target, reply.getJSONObject("data").getBooleanValue("editable"));
            }
            List<JSONObject> readOnly = new ArrayList<>();
            officeAccess.forEach((target, editable) -> { if (!editable) readOnly.add(target); });
            if (!readOnly.isEmpty()) {
                focusCommand += "\n\n【本轮文件权限】以下文件只读。可以读取、回答问题和定位。不要编辑、删除、移动或重命名这些文件。"
                        + "用户明确要求写入其他位置时，按该目标的权限继续。\n" + JSON.toJSONString(readOnly);
            }
            agentRunService.setQuery(run, focusCommand);
            if (focusNotice != null) {
                sendSse(emitter, "{\"type\":\"notice\",\"message\":" + escapeJson(focusNotice) + "}");
            }
            if (attachNotice != null) {
                sendSse(emitter, "{\"type\":\"notice\",\"message\":" + escapeJson(attachNotice) + "}");
            }
            if (operation != null || (verifiedFocus != null && !verifiedFocus.isEmpty())) {
                log.info("focus: operation={}, items={}, kept={}", operation,
                        focusItems != null ? focusItems.size() : 0,
                        verifiedFocus != null ? verifiedFocus.size() : 0);
            }
            if (!attachmentItems.isEmpty()) {
                log.info("attachments: requested={}, kept={}",
                        attachmentRefs != null ? attachmentRefs.size() : 0, attachmentItems.size());
            }

            String lowerCmd = command.toLowerCase().trim();
            boolean isAiChat = !toolLoopEnabled && (lowerCmd.startsWith("chat ") ||
                               lowerCmd.startsWith("问") ||
                               lowerCmd.startsWith("关于") ||
                               lowerCmd.equals("chat"));
            // These commands are NOT AI chat — route to SubAgent CLI handlers instead
            boolean isCliCommand = lowerCmd.equals("banner") || lowerCmd.equals("status") ||
                                   lowerCmd.equals("help") || lowerCmd.equals("config") ||
                                   lowerCmd.startsWith("help-") || lowerCmd.startsWith("list-") ||
                                   lowerCmd.startsWith("search ") || lowerCmd.startsWith("create-") ||
                                   lowerCmd.startsWith("delete-") || lowerCmd.startsWith("get-") ||
                                   lowerCmd.startsWith("download-") || lowerCmd.startsWith("upload-") ||
                                   lowerCmd.startsWith("move-") || lowerCmd.startsWith("copy-") ||
                                   lowerCmd.startsWith("rename-") || lowerCmd.startsWith("lock-") ||
                                   lowerCmd.startsWith("unlock-") || lowerCmd.startsWith("repos-") ||
                                   lowerCmd.equals("login") || lowerCmd.equals("logout") ||
                                   lowerCmd.equals("whoami") || lowerCmd.equals("models") ||
                                   lowerCmd.startsWith("chat-with-docs") || lowerCmd.equals("ai-models");

            if (isAiChat && !isCliCommand && llmService != null) {
                String message = focusCommand;

                String effectiveSession = sessionId != null ? sessionId : "stream-" + System.currentTimeMillis();
                StringBuilder fullContent = new StringBuilder();
                StringBuilder reasoningAccum = new StringBuilder();

                try {
                    // 构建消息列表（T7.1.1）：软化 system + DB 历史（最近 20 条 user/assistant）+ 当前消息
                    List<Map<String, String>> chatMessages = new ArrayList<>();
                    Map<String, String> sysMsg = new HashMap<>();
                    sysMsg.put("role", "system");
                    sysMsg.put("content", "DocSys document management context: help users with documents, " +
                            "repositories, and related tasks. Be concise and helpful. " +
                            "You do not know what model or architecture you run on — " +
                            "if asked, say you are an assistant in DocSys and focus on the user's needs.");
                    chatMessages.add(sysMsg);
                    if (conversationHistoryService != null) {
                        List<com.DocSystem.agent.session.SessionMessageEntity> history =
                                conversationHistoryService.getHistory(effectiveSession);
                        if (history != null && !history.isEmpty()) {
                            int start = Math.max(0, history.size() - 20);
                            for (int i = start; i < history.size(); i++) {
                                com.DocSystem.agent.session.SessionMessageEntity m = history.get(i);
                                String role = m.getRole();
                                if (!"user".equals(role) && !"assistant".equals(role)) continue;
                                Map<String, String> histMsg = new HashMap<>();
                                histMsg.put("role", role);
                                histMsg.put("content", m.getContent() != null ? m.getContent() : "");
                                chatMessages.add(histMsg);
                            }
                        }
                    }
                    Map<String, String> chatUserMsg = new HashMap<>();
                    chatUserMsg.put("role", "user");
                    chatUserMsg.put("content", message);
                    chatMessages.add(chatUserMsg);

                    // 真流式 + reasoning 分离（T7.1.2）
                    Iterator<com.DocSystem.agent.llm.StreamChunk> chunks =
                            llmService.streamChatChunks(chatMessages, resolvedLlm);
                    while (chunks.hasNext()) {
                        com.DocSystem.agent.llm.StreamChunk chunk = chunks.next();
                        if (chunk.isDone()) break;
                        if (chunk.isReasoning()) {
                            reasoningAccum.append(chunk.content);
                            sendSse(emitter, "{\"type\":\"reasoning\",\"content\":" + escapeJson(chunk.content) + "}");
                        } else if (chunk.isText()) {
                            fullContent.append(chunk.content);
                            sendSse(emitter, "{\"type\":\"text\",\"content\":" + escapeJson(chunk.content) + "}");
                        }
                    }
                } catch (Exception e) {
                    log.warn("isAiChat streaming failed: {}", e.getMessage());
                    // Key 无效/积分不足等接入问题 → 给可操作的提示；并把 run 落到失败终态，
                    // 否则前端轮询一直看到 running，气泡会永远停在“AI 正在思考”
                    com.DocSystem.agent.llm.LlmHttpException llmFailure =
                            com.DocSystem.agent.llm.LlmHttpException.unwrap(e);
                    String hint = llmFailure != null ? llmFailure.userHint() : null;
                    String failureText = hint != null
                            ? hint + "。本次对话未完成，请处理模型问题后重试。"
                            : "AI 流式响应失败: " + e.getMessage();
                    try {
                        agentRunService.fail(run, failureText);
                        if (conversationHistoryService != null) {
                            conversationHistoryService.saveExchange(effectiveSession, message, failureText);
                        }
                    } catch (RuntimeException finalizeFailure) {
                        log.warn("isAiChat failure finalization failed: {}", finalizeFailure.getMessage());
                    }
                    sendSse(emitter, "{\"type\":\"error\",\"message\":" + escapeJson(failureText) + "}");
                        return;
                }

                // D10：**先落库、再推送**。客户端可能早已断开（用户离开网络去别处、
                // 稍后才回来批准），此时 send 会失败/被吞 —— 但会话历史里必须有这条回答，
                // 否则"批准了却看不到结果"。落库自身失败也不阻断后续推送。
                try {
                    if (conversationHistoryService != null) {
                        conversationHistoryService.saveExchange(effectiveSession, message,
                                fullContent.toString(), reasoningAccum.toString());
                    }
                } catch (Exception e) {
                    log.warn("saveExchange failed (answer not persisted): {}", e.getMessage());
                }
                sendSse(emitter, "{\"type\":\"done\",\"fullContent\":" + escapeJson(fullContent.toString()) + "}");
                agentRunService.finish(run, AgentResponse.ok(fullContent.toString()));

            } else {
                // Non-AI command: execute and stream result
                // ===== ToolUseLoop：全局开启时走工具推理（SSE 真流式 + 确认推送） =====
                if (toolLoopEnabled && llmService != null) {
                    StreamingLoopOutcome outcome = null;
                    try {
                        outcome = runToolLoopStreamingWithSse(
                                focusCommand, capturedUsername, capturedJsessionid, sessionId, resolvedLlm, emitter);
                    } catch (Exception ex) {
                        com.DocSystem.agent.run.RunCancellation.checkCurrent();
                        log.warn("ToolUseLoop SSE execution failed: {}",
                                com.DocSystem.agent.audit.AuditLogSanitizer.failure(ex));
                    }
                    if (outcome != null && outcome.response != null) {
                        com.DocSystem.agent.run.RunCancellation.checkCurrent();
                        AgentResponse toolResp = outcome.response;
                        sendSse(emitter, "{\"type\":\"ready\",\"steerable\":false}");
                        toolResp.setMessage(toolResp.getMessage() + agentRunService.screenshotFooter(run));
                        JSONArray decisions = agentRunService.businessDecisions(run);
                        boolean llmUnavailable = "true".equals(toolResp.getMetadata().get("llmUnavailable"));
                        if (!"awaiting_decision".equals(toolResp.getMetadata().get("status")) && !llmUnavailable) {
                            // 大模型接入已判定不可用（Key/积分/限流）时跳过收尾复核：
                            // 复核本身也是一次 LLM 调用，注定失败且只会拖长“思考中”的观感
                            sendSse(emitter, "{\"type\":\"notice\",\"message\":\"正在核对本次任务要求与执行回执\"}");
                            JSONObject evidence = agentRunService.snapshot(sessionId, capturedUsername);
                            if (!decisions.isEmpty()) evidence.put("businessDecisions", decisions);
                            com.DocSystem.agent.run.TaskCompletionReview.apply(toolResp, evidence, outcome.reviewEvidence,
                                    currentAttachments.get(), capturedUsername, llmService, resolvedLlm);
                        }
                        String responseText = toolResp.isSuccess()
                                ? toolResp.getMessage() : "错误: " + toolResp.getMessage();
                        String completionWarning = null;
                        try {
                            String learningWarning = agentRunService.finish(run, toolResp);
                            responseText = toolResp.getMessage();
                            if (learningWarning != null) completionWarning = completionWarning == null
                                    ? learningWarning : completionWarning + " " + learningWarning;
                        } catch (RuntimeException failure) {
                            completionWarning = "执行结果已取得，但任务收尾状态保存失败；请先核对已执行操作，不要重复提交。";
                            log.warn("Run finalization failed after execution: {}",
                                    com.DocSystem.agent.audit.AuditLogSanitizer.failure(failure));
                        }
                        try {
                            if (conversationHistoryService != null) {
                                JSONObject history = outcome.processStepsJson == null ? new JSONObject(true)
                                        : JSON.parseObject(outcome.processStepsJson);
                                history.put("officeChanges", toolResp.getMetadata().get("officeChanges"));
                                history.put("runStatus", toolResp.getMetadata().get("status"));
                                if (!officeSelections.isEmpty()) history.put("officeSelections", officeSelections);
                                conversationHistoryService.saveExchange(
                                        sessionId != null ? sessionId : capturedJsessionid,
                                        historyCommand, responseText, outcome.reasoning, history.toJSONString());
                            }
                        } catch (RuntimeException failure) {
                            String historyWarning = "执行结果已取得，但会话历史保存失败；不要重复提交已执行的操作。";
                                if (agentRunService.inputs(run).stream().anyMatch(value -> {
                                    JSONObject input = (JSONObject) value;
                                    return "queue".equals(input.getString("mode")) && "pending".equals(input.getString("status"));
                                })) {
                                    agentRunService.cancel(sessionId, capturedUsername, run.id);
                                    historyWarning += " 后续排队消息已取消，请核对本轮结果后再发送。";
                                }
                            completionWarning = completionWarning == null ? historyWarning
                                    : completionWarning + " " + historyWarning;
                            log.warn("Run history finalization failed: {}",
                                    com.DocSystem.agent.audit.AuditLogSanitizer.failure(failure));
                        }
                        if (completionWarning != null) {
                            toolResp.getMetadata().put("completionWarning", completionWarning);
                            responseText += "\n\n收尾警告：" + completionWarning;
                        }
                        // An execution outcome is final: persistence/learning failures never replay it.
                        String meta = JSON.toJSONString(toolResp.getMetadata());
                        sendSse(emitter, "{\"type\":\"done\",\"fullContent\":" + escapeJson(responseText) +
                                ",\"meta\":" + meta + "}");
                        return;
                    }
                    if (!officeSelections.isEmpty() || !agentRunService.businessDecisions(run).isEmpty() || agentRunService.hasToolSteps(run)) {
                        String message = "工具执行已开始，但未取得完整结果。已执行的操作保留，请核对任务进度后继续；不会自动重跑原请求。";
                        agentRunService.fail(run, message);
                        if (conversationHistoryService != null) conversationHistoryService.saveExchange(sessionId, historyCommand, message);
                        sendSse(emitter, "{\"type\":\"error\",\"message\":" + escapeJson(message) + "}");
                        return;
                    }
                    log.warn("ToolUseLoop SSE path returned no outcome, falling back to legacy");
                    com.DocSystem.agent.orchestrator.MainAgent.logLegacyFallback(
                            "sse-tool-loop-returned-null", null);
                    com.DocSystem.agent.orchestrator.MainAgent.markToolLoopAttempted();
                }

                // Per D-12, D-13: Write operations require SSE confirmation
                lowerCmd = command.toLowerCase().trim();
                String operationType = extractOperationType(lowerCmd);
                boolean isWriteOp = auditLogService != null && auditLogService.isWriteOperation(operationType);

                if (isWriteOp) {
                    // Per D-13: Emit SSE confirm event and wait for user approval
                    String userId = capturedUsername;
                    String effectiveSession = capturedJsessionid;
                    String traceId = MDC.get("traceId");

                    // Build params for audit log
                    Map<String, String> params = new HashMap<>();
                    params.put("command", command);
                    params.put("operation", operationType);

                    // ⚠️ token 必须用**落库那一个**（原来先自己 UUID.randomUUID() 再建审计、
                    //    把审计返回的 token 丢掉 ⇒ 等待时永远查不到该行，被当成"拒绝"）
                    String confirmToken = auditLogService.createPendingEntry(userId, effectiveSession,
                            operationType, params, capturedClientIp, traceId);
                    if (confirmToken == null) {
                        log.warn("Cannot create pending audit for operation '{}' — refusing", operationType);
                        sendSse(emitter, "{\"type\":\"error\",\"message\":" + escapeJson(
                                "无法创建确认请求，操作已取消。") + "}");
                        return;
                    }

                    // Emit SSE confirm event (per D-13: SSE pause + frontend confirm dialog)
                    String confirmMessage = buildConfirmMessage(operationType, command);
                    sendSse(emitter, "{\"type\":\"confirm\",\"confirmToken\":\"" + confirmToken +
                          "\",\"operation\":\"" + operationType +
                          "\",\"message\":" + escapeJson(confirmMessage) + "}");

                    // 等待用户确认（D5：不设时限、到点不做任何决定；D10：复用挂起上限，
                    // 2026-10-10 起按会话分名额）
                    if (!com.DocSystem.agent.tool.AuditWriteConfirmGate.tryAcquirePendingSlot(effectiveSession)) {
                        log.warn("Too many pending confirmations — refusing operation '{}'", operationType);
                        sendSse(emitter, "{\"type\":\"error\",\"message\":" + escapeJson(
                                com.DocSystem.agent.tool.AuditWriteConfirmGate
                                        .pendingBusyMessage(effectiveSession)) + "}");
                        return;
                    }
                    boolean approved;
                    try {
                        approved = waitForConfirmation(confirmToken, 0, TimeUnit.SECONDS);
                    } finally {
                        com.DocSystem.agent.tool.AuditWriteConfirmGate.releasePendingSlot(effectiveSession);
                    }
                    if (!approved) {
                        sendSse(emitter, "{\"type\":\"error\",\"message\":\"操作被拒绝\"}");
                        return;
                    }
                    log.info("User confirmed write operation: confirmToken={}, operation={}",
                            com.DocSystem.agent.tool.AuditWriteConfirmGate.maskToken(confirmToken),
                            operationType);
                }

                AgentResponse result;
                try {
                    result = runCommand(command, capturedUsername, capturedJsessionid, resolvedLlm);
                } catch (Exception ex) {
                    log.error("executeInternal failed", ex);
                    sendSse(emitter, "{\"type\":\"error\",\"message\":" + escapeJson("执行失败: " + ex.getMessage()) + "}");
                        return;
                }

                // Mark operation completed in audit log
                if (isWriteOp) {
                    String resultMessage = result.isSuccess() ? "Completed successfully" : result.getMessage();
                    if (result.isSuccess()) {
                        auditLogService.markCompleted(operationType, resultMessage);
                    } else {
                        auditLogService.markFailed(operationType, resultMessage);
                    }
                }

                agentRunService.finish(run, result);
                String responseText = result.getMessage();

                // Stream in small chunks（sendSse：客户端断开也不抛，避免中断整个流程）
                int chunkSize = 5;
                for (int i = 0; i < responseText.length(); i += chunkSize) {
                    int end = Math.min(i + chunkSize, responseText.length());
                    String part = responseText.substring(i, end);
                    sendSse(emitter, "{\"type\":\"chunk\",\"content\":" + escapeJson(part) + "}");
                    if (i + chunkSize < responseText.length()) {
                        Thread.sleep(15); // typing effect delay
                    }
                }

                // D10：**先落库、再推送**（客户端可能已断开；结果必须能在会话历史里回看）
                try {
                    if (conversationHistoryService != null) {
                        conversationHistoryService.saveExchange(
                                sessionId != null ? sessionId : capturedJsessionid,
                                command, responseText);
                    }
                } catch (Exception e) {
                    log.warn("saveExchange failed (answer not persisted): {}", e.getMessage());
                }
                sendSse(emitter, "{\"type\":\"done\",\"fullContent\":" + escapeJson(responseText) +
                        ",\"meta\":" + JSON.toJSONString(result.getMetadata()) + "}");
            }
        } catch (java.util.concurrent.CancellationException cancelled) {
            // The cancellation token remains set; clear interruption so terminal I/O can finish.
            Thread.interrupted();
            agentRunService.fail(run, "任务已停止");
            JSONObject state = agentRunService.snapshot(sessionId, capturedUsername);
            String answer = state != null ? state.getString("answer") : "";
            String message = (answer == null ? "" : answer) + "\n任务已停止，已生效的操作保留。";
            if (conversationHistoryService != null) {
                conversationHistoryService.saveExchange(sessionId, command, message);
            }
            sendSse(emitter, "{\"type\":\"cancelled\",\"fullContent\":" + escapeJson(message) + "}");
        } catch (Error fatal) {
            fatalFailure = fatal;
            String message = "工具执行、核验或任务收尾因致命错误（" + fatal.getClass().getSimpleName()
                    + "）终止。已生效的操作保留，请先核对结果，不要重复写入；后续排队任务已停止。";
            try {
                message = agentRunService.failFatal(run, fatal);
            } catch (RuntimeException | Error finalizationFailure) {
                if (finalizationFailure != fatal) fatal.addSuppressed(finalizationFailure);
            }
            try {
                emitter.send(SseEmitter.event().data("{\"type\":\"error\",\"runId\":" + escapeJson(run.id)
                        + ",\"message\":" + escapeJson(message) + "}", MediaType.TEXT_PLAIN));
            } catch (Exception | Error sendFailure) {
                if (sendFailure != fatal) fatal.addSuppressed(sendFailure);
            }
            throw fatal;
        } catch (Exception e) {
            agentRunService.fail(run, "任务执行失败，请查看任务进度后重试");
            log.error("SSE stream error", e);
            try {
                emitter.send(SseEmitter.event()
                    .data("{\"type\":\"error\",\"message\":" + escapeJson(e.getMessage()) + "}", MediaType.TEXT_PLAIN));
            } catch (Exception ignored) {}
        } finally {
            try {
                if (fatalFailure == null && agentRunService.isCurrent(run)) {
                    agentRunService.fail(run, "任务未正常完成，请核对已执行操作后继续");
                }
            } finally {
                try {
                    agentRunService.detachWorker(run);
                } catch (RuntimeException | Error cleanupFailure) {
                    if (fatalFailure == null) throw cleanupFailure;
                    if (cleanupFailure != fatalFailure) fatalFailure.addSuppressed(cleanupFailure);
                } finally {
                    currentRun.remove();
                    currentAttachments.remove();
                    currentRunUser.remove();
                    currentContextPath.remove();
                    MDC.remove("requestId");
                }
            }
        }
    }

    private static String escapeJson(String s) {
        if (s == null) return "\"\"";
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t") + "\"";
    }

    /**
     * List available commands/skills
     * Returns all registered skills, filtered by visibility for authenticated users.
     * Normal users only see their own skills (PRIVATE with creator match).
     * Admin users see all skills.
     */
    @GetMapping("/skills")
    public AgentResponse listSkills(HttpServletRequest request) {
        try {
            JSONObject page = skillCatalog.search(currentUser(request), request.getParameter("query"),
                    request.getParameter("offset") == null ? 0 : Integer.parseInt(request.getParameter("offset")),
                    request.getParameter("limit") == null ? 100 : Integer.parseInt(request.getParameter("limit")), true);
            page.put("skills", page.get("items"));
            return AgentResponse.ok(page);
        } catch (Exception failure) {
            return AgentResponse.error("无法读取技能列表：" + failure.getMessage());
        }
    }

    /**
     * 上传并安装技能包（支持 zip 或文件夹）
     * agentskills.io 规范要求：
     * - skill.md (必需): 技能定义，含 YAML frontmatter
     * - agent.md (可选): Agent 行为定义
     * - .permissions (可选): 权限要求
     */
    @PostMapping("/skills/upload")
    public AgentResponse uploadSkill(@RequestParam("file") MultipartFile file,
            @RequestParam(value = "skillId", required = false) String providedSkillId,
            @RequestParam(value = "visibility", required = false, defaultValue = "PRIVATE") String visibility,
            HttpServletRequest request) {
        if (providedSkillId != null && !providedSkillId.trim().isEmpty()) {
            return AgentResponse.error("安装会生成新的私人技能标识，不覆盖已有技能");
        }
        if (!"PRIVATE".equals(visibility)) return AgentResponse.error("先安装私人技能，管理员可在审阅后公开发布");
        try (java.io.InputStream input = file.getInputStream()) {
            return AgentResponse.ok("技能已安装").withData(skillInstaller.install(currentUser(request), file.getOriginalFilename(), input));
        } catch (Exception failure) {
            return AgentResponse.error("技能安装失败：" + failure.getMessage());
        }
    }

    @PostMapping("/skills/validate")
    public AgentResponse validateSkill(@RequestParam("file") MultipartFile file) {
        try {
            if (file.isEmpty()) {
                return AgentResponse.error("文件不能为空");
            }

            String fileName = file.getOriginalFilename() != null ? file.getOriginalFilename() : "";
            List<String> errors = new ArrayList<>();
            List<String> warnings = new ArrayList<>();
            Map<String, Object> info = new HashMap<>();

            info.put("fileName", fileName);
            info.put("fileSize", file.getSize());

            if (fileName.toLowerCase().endsWith(".zip")) {
                // 检查 zip 内容
                byte[] bytes = file.getBytes();
                Path tempZip = Files.createTempFile("skill_validate_", ".zip");
                Files.write(tempZip, bytes);

                try (java.util.zip.ZipInputStream zis =
                        new java.util.zip.ZipInputStream(Files.newInputStream(tempZip))) {
                    java.util.zip.ZipEntry entry;
                    boolean hasSkillMd = false;
                    boolean hasAgentMd = false;
                    boolean hasPermissions = false;

                    while ((entry = zis.getNextEntry()) != null) {
                        String name = entry.getName().toLowerCase();
                        if (name.endsWith("skill.md")) hasSkillMd = true;
                        if (name.endsWith("agent.md")) hasAgentMd = true;
                        if (name.endsWith(".permissions")) hasPermissions = true;
                        zis.closeEntry();
                    }

                    if (!hasSkillMd) {
                        errors.add("缺少必需文件: skill.md (agentskills.io 规范要求)");
                    }
                    if (!hasAgentMd) {
                        warnings.add("缺少可选文件: agent.md (建议包含 Agent 行为定义)");
                    }
                    if (!hasPermissions) {
                        warnings.add("缺少可选文件: .permissions (建议包含权限要求)");
                    }

                    info.put("hasSkillMd", hasSkillMd);
                    info.put("hasAgentMd", hasAgentMd);
                    info.put("hasPermissions", hasPermissions);
                } finally {
                    Files.deleteIfExists(tempZip);
                }
            } else if (fileName.toLowerCase().endsWith(".md")) {
                // 检查 skill.md 内容
                String content = new String(file.getBytes());
                if (!content.contains("---")) {
                    errors.add("skill.md 缺少 YAML frontmatter (--- 分隔符)");
                }
                if (!content.contains("name:")) {
                    errors.add("skill.md 缺少 name 字段");
                }
                if (!content.contains("description:")) {
                    warnings.add("skill.md 缺少 description 字段");
                }
            } else {
                errors.add("仅支持 .zip 技能包或 .md 技能定义文件");
            }

            boolean valid = errors.isEmpty();
            info.put("valid", valid);
            info.put("errors", errors);
            info.put("warnings", warnings);

            if (valid && !warnings.isEmpty()) {
                Map<String, Object> warnData = new HashMap<>();
                warnData.put("valid", true);
                warnData.put("info", info);
                warnData.put("warnings", warnings);
                return AgentResponse.ok("验证通过（有建议）").withData(warnData);
            } else if (valid) {
                Map<String, Object> validData = new HashMap<>();
                validData.put("valid", true);
                validData.put("info", info);
                return AgentResponse.ok("验证通过，符合 agentskills.io 规范").withData(validData);
            } else {
                Map<String, Object> errData = new HashMap<>();
                errData.put("valid", false);
                errData.put("info", info);
                errData.put("errors", errors);
                return AgentResponse.error("验证失败").withData(errData);
            }

        } catch (Exception e) {
            log.error("Skill validation failed", e);
            return AgentResponse.error("验证失败: " + e.getMessage());
        }
    }

    /**
     * 启用/禁用技能
     */
    @PostMapping("/skills/toggle")
    public AgentResponse toggleSkill(@RequestBody Map<String, Object> body, HttpServletRequest request) {
        if (!(body.get("enabled") instanceof Boolean)) return AgentResponse.error("enabled 必须为布尔值");
        try {
            return AgentResponse.ok(skillCatalog.setEnabled(currentUser(request), (String) body.get("skillId"),
                    (Boolean) body.get("enabled")));
        } catch (Exception failure) { return AgentResponse.error(failure.getMessage()); }
    }

    /**
     * P1：读取当前会话的权限模式与已授权规则（前端模式 chip 用）。
     *
     * <p>返回：当前模式（含 label/description）、全部可选档位、会话内规则条数、以及
     * 管理员开关状态（P3 接入前默认允许"全部允许"档）。</p>
     */
    @GetMapping("/permission")
    public AgentResponse getPermission(
            @RequestParam(value = "sessionId", required = false) String sessionId,
            HttpServletRequest request) {
        AgentResponse accessError = sessionAccessError(sessionId, request);
        if (accessError != null) return accessError;
        try {
            String sid = resolvePermissionSessionId(sessionId, request);
            com.DocSystem.agent.permission.PermissionMode mode =
                    permissionStore != null
                            ? permissionStore.getMode(sid)
                            : com.DocSystem.agent.permission.PermissionMode.DEFAULT;
            java.util.List<com.DocSystem.agent.permission.PermissionRule> rules =
                    permissionStore != null ? permissionStore.getRules(sid) : java.util.Collections.emptyList();
            java.util.List<Map<String, String>> modes = new java.util.ArrayList<>();
            for (com.DocSystem.agent.permission.PermissionMode m
                    : com.DocSystem.agent.permission.PermissionMode.values()) {
                Map<String, String> item = new HashMap<>();
                item.put("id", m.id);
                item.put("label", m.label);
                item.put("description", m.description);
                modes.add(item);
            }
            java.util.List<String> ruleTexts = new java.util.ArrayList<>();
            for (com.DocSystem.agent.permission.PermissionRule r : rules) {
                ruleTexts.add(r.describe());
            }
            Map<String, Object> data = new HashMap<>();
            data.put("mode", mode.id);
            data.put("label", mode.label);
            data.put("description", mode.description);
            data.put("modes", modes);
            data.put("rules", ruleTexts);
            data.put("absoluteGuarded",
                    new java.util.ArrayList<>(com.DocSystem.agent.permission.ToolRiskCatalog.ABSOLUTE_GUARDED));
            return AgentResponse.ok(data);
        } catch (Exception e) {
            log.warn("getPermission failed: {}", e.getMessage());
            return AgentResponse.error("读取权限模式失败: " + e.getMessage());
        }
    }

    /**
     * P1：切换当前会话的权限模式（计划 / 手动 / 自动 / 全部允许）。
     *
     * <p>会话级存储（{@code agent_sessions.metadata.permissionMode}）；非法值拒绝；
     * 未登录也能读默认模式，但切换需要登录（与写操作一致）。</p>
     */
    @PostMapping("/permission/mode")
    public AgentResponse setPermissionMode(
            @RequestParam("mode") String mode,
            @RequestParam(value = "sessionId", required = false) String sessionId,
            HttpServletRequest request) {
        AgentResponse accessError = sessionAccessError(sessionId, request);
        if (accessError != null) return accessError;
        try {
            com.DocSystem.agent.permission.PermissionMode target =
                    com.DocSystem.agent.permission.PermissionMode.fromId(mode);
            if (target == null) {
                return AgentResponse.error("非法权限模式: " + mode);
            }
            if (permissionStore == null) {
                return AgentResponse.error("权限模式不可用（服务未装配）");
            }
            String sid = resolvePermissionSessionId(sessionId, request);
            if (!permissionStore.setMode(sid, target)) {
                return AgentResponse.error("切换权限模式失败（会话不存在）");
            }
            Map<String, Object> data = new HashMap<>();
            data.put("mode", target.id);
            data.put("label", target.label);
            data.put("sessionId", sid);
            return AgentResponse.ok(data);
        } catch (Exception e) {
            log.warn("setPermissionMode failed: {}", e.getMessage());
            return AgentResponse.error("切换权限模式失败: " + e.getMessage());
        }
    }

    /**
     * P1：清空本会话已授权规则（模式 chip 里"清空授权"用） */    @PostMapping("/permission/rules/clear")
    public AgentResponse clearPermissionRules(
            @RequestParam(value = "sessionId", required = false) String sessionId,
            HttpServletRequest request) {
        AgentResponse accessError = sessionAccessError(sessionId, request);
        if (accessError != null) return accessError;
        try {
            if (permissionStore == null) {
                return AgentResponse.error("权限模式不可用（服务未装配）");
            }
            String sid = resolvePermissionSessionId(sessionId, request);
            permissionStore.clearRules(sid);
            return AgentResponse.ok(Collections.singletonMap("cleared", "true"));
        } catch (Exception e) {
            return AgentResponse.error("清空授权失败: " + e.getMessage());
        }
    }

    /**
     * P3：读取管理员全局配置（设置弹窗"管理员"分区用）。
     *
     * <p>非管理员只拿到 {@code isAdmin=false}（其余字段不下发）。</p>
     *
     * <p><b>不含提示词</b>：{@code system_prompt_override}/{@code system_prompt_suffix} 的
     * 唯一编辑入口是管理后台「提示词管理」页（{@code WebRoot/manager/tmpl/promptConfig.html}，
     * 走 {@code GET/POST /agent/config/system-prompt}），此处不重复提供，避免双入口口径分叉。</p>
     */
    @GetMapping("/config/admin-permission")
    public AgentResponse getAdminPermissionConfig(HttpServletRequest servletRequest) {
        Map<String, Object> data = new HashMap<>();
        User user = currentUser(servletRequest);
        boolean admin = user != null && isSystemAdmin(user);
        data.put("isAdmin", admin);
        if (!admin) {
            return AgentResponse.ok(data);
        }
        int maxTurns = com.DocSystem.agent.orchestrator.ToolUseLoop.MAX_TURNS;
        java.util.List<String> extra = java.util.Collections.emptyList();
        if (agentConfigService != null) {
            try {
                String mt = agentConfigService.getGlobal(
                        com.DocSystem.agent.config.AgentConfigService.KEY_AGENT_MAX_TURNS);
                if (mt != null && !mt.trim().isEmpty()) {
                    maxTurns = Integer.parseInt(mt.trim());
                }
                extra = com.DocSystem.agent.permission.PermissionConfig.parseToolList(
                        agentConfigService.getGlobal(
                                com.DocSystem.agent.config.AgentConfigService.KEY_AGENT_ABSOLUTE_GUARDED_EXTRA));
            } catch (Exception e) {
                log.warn("读取管理员权限配置失败: {}", e.getMessage());
            }
        }
        data.put("maxTurns", maxTurns);
        data.put("absoluteGuarded",
                new java.util.ArrayList<>(com.DocSystem.agent.permission.ToolRiskCatalog.ABSOLUTE_GUARDED));
        data.put("absoluteGuardedExtra", extra);
        return AgentResponse.ok(data);
    }

    /**
     * P3：保存管理员全局配置（仅管理员；白名单键，逐项校验）。
     *
     * <p>可传：{@code maxTurns} (0 = unlimited; otherwise 5~1000)、{@code absoluteGuardedExtra}（逗号分隔工具名，
     * 仅限字母数字下划线）。
     * <b>提示词不在此处</b>（见 {@link #getAdminPermissionConfig}）：若仍传
     * {@code systemPromptOverride}/{@code systemPromptSuffix} 则**显式报错**——避免旧缓存页面
     * 把提示词编辑静默丢弃后仍提示"保存成功"。</p>
     */
    @PostMapping("/config/admin-permission")
    public AgentResponse saveAdminPermissionConfig(
            @RequestParam(value = "maxTurns", required = false) String maxTurns,
            @RequestParam(value = "absoluteGuardedExtra", required = false) String absoluteGuardedExtra,
            @RequestParam(value = "systemPromptOverride", required = false) String systemPromptOverride,
            @RequestParam(value = "systemPromptSuffix", required = false) String systemPromptSuffix,
            HttpServletRequest servletRequest) {
        if (systemPromptOverride != null || systemPromptSuffix != null) {
            return AgentResponse.error("提示词不在此处配置，请在管理后台「提示词管理」中修改");
        }
        User user = currentUser(servletRequest);
        if (user == null) {
            return AgentResponse.error("NOT_LOGGED_IN");
        }
        if (!isSystemAdmin(user)) {
            return AgentResponse.error("仅管理员可修改全局权限配置");
        }
        if (agentConfigService == null) {
            return AgentResponse.error("配置服务不可用");
        }
        try {
            if (maxTurns != null && !maxTurns.trim().isEmpty()) {
                int n;
                try {
                    n = Integer.parseInt(maxTurns.trim());
                } catch (NumberFormatException nfe) {
                    return AgentResponse.error("执行上限必须是整数");
                }
                if (n != 0 && (n < com.DocSystem.agent.orchestrator.ToolUseLoop.MIN_TURNS
                        || n > com.DocSystem.agent.orchestrator.ToolUseLoop.MAX_TURNS_LIMIT)) {
                    return AgentResponse.error("执行上限必须为 0（不限轮数）或 5~1000");
                }
                agentConfigService.setGlobal(
                        com.DocSystem.agent.config.AgentConfigService.KEY_AGENT_MAX_TURNS, String.valueOf(n));
            }
            if (absoluteGuardedExtra != null) {
                java.util.List<String> names = com.DocSystem.agent.permission.PermissionConfig
                        .parseToolList(absoluteGuardedExtra);
                java.util.List<String> bad = com.DocSystem.agent.permission.PermissionConfig
                        .invalidToolNames(names);
                if (!bad.isEmpty()) {
                    return AgentResponse.error("工具名不合法: " + bad);
                }
                agentConfigService.setGlobal(
                        com.DocSystem.agent.config.AgentConfigService.KEY_AGENT_ABSOLUTE_GUARDED_EXTRA,
                        String.join(",", names));
            }
            com.DocSystem.common.Log.info("[Permission][ADMIN] 全局权限配置已更新 by " + user.getName());
            return getAdminPermissionConfig(servletRequest);
        } catch (Exception e) {
            log.warn("saveAdminPermissionConfig failed: {}", e.getMessage());
            return AgentResponse.error("保存失败: " + e.getMessage());
        }
    }

    /**
     * P2：批准并记住 —— 把一次确认转成**会话内作用域规则**。
     *
     * <p>作用域（2026-10-10 D9 起）：{@code tool}（该工具）/ {@code dir}（该目录内的**该工具**，含子目录）/
     * {@code dirAll}（该目录内的**所有写操作**，显式宽授权）/ {@code repo}（该仓库内的**该工具**）。
     * 存 {@code agent_sessions.metadata.permissionRules}，命中后同作用域内不再弹窗
     * （**但不能豁免绝对保护**，如删仓库）。</p>
     *
     * <p>2026-10-10 D2：规则**不再限制"仅自动档产生"**——标准档也允许用户主动授权
     * （否则"整理目录"在标准档下无路可脱身）。</p>
     */
    @PostMapping("/permission/rule")
    public AgentResponse addPermissionRule(
            @RequestParam("scope") String scope,
            @RequestParam(value = "tool", required = false) String tool,
            @RequestParam(value = "vid", required = false) Integer vid,
            @RequestParam(value = "path", required = false) String path,
            @RequestParam(value = "sessionId", required = false) String sessionId,
            HttpServletRequest request) {
        AgentResponse accessError = sessionAccessError(sessionId, request);
        if (accessError != null) return accessError;
        try {
            if (permissionStore == null) {
                return AgentResponse.error("权限模式不可用（服务未装配）");
            }
            com.DocSystem.agent.permission.PermissionRule.Kind kind =
                    com.DocSystem.agent.permission.PermissionRule.Kind.fromId(scope);
            if (kind == null) {
                return AgentResponse.error("非法作用域: " + scope);
            }
            String sid = resolvePermissionSessionId(sessionId, request);
            if (sid == null) {
                return AgentResponse.error("缺少会话标识");
            }
            com.DocSystem.agent.permission.PermissionRule rule =
                    new com.DocSystem.agent.permission.PermissionRule(kind, tool, vid, path);
            java.util.List<com.DocSystem.agent.permission.PermissionRule> rules =
                    permissionStore.addRule(sid, rule);
            java.util.List<String> texts = new java.util.ArrayList<>();
            for (com.DocSystem.agent.permission.PermissionRule r : rules) {
                texts.add(r.describe());
            }
            Map<String, Object> data = new HashMap<>();
            data.put("added", rule.describe());
            data.put("count", rules.size());
            data.put("rules", texts);
            return AgentResponse.ok(data);
        } catch (Exception e) {
            log.warn("addPermissionRule failed: {}", e.getMessage());
            return AgentResponse.error("保存授权规则失败: " + e.getMessage());
        }
    }

    /**
     * P2：从判定痕迹推导风险类别（供 confirm 事件里的作用域提示语用）。
     *
     * @param trace {@code ASK:hardlist(destructive)} / {@code ASK:absolute} / {@code ASK:mode(manual)} …
     * @return normal / destructive / permission / absolute
     */
    static String riskFromTrace(String trace) {
        if (trace == null || trace.isEmpty()) {
            return "normal";
        }
        if (trace.contains("absolute")) {
            return "absolute";
        }
        if (trace.contains("permission")) {
            return "permission";
        }
        if (trace.contains("destructive")) {
            return "destructive";
        }
        return "normal";
    }

    /**
     * 调用涉及的"目录类"参数 → {@code [{"key":"srcPath","label":"源目录","path":"..."}]}。
     *
     * <p>弹窗据此给出"本目录内不再询问"。只列**实际出现**的参数（空串 = 仓库根目录，是合法值）；
     * 一个都没有 → {@code []}。移动/复制用 {@code srcPath}/{@code dstPath}，其余写工具用 {@code path}。</p>
     */
    static String dirArrayJson(com.alibaba.fastjson.JSONObject args) {
        StringBuilder sb = new StringBuilder("[");
        if (args != null) {
            for (String key : com.DocSystem.agent.permission.PermissionRule.DIR_ARGS) {
                if (!args.containsKey(key)) {
                    continue;
                }
                if (sb.length() > 1) {
                    sb.append(',');
                }
                sb.append("{\"key\":\"").append(key).append("\",\"label\":\"")
                  .append(dirArgLabel(key)).append("\",\"path\":")
                  .append(escapeJson(args.getString(key))).append("}");
            }
        }
        return sb.append(']').toString();
    }

    /** 目录类参数的展示名（弹窗里显示"目录/源目录/目标目录"） */
    private static String dirArgLabel(String key) {
        if ("srcPath".equals(key)) {
            return "源目录";
        }
        if ("dstPath".equals(key)) {
            return "目标目录";
        }
        return "目录";
    }

    /** 权限模式的会话 id：优先前端传的对话会话 id，其次 HTTP 会话 id（两者都无 → null） */
    private String resolvePermissionSessionId(String sessionId, HttpServletRequest request) {
        String sid = sessionId == null || sessionId.isEmpty() ? currentHttpSessionId(request) : sessionId;
        if (sid != null && sessionService.findBySessionId(sid) == null) {
            sessionService.createSession(sid, currentUser(request).getName(), null);
        }
        return sid;
    }

    /**
     * 获取已启用的技能列表
     */
    @GetMapping("/skills/enabled")
    public AgentResponse getEnabledSkills(HttpServletRequest request) {
        try { return AgentResponse.ok(skillCatalog.search(currentUser(request), "", 0, 100)); }
        catch (Exception failure) { return AgentResponse.error(failure.getMessage()); }
    }

    /**
     * 更新技能可见范围（仅管理员可用）
     */
    @PostMapping("/skills/visibility")
    public AgentResponse updateSkillVisibility(@RequestParam("skillId") String skillId,
            @RequestParam("visibility") String visibility,
            @RequestParam(value = "allowedUserIds", required = false) String allowedUserIds,
            HttpServletRequest request) {
        if (allowedUserIds != null && !allowedUserIds.isEmpty()) return AgentResponse.error("本版技能仅支持私人或管理员公开发布");
        try { return AgentResponse.ok(skillCatalog.setVisibility(currentUser(request), skillId, visibility)); }
        catch (Exception failure) { return AgentResponse.error(failure.getMessage()); }
    }

    /**
     * 获取技能元数据（可见范围、上传者等）
     */
    @GetMapping("/skills/metadata")
    public AgentResponse getSkillMetadata(@RequestParam("skillId") String skillId, HttpServletRequest request) {
        try { return AgentResponse.ok(skillCatalog.metadata(currentUser(request), skillId)); }
        catch (Exception failure) { return AgentResponse.error(failure.getMessage()); }
    }

    // ===== helpers =====
    private Path findSkillMd(Path dir) {
        try {
            return Files.walk(dir)
                .filter(p -> p.getFileName().toString().equalsIgnoreCase("skill.md"))
                .findFirst()
                .orElse(null);
        } catch (Exception e) {
            return null;
        }
    }

    private String extractSkillIdFromContent(String content, String fileName) {
        // Try to extract name from YAML frontmatter first
        String[] lines = content.split("\n");
        boolean inFrontmatter = false;
        for (String line : lines) {
            if (line.trim().equals("---")) {
                if (!inFrontmatter) inFrontmatter = true;
                else break;
                continue;
            }
            if (inFrontmatter && line.trim().startsWith("name:")) {
                String name = line.substring(line.indexOf(':') + 1).trim();
                return name.toLowerCase().replaceAll("[^a-z0-9_-]", "_");
            }
        }
        // Fallback to filename-based
        return fileName.replaceAll("\\.(md|yaml|json)$", "").replaceAll("[^a-zA-Z0-9_-]", "_");
    }

    /**
     * Simple intent extraction from command for metrics labeling.
     */
    private String extractIntent(String command) {
        if (command == null) return "unknown";
        String lower = command.toLowerCase().trim();
        if (lower.startsWith("list") || lower.contains("列出")) return "list";
        if (lower.startsWith("create") || lower.contains("创建")) return "create";
        if (lower.startsWith("delete") || lower.contains("删除")) return "delete";
        if (lower.startsWith("search") || lower.contains("搜索")) return "search";
        if (lower.startsWith("upload") || lower.contains("上传")) return "upload";
        if (lower.startsWith("chat") || lower.contains("聊天") || lower.contains("问")) return "chat";
        if (lower.startsWith("get") || lower.contains("获取")) return "get";
        return "other";
    }

    /**
     * 智能执行接口 - 支持 CLI 优先 + 可视化备选
     *
     * 参数:
     * - command: 执行命令
     * - mode: 执行模式 (cli/visual/auto)
     *   - cli: 仅 CLI
     *   - visual: 仅可视化
     *   - auto: 自动 (CLI 优先，失败则可视化)
     * - sessionId: 会话 ID
     *
     * 智能冗余策略:
     * 1. 默认使用 auto 模式
     * 2. 先尝试 CLI API (5秒超时)
     * 3. 如果 CLI 失败，自动切换到 Web 自动化
     * 4. 返回结果包含执行方式信息
     */
    @PostMapping("/executeSmart")
    public AgentResponse executeSmart(
            @RequestBody ExecuteSmartRequest request,
            HttpServletRequest servletRequest) {

        AgentResponse accessError = sessionAccessError(request.getSessionId(), servletRequest);
        if (accessError != null) return accessError;

        String command = request.getCommand();
        String mode = request.getMode();
        boolean visualFallback = request.isVisualFallback();

        log.info("executeSmart: command length={}, mode='{}', visualFallback={}",
            command != null ? command.length() : 0, mode, visualFallback);

        // 处理空命令
        if (command == null || command.isEmpty()) {
            return AgentResponse.error("Command is required");
        }

        // 认证：来自共享 HttpSession 的当前用户
        User user = currentUser(servletRequest);
        if (user == null) {
            return AgentResponse.error("NOT_LOGGED_IN");
        }
        String username = user.getName();
        String jsessionid = servletRequest.getSession().getId();

        // 根据模式执行
        if ("visual".equals(mode)) {
            // 仅可视化模式
            return executeVisual(command, username, jsessionid);
        } else if ("cli".equals(mode)) {
            // 仅 CLI 模式
            return runCommand(command, username, jsessionid);
        } else {
            // 自动模式: CLI 优先 + 可视化备选
            return executeWithFallback(command, username, jsessionid);
        }
    }

    /**
     * CLI 优先 + 可视化备选执行
     */
    private AgentResponse executeWithFallback(String command, String username, String jsessionid) {
        long startTime = System.currentTimeMillis();

        // Step 1: 尝试 CLI (5秒超时)
        try {
            AgentResponse cliResponse = runCommand(command, username, jsessionid);
            long cliTime = System.currentTimeMillis() - startTime;

            if (cliResponse.isSuccess()) {
                log.info("CLI succeeded in {}ms", cliTime);
                // 添加执行方式标记
                cliResponse.setMessage(cliResponse.getMessage() + "\n[执行方式: CLI, 耗时: " + cliTime + "ms]");
                return cliResponse;
            }

            log.warn("CLI failed: {}. Trying visual...", cliResponse.getMessage());
        } catch (Exception e) {
            log.warn("CLI exception: {}. Trying visual...", e.getMessage());
        }

        // Step 2: CLI 失败，尝试可视化
        long visualStartTime = System.currentTimeMillis();
        try {
            AgentResponse visualResponse = executeVisual(command, username, jsessionid);
            long visualTime = System.currentTimeMillis() - visualStartTime;

            log.info("Visual succeeded in {}ms", visualTime);
            visualResponse.setMessage(visualResponse.getMessage() + "\n[执行方式: Visual Automation, 耗时: " + visualTime + "ms]");
            return visualResponse;
        } catch (Exception e) {
            log.error("Visual also failed", e);
            return AgentResponse.error("Both CLI and visual failed. Last error: " + e.getMessage());
        }
    }
    
    /**
     * 执行可视化操作
     */
    private AgentResponse executeVisual(String command, String sessionId, String jsessionid) {
        log.info("Executing visual (disabled): {}", command);

        // 浏览器自动化(Playwright)兜底已移除：CLI/API 为同域直连，不存在需要浏览器兜底的场景。
        // executeWithFallback 仍会先走 CLI；CLI 成功即返回，失败则回落到此处的明确错误。
        return AgentResponse.error("浏览器自动化功能未启用。请使用 CLI/API 方式操作。");
    }

    /**
     * List available repositories for the current session.
     * Returns repos as JSON array for frontend auto-discovery.
     * GET /api/agent/repos?sessionId=xxx
     */
    @GetMapping("/repos")
    public AgentResponse listRepos(HttpServletRequest request) {

        User user = currentUser(request);
        if (user == null) {
            return AgentResponse.error("NOT_LOGGED_IN");
        }
        String jsessionid = request.getSession().getId();

        DocSysClient client = getSessionClient(jsessionid);

        try {
            Map<String, Object> raw = client.getReposList();
            List<Map<String, Object>> repos = new java.util.ArrayList<>();

            if (raw != null) {
                // DocSystem returns: { "data": [...], "status": "ok" } or { "list": [...] }
                Object data = raw.get("data");
                if (data instanceof java.util.List) {
                    @SuppressWarnings("unchecked")
                    List<Map<String, Object>> list = (List<Map<String, Object>>) data;
                    for (Map<String, Object> item : list) {
                        Map<String, Object> repoItem = new HashMap<>();
                        repoItem.put("vid", item.get("vid") != null ? item.get("vid") : item.get("id") != null ? item.get("id") : 0);
                        repoItem.put("name", item.get("name") != null ? item.get("name") : "unknown");
                        repoItem.put("path", item.get("path") != null ? item.get("path") : "");
                        repos.add(repoItem);
                    }
                } else if (data instanceof java.util.Map) {
                    // Single repos object
                    @SuppressWarnings("unchecked")
                    Map<String, Object> m = (Map<String, Object>) data;
                    Map<String, Object> repoItem2 = new HashMap<>();
                    repoItem2.put("vid", m.get("vid") != null ? m.get("vid") : m.get("id") != null ? m.get("id") : 0);
                    repoItem2.put("name", m.get("name") != null ? m.get("name") : "unknown");
                    repoItem2.put("path", m.get("path") != null ? m.get("path") : "");
                    repos.add(repoItem2);
                }
            }

            Integer firstVid = repos.isEmpty() ? null : (Integer) repos.get(0).get("vid");
            Map<String, Object> reposData = new HashMap<>();
            reposData.put("repos", repos);
            reposData.put("firstVid", firstVid != null ? firstVid : 0);
            reposData.put("total", repos.size());
            return AgentResponse.ok(reposData);
        } catch (Exception e) {
            log.warn("Failed to list repos: {}", e.getMessage());
            Map<String, Object> errData = new HashMap<>();
            errData.put("repos", java.util.Collections.emptyList());
            errData.put("firstVid", 0);
            errData.put("total", 0);
            errData.put("error", e.getMessage());
            return AgentResponse.ok(errData);
        }
    }

    @GetMapping("/health")
    public AgentResponse health(HttpServletRequest request, HttpServletResponse response) {
        Map<String, Object> details = new HashMap<>();
        boolean databaseReady;
        try {
            sessionService.countActiveSessions();
            databaseReady = true;
        } catch (Exception e) {
            databaseReady = false;
        }
        details.put("database", databaseReady ? "UP" : "DOWN");
        boolean initialized = agentInitService != null && agentInitService.isReady();
        details.put("initialization", agentInitService == null ? "UNAVAILABLE" : agentInitService.getStatus());
        User user = currentUser(request);
        boolean modelConfigured = false;
        try {
            com.DocSystem.agent.llm.ResolvedLlmConfig model = userLlmModelService == null ? null
                    : userLlmModelService.resolve(null, user == null ? null : user.getName());
            if (model == null && user != null && userLlmModelService != null) {
                java.util.List<com.DocSystem.agent.learning.entity.UserCustomLlmModel> personal = userLlmModelService.listForUser(user.getName());
                if (!personal.isEmpty()) model = userLlmModelService.resolve("user:" + personal.get(0).getId(), user.getName());
            }
            modelConfigured = model != null && model.endpoint != null && !model.endpoint.isEmpty()
                    && model.model != null && !model.model.isEmpty();
        } catch (Exception ignored) { }
        details.put("model", modelConfigured ? "CONFIGURED_NOT_PROBED" : "NOT_CONFIGURED");
        javax.servlet.http.HttpSession httpSession = request.getSession(false);
        javax.servlet.ServletContext servletContext = httpSession != null ? httpSession.getServletContext()
                : org.springframework.web.context.ContextLoader.getCurrentWebApplicationContext().getServletContext();
        String officeRoot = servletContext.getRealPath("/web/static/office-editor");
        boolean officeReady = officeRoot != null
                && new java.io.File(officeRoot, "web-apps/apps/api/documents/api.js").isFile()
                && new java.io.File(officeRoot, "sdkjs/common/AllFonts.js").isFile()
                && new java.io.File(officeRoot, "server/FileConverter/bin/font_selection.bin").isFile();
        details.put("office", officeReady ? "INSTALLED_NOT_PROBED" : "NOT_INSTALLED");
        JSONObject browser = browserService == null ? null : browserService.readiness();
        boolean browserReady = browser != null && browser.getBooleanValue("ready");
        details.put("browser", browserReady ? "INSTALLED_NOT_PROBED" : "NOT_INSTALLED");
        boolean ready = initialized && databaseReady && modelConfigured && officeReady && browserReady;
        Map<String, Object> healthData = new HashMap<>();
        healthData.put("status", ready ? "UP" : databaseReady ? "DEGRADED" : "DOWN");
        healthData.put("ready", ready);
        healthData.put("deployment", "single-server");
        healthData.put("components", details);
        if (!databaseReady) response.setStatus(503);
        return AgentResponse.ok(healthData);
    }

    /**
     * GET /api/agent/current-key
     * Returns the widget API key from .env for same-origin widget auto-discovery.
     * Response: { "key": "dsa_xxxxx" } or { "key": null } if not configured.
     */
    @GetMapping("/current-key")
    public AgentResponse getCurrentKey() {
        String key = envConfig.loadWidgetKey().orElse(null);
        Map<String, Object> keyData = new HashMap<>();
        keyData.put("key", key != null ? key : "");
        return AgentResponse.ok(keyData);
    }

    /**
     * GET /api/agent/widget-config
     * Returns adaptive widget configuration for embed-injector.js.
     * Resolution priority: .env DOCSYS_AGENT_URL > agent.widget-url config > auto-discovery
     *
     * Response:
     *   {
     *     "agentUrl": "/api/agent" | "http://localhost:8110" | "",
     *     "apiKey": "dsa_xxxxx",
     *     "version": "1.0.0",
     *     "docsysUrl": "http://localhost:8100/DocSystem"
     *   }
     *
     * Widget auto-discovery logic (embed-injector.js):
     *   1. If DOCSYS_AGENT_URL is set → use it
     *   2. Else auto-discover from own script src (extracts host:port)
     *   3. Else fall back to /api/agent (Apache proxy convention)
     */
    @GetMapping("/widget-config")
    public AgentResponse getWidgetConfig(HttpServletRequest request) {
        // Priority: env DOCSYS_AGENT_URL > agent.widget-url config > empty (auto-discovery)
        String configuredUrl = envConfig.loadAgentUrl().orElse(null);
        if (configuredUrl == null || configuredUrl.trim().isEmpty()) {
            configuredUrl = agentWidgetUrl;
        }

        // Fallback: derive from request if not configured (for direct-mode debugging)
        String resolvedUrl;
        if (configuredUrl == null || configuredUrl.trim().isEmpty()) {
            String scheme = request.getScheme();
            int serverPort = request.getServerPort();
            String serverName = request.getServerName();
            // Detect if running behind reverse proxy (has X-Forwarded-* headers)
            String forwardedScheme = request.getHeader("X-Forwarded-Proto");
            String forwardedHost = request.getHeader("X-Forwarded-Host");
            String forwardedPrefix = request.getHeader("X-Forwarded-Prefix");
            if (forwardedHost != null && !forwardedHost.trim().isEmpty()) {
                scheme = forwardedScheme != null ? forwardedScheme : scheme;
                resolvedUrl = scheme + "://" + forwardedHost + (forwardedPrefix != null ? forwardedPrefix : "");
            } else {
                // Direct mode: use scheme://host:port (no context-path if behind Apache)
                String contextPath = request.getContextPath();
                resolvedUrl = scheme + "://" + serverName
                    + (serverPort == 80 || serverPort == 443 ? "" : ":" + serverPort)
                    + (contextPath != null && !contextPath.isEmpty() ? contextPath : "");
            }
        } else {
            resolvedUrl = configuredUrl;
        }

        // Strip trailing slash for consistency
        resolvedUrl = resolvedUrl.replaceAll("/+$", "");

        // Widget key: env DOCSYS_AGENT_WIDGET_KEY > agent.widget-key config
        String widgetKey = envConfig.loadWidgetKey().orElse(null);
        if (widgetKey == null || widgetKey.trim().isEmpty()) {
            widgetKey = agentWidgetKey;
        }
        if (widgetKey == null || widgetKey.trim().isEmpty()) {
            widgetKey = "";
        }

        Map<String, Object> config = new java.util.LinkedHashMap<>();
        config.put("agentUrl", resolvedUrl);
        config.put("apiKey", widgetKey);
        config.put("version", "1.0.0");
        config.put("docsysUrl", envConfig.loadDocSysUrl());
        return AgentResponse.ok(config);
    }

    /**
     * GET /api/agent/docsys-user
     * Called by embed-injector.js to relay DocSystem session info to Agent backend.
     * This is a no-auth proxy — actual auth is validated by DocSystem cookie sent with the request.
     * Response: { data: { userId, userName, userEmail } } or empty if not logged in.
     */
    @GetMapping("/docsys-user")
    public AgentResponse getDocSysUserInfo(
            @RequestParam(required = false) String userId,
            @RequestParam(required = false) String userName,
            @RequestParam(required = false) String userEmail) {
        if (userId == null || userId.isEmpty()) {
            return AgentResponse.ok(Collections.emptyMap());
        }
        Map<String, Object> userData = new HashMap<>();
        userData.put("userId", userId);
        userData.put("userName", userName != null ? userName : "");
        userData.put("userEmail", userEmail != null ? userEmail : "");
        return AgentResponse.ok(userData);
    }

    // ==================== SSE Confirm Helpers (UX-01, D-12, D-13) ====================

    /**
     * Extract operation type from command string.
     * Maps command patterns to skill IDs for audit logging.
     */
    private String extractOperationType(String command) {
        if (command == null) return "unknown";
        String lower = command.toLowerCase().trim();
        if (lower.startsWith("delete") || lower.contains("删除")) return "delete_doc";
        if (lower.startsWith("create") || lower.startsWith("add") || lower.contains("创建") || lower.contains("添加")) return "add_repos";
        if (lower.startsWith("upload") || lower.contains("上传")) return "upload_doc";
        if (lower.contains("backup") || lower.contains("备份")) return "backup_repos";
        if (lower.contains("restore")) return "restore_repos";
        if (lower.contains("wipe")) return "wipe_repos";
        if (lower.contains("rename")) return "rename_doc";
        if (lower.contains("move")) return "move_doc";
        if (lower.contains("copy")) return "copy_doc";
        return "unknown";
    }

    /**
     * Build user-friendly confirmation message from operation type.
     * Per D-13: Frontend displays this in the confirm dialog.
     */
    private String buildConfirmMessage(String operation, String command) {
        if ("delete_doc".equals(operation) || "delete_repos".equals(operation)) {
            return "此操作将永久删除数据，是否继续？";
        } else if ("backup_repos".equals(operation)) {
            return "此操作将创建仓库备份，是否继续？";
        } else if ("restore_repos".equals(operation)) {
            return "此操作将恢复仓库数据，是否继续？";
        } else if ("wipe_repos".equals(operation)) {
            return "此操作将清空仓库所有数据，是否继续？";
        } else if ("upload_doc".equals(operation)) {
            return "此操作将上传文件到仓库，是否继续？";
        } else if ("add_repos".equals(operation) || "create_repos".equals(operation)) {
            return "此操作将创建新仓库，是否继续？";
        } else {
            return "此操作将执行以下命令：\n" + command + "\n\n是否继续？";
        }
    }

    /**
     * 等待用户确认（操作级确认的旧路径，供 streamInternal 用）。
     *
     * <p>2026-10-10 裁定 D5 同样适用：**到点不做任何批准/否决**——若 {@code timeout <= 0}
     * （或到点后）就继续等待，只在到点时 WARN 一次；有界面在时不存在"没人能答"的问题。</p>
     */
    private boolean waitForConfirmation(String confirmToken, long timeout, TimeUnit unit) {
        if (auditLogService == null) return true;  // Graceful degradation
        boolean unlimited = timeout <= 0;
        long deadline = unlimited ? Long.MAX_VALUE : System.currentTimeMillis() + unit.toMillis(timeout);
        boolean deadlineWarned = false;
        int pollIntervalMs = 500;

        while (true) {
            try {
                AuditLogEntity entry = auditLogService.getPendingEntry(confirmToken);
                if (entry == null) {
                    // 已离开 PENDING（批准/拒绝/过期/被清理）→ 按**实际终态**决定。
                    // 注意：原来这里直接 return false，会把"用户已批准"也当成拒绝（旧缺陷），
                    // 故改为读终态；读不到（null）→ 视为拒绝（保守）。
                    String status = auditLogService.getStatusByConfirmToken(confirmToken);
                    boolean approved = "APPROVED".equals(status);
                    log.info("Operation confirmation finished (status={}): {}", status,
                            com.DocSystem.agent.tool.AuditWriteConfirmGate.maskToken(confirmToken));
                    return approved;
                }
                if (!unlimited && System.currentTimeMillis() >= deadline) {
                    // D5：到点**不做任何决定**，只告警一次并继续等（用户可能很久才回答）
                    if (!deadlineWarned) {
                        log.warn("Operation confirmation still PENDING after {} {} ({}); keep waiting — "
                                + "never auto approve/reject (D5)", timeout, unit,
                                com.DocSystem.agent.tool.AuditWriteConfirmGate.maskToken(confirmToken));
                        deadlineWarned = true;
                    }
                    unlimited = true;
                }
                Thread.sleep(pollIntervalMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
    }

    // ==================== FILE UPLOAD ENDPOINTS ====================

    /**
     * Upload request DTO
     */
    public static class UploadRequest {
        private Integer reposId;
        private Long pid;
        private String path;
        private String name;
        private String dirPath;
        private Long batchStartTime;
        private Integer totalCount;
        private Integer isEnd;
        private String commitMsg;
        private String checkSum;

        public Integer getReposId() { return reposId; }
        public void setReposId(Integer reposId) { this.reposId = reposId; }

        public Long getPid() { return pid; }
        public void setPid(Long pid) { this.pid = pid; }

        public String getPath() { return path; }
        public void setPath(String path) { this.path = path; }

        public String getName() { return name; }
        public void setName(String name) { this.name = name; }

        public String getDirPath() { return dirPath; }
        public void setDirPath(String dirPath) { this.dirPath = dirPath; }

        public Long getBatchStartTime() { return batchStartTime; }
        public void setBatchStartTime(Long batchStartTime) { this.batchStartTime = batchStartTime; }

        public Integer getTotalCount() { return totalCount; }
        public void setTotalCount(Integer totalCount) { this.totalCount = totalCount; }

        public Integer getIsEnd() { return isEnd; }
        public void setIsEnd(Integer isEnd) { this.isEnd = isEnd; }

        public String getCommitMsg() { return commitMsg; }
        public void setCommitMsg(String commitMsg) { this.commitMsg = commitMsg; }

        public String getCheckSum() { return checkSum; }
        public void setCheckSum(String checkSum) { this.checkSum = checkSum; }
    }

    // ==================== P2：附件（临时文件，不属于仓库） ====================

    /** 清理超期附件目录：每 JVM 只做一次（懒执行，不依赖启动钩子） */
    private static final java.util.concurrent.atomic.AtomicBoolean ATTACH_SWEEP_DONE =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    private void sweepAttachmentsOnce() {
        if (!ATTACH_SWEEP_DONE.compareAndSet(false, true)) {
            return;
        }
        try {
            int removed = com.DocSystem.agent.attachment.AgentAttachmentSupport.sweepExpired(
                    com.DocSystem.agent.attachment.AgentAttachmentSupport.RETENTION_DAYS * 24L * 3600L * 1000L);
            if (removed > 0) {
                log.info("attachments: swept {} expired session dirs", removed);
            }
        } catch (Exception e) {
            log.warn("attachments sweep failed: {}", e.getMessage());
        }
    }

    /**
     * 上传附件（临时）——为<b>本轮对话</b>提供输入，不写仓库。
     * POST /agent/attachment（multipart: file + sessionId）
     *
     * @return data: {id, name, size, mime, kind}
     */
    @PostMapping("/attachment")
    public AgentResponse uploadAttachment(
            @RequestParam(value = "file", required = false) MultipartFile file,
            @RequestParam(value = "sessionId", required = false) String sessionId,
            HttpServletRequest servletRequest) {
        AgentResponse accessError = sessionAccessError(sessionId, servletRequest);
        if (accessError != null) return accessError;
        User user = currentUser(servletRequest);
        if (user == null) {
            return AgentResponse.error("NOT_LOGGED_IN");
        }
        if (file == null || file.isEmpty()) {
            return AgentResponse.error("未选择文件");
        }
        if (file.getSize() > com.DocSystem.agent.attachment.AgentAttachmentSupport.MAX_FILE_BYTES) {
            return AgentResponse.error("文件过大（上限 "
                    + (com.DocSystem.agent.attachment.AgentAttachmentSupport.MAX_FILE_BYTES / 1024 / 1024) + "MB）");
        }
        String name = com.DocSystem.agent.attachment.AgentAttachmentSupport.sanitizeName(file.getOriginalFilename());
        if (name == null) {
            return AgentResponse.error("文件名非法");
        }
        sweepAttachmentsOnce();
        String userId = user.getName() != null ? user.getName() : "anonymous";
        java.io.File dir = com.DocSystem.agent.attachment.AgentAttachmentSupport.sessionDir(
                userId, attachSessionKey(sessionId), true);
        try {
            List<com.DocSystem.agent.attachment.AgentAttachmentSupport.Item> existing =
                    com.DocSystem.agent.attachment.AgentAttachmentSupport.listItems(dir);
            if (existing.size() >= com.DocSystem.agent.attachment.AgentAttachmentSupport.MAX_ATTACHMENTS) {
                return AgentResponse.error("附件数量已达上限（"
                        + com.DocSystem.agent.attachment.AgentAttachmentSupport.MAX_ATTACHMENTS + " 个）");
            }
            java.io.File target = new java.io.File(dir, name);
            if (target.exists()) {   // 同名：加序号后缀，避免覆盖已上传内容
                String ext = com.DocSystem.agent.attachment.AgentAttachmentSupport.extensionOf(name);
                String base = ext.isEmpty() ? name : name.substring(0, name.length() - ext.length() - 1);
                for (int i = 2; i < 100 && target.exists(); i++) {
                    String cand = base + "-" + i + (ext.isEmpty() ? "" : "." + ext);
                    name = com.DocSystem.agent.attachment.AgentAttachmentSupport.sanitizeName(cand);
                    if (name == null) {
                        return AgentResponse.error("文件名非法");
                    }
                    target = new java.io.File(dir, name);
                }
            }
            file.transferTo(target);
            com.DocSystem.agent.attachment.AgentAttachmentSupport.Item item =
                    new com.DocSystem.agent.attachment.AgentAttachmentSupport.Item(name, name, target.length());
            Map<String, Object> data = new HashMap<String, Object>();
            data.put("id", item.id);
            data.put("name", item.name);
            data.put("size", item.size);
            data.put("mime", item.mime);
            data.put("kind", item.kind);
            data.put("imported", false);   // 刚上传，尚未入库
            log.info("attachment uploaded: user={}, session={}, name={}, size={}",
                    userId, attachSessionKey(sessionId), name, item.size);
            return AgentResponse.ok("附件已上传（临时）").withData(data);
        } catch (Exception e) {
            log.warn("attachment upload failed: {}", e.getMessage());
            return AgentResponse.error("附件上传失败: " + e.getMessage());
        }
    }

    /** 列出当前会话的附件（页面刷新/切会话后恢复 chips）GET /agent/attachments?sessionId= */
    @GetMapping("/attachments")
    public AgentResponse listAttachments(@RequestParam(value = "sessionId", required = false) String sessionId,
                                         HttpServletRequest servletRequest) {
        AgentResponse accessError = sessionAccessError(sessionId, servletRequest);
        if (accessError != null) return accessError;
        User user = currentUser(servletRequest);
        if (user == null) {
            return AgentResponse.error("NOT_LOGGED_IN");
        }
        String userId = user.getName() != null ? user.getName() : "anonymous";
        java.io.File dir = com.DocSystem.agent.attachment.AgentAttachmentSupport.sessionDir(
                userId, attachSessionKey(sessionId), false);
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        for (com.DocSystem.agent.attachment.AgentAttachmentSupport.Item it :
                com.DocSystem.agent.attachment.AgentAttachmentSupport.listItems(dir)) {
            Map<String, Object> one = new HashMap<String, Object>();
            one.put("id", it.id);
            one.put("name", it.name);
            one.put("size", it.size);
            one.put("mime", it.mime);
            one.put("kind", it.kind);
            // 已入库（每附件一次）→ 前端 chip 显示「✓ 已入库」且不再提供入库按钮
            one.put("imported", it.imported);
            out.add(one);
        }
        return AgentResponse.ok(out);
    }

    /**
     * 删除会话中的一个临时附件。
     *
     * <p>POST /agent/attachment/delete，body: {@code {sessionId, id}} —— **中文文件名不能走 query**：
     * Tomcat 7 默认 {@code URIEncoding=ISO-8859-1}，会把 URL 里的 UTF-8 百分号编码解成乱码，
     * 结果 resolve 不到文件（返回“附件不存在”）而前端看起来像“删了但刷新又回来”。
     */
    @PostMapping("/attachment/delete")
    public AgentResponse deleteAttachment(@RequestBody AttachmentDeleteRequest body,
                                          HttpServletRequest servletRequest) {
        if (body == null) {
            return AgentResponse.error("参数错误");
        }
        return deleteAttachmentInternal(body.getSessionId(), body.getId(), servletRequest);
    }

    /** 兼容旧调用：DELETE /agent/attachment?sessionId=&id=（query 传中文时按 Tomcat 默认编码补正） */
    @DeleteMapping("/attachment")
    public AgentResponse deleteAttachmentByQuery(
            @RequestParam("id") String id,
            @RequestParam(value = "sessionId", required = false) String sessionId,
            HttpServletRequest servletRequest) {
        return deleteAttachmentInternal(sessionId, fixQueryEncoding(id), servletRequest);
    }

    /** query 参数编码补正（与项目其他 DocSys 端点同一做法：ISO-8859-1 字串还原为 UTF-8） */
    private static String fixQueryEncoding(String raw) {
        if (raw == null || raw.isEmpty()) {
            return raw;
        }
        try {
            return new String(raw.getBytes("ISO8859-1"), "UTF-8");
        } catch (Exception e) {
            return raw;
        }
    }

    private AgentResponse deleteAttachmentInternal(String sessionId, String id,
                                                   HttpServletRequest servletRequest) {
        AgentResponse accessError = sessionAccessError(sessionId, servletRequest);
        if (accessError != null) return accessError;
        User user = currentUser(servletRequest);
        if (user == null) {
            return AgentResponse.error("NOT_LOGGED_IN");
        }
        String userId = user.getName() != null ? user.getName() : "anonymous";
        java.io.File dir = com.DocSystem.agent.attachment.AgentAttachmentSupport.sessionDir(
                userId, attachSessionKey(sessionId), false);
        java.io.File f = com.DocSystem.agent.attachment.AgentAttachmentSupport.resolve(dir, id);
        if (f == null) {
            log.warn("attachment delete: not found, user={}, session={}, id={}", userId, sessionId, id);
            return AgentResponse.error("附件不存在");
        }
        boolean ok = f.delete();
        if (ok) {
            // 附件被移除 → 其「已入库」标记也清掉；否则用户重新上传同名文件时会被误判为“已入库”
            com.DocSystem.agent.attachment.AgentAttachmentSupport.unmarkImported(dir, id);
        }
        return ok ? AgentResponse.ok("附件已删除") : AgentResponse.error("附件删除失败");
    }

    /** 删除附件请求体（中文文件名必须走 body，见 deleteAttachment 注释） */
    public static class AttachmentDeleteRequest {
        private String sessionId;
        private String id;
        public String getSessionId() { return sessionId; }
        public void setSessionId(String sessionId) { this.sessionId = sessionId; }
        public String getId() { return id; }
        public void setId(String id) { this.id = id; }
    }

    /** 附件入库请求体（用户显式选目标仓库与目录） */
    public static class AttachmentImportRequest {
        private String sessionId;
        private String id;
        private Integer reposId;
        private Long pid;
        private String path;
        private String name;
        /** 是否强制替换目标目录里的同名文件（默认 false：有同名文件则回 DOC_EXISTS，由前端弹窗询问） */
        private boolean force;
        public String getSessionId() { return sessionId; }
        public void setSessionId(String sessionId) { this.sessionId = sessionId; }
        public String getId() { return id; }
        public void setId(String id) { this.id = id; }
        public Integer getReposId() { return reposId; }
        public void setReposId(Integer reposId) { this.reposId = reposId; }
        public Long getPid() { return pid; }
        public void setPid(Long pid) { this.pid = pid; }
        public String getPath() { return path; }
        public void setPath(String path) { this.path = path; }
        public String getName() { return name; }
        public void setName(String name) { this.name = name; }
        public boolean isForce() { return force; }
        public void setForce(boolean force) { this.force = force; }
    }

    /**
     * 目标目录里是否已有同名条目。
     *
     * <p>DocSys 的上传遇到同名文件是“直接覆盖 + 生成新版本”，会改掉已有内容 —— 默认必须先问用户，
     * 而上传后再判别已经太晚（内容已被改）。所以入库前先用子目录列表探测一次。
     *
     * @return "file"（同名文件）/ "dir"（同名目录）/ null（无冲突或列表拿不到，按无冲突处理）
     */
    private String findNameConflict(DocSysClient client, Integer reposId, String dirPath, String fileName) {
        try {
            // 【R1-6】目标目录只能用 path 定位：ReposController.getSubDocList 只把 path==null 当仓库根，
            // docId/pid 它**从来不读**（实测 vid=5&docId=… 与 vid=5 返回完全相同的根目录列表）
            // → 旧实现（传 folderDocId + path=null）在子目录入库时永远只查根目录，同名冲突探测形同虚设。
            String canonical = AgentFocusSupport.normalizePath(dirPath);
            Map<String, Object> list = client.getDocList(reposId, null, null,
                    canonical.isEmpty() ? null : canonical);
            Object data = list != null ? list.get("data") : null;
            if (!(data instanceof List)) {
                return null;
            }
            for (Object o : (List<?>) data) {
                if (!(o instanceof Map)) {
                    continue;
                }
                Map<?, ?> d = (Map<?, ?>) o;
                if (!fileName.equals(String.valueOf(d.get("name")))) {
                    continue;
                }
                Object t = d.get("type");
                return (t instanceof Number && ((Number) t).intValue() == 2) ? "dir" : "file";
            }
            return null;
        } catch (Exception e) {
            log.warn("conflict check failed (treated as no conflict): {}", e.getMessage());
            return null;
        }
    }

    /**
     * 把临时附件导入仓库（显式动作）POST /agent/attachment/import
     * 目标仓库/目录由用户在选择器里指定；服务端直接把临时文件内容写入仓库。
     */
    @PostMapping("/attachment/import")
    public AgentResponse importAttachment(@RequestBody AttachmentImportRequest body,
                                          HttpServletRequest servletRequest) {
        AgentResponse accessError = sessionAccessError(body != null ? body.getSessionId() : null, servletRequest);
        if (accessError != null) return accessError;
        User user = currentUser(servletRequest);
        if (user == null) {
            return AgentResponse.error("NOT_LOGGED_IN");
        }
        if (body == null || body.getReposId() == null || body.getReposId() <= 0) {
            return AgentResponse.error("请选择目标仓库");
        }
        String userId = user.getName() != null ? user.getName() : "anonymous";
        java.io.File dir = com.DocSystem.agent.attachment.AgentAttachmentSupport.sessionDir(
                userId, attachSessionKey(body.getSessionId()), false);
        java.io.File src = com.DocSystem.agent.attachment.AgentAttachmentSupport.resolve(dir, body.getId());
        if (src == null) {
            return AgentResponse.error("附件不存在或已过期，请重新上传");
        }
        // 一个附件只允许入库一次：已标记过直接拒绝（前端也会把入库按钮换成「已入库」，这里只是兜底）
        if (com.DocSystem.agent.attachment.AgentAttachmentSupport.isImported(dir, body.getId())) {
            return AgentResponse.error("该附件已入库，不能重复入库（如需重新入库，请先移除附件再重新上传）");
        }
        try {
            String name = com.DocSystem.agent.attachment.AgentAttachmentSupport.sanitizeName(
                    body.getName() != null ? body.getName() : src.getName());
            if (name == null) {
                return AgentResponse.error("文件名非法");
            }
            byte[] data = Files.readAllBytes(src.toPath());
            DocSysClient client = getSessionClient(servletRequest.getSession().getId());
            // 【R1-6】入库目标目录统一按 path 口径归一化（根目录 = ""）：
            // 前端传的 "/" 会被服务端当成一个“level 偏移的伪根目录”（path 未规范化 → docId 静默算错），
            // 冲突探测也会因 path=="/" 落到另一个 doc 上。
            String targetPath = AgentFocusSupport.normalizePath(body.getPath());
            // 同名冲突：默认不覆盖，交给用户确认（前端拿 DOC_EXISTS 弹“是否替换”，确认后带 force 重发）
            if (!body.isForce()) {
                String conflict = findNameConflict(client, body.getReposId(), targetPath, name);
                if ("dir".equals(conflict)) {
                    return AgentResponse.error("目标目录已存在同名文件夹，无法入库：" + name, "DOC_EXISTS");
                }
                if ("file".equals(conflict)) {
                    return AgentResponse.error("目标目录已存在同名文件，请确认是否替换：" + name, "DOC_EXISTS");
                }
            }
            Map<String, Object> result = client.uploadFile(body.getReposId(),
                    body.getPid() != null ? body.getPid() : 0L,
                    targetPath, name, data, name);
            boolean ok = result != null && ("ok".equals(result.get("status"))
                    || Boolean.TRUE.equals(result.get("success")));
            if (!ok) {
                String msg = result != null && result.get("msgInfo") != null
                        ? String.valueOf(result.get("msgInfo")) : "导入失败";
                return AgentResponse.error(msg);
            }
            // DocSys 对同名文件的写入走 UPDATE：返回 status=ok 但 data 里没有 docId（不设 data）；
            // 新增文件才带 docId。入库文案据此如实说明是“新增”还是“替换了同名文件”。
            Object inner = result.get("data");
            boolean added = inner instanceof Map && ((Map<?, ?>) inner).get("docId") != null;
            // 入库成功 → 打上「已入库」标记，chip 从此只显示状态、不再提供入库
            com.DocSystem.agent.attachment.AgentAttachmentSupport.markImported(dir, body.getId());
            log.info("attachment imported: user={}, name={}, repo={}, path={}, added={}, force={}",
                    userId, name, body.getReposId(), body.getPath(), added, body.isForce());
            if (!added && body.isForce()) {
                return AgentResponse.ok("已替换入库：" + name + "（原同名文件已生成新版本）");
            }
            return AgentResponse.ok("已入库：" + name);
        } catch (Exception e) {
            log.warn("attachment import failed: {}", e.getMessage());
            return AgentResponse.error("导入失败: " + e.getMessage());
        }
    }

    /**
     * 文件上传端点
     *
     * 支持:
     * - 单文件上传 (multipart/form-data)
     * - 多文件上传 (多次调用或 files 参数)
     * - 文件夹上传 (通过 dirPath, batchStartTime, totalCount, isEnd 参数)
     *
     * 参数:
     * - file: 上传的文件 (MultipartFile)
     * - reposId: 仓库 ID (必填)
     * - pid: 父目录 ID (默认 0)
     * - path: 目标路径
     * - name: 文件名 (可选，默认使用原始文件名)
     * - dirPath: 目录路径 (文件夹上传时使用)
     * - batchStartTime: 批次开始时间 (文件夹上传时使用)
     * - totalCount: 文件总数 (文件夹上传时使用)
     * - isEnd: 是否结束 (文件夹上传时使用)
     * - commitMsg: 提交信息
     * - sessionId: 会话 ID
     */
    @PostMapping("/upload")
    public AgentResponse upload(
            @RequestParam(value = "file", required = false) MultipartFile file,
            @RequestParam(value = "files", required = false) MultipartFile[] files,
            @RequestParam(value = "metadata", required = false) String metadataJson,
            @RequestParam(value = "reposId", required = false) Integer reposIdParam,
            HttpServletRequest servletRequest) {
        log.info("Upload endpoint hit - content-type received");

        // 解析 metadata JSON
        UploadRequest request;
        try {
            request = metadataJson != null
                ? com.alibaba.fastjson.JSON.parseObject(metadataJson, UploadRequest.class)
                : new UploadRequest();
        } catch (Exception e) {
            log.warn("Failed to parse metadata JSON, using defaults: {}", e.getMessage());
            request = new UploadRequest();
        }

        // Fallback: reposId from direct form field (if not in metadata JSON)
        if (request.getReposId() == null && reposIdParam != null) {
            request.setReposId(reposIdParam);
        }

        log.info("Upload called - reposId: {}, file: {}, files count: {}",
            request.getReposId(), file != null ? file.getOriginalFilename() : "null",
            files != null ? files.length : 0);

        try {
            // 认证：来自共享 HttpSession 的当前用户
            User user = currentUser(servletRequest);
            if (user == null) {
                return AgentResponse.error("NOT_LOGGED_IN");
            }
            String jsessionid = servletRequest.getSession().getId();

            DocSysClient uploadClient = getSessionClient(jsessionid);

            // 处理多文件上传
            if (files != null && files.length > 0) {
                return uploadMultipleFiles(uploadClient, files, request);
            }

            // 处理单文件上传
            if (file != null && !file.isEmpty()) {
                return uploadSingleFile(uploadClient, file, request);
            }

            return AgentResponse.error("No file provided for upload.");

        } catch (Exception e) {
            log.error("Upload failed", e);
            return AgentResponse.error("Upload failed: " + e.getMessage());
        }
    }

    /**
     * 上传单个文件
     *
     * 优先使用简单上传路径（不传 batch 参数），避免 DocSystem 后端的
     * checkAndCreateFolderUploadAction NPE bug（docLock 为 null 时仍访问 createTime）。
     * 仅在明确指定 batch 参数时才走批量上传路径。
     */
    private AgentResponse uploadSingleFile(DocSysClient client, MultipartFile file, UploadRequest request) throws Exception {
        String fileName = request.getName() != null ? request.getName() : file.getOriginalFilename();
        byte[] fileData = file.getBytes();

        log.info("Uploading single file: {}, size: {} bytes, batchStartTime: {}",
            fileName, fileData.length, request.getBatchStartTime());

        // 计算 MD5
        String checkSum = request.getCheckSum();
        if (checkSum == null) {
            checkSum = DocSysClient.calculateMD5(fileData);
        }

        Map<String, Object> result;
        boolean isBatchUpload = request.getBatchStartTime() != null && request.getDirPath() != null && !"/".equals(request.getDirPath());

        if (isBatchUpload) {
            // 批量上传：确保父目录存在（解决后端 lockDoc null NPE）
            AgentResponse dirResult = ensureParentDirExists(client, request);
            if (!dirResult.isSuccess()) {
                return dirResult;
            }
            result = client.uploadDoc(
                request.getReposId(),
                request.getPid() != null ? request.getPid() : 0L,
                request.getPath(),
                fileName,
                1,  // type = file
                (long) fileData.length,
                checkSum,
                fileData,
                fileName,
                request.getDirPath(),
                request.getBatchStartTime(),
                request.getTotalCount(),
                request.getIsEnd(),
                request.getCommitMsg() != null ? request.getCommitMsg() : "上传文件 [" + fileName + "]"
            );
        } else {
            // 简单上传：不传 batch 参数，走 DocSystem 普通文件上传路径
            result = client.uploadFile(
                request.getReposId(),
                request.getPid() != null ? request.getPid() : 0L,
                request.getPath(),
                fileName,
                fileData,
                fileName
            );
        }

        if ("ok".equals(result.get("status")) || Boolean.TRUE.equals(result.get("success"))) {
            log.info("Upload successful: {}", fileName);
            return AgentResponse.ok("File uploaded successfully: " + fileName).withData(result);
        } else {
            // Support multiple DocSystem response formats: msgInfo, message, or generic
            String msg = result.get("msgInfo") != null ? result.get("msgInfo").toString()
                    : result.get("message") != null ? result.get("message").toString()
                    : "Upload failed";
            log.warn("Upload failed: {}", msg);
            return AgentResponse.error(msg);
        }
    }

    /**
     * 确保父目录存在，通过逐级创建（type=1 文件夹）来避免后端 lockDoc null NPE。
     * DocSystem 的 checkAndCreateFolderUploadAction 在目录不存在时 lockDoc 返回 null，
     * 导致访问 docLock.createTime 时 NPE。此方法在批量上传前先创建目录来规避该 bug。
     */
    private AgentResponse ensureParentDirExists(DocSysClient client, UploadRequest request) {
        String dirPath = request.getDirPath();
        if (dirPath == null || dirPath.isEmpty() || "/".equals(dirPath)) {
            return AgentResponse.ok("Root directory, no need to create");
        }

        Integer reposId = request.getReposId();
        if (reposId == null) reposId = 1;

        // 逐级创建目录（/a/b/c -> 先创建 /a，再 /a/b，再 /a/b/c）
        String[] parts = dirPath.split("/");
        StringBuilder currentPath = new StringBuilder();

        for (int i = 1; i < parts.length; i++) {
            String part = parts[i];
            if (part.isEmpty()) continue;
            currentPath.append("/").append(part);

            try {
                Map<String, Object> r = client.addDoc(reposId, 0L, currentPath.toString(), part, 1, 0, null,
                    "创建目录 [" + currentPath + "]");
                log.info("ensureParentDir: {} -> status={}", currentPath, r.get("status"));
            } catch (Exception e) {
                log.warn("ensureParentDir {} failed (may already exist): {}", currentPath, e.getMessage());
                // 忽略错误（目录可能已存在），继续尝试下一级
            }
        }
        return AgentResponse.ok("Parent directories ensured");
    }

    /**
     * 上传多个文件
     */
    private AgentResponse uploadMultipleFiles(DocSysClient client, MultipartFile[] files, UploadRequest request) {
        log.info("Uploading {} files", files.length);

        int successCount = 0;
        int failCount = 0;
        Map<String, Object> failedFiles = new HashMap<>();

        // 如果是批量上传（指定了 batchStartTime），确保父目录存在
        if (request.getBatchStartTime() != null && request.getDirPath() != null) {
            AgentResponse dirResult = ensureParentDirExists(client, request);
            log.info("ensureParentDir result: {}", dirResult.getMessage());
        }

        for (int i = 0; i < files.length; i++) {
            MultipartFile file = files[i];
            if (file.isEmpty()) continue;

            try {
                // 为每个文件设置批次信息
                request.setTotalCount(files.length);
                request.setIsEnd(i == files.length - 1 ? 1 : 0);  // 最后一个文件标记为结束

                AgentResponse result = uploadSingleFile(client, file, request);
                if (result.isSuccess()) {
                    successCount++;
                } else {
                    failCount++;
                    failedFiles.put(file.getOriginalFilename(), result.getMessage());
                }
            } catch (Exception e) {
                failCount++;
                failedFiles.put(file.getOriginalFilename(), e.getMessage());
                log.error("Failed to upload file: {}", file.getOriginalFilename(), e);
            }
        }

        Map<String, Object> response = new HashMap<>();
        response.put("total", files.length);
        response.put("success", successCount);
        response.put("failed", failCount);
        response.put("failedFiles", failedFiles);

        if (failCount == 0) {
            return AgentResponse.ok("All files uploaded successfully").withData(response);
        } else if (successCount > 0) {
            return AgentResponse.ok("Partial upload: " + successCount + " success, " + failCount + " failed").withData(response);
        } else {
            return AgentResponse.error("All uploads failed").withData(response);
        }
    }

    /**
     * 获取文件夹内文件列表（用于文件夹上传预处理）
     */
    @PostMapping("/upload/folder/prepare")
    public AgentResponse prepareFolderUpload(
            @RequestBody UploadRequest request,
            @RequestParam(value = "sessionId", required = false) String sessionId,
            @RequestHeader(value = "Cookie", required = false) String cookie) {

        log.info("Prepare folder upload - reposId: {}, dirPath: {}", request.getReposId(), request.getDirPath());

        Map<String, Object> response = new HashMap<>();
        response.put("batchStartTime", System.currentTimeMillis());
        response.put("ready", true);

        return AgentResponse.ok("Folder upload prepared").withData(response);
    }
    
    private AgentContext getContext(String username, String sessionId) {
        if (sessionId == null) {
            return AgentContext.builder().withSessionId("anonymous").build();
        }
        AgentContext.Builder builder = AgentContext.builder().withSessionId(sessionId);
        if (username != null) {
            builder.withUsername(username);
            builder.withUserId(username);
        }
        User user = currentRunUser.get();
        if (user != null) builder.withRole(user.getType());
        return builder.build();
    }
    
    public static class SessionInfo {
        public String username;
        public String sessionId;
        public String jsessionid;
        public String tenantId;
        /**
         * P2：对话会话 id（＝前端 payload.sessionId）。附件临时目录按它隔离，
         * 必须与 /agent/attachment（上传/列表/删除/入库）使用同一个 id；为空时回退 jsessionid。
         */
        public String agentSessionId;
        public java.util.List<com.DocSystem.agent.attachment.AgentAttachmentSupport.Item> attachments;
        public java.util.function.Consumer<String> noticeSink;
        public java.util.function.Consumer<JSONObject> eventSink;
        public User user;
        public String contextPath;

        /** 附件会话目录键所用的 id（与上传端点一致） */
        public String attachmentSessionKey() {
            return (agentSessionId != null && !agentSessionId.trim().isEmpty()) ? agentSessionId : sessionId;
        }
        
        public SessionInfo(String username, String sessionId) {
            this.username = username;
            this.sessionId = sessionId;
        }
        
        public SessionInfo(String username, String sessionId, String jsessionid) {
            this.username = username;
            this.sessionId = sessionId;
            this.jsessionid = jsessionid;
        }
        
        public SessionInfo(String username, String sessionId, String jsessionid, String tenantId) {
            this.username = username;
            this.sessionId = sessionId;
            this.jsessionid = jsessionid;
            this.tenantId = tenantId;
        }
    }
}
