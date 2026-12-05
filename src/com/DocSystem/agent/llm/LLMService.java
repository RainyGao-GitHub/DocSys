package com.DocSystem.agent.llm;

import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import javax.annotation.PostConstruct;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.DocSystem.agent.tool.ToolCall;
import com.DocSystem.agent.run.RunCancellation;
import com.DocSystem.agent.attachment.AttachmentVision;
import com.DocSystem.agent.audit.AuditLogSanitizer;
import com.DocSystem.agent.monitoring.AgentMetrics;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.BufferedReader;
import java.net.ProxySelector;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * LLM Service - integrates with Ollama for natural language responses
 */
@Service
public class LLMService {

    private static final Logger log = LoggerFactory.getLogger(LLMService.class);

    private static final MediaType JSON_MEDIA = MediaType.parse("application/json; charset=utf-8");

    @Value("${llm.endpoint:http://localhost:11434}")
    private String endpoint;

    @Value("${llm.model:llama3}")
    private String defaultModel;

    @Value("${llm.temperature:0.7}")
    private double temperature;

    /**
     * 单次请求的输出上限。⚠️ 推理模型的 reasoning（CoT）**也计入**该预算
     * （DeepSeek 等：`usage.completion_tokens_details.reasoning_tokens` 是其中的一部分）。
     *
     * <p>2026-10-08：默认值 2048 → **8192**。原值对推理模型太小：多步任务的 reasoning 一长就把预算吃光，
     * `finish_reason=length` 且正文（content）为空 → 上层把"空正文"当最终回答，Agent 无声停在半路
     * （取证见 DevAgentControl/CURRENT_STATE_agent任务中途停止.md）。</p>
     *
     * <p>⚠️ 生效时机：Spring bean 初始化时**静态读取** → 改 properties 后必须重启。
     * 想要**按模型**配就填「AI接入设置 → 高级参数 → maxTokens」（2026-10-08 已接线，见
     * {@link ResolvedLlmConfig#maxTokens}；请求级覆盖值优先于本默认值）。</p>
     */
    @Value("${llm.max-tokens:8192}")
    private int maxTokens;

    /**
     * 本请求实际使用的输出上限：**按模型配置优先**（{@link ResolvedLlmConfig#maxTokens}，来自
     * 「AI接入设置 → 高级参数 → maxTokens」），否则回落到全局默认 {@link #maxTokens}。
     *
     * <p>2026-10-08：此前只认全局默认 → 高级参数里存的 maxTokens **存了也不生效**；而推理模型的
     * reasoning 也吃这个预算，撞上限即 {@code finish_reason=length} + 空正文。</p>
     */
    private int effectiveMaxTokens(Integer override) {
        return override != null && override.intValue() > 0 ? override.intValue() : maxTokens;
    }

    /** 全局默认输出上限（未配按模型值时生效；MainAgent 的"撞顶升级重试"以它为基准） */
    public int getDefaultMaxTokens() {
        return maxTokens;
    }

    @Value("${llm.connect-timeout:30}")
    private int connectTimeout;

    @Value("${llm.chat-timeout:60}")
    private int chatTimeout;

    @Value("${llm.embedding-timeout:10}")
    private int embeddingTimeout;

    @Value("${llm.api-key:}")
    private String apiKey;

    private OkHttpClient httpClient;

    @Autowired(required = false)
    private AgentMetrics agentMetrics;

    /** Measure only the HTTP attempt through response headers, not response-body consumption. */
    private Response executeRequest(Request request) throws IOException {
        RunCancellation.checkCurrent();
        long started = System.nanoTime();
        String outcome = "error";
        try {
            Response response = RunCancellation.execute(httpClient, request);
            if (response.code() == 401) {
                refreshCloudConfigOnAuthFailure();
            }
            outcome = response.isSuccessful() ? "success" : "http_error";
            return response;
        } catch (CancellationException cancelled) {
            outcome = "cancelled";
            throw cancelled;
        } catch (IOException failure) {
            outcome = "io_error";
            if (failure instanceof javax.net.ssl.SSLHandshakeException || failure instanceof java.net.SocketException)
                throw new BeforeResponseException(failure);
            throw failure;
        } finally {
            if (agentMetrics != null) agentMetrics.recordLlmRequest(System.nanoTime() - started, outcome);
        }
    }

    /** 全局大模型 Key 在云端轮换后的自愈：收到 401 即刷新云端配置（本次请求仍按失败处理，下一次请求用新 Key） */
    private static void refreshCloudConfigOnAuthFailure() {
        try {
            AgentCloudSupport cloud = AgentCloudSupportFactory.getInstance();
            if (cloud != null) {
                cloud.refreshNow();
            }
        } catch (Throwable ignored) {
        }
    }

    private static final class BeforeResponseException extends IOException {
        BeforeResponseException(IOException cause) { super(cause.getMessage(), cause); }
    }

    public static boolean beforeResponseTransportFailure(IOException failure) {
        Throwable cause = failure instanceof BeforeResponseException ? failure.getCause() : failure;
        return cause instanceof javax.net.ssl.SSLHandshakeException
                || failure instanceof BeforeResponseException && cause instanceof java.net.SocketException;
    }

    /** Whether endpoint uses OpenAI-compatible format (vs Ollama native) */
    private boolean openAiCompatible = false;
    private final Map<String, List<Map<String, String>>> conversationHistory = new ConcurrentHashMap<>();

    @Value("${llm.backup.endpoint:}")
    private String backupEndpoint;

    @Value("${llm.backup.model:}")
    private String backupModel;

    private boolean hasBackup = false;

    @Autowired(required = false)
    private CircuitBreakerRegistry circuitBreakerRegistry;

    @PostConstruct
    public void init() {
        OkHttpClient.Builder builder = new OkHttpClient.Builder()
                .connectTimeout(connectTimeout, TimeUnit.SECONDS)
                .readTimeout(chatTimeout, TimeUnit.SECONDS)
                .writeTimeout(chatTimeout, TimeUnit.SECONDS);

        // Try to use system proxy on Windows for external APIs (bigmodel.cn)
        try {
            ProxySelector defaultSelector = ProxySelector.getDefault();
            if (defaultSelector != null) {
                builder.proxySelector(defaultSelector);
                List<java.net.Proxy> proxies = defaultSelector.select(URI.create(endpoint));
                log.info("Proxy for {}: {}", AuditLogSanitizer.summary(endpoint),
                        AuditLogSanitizer.summary(String.valueOf(proxies)));
            }
        } catch (Exception e) {
            log.warn("Could not set system proxy: {}", AuditLogSanitizer.failure(e));
        }
        this.httpClient = builder.build();

        // Detect format: Ollama uses /api/chat with native format; OpenAI-compatible uses /v4/chat/completions
        this.openAiCompatible = endpoint != null && (
            endpoint.contains("openai.com") ||
            endpoint.contains("bigmodel.cn") ||
            endpoint.contains("deepseek.com") ||
            endpoint.contains("/v1/") ||
            endpoint.contains("/v4/"));
        this.hasBackup = backupEndpoint != null && !backupEndpoint.isEmpty();
        if (this.hasBackup) {
            log.info("LLM backup configured: endpoint={}, model={}", AuditLogSanitizer.summary(backupEndpoint),
                    AuditLogSanitizer.summary(backupModel.isEmpty() ? defaultModel : backupModel));
        }
        log.info("LLMService initialized: endpoint={}, model={}, connectTimeout={}s, chatTimeout={}s, openAiCompatible={}",
                AuditLogSanitizer.summary(endpoint), AuditLogSanitizer.summary(defaultModel),
                connectTimeout, chatTimeout, openAiCompatible);
    }

    /**
     * Check if primary LLM circuit breaker is open (per D-07).
     */
    private boolean isPrimaryCircuitOpen() {
        RunCancellation.checkCurrent();
        if (circuitBreakerRegistry == null) return false;
        try {
            CircuitBreaker cb = circuitBreakerRegistry.circuitBreaker("llm");
            return cb.getState() == CircuitBreaker.State.OPEN;
        } catch (Exception e) {
            if (e instanceof CancellationException) throw (CancellationException) e;
            RunCancellation.checkCurrent();
            log.debug("Could not check circuit breaker state: {}", AuditLogSanitizer.failure(e));
            return false;
        }
    }

    /**
     * 判断 endpoint 是否为 OpenAI 兼容格式（vs Ollama 原生 /api/chat）。
     * 抽为 static 供 {@link ResolvedLlmConfig} 与请求级路径复用，与 init() 内的探测规则保持一致。
     */
    public static boolean detectOpenAiCompatible(String ep) {
        return ep != null && (
            ep.contains("openai.com") ||
            ep.contains("bigmodel.cn") ||
            ep.contains("deepseek.com") ||
            ep.contains("/v1/") ||
            ep.contains("/v4/") || ep.endsWith("/v1") || ep.endsWith("/v4"));
    }

    private static String chatUrl(String endpoint, boolean openAi) {
        String base = endpoint.endsWith("/") ? endpoint.substring(0, endpoint.length() - 1) : endpoint;
        if (!openAi) return base.endsWith("/api/chat") ? base : base + "/api/chat";
        if (base.endsWith("/chat/completions")) return base;
        if (base.endsWith("/v1") || base.endsWith("/v4")) return base + "/chat/completions";
        return base + (base.contains("bigmodel.cn") ? "/v4/chat/completions" : "/v1/chat/completions");
    }

    /** Keep the marked current user image through internal user/tool messages. */
    private static List<Map<String, Object>> requestMessages(List<? extends Map<String, ?>> messages,
            boolean openAi, boolean supportsVision) {
        int lastUser = -1;
        int currentUser = -1;
        for (int i = 0; i < messages.size(); i++) {
            Map<String, ?> message = messages.get(i);
            if ("user".equals(message.get("role"))) {
                lastUser = i;
                if (Boolean.TRUE.equals(message.get(AttachmentVision.CURRENT_TURN))) currentUser = i;
            }
        }
        // Public callers without a builder marker retain last-user-only behavior.
        if (currentUser < 0) currentUser = lastUser;
        List<Map<String, Object>> result = new ArrayList<>();
        for (int i = 0; i < messages.size(); i++) {
            RunCancellation.checkCurrent();
            Map<String, Object> message = new LinkedHashMap<>(messages.get(i));
            message.remove(AttachmentVision.CURRENT_TURN);
            boolean toolImage = Boolean.TRUE.equals(message.remove(AttachmentVision.TOOL_IMAGE)) && i > currentUser;
            Object content = message.get("content");
            if (message.containsKey("images")) {
                throw new IllegalArgumentException("Use validated attachment image_url parts, not raw images");
            }
            if (content instanceof List) {
                String text = AttachmentVision.textOnlyContent(content);
                if (!supportsVision || (i != currentUser && !toolImage) || !"user".equals(message.get("role"))) {
                    message.put("content", text + (!supportsVision
                            ? "\n[当前接入未启用图片输入，仅发送文字，未发送图片内容]" : ""));
                } else {
                    List<Map<String, Object>> parts = new ArrayList<>();
                    List<String> images = new ArrayList<>();
                    StringBuilder plainText = new StringBuilder();
                    for (Object value : (List<?>) content) {
                        Map<?, ?> part = (Map<?, ?>) value;
                        if ("text".equals(part.get("type"))) {
                            String partText = (String) part.get("text");
                            Map<String, Object> copy = new LinkedHashMap<>();
                            copy.put("type", "text");
                            copy.put("text", partText);
                            parts.add(copy);
                            plainText.append(partText);
                        } else if ("image_url".equals(part.get("type"))) {
                            Object imageValue = part.get("image_url");
                            Object urlValue = imageValue instanceof Map ? ((Map<?, ?>) imageValue).get("url") : null;
                            if (!(urlValue instanceof String)) throw new IllegalArgumentException("Invalid image part");
                            String url = (String) urlValue;
                            if (!url.matches("data:image/(png|jpeg|gif|webp);base64,[A-Za-z0-9+/]+={0,2}")) {
                                throw new IllegalArgumentException("Only inline validated attachment images are supported");
                            }
                            Map<String, Object> image = new LinkedHashMap<>();
                            image.put("url", url);
                            Map<String, Object> copy = new LinkedHashMap<>();
                            copy.put("type", "image_url");
                            copy.put("image_url", image);
                            parts.add(copy);
                            images.add(url.substring(url.indexOf(',') + 1));
                        }
                    }
                    if (openAi) {
                        message.put("content", parts);
                    } else {
                        message.put("content", plainText.toString());
                        if (!images.isEmpty()) message.put("images", images);
                    }
                }
            }
            result.add(message);
        }
        return result;
    }

    /**
     * Execute LLM chat with a specific endpoint and model.
     * Extracted from chat() to support primary/backup switching.
     */
    private String doChat(String targetEndpoint, String targetModel,
                          String targetApiKey, List<? extends Map<String, ?>> messages,
                          Integer maxTokensOverride, boolean supportsVision) throws IOException {
        boolean targetOpenAi = detectOpenAiCompatible(targetEndpoint);

        Map<String, Object> requestBody = new HashMap<>();
        requestBody.put("model", targetModel);
        requestBody.put("messages", requestMessages(messages, targetOpenAi, supportsVision));
        requestBody.put("temperature", temperature);
        requestBody.put("max_tokens", effectiveMaxTokens(maxTokensOverride));
        requestBody.put("stream", false);

        String json = JSON.toJSONString(requestBody);
        LLMUsageMeter.addRequest(json);
        String url = chatUrl(targetEndpoint, targetOpenAi);

        Request.Builder reqBuilder = new Request.Builder()
                .url(url)
                .header("Content-Type", "application/json")
                .post(RequestBody.create(JSON_MEDIA, json));
        if (targetApiKey != null && !targetApiKey.isEmpty()) {
            reqBuilder.header("Authorization", "Bearer " + targetApiKey);
        }
        Request request = reqBuilder.build();

        log.debug("LLM doChat: url={}, model={}, hasApiKey={}", AuditLogSanitizer.summary(url),
                AuditLogSanitizer.summary(targetModel), targetApiKey != null && !targetApiKey.isEmpty());
        Response response = executeRequest(request);
        String body = null;
        try {
            int code = response.code();
            ResponseBody respBody = response.body();
            body = respBody != null ? respBody.string() : "";
            RunCancellation.checkCurrent();
            log.info("LLM doChat response: status={}, bodyLen={}", code, body.length());

            if (code == 200) {
                JSONObject result = JSON.parseObject(body);
                LlmUsage.record(targetModel, result);
                String assistantMessage;

                if (targetOpenAi) {
                    JSONArray choices = result.getJSONArray("choices");
                    if (choices != null && !choices.isEmpty()) {
                        if ("length".equals(choices.getJSONObject(0).getString("finish_reason")))
                            throw new OutputTruncatedException();
                        JSONObject msg = choices.getJSONObject(0).getJSONObject("message");
                        assistantMessage = msg != null ? msg.getString("content") : "";
                    } else {
                        assistantMessage = "";
                    }
                } else {
                    if ("length".equals(result.getString("done_reason"))) throw new OutputTruncatedException();
                    JSONObject messageResult = result.getJSONObject("message");
                    assistantMessage = messageResult != null ? messageResult.getString("content") : "";
                }
                LLMUsageMeter.addResponse(assistantMessage);
                return assistantMessage;
            }

            log.warn("LLM doChat returned status {}: {}", code, AuditLogSanitizer.summary(body));
            throw new LlmHttpException(code, "LLM returned HTTP " + code + ": " + body);
        } finally {
            response.close();
        }
    }

    public static final class OutputTruncatedException extends IOException {
        public OutputTruncatedException() { super("Model output reached the configured token limit"); }
    }

    /**
     * Chat with LLM
     */
    public String chat(String message, String sessionId) throws IOException {
        RunCancellation.checkCurrent();
        // 每次对话前从 DocSystem 现取当前模型（默认第一个），再用刷新后的 defaultModel
        refreshFromSystemConfig(null);
        return chat(message, sessionId, defaultModel);
    }

    /**
     * Chat with specific model
     */
    // Note: @CircuitBreaker and @Retry annotations removed for Spring 4 compatibility
    // Circuit breaker functionality available via isPrimaryCircuitOpen() check
    public String chat(String message, String sessionId, String model) throws IOException {
        RunCancellation.checkCurrent();
        // Get or create conversation history
        List<Map<String, String>> messages = conversationHistory.computeIfAbsent(
            sessionId, k -> new ArrayList<>()
        );

        // Add system prompt
        if (messages.isEmpty()) {
            Map<String, String> sysMsg = new HashMap<>();
            sysMsg.put("role", "system");
            sysMsg.put("content", "DocSys document management context: help users with documents, " +
                       "repositories, and related tasks. Be concise and helpful. " +
                       "You do not know what model or architecture you run on — " +
                       "if asked, say you are an assistant in DocSys and focus on the user's needs.");
            messages.add(sysMsg);
        }

        // Add user message
        Map<String, String> userMsg = new HashMap<>();
        userMsg.put("role", "user");
        userMsg.put("content", message);
        messages.add(userMsg);

        // Per D-06, D-07: Check circuit breaker state for primary/backup switching
        if (hasBackup && isPrimaryCircuitOpen()) {
            log.info("Primary LLM circuit breaker OPEN — switching to backup endpoint");
            String backupM = backupModel.isEmpty() ? defaultModel : backupModel;
            try {
                String response = doChat(backupEndpoint, backupM, apiKey, messages, null, false);
                // Per D-08: Add to conversation history (preserved for next call)
                Map<String, String> asstMsg = new HashMap<>();
                asstMsg.put("role", "assistant");
                asstMsg.put("content", response);
                messages.add(asstMsg);
                while (messages.size() > 20) messages.remove(1);
                return response;
            } catch (Exception e) {
                if (e instanceof CancellationException) throw (CancellationException) e;
                RunCancellation.checkCurrent();
                log.error("Backup LLM also failed: {}", AuditLogSanitizer.failure(e));
                throw e;  // Propagate to circuit breaker / fallback
            }
        }

        // Primary LLM call
        String response = doChat(endpoint, model, apiKey, messages, null, false);
        // Add to conversation history
        Map<String, String> asstMsg2 = new HashMap<>();
        asstMsg2.put("role", "assistant");
        asstMsg2.put("content", response);
        messages.add(asstMsg2);
        while (messages.size() > 20) messages.remove(1);
        return response;
    }

    /**
     * 无状态非流式对话入口：目标 endpoint/model/apiKey 全部来自 {@link ResolvedLlmConfig} 参数，
     * 作为局部变量传递，绝不写入共享字段 —— 因此并发请求各选各的模型互不干扰。
     *
     * <p>与 {@link #chat(String, String)} 的区别：本重载不调用 refreshFromSystemConfig / applyConfig，
     * 全程使用 resolved 中的配置，线程安全。
     */
    public String chat(String message, String sessionId, ResolvedLlmConfig resolved) throws IOException {
        RunCancellation.checkCurrent();
        List<Map<String, String>> messages = conversationHistory.computeIfAbsent(
            sessionId, k -> new ArrayList<>()
        );

        // Add system prompt (same softened prompt as streamChat)
        if (messages.isEmpty()) {
            Map<String, String> sysMsg = new HashMap<>();
            sysMsg.put("role", "system");
            sysMsg.put("content", "DocSys document management context: help users with documents, " +
                       "repositories, and related tasks. Be concise and helpful. " +
                       "You do not know what model or architecture you run on — " +
                       "if asked, say you are an assistant in DocSys and focus on the user's needs.");
            messages.add(sysMsg);
        }

        // Add user message
        Map<String, String> userMsg = new HashMap<>();
        userMsg.put("role", "user");
        userMsg.put("content", message);
        messages.add(userMsg);

        // 目标配置全部来自 resolved（请求级局部变量），不写共享字段
        String chatEndpoint = resolved.endpoint;
        String chatModel = resolved.model;
        String chatApiKey = resolved.apiKey;
        boolean supportsVision = resolved.supportsVision;
        boolean chatOpenAi = resolved.openAiCompatible;

        // Circuit breaker: primary/backup switching
        if (hasBackup && isPrimaryCircuitOpen()) {
            log.info("Primary LLM circuit breaker OPEN — switching to backup endpoint");
            chatEndpoint = backupEndpoint;
            chatModel = backupModel.isEmpty() ? defaultModel : backupModel;
            chatApiKey = apiKey;
            supportsVision = false;
            chatOpenAi = detectOpenAiCompatible(chatEndpoint);
        }

        String response = doChat(chatEndpoint, chatModel, chatApiKey, messages, resolved.maxTokens, supportsVision);

        // Add to conversation history
        Map<String, String> asstMsg = new HashMap<>();
        asstMsg.put("role", "assistant");
        asstMsg.put("content", response);
        messages.add(asstMsg);
        while (messages.size() > 20) messages.remove(1);
        return response;
    }

    /**
     * 无状态对话重载：直接传入完整消息列表（含自定义 system prompt / tool 结果），
     * 不管理 conversationHistory，不写共享字段。
     *
     * <p>供 ToolUseLoop（工具推理循环）使用——它需要自行控制 system 提示词
     * 与工具执行结果回灌，无法复用按 sessionId 管理的对话历史。</p>
     *
     * @param messages 完整消息列表（role ∈ system/user/assistant）
     * @param resolved 请求级模型配置；null 时回退系统默认（只读解析，不写共享字段）
     * @return LLM 原始输出
     */
    public String chat(List<? extends Map<String, ?>> messages, ResolvedLlmConfig resolved) throws IOException {
        RunCancellation.checkCurrent();
        if (resolved == null) {
            resolved = resolveDefaultConfig();
        }
        // 目标配置全部来自 resolved（请求级局部变量），不写共享字段
        String chatEndpoint = resolved.endpoint;
        String chatModel = resolved.model;
        String chatApiKey = resolved.apiKey;
        boolean supportsVision = resolved.supportsVision;

        // Circuit breaker: primary/backup switching
        if (hasBackup && isPrimaryCircuitOpen()) {
            log.info("Primary LLM circuit breaker OPEN — switching to backup endpoint");
            chatEndpoint = backupEndpoint;
            chatModel = backupModel.isEmpty() ? defaultModel : backupModel;
            chatApiKey = apiKey;
            supportsVision = false;
        }

        return doChat(chatEndpoint, chatModel, chatApiKey, messages, resolved.maxTokens, supportsVision);
    }

    /**
     * T10：非流式原生工具调用通道 —— 请求携带 tools + tool_choice，返回结构化 tool_calls。
     *
     * <p>双通道语义：{@link LlmTurnResult#nativeToolCalls} 非空 → 调用方直接执行；
     * 端点 400 拒绝 tools（thinking 类模型）→ 去 tools 重试一次，返回 {@code toolsRejected=true}
     * 的纯文本结果，由调用方切换文本通道。</p>
     *
     * @param messages   完整消息列表（role ∈ system/user/assistant/tool；tool 消息含 tool_call_id）
     * @param resolved   请求级模型配置
     * @param tools      OpenAI 格式工具数组（null/空 → 不带 tools）
     * @param toolChoice "auto"/null → auto；其它值原样下发
     */
    public LlmTurnResult chatNative(List<Map<String, Object>> messages, ResolvedLlmConfig resolved,
                                    JSONArray tools, String toolChoice) throws IOException {
        RunCancellation.checkCurrent();
        if (resolved == null) {
            resolved = resolveDefaultConfig();
        }
        String chatEndpoint = resolved.endpoint;
        String chatModel = resolved.model;
        String chatApiKey = resolved.apiKey;
        boolean supportsVision = resolved.supportsVision;

        // Circuit breaker: primary/backup switching
        if (hasBackup && isPrimaryCircuitOpen()) {
            log.info("Primary LLM circuit breaker OPEN — switching to backup endpoint");
            chatEndpoint = backupEndpoint;
            chatModel = backupModel.isEmpty() ? defaultModel : backupModel;
            chatApiKey = apiKey;
            supportsVision = false;
        }

        boolean toolsRequested = tools != null && !tools.isEmpty();
        LlmTurnResult result = doChatNative(chatEndpoint, chatModel, chatApiKey, messages, tools, toolChoice,
                resolved.maxTokens, supportsVision);
        RunCancellation.checkCurrent();
        if (result.toolsRejected && toolsRequested) {
            log.warn("LLM native tools rejected (HTTP 400) — retrying once without tools");
            LlmTurnResult retried = doChatNative(chatEndpoint, chatModel, chatApiKey, com.DocSystem.agent.tool.ToolPromptBuilder.withTextToolSchemas(messages, tools), null, null,
                    resolved.maxTokens, supportsVision);
            // 保留 rejected 标记（调用方据此在后续轮次关闭原生通道），文本取重试结果
            return retried.withToolsRejected();
        }
        return result;
    }

    /** 单次原生请求：带 tools 时 400 → 返回 rejected 结果（不抛异常，交由上层去 tools 重试） */
    private LlmTurnResult doChatNative(String targetEndpoint, String targetModel, String targetApiKey,
            List<Map<String, Object>> messages, JSONArray tools, String toolChoice,
            Integer maxTokensOverride, boolean supportsVision) throws IOException {
        boolean targetOpenAi = detectOpenAiCompatible(targetEndpoint);
        boolean toolsRequested = tools != null && !tools.isEmpty();

        Map<String, Object> requestBody = new HashMap<>();
        requestBody.put("model", targetModel);
        requestBody.put("messages", requestMessages(messages, targetOpenAi, supportsVision));
        requestBody.put("temperature", temperature);
        requestBody.put("max_tokens", effectiveMaxTokens(maxTokensOverride));
        requestBody.put("stream", false);
        if (toolsRequested) {
            requestBody.put("tools", tools);
            requestBody.put("tool_choice",
                    toolChoice != null && !toolChoice.trim().isEmpty() ? toolChoice.trim() : "auto");
        }

        String json = JSON.toJSONString(requestBody);
        LLMUsageMeter.addRequest(json);
        String url = chatUrl(targetEndpoint, targetOpenAi);

        Request.Builder reqBuilder = new Request.Builder()
                .url(url)
                .header("Content-Type", "application/json")
                .post(RequestBody.create(JSON_MEDIA, json));
        if (targetApiKey != null && !targetApiKey.isEmpty()) {
            reqBuilder.header("Authorization", "Bearer " + targetApiKey);
        }
        Request request = reqBuilder.build();

        Response response = executeRequest(request);
        String body = null;
        try {
            int code = response.code();
            ResponseBody respBody = response.body();
            body = respBody != null ? respBody.string() : "";
            RunCancellation.checkCurrent();
            log.info("LLM chatNative response: status={}, bodyLen={}, toolsSent={}", code, body.length(), toolsRequested);

            if (code == 200) {
                JSONObject result = JSON.parseObject(body);
                LlmUsage.record(targetModel, result);
                if (targetOpenAi) {
                    JSONArray choices = result.getJSONArray("choices");
                    if (choices != null && !choices.isEmpty()) {
                        JSONObject msg = choices.getJSONObject(0).getJSONObject("message");
                        String text = msg != null && msg.getString("content") != null
                                ? msg.getString("content") : "";
                        boolean truncated = "length".equals(choices.getJSONObject(0).getString("finish_reason"));
                        if (truncated) return LlmTurnResult.text(text, true);
                        try {
                            List<ToolCall> calls = parseNativeToolCalls(msg);
                            return calls.isEmpty() ? LlmTurnResult.text(text) : LlmTurnResult.toolCalls(text, calls);
                        } catch (InvalidToolCallException invalid) {
                            return LlmTurnResult.malformed(text);
                        }
                    }
                    return LlmTurnResult.text("");
                }
                JSONObject messageResult = result.getJSONObject("message");
                String assistantMessage = messageResult != null && messageResult.getString("content") != null
                        ? messageResult.getString("content") : "";
                return LlmTurnResult.text(assistantMessage, "length".equals(result.getString("done_reason")));
            }
            if (code == 400 && toolsRequested) {
                log.warn("LLM chatNative tools rejected: status=400 body={}",
                        AuditLogSanitizer.summary(body));
                return LlmTurnResult.rejected("");
            }
            log.warn("LLM chatNative returned status {}: {}", code, AuditLogSanitizer.summary(body));
            throw new LlmHttpException(code, "LLM returned HTTP " + code + ": " + body);
        } finally {
            response.close();
        }
    }

    /**
     * T10：解析 OpenAI 兼容 message.tool_calls[] → ToolCall 列表。
     * Arguments must be a complete JSON object; malformed batches are never executable.
     */
    public static List<ToolCall> parseNativeToolCalls(JSONObject message) {
        List<ToolCall> calls = new ArrayList<>();
        if (message == null) {
            return calls;
        }
        JSONArray tcs = message.getJSONArray("tool_calls");
        if (tcs == null) {
            return calls;
        }
        for (int i = 0; i < tcs.size(); i++) {
            JSONObject tc = tcs.getJSONObject(i);
            if (tc == null) throw new InvalidToolCallException();
            String id = tc.getString("id");
            JSONObject fn = tc.getJSONObject("function");
            if (fn == null) throw new InvalidToolCallException();
            String name = fn.getString("name");
            if (name == null || name.trim().isEmpty()) throw new InvalidToolCallException();
            String argsStr = fn.getString("arguments");
            JSONObject args = parseToolArguments(argsStr);
            calls.add(new ToolCall(id, name, args, argsStr));
        }
        return calls;
    }

    public static final class InvalidToolCallException extends IllegalArgumentException {
        public final boolean toolsRejected;
        public InvalidToolCallException() { this(false); }
        public InvalidToolCallException(boolean toolsRejected) {
            super("Native tool arguments must be a complete JSON object");
            this.toolsRejected = toolsRejected;
        }
    }

    /** Validate before parsing: Fastjson's permissive parser alone accepts non-JSON syntax. */
    public static JSONObject parseToolArguments(String raw) {
        try {
            if (raw != null && raw.trim().startsWith("{")
                    && com.alibaba.fastjson.JSONValidator.from(raw).setSupportMultiValue(false).validate()) {
                return JSON.parseObject(raw);
            }
        } catch (Exception e) {
            if (e instanceof CancellationException) throw (CancellationException) e;
            RunCancellation.checkCurrent();
        }
        log.warn("LLM native tool_call arguments not JSON: {}", AuditLogSanitizer.summary(raw));
        throw new InvalidToolCallException();
    }

    /**
     * Clear conversation history
     */
    public void clearHistory(String sessionId) {
        conversationHistory.remove(sessionId);
    }

    /**
     * Get available models
     */
    public List<String> getAvailableModels() {
        RunCancellation.checkCurrent();
        try {
            String modelsPath = openAiCompatible ? "/v1/models" : "/api/tags";
            Request.Builder reqBuilder = new Request.Builder()
                    .url(endpoint + modelsPath)
                    .get();
            if (apiKey != null && !apiKey.isEmpty()) {
                reqBuilder.header("Authorization", "Bearer " + apiKey);
            }
            Request request = reqBuilder.build();

            Response response = executeRequest(request);
            try {
                if (response.code() == 200) {
                    ResponseBody respBody = response.body();
                    String bodyStr = respBody != null ? respBody.string() : "";
                    RunCancellation.checkCurrent();
                    if (openAiCompatible) {
                        // OpenAI/bigmodel format: {"data":[{"id":"model-name","object":"model"}]}
                        JSONObject result = JSON.parseObject(bodyStr);
                        JSONArray modelsArray = result.getJSONArray("data");
                        if (modelsArray != null) {
                            List<String> modelNames = new ArrayList<>();
                            for (int i = 0; i < modelsArray.size(); i++) {
                                JSONObject model = modelsArray.getJSONObject(i);
                                if (model != null) {
                                    modelNames.add(model.getString("id"));
                                }
                            }
                            return modelNames;
                        }
                    } else {
                        // Ollama format: {"models":[{"name":"..."}]}
                        JSONObject result = JSON.parseObject(bodyStr);
                        JSONArray modelsArray = result.getJSONArray("models");
                        if (modelsArray != null) {
                            List<String> modelNames = new ArrayList<>();
                            for (int i = 0; i < modelsArray.size(); i++) {
                                JSONObject model = modelsArray.getJSONObject(i);
                                if (model != null) {
                                    modelNames.add(model.getString("name"));
                                }
                            }
                            return modelNames;
                        }
                    }
                }
            } finally {
                response.close();
            }
        } catch (Exception e) {
            if (e instanceof CancellationException) throw (CancellationException) e;
            RunCancellation.checkCurrent();
            log.error("Failed to get models: {}", AuditLogSanitizer.failure(e));
        }

        return Arrays.asList(defaultModel);
    }

    /**
     * Check if LLM service is available
     */
    public boolean isAvailable() {
        RunCancellation.checkCurrent();
        try {
            // 现取当前模型配置，确保可用性检查针对的是 DocSystem 实际配置的模型
            refreshFromSystemConfig(null);
            // Probe the actual chat endpoint with a minimal request — this works for both
            // OpenAI-compatible (bigmodel.cn, deepseek, etc.) and Ollama.
            String chatPath = openAiCompatible
                    ? ((endpoint != null && endpoint.contains("bigmodel.cn")) ? "/v4/chat/completions" : "/v1/chat/completions")
                    : "/api/chat";

            Map<String, Object> requestBody = new HashMap<>();
            requestBody.put("model", defaultModel);
            Map<String, String> pingMsg = new HashMap<>();
            pingMsg.put("role", "user");
            pingMsg.put("content", "ping");
            requestBody.put("messages", Arrays.asList(pingMsg));
            requestBody.put("max_tokens", 1);
            requestBody.put("stream", false);
            String json = JSON.toJSONString(requestBody);

            Request.Builder reqBuilder = new Request.Builder()
                    .url(endpoint + chatPath)
                    .header("Content-Type", "application/json")
                    .post(RequestBody.create(JSON_MEDIA, json));
            if (apiKey != null && !apiKey.isEmpty()) {
                reqBuilder.header("Authorization", "Bearer " + apiKey);
            }
            Request request = reqBuilder.build();

            log.debug("LLM availability check: url={}", AuditLogSanitizer.summary(endpoint + chatPath));
            Response response = executeRequest(request);
            try {
                int code = response.code();
                log.info("LLM availability: status={}", code);
                // Accept any non-5xx status as "available" (4xx = auth/model issue, not connectivity)
                return code >= 200 && code < 500;
            } finally {
                response.close();
            }
        } catch (Exception e) {
            if (e instanceof CancellationException) throw (CancellationException) e;
            RunCancellation.checkCurrent();
            log.warn("LLM availability check failed: {}", AuditLogSanitizer.failure(e));
            return false;
        }
    }

    /**
     * Apply LLM configuration (called from SubAgent).
     */
    public void applyConfig(String url, String model, String apiKey) {
        if (url != null && !url.trim().isEmpty()) {
            this.endpoint = url;
        }
        if (model != null && !model.trim().isEmpty()) {
            this.defaultModel = model;
        }
        if (apiKey != null && !apiKey.trim().isEmpty()) {
            this.apiKey = apiKey;
        }
        // 重新检测 endpoint 格式（OpenAI 兼容 vs Ollama），否则切换 endpoint 后路径判断仍用旧值
        this.openAiCompatible = endpoint != null && (
            endpoint.contains("openai.com") ||
            endpoint.contains("bigmodel.cn") ||
            endpoint.contains("deepseek.com") ||
            endpoint.contains("/v1/") ||
            endpoint.contains("/v4/") ||
            endpoint.endsWith("/v1") ||
            endpoint.endsWith("/v4"));
    }

    /**
     * 每次对话/可用性检查前，从 DocSystem 的内存配置 {@code BaseFunction.systemLLMConfig}
     * 现取当前模型（默认第一个），覆盖本 Service 的 endpoint/model/apiKey。
     *
     * <p>这与 DocSystem AIChat 的理念一致：模型在“使用时”确定，支持多模型；DocSystem 未配置
     * 或配置不可用时不做兜底（不再 fallback 到 Ollama 默认 localhost:11434），保持原字段值，
     * 让后续真实请求自然报错，由上层正确显示——配置错误/模型不可用是正常情况，报错即可。
     *
     * @param llmIndex 用户选择的模型序号（null 表示默认第一个）
     */
    private void refreshFromSystemConfig(Integer llmIndex) {
        try {
            com.DocSystem.common.entity.SystemLLMConfig cfg =
                com.DocSystem.common.BaseFunction.systemLLMConfig;
            if (cfg == null || !cfg.enabled
                    || cfg.llmConfigList == null || cfg.llmConfigList.isEmpty()) {
                return; // DocSystem 未配置可用 LLM：不覆盖，交由真实请求报错
            }
            int idx = (llmIndex != null && llmIndex >= 0 && llmIndex < cfg.llmConfigList.size())
                ? llmIndex : 0;
            com.DocSystem.common.entity.LLMConfig m = cfg.llmConfigList.get(idx);
            applyConfig(m.url, m.modelName, m.apikey);
        } catch (Exception e) {
            if (e instanceof CancellationException) throw (CancellationException) e;
            RunCancellation.checkCurrent();
            log.warn("refreshFromSystemConfig failed (ignored, will use existing config): {}", AuditLogSanitizer.failure(e));
        }
    }

    /**
     * 只读解析系统默认 LLM 配置（不写共享字段，无并发竞态）。
     *
     * <p>供无状态入口（{@link #chat(List, ResolvedLlmConfig)}）在 resolved=null 时回退使用：
     * 优先从 DocSystem 内存配置 {@code systemLLMConfig} 取第一个模型；
     * 未配置时回退当前共享字段（只读）。</p>
     */
    private ResolvedLlmConfig resolveDefaultConfig() {
        try {
            com.DocSystem.common.entity.SystemLLMConfig cfg =
                com.DocSystem.common.BaseFunction.systemLLMConfig;
            if (cfg != null && cfg.enabled
                    && cfg.llmConfigList != null && !cfg.llmConfigList.isEmpty()) {
                com.DocSystem.common.entity.LLMConfig m = cfg.llmConfigList.get(0);
                if (m != null && m.url != null && !m.url.isEmpty()) {
                    String modelName = m.modelName != null ? m.modelName : defaultModel;
                    return new ResolvedLlmConfig(m.url, modelName, m.apikey, modelName,
                            ResolvedLlmConfig.parseSupportsVision(m.settings),
                            ResolvedLlmConfig.parseMaxTokens(m.settings));
                }
            }
        } catch (Exception e) {
            if (e instanceof CancellationException) throw (CancellationException) e;
            RunCancellation.checkCurrent();
            log.warn("resolveDefaultConfig failed (using shared fields): {}", AuditLogSanitizer.failure(e));
        }
        return new ResolvedLlmConfig(endpoint, defaultModel, apiKey, defaultModel);
    }

    /**
     * Get configuration summary (called from SubAgent).
     */
    public String getConfigSummary() {
        return "endpoint=" + endpoint + ", model=" + defaultModel + ", apiKey=" + (apiKey != null ? "***" : "null");
    }

    /**
     * Error handler for LLM failures.
     * Returns a user-friendly message instead of a raw exception.
     */
    private String handleLLMError(String message, String sessionId, String model, Exception e) {
        if (e instanceof CancellationException) throw (CancellationException) e;
        RunCancellation.checkCurrent();
        log.error("LLM call failed: {}", AuditLogSanitizer.failure(e));
        return "抱歉，AI 服务暂时不可用（" + e.getClass().getSimpleName() + "），请稍后重试。";
    }

    /**
     * Error handler for streaming chat failures.
     * Returns an iterator with a single error marker so the SSE handler emits a proper error.
     */
    private Iterator<String> handleStreamError(String message, String sessionId, String model, Exception e) {
        if (e instanceof CancellationException) throw (CancellationException) e;
        RunCancellation.checkCurrent();
        log.error("LLM streaming failed: {}", AuditLogSanitizer.failure(e));
        return Arrays.asList("[ERROR] 抱歉，AI 服务暂时不可用（" + e.getClass().getSimpleName() + "），请稍后重试。").iterator();
    }

    /**
     * Error handler for streaming chat (3-param overload).
     */
    private Iterator<String> handleStreamError(String message, String sessionId, Exception e) {
        if (e instanceof CancellationException) throw (CancellationException) e;
        RunCancellation.checkCurrent();
        log.error("LLM streaming failed: {}", AuditLogSanitizer.failure(e));
        return Arrays.asList("[ERROR] 抱歉，AI 服务暂时不可用（" + e.getClass().getSimpleName() + "），请稍后重试。").iterator();
    }

    /**
     * Streaming chat - returns lines for SSE
     * Each line is a JSON object with "content" field for partial responses
     * or "done" for completion
     */
    // Note: @CircuitBreaker and @Retry annotations removed for Spring 4 compatibility
    public Iterator<String> streamChat(String message, String sessionId) throws IOException {
        RunCancellation.checkCurrent();
        // 每次流式对话前从 DocSystem 现取当前模型
        refreshFromSystemConfig(null);
        return streamChat(message, sessionId, defaultModel);
    }

    // Note: @CircuitBreaker and @Retry annotations removed for Spring 4 compatibility
    public Iterator<String> streamChat(String message, String sessionId, String model) throws IOException {
        RunCancellation.checkCurrent();
        // 向后兼容：用当前共享字段包装成 ResolvedLlmConfig
        return streamChat(message, sessionId,
                new ResolvedLlmConfig(endpoint, model, apiKey, defaultModel));
    }

    /**
     * 无状态流式对话入口：目标 endpoint/model/apiKey 全部来自 {@link ResolvedLlmConfig} 参数，
     * 作为局部变量传递，绝不写入共享字段 —— 因此并发请求各选各的模型互不干扰。
     */
    public Iterator<String> streamChat(String message, String sessionId, ResolvedLlmConfig resolved) throws IOException {
        RunCancellation.checkCurrent();
        List<String> chunks = new java.util.concurrent.CopyOnWriteArrayList<>();

        try {
            List<Map<String, String>> messages = conversationHistory.computeIfAbsent(
                sessionId, k -> new ArrayList<>()
            );

            if (messages.isEmpty()) {
                Map<String, String> sysMsg = new HashMap<>();
                sysMsg.put("role", "system");
                sysMsg.put("content", "DocSys document management context: help users with documents, " +
                               "repositories, and related tasks. Be concise and helpful. " +
                               "You do not know what model or architecture you run on — " +
                               "if asked, say you are an assistant in DocSys and focus on the user's needs.");
                messages.add(sysMsg);
            }
            Map<String, String> userMsg = new HashMap<>();
            userMsg.put("role", "user");
            userMsg.put("content", message);
            messages.add(userMsg);

            // 目标配置来自 resolved（请求级），全程局部变量，不写共享字段
            String streamEndpoint = resolved.endpoint;
            String streamModel = resolved.model;
            String streamApiKey = resolved.apiKey;
            boolean supportsVision = resolved.supportsVision;
            boolean streamOpenAi = resolved.openAiCompatible;
            // Per D-07: Check circuit breaker state for primary/backup switching
            if (hasBackup && isPrimaryCircuitOpen()) {
                log.info("Primary LLM circuit breaker OPEN for streaming — switching to backup");
                streamEndpoint = backupEndpoint;
                streamModel = backupModel.isEmpty() ? defaultModel : backupModel;
                streamApiKey = apiKey;
                supportsVision = false;
                streamOpenAi = detectOpenAiCompatible(streamEndpoint);
            }

            Map<String, Object> requestBody = new HashMap<>();
            requestBody.put("model", streamModel);
            requestBody.put("messages", requestMessages(messages, streamOpenAi, supportsVision));
            requestBody.put("temperature", temperature);
            requestBody.put("max_tokens", effectiveMaxTokens(resolved.maxTokens));
            requestBody.put("stream", true);

            String json = JSON.toJSONString(requestBody);
            LLMUsageMeter.addRequest(json);
            String url = chatUrl(streamEndpoint, streamOpenAi);

            Request.Builder reqBuilder = new Request.Builder()
                    .url(url)
                    .header("Content-Type", "application/json")
                    .post(RequestBody.create(JSON_MEDIA, json));
            if (streamApiKey != null && !streamApiKey.isEmpty()) {
                reqBuilder.header("Authorization", "Bearer " + streamApiKey);
            }
            Request request = reqBuilder.build();

            Response response = executeRequest(request);
            try {
                if (response.code() == 200) {
                    ResponseBody respBody = response.body();
                    if (respBody != null) {
                        InputStream in = respBody.byteStream();
                        try (BufferedReader reader = new BufferedReader(
                                new InputStreamReader(in, StandardCharsets.UTF_8))) {
                            StringBuilder fullResponse = new StringBuilder();
                            String line;
                            while ((line = reader.readLine()) != null) {
                                RunCancellation.checkCurrent();
                                if (line.startsWith("data: ")) {
                                    line = line.substring(6);
                                }
                                if (line.isEmpty() || line.equals("[DONE]")) continue;

                                try {
                                    JSONObject obj = JSON.parseObject(line);
                                    String content = null;
                                    boolean done = false;

                                    if (streamOpenAi) {
                                        // OpenAI SSE format: {"choices":[{"delta":{"content":"..."}}]}
                                        JSONArray choices = obj.getJSONArray("choices");
                                        if (choices != null && !choices.isEmpty()) {
                                            JSONObject delta = choices.getJSONObject(0).getJSONObject("delta");
                                            if (delta != null) content = delta.getString("content");
                                            // OpenAI uses choices[0].finish_reason != null to signal done
                                            String finishReason = choices.getJSONObject(0).getString("finish_reason");
                                            done = finishReason != null && !finishReason.isEmpty() && !"length".equals(finishReason);
                                        }
                                    } else {
                                        // Ollama SSE format: {"message":{"content":"..."},"done":true}
                                        JSONObject msg = obj.getJSONObject("message");
                                        if (msg != null) content = msg.getString("content");
                                        Boolean d = obj.getBoolean("done");
                                        done = d != null && d;
                                    }

                                    if (content != null && !content.isEmpty()) {
                                        fullResponse.append(content);
                                        chunks.add(content);
                                    }
                                    if (done) {
                                        chunks.add("[DONE]");
                                        // Add to history
                                        Map<String, String> asstMsg = new HashMap<>();
                                        asstMsg.put("role", "assistant");
                                        asstMsg.put("content", fullResponse.toString());
                                        messages.add(asstMsg);
                                        while (messages.size() > 20) messages.remove(1);
                                    }
                                } catch (Exception e) {
                                    if (e instanceof CancellationException) throw (CancellationException) e;
                                    RunCancellation.checkCurrent();
                                    // Skip malformed JSON
                                }
                            }
                        }
                    }
                } else {
                    // Non-200 response: throw so outer catch can rethrow to Resilience4j
                    throw new LlmHttpException(response.code(),
                        "LLM streaming returned HTTP " + response.code());
                }
            } finally {
                response.close();
            }
        } catch (Exception e) {
            if (e instanceof CancellationException) throw (CancellationException) e;
            RunCancellation.checkCurrent();
            log.error("LLM streaming failed, propagating to circuit breaker: {}", AuditLogSanitizer.failure(e));
            throw new RuntimeException("LLM streaming failed: " + e.getMessage(), e);
        }

        RunCancellation.checkCurrent();
        // Ensure [DONE] is always present
        if (!chunks.isEmpty() && !"[DONE]".equals(chunks.get(chunks.size() - 1))) {
            chunks.add("[DONE]");
        }
        final RunCancellation cancellation = RunCancellation.current();
        final Iterator<String> iterator = chunks.iterator();
        return new Iterator<String>() {
            @Override
            public boolean hasNext() {
                if (cancellation != null) cancellation.check();
                RunCancellation.checkCurrent();
                return iterator.hasNext();
            }

            @Override
            public String next() {
                if (!hasNext()) throw new NoSuchElementException();
                return iterator.next();
            }
        };
    }

    /**
     * 无状态多消息流式对话（T7.1.1/T7.1.2）：对偶 {@link #chat(List, ResolvedLlmConfig)} 的流式版本。
     *
     * <p>与现有 {@link #streamChat(String, String, ResolvedLlmConfig)} 的区别：</p>
     * <ul>
     *   <li>直接接收完整消息列表（自定义 system prompt / 工具结果回灌），不管理 conversationHistory；</li>
     *   <li>返回 {@link StreamChunk} 迭代器——text 与 reasoning 分片分离
     *       （OpenAI 兼容流 delta 的 {@code reasoning_content}/{@code reasoning} 字段）；</li>
     *   <li>全程请求级局部变量，不写共享字段（线程安全）。</li>
     * </ul>
     *
     * @param messages 完整消息列表（role ∈ system/user/assistant）
     * @param resolved 请求级模型配置；null 时回退系统默认（只读解析，不写共享字段）
     * @return StreamChunk 迭代器（末尾必有 done 标记）
     */
    public Iterator<StreamChunk> streamChatChunks(List<? extends Map<String, ?>> messages,
                                                  ResolvedLlmConfig resolved) throws IOException {
        RunCancellation.checkCurrent();
        try {
            if (resolved == null) {
                resolved = resolveDefaultConfig();
            }
            String streamEndpoint = resolved.endpoint;
            String streamModel = resolved.model;
            String streamApiKey = resolved.apiKey;
            boolean supportsVision = resolved.supportsVision;
            boolean streamOpenAi = resolved.openAiCompatible;

            // Circuit breaker: primary/backup switching
            if (hasBackup && isPrimaryCircuitOpen()) {
                log.info("Primary LLM circuit breaker OPEN for streaming — switching to backup endpoint");
                streamEndpoint = backupEndpoint;
                streamModel = backupModel.isEmpty() ? defaultModel : backupModel;
                streamApiKey = apiKey;
                supportsVision = false;
                streamOpenAi = detectOpenAiCompatible(streamEndpoint);
            }

            Map<String, Object> requestBody = new HashMap<>();
            requestBody.put("model", streamModel);
            requestBody.put("messages", requestMessages(messages, streamOpenAi, supportsVision));
            requestBody.put("temperature", temperature);
            requestBody.put("max_tokens", effectiveMaxTokens(resolved.maxTokens));
            requestBody.put("stream", true);

            String json = JSON.toJSONString(requestBody);
            LLMUsageMeter.addRequest(json);
            String url = chatUrl(streamEndpoint, streamOpenAi);

            Request.Builder reqBuilder = new Request.Builder()
                    .url(url)
                    .header("Content-Type", "application/json")
                    .post(RequestBody.create(JSON_MEDIA, json));
            if (streamApiKey != null && !streamApiKey.isEmpty()) {
                reqBuilder.header("Authorization", "Bearer " + streamApiKey);
            }
            Request request = reqBuilder.build();

            Response response = executeRequest(request);
            if (response.code() != 200) {
                String errBody = "";
                try {
                    ResponseBody rb = response.body();
                    errBody = rb != null ? rb.string() : "";
                } catch (CancellationException e) {
                    throw e;
                } catch (Exception e) {
                    RunCancellation.checkCurrent();
                } finally {
                    response.close();
                }
                RunCancellation.checkCurrent();
                log.warn("LLM streaming returned status {}: {}", response.code(), AuditLogSanitizer.summary(errBody));
                throw new LlmHttpException(response.code(),
                        "LLM streaming returned HTTP " + response.code() + ": " + errBody);
            }
            ResponseBody respBody = response.body();
            if (respBody == null) {
                response.close();
                List<StreamChunk> onlyDone = new ArrayList<>();
                onlyDone.add(StreamChunk.done());
                return onlyDone.iterator();
            }
            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(respBody.byteStream(), StandardCharsets.UTF_8));
            // ★ 真流式：返回惰性迭代器，逐行读取 SSE 响应，分片到达即返回（绝不先缓冲全部）
            return new StreamChunkIterator(reader, response, streamOpenAi);
        } catch (IOException e) {
            RunCancellation.checkCurrent();
            throw e;
        } catch (Exception e) {
            if (e instanceof CancellationException) throw (CancellationException) e;
            RunCancellation.checkCurrent();
            log.error("LLM streaming (chunks) failed: {}", AuditLogSanitizer.failure(e));
            throw new RuntimeException("LLM streaming failed: " + e.getMessage(), e);
        }
    }

    /**
     * T10：流式原生工具调用通道 —— 请求携带 tools + tool_choice，
     * 逐 token 返回 text/reasoning 分片；流结束后、done 之前逐个返回 {@link StreamChunk#toolCall} 完成块。
     *
     * <p>端点 400 拒绝 tools（thinking 类模型）→ 自动去 tools 重试一次，并在分片最前返回
     * {@link StreamChunk#toolsRejected()} 标记块（调用方据此在后续轮次关闭 tools）。</p>
     *
     * @param messages   完整消息列表（role ∈ system/user/assistant/tool）
     * @param resolved   请求级模型配置
     * @param tools      OpenAI 格式工具数组（null/空 → 不带 tools，等价旧 streamChatChunks）
     * @param toolChoice "auto"/null → auto；其它值原样下发
     */
    public Iterator<StreamChunk> streamChatChunksNative(List<Map<String, Object>> messages,
                                                        ResolvedLlmConfig resolved,
                                                        JSONArray tools, String toolChoice) throws IOException {
        RunCancellation.checkCurrent();
        try {
            if (resolved == null) {
                resolved = resolveDefaultConfig();
            }
            String streamEndpoint = resolved.endpoint;
            String streamModel = resolved.model;
            String streamApiKey = resolved.apiKey;
            boolean supportsVision = resolved.supportsVision;
            boolean streamOpenAi = resolved.openAiCompatible;

            // Circuit breaker: primary/backup switching
            if (hasBackup && isPrimaryCircuitOpen()) {
                log.info("Primary LLM circuit breaker OPEN for streaming — switching to backup endpoint");
                streamEndpoint = backupEndpoint;
                streamModel = backupModel.isEmpty() ? defaultModel : backupModel;
                streamApiKey = apiKey;
                supportsVision = false;
                streamOpenAi = detectOpenAiCompatible(streamEndpoint);
            }

            boolean toolsRequested = tools != null && !tools.isEmpty();
            String effectiveToolChoice = toolsRequested
                    ? (toolChoice != null && !toolChoice.trim().isEmpty() ? toolChoice.trim() : "auto")
                    : null;
            StreamOpenResult open = openStreamResponse(streamEndpoint, streamModel, streamApiKey,
                    streamOpenAi, messages, toolsRequested ? tools : null, effectiveToolChoice,
                    resolved.maxTokens, supportsVision);

            ResponseBody respBody = open.response.body();
            if (respBody == null) {
                open.response.close();
                List<StreamChunk> onlyDone = new ArrayList<>();
                onlyDone.add(StreamChunk.done());
                return onlyDone.iterator();
            }
            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(respBody.byteStream(), StandardCharsets.UTF_8));
            // ★ 真流式：返回惰性迭代器，逐行读取 SSE；text/reasoning 即时返回，tool_calls 流末聚合，done 收尾
            return new StreamChunkIterator(reader, open.response, streamOpenAi,
                    toolsRequested, open.toolsRejected);
        } catch (IOException e) {
            RunCancellation.checkCurrent();
            throw e;
        } catch (Exception e) {
            if (e instanceof CancellationException) throw (CancellationException) e;
            RunCancellation.checkCurrent();
            log.error("LLM native streaming failed: {}", AuditLogSanitizer.failure(e));
            throw new RuntimeException("LLM native streaming failed: " + e.getMessage(), e);
        }
    }

    /** 打开流式响应；带 tools 时 400 → 去 tools 重试一次并置 toolsRejected */
    private static class StreamOpenResult {
        final Response response;
        final boolean toolsRejected;
        StreamOpenResult(Response response, boolean toolsRejected) {
            this.response = response;
            this.toolsRejected = toolsRejected;
        }
    }

    private StreamOpenResult openStreamResponse(String endpoint, String model, String apiKey,
            boolean openAi, List<Map<String, Object>> messages, JSONArray tools, String toolChoice,
            Integer maxTokensOverride, boolean supportsVision)
            throws IOException {
        Map<String, Object> requestBody = new HashMap<>();
        requestBody.put("model", model);
        requestBody.put("messages", requestMessages(messages, openAi, supportsVision));
        requestBody.put("temperature", temperature);
        requestBody.put("max_tokens", effectiveMaxTokens(maxTokensOverride));
        requestBody.put("stream", true);
        if (tools != null && !tools.isEmpty()) {
            requestBody.put("tools", tools);
            requestBody.put("tool_choice", toolChoice != null ? toolChoice : "auto");
        }

        String json = JSON.toJSONString(requestBody);
        LLMUsageMeter.addRequest(json);
        String url = chatUrl(endpoint, openAi);

        Request.Builder reqBuilder = new Request.Builder()
                .url(url)
                .header("Content-Type", "application/json")
                .post(RequestBody.create(JSON_MEDIA, json));
        if (apiKey != null && !apiKey.isEmpty()) {
            reqBuilder.header("Authorization", "Bearer " + apiKey);
        }
        Request request = reqBuilder.build();

        Response response = executeRequest(request);
        if (response.code() == 400 && tools != null && !tools.isEmpty()) {
            String errBody = "";
            try {
                ResponseBody rb = response.body();
                errBody = rb != null ? rb.string() : "";
            } catch (CancellationException e) {
                throw e;
            } catch (Exception e) {
                RunCancellation.checkCurrent();
            } finally {
                response.close();
            }
            RunCancellation.checkCurrent();
            log.warn("LLM native streaming tools rejected (HTTP 400) — retrying once without tools: {}",
                    AuditLogSanitizer.summary(errBody));
            // 去 tools 重试（toolChoice 一并去掉）
            Map<String, Object> retryBody = new HashMap<>();
            retryBody.put("model", model);
            retryBody.put("messages", requestMessages(com.DocSystem.agent.tool.ToolPromptBuilder.withTextToolSchemas(messages, tools), openAi, supportsVision));
            retryBody.put("temperature", temperature);
            retryBody.put("max_tokens", effectiveMaxTokens(maxTokensOverride));
            retryBody.put("stream", true);
            Request.Builder retryBuilder = new Request.Builder()
                    .url(url)
                    .header("Content-Type", "application/json")
                    .post(RequestBody.create(JSON_MEDIA, JSON.toJSONString(retryBody)));
            if (apiKey != null && !apiKey.isEmpty()) {
                retryBuilder.header("Authorization", "Bearer " + apiKey);
            }
            Response retryResponse = executeRequest(retryBuilder.build());
            if (retryResponse.code() != 200) {
                String err2 = "";
                try {
                    ResponseBody rb2 = retryResponse.body();
                    err2 = rb2 != null ? rb2.string() : "";
                } catch (CancellationException e) {
                    throw e;
                } catch (Exception e) {
                    RunCancellation.checkCurrent();
                } finally {
                    retryResponse.close();
                }
                RunCancellation.checkCurrent();
                throw new LlmHttpException(retryResponse.code(),
                        "LLM streaming returned HTTP " + retryResponse.code() + ": " + err2);
            }
            return new StreamOpenResult(retryResponse, true);
        }
        if (response.code() != 200) {
            String errBody = "";
            try {
                ResponseBody rb = response.body();
                errBody = rb != null ? rb.string() : "";
            } catch (CancellationException e) {
                throw e;
            } catch (Exception e) {
                RunCancellation.checkCurrent();
            } finally {
                response.close();
            }
            RunCancellation.checkCurrent();
            log.warn("LLM native streaming returned status {}: {}", response.code(), AuditLogSanitizer.summary(errBody));
            throw new LlmHttpException(response.code(),
                    "LLM streaming returned HTTP " + response.code() + ": " + errBody);
        }
        return new StreamOpenResult(response, false);
    }

    /**
     * 惰性流式迭代器（T7.1.1 真流式核心；T10 扩展工具收集）：
     * 持有 OkHttp Response + BufferedReader，每次 hasNext/next 才读下一行 SSE；
     * reasoning/text 分片到达即返回；流结束（[DONE]/finish_reason/EOF）前，
     * 若收集到原生 tool_calls（collectToolCalls）则先逐个返回 tool_call 完成块，
     * 最后返回 done 并关闭响应。toolsRejected 时首个分片为 tools_rejected 标记块。
     *
     * <p>Chunks are delivered progressively. Cancellation is propagated to the
     * caller instead of producing a done chunk.</p>
     */
    private static class StreamChunkIterator implements Iterator<StreamChunk> {

        /** 工具调用累积桶（key = delta.tool_calls[].index） */
        private static final class ToolCallAcc {
            String id;
            String name;
            final StringBuilder args = new StringBuilder();
        }

        private final BufferedReader reader;
        private final Response response;
        private final RunCancellation cancellation = RunCancellation.current();
        private final boolean openAi;
        private final boolean collectToolCalls;
        private final boolean toolsRejected;
        private final Map<Integer, ToolCallAcc> toolCallAccs = new LinkedHashMap<>();
        private final Deque<StreamChunk> pending = new ArrayDeque<>();
        private StreamChunk next;
        private boolean finished = false;
        private boolean toolCallsFlushed = false;
        private boolean completionSeen = false;
        private boolean closed = false;
        /** 本轮是否撞上输出上限（finish_reason=length）——见 {@link StreamChunk#TYPE_OUTPUT_TRUNCATED} */
        private boolean outputTruncated = false;
        private boolean usageRecorded = false;

        StreamChunkIterator(BufferedReader reader, Response response, boolean openAi) {
            this(reader, response, openAi, false, false);
        }

        StreamChunkIterator(BufferedReader reader, Response response, boolean openAi,
                            boolean collectToolCalls, boolean toolsRejected) {
            this.reader = reader;
            this.response = response;
            this.openAi = openAi;
            this.collectToolCalls = collectToolCalls;
            this.toolsRejected = toolsRejected;
        }

        @Override
        public boolean hasNext() {
            checkCancellation();
            if (next != null) return true;
            if (!pending.isEmpty()) {
                next = pending.poll();
                return true;
            }
            if (finished) return false;
            try {
                next = readNext();
            } catch (LlmHttpException streamFailure) {
                // Iterator 接口不能抛受检异常：包一层运行时异常，消费方按 cause 链识别 LlmHttpException
                throw new RuntimeException(streamFailure.getMessage(), streamFailure);
            }
            checkCancellation();
            return next != null;
        }

        @Override
        public StreamChunk next() {
            if (!hasNext()) {
                throw new NoSuchElementException("stream already finished");
            }
            StreamChunk c = next;
            next = null;
            if (c != null && (c.isText() || c.isReasoning())) {
                LLMUsageMeter.addResponse(c.content);
            }
            return c;
        }

        /** 读下一行 SSE 并解析为分片；返回 null 表示流已结束（done 已发出） */
        private StreamChunk readNext() throws LlmHttpException {
            if (!pending.isEmpty()) {
                return pending.poll();
            }
            try {
                String line;
                while (true) {
                    checkCancellation();
                    line = reader.readLine();
                    checkCancellation();
                    if (line == null) break;
                    if (line.startsWith("data: ")) {
                        line = line.substring(6);
                    }
                    if (line.equals("[DONE]")) {
                        completionSeen = true;
                        finish();
                        return nextFromPendingOrDone();
                    }
                    if (line.isEmpty()) continue;

                    try {
                        JSONObject obj = JSON.parseObject(line);
                        if (obj != null && obj.containsKey("error")) {
                            // HTTP 200 但流内携带 error 载荷（部分兼容端点对 Key 无效/余额不足这样做）
                            JSONObject err = obj.getJSONObject("error");
                            String errMessage = err != null ? err.getString("message") : null;
                            if (errMessage == null || errMessage.trim().isEmpty()) {
                                Object raw = obj.get("error");
                                if (raw != null) errMessage = String.valueOf(raw);
                            }
                            if (errMessage != null && !errMessage.trim().isEmpty()) {
                                throw new LlmHttpException(LlmHttpException.STREAM_ERROR,
                                        "LLM stream error: " + errMessage);
                            }
                        }
                        if (!usageRecorded && obj != null && (obj.get("usage") instanceof JSONObject
                                || obj.containsKey("prompt_eval_count") || obj.containsKey("eval_count"))) {
                            usageRecorded = true;
                            LlmUsage.record(obj.getString("model"), obj);
                        }
                        String text = null;
                        String reasoning = null;
                        boolean done = false;

                        if (openAi) {
                            // OpenAI SSE format: {"choices":[{"delta":{"content":"...","reasoning_content":"..."}}]}
                            JSONArray choices = obj.getJSONArray("choices");
                            if (choices != null && !choices.isEmpty()) {
                                JSONObject delta = choices.getJSONObject(0).getJSONObject("delta");
                                if (delta != null) {
                                    text = delta.getString("content");
                                    // reasoning 字段：DeepSeek/Qwen/GLM 等用 reasoning_content，部分模型用 reasoning
                                    reasoning = delta.getString("reasoning_content");
                                    if (reasoning == null) {
                                        reasoning = delta.getString("reasoning");
                                    }
                                    // T10：原生工具调用 delta（按 index 聚合 id/name/arguments 分片）
                                    if (collectToolCalls) {
                                        accumulateToolCallDelta(delta);
                                    }
                                }
                                String finishReason = choices.getJSONObject(0).getString("finish_reason");
                                if (finishReason != null && !finishReason.isEmpty()) completionSeen = true;
                                done = finishReason != null && !finishReason.isEmpty() && !"length".equals(finishReason);
                                if ("length".equals(finishReason)) {
                                    // 撞上 max_tokens 上限：推理模型的正文可能整个没输出（reasoning 吃光预算）
                                    markOutputTruncated();
                                }
                            }
                        } else {
                            // Ollama SSE format: {"message":{"content":"..."},"done":true}
                            JSONObject msg = obj.getJSONObject("message");
                            if (msg != null) {
                                text = msg.getString("content");
                                reasoning = msg.getString("reasoning_content");
                                if (reasoning == null) {
                                    reasoning = msg.getString("reasoning");
                                }
                            }
                            Boolean d = obj.getBoolean("done");
                            done = d != null && d;
                            if (done) completionSeen = true;
                            // Ollama 原生流：done_reason=length 同样表示撞上输出上限
                            if ("length".equals(obj.getString("done_reason"))) {
                                markOutputTruncated();
                            }
                        }

                        if (reasoning != null && !reasoning.isEmpty()) pending.add(StreamChunk.reasoning(reasoning));
                        if (text != null && !text.isEmpty()) pending.add(StreamChunk.text(text));
                        if (done) finish();
                        if (!pending.isEmpty()) return pending.poll();
                    } catch (Exception e) {
                        if (e instanceof InvalidToolCallException) throw (InvalidToolCallException) e;
                        if (e instanceof LlmHttpException) throw (LlmHttpException) e;
                        if (e instanceof CancellationException) throw (CancellationException) e;
                        RunCancellation.checkCurrent();
                        // Skip malformed JSON line
                    }
                }
                // 流自然结束（EOF）
                finish();
                return nextFromPendingOrDone();
            } catch (Exception e) {
                if (e instanceof InvalidToolCallException) {
                    close();
                    throw (InvalidToolCallException) e;
                }
                if (e instanceof LlmHttpException) {
                    // 流内 error 载荷（Key/余额类）：不能当传输抖动吞掉后伪造成正常结束
                    close();
                    throw (LlmHttpException) e;
                }
                if (e instanceof CancellationException) {
                    close();
                    throw (CancellationException) e;
                }
                checkCancellation();
                log.warn("LLM SSE stream read error (falling back to done): {}", AuditLogSanitizer.failure(e));
                finish();
                return nextFromPendingOrDone();
            }
        }

        /** T10：聚合一条 delta.tool_calls（index 分桶；id/name 覆盖；arguments 拼接） */
        private void accumulateToolCallDelta(JSONObject delta) {
            JSONArray tcs = delta.getJSONArray("tool_calls");
            if (tcs == null) {
                return;
            }
            for (int i = 0; i < tcs.size(); i++) {
                JSONObject tc = tcs.getJSONObject(i);
                if (tc == null) {
                    continue;
                }
                Integer index = tc.getInteger("index");
                if (index == null) {
                    index = toolCallAccs.size();
                }
                ToolCallAcc acc = toolCallAccs.get(index);
                if (acc == null) {
                    acc = new ToolCallAcc();
                    toolCallAccs.put(index, acc);
                }
                String id = tc.getString("id");
                if (id != null) {
                    acc.id = id;
                }
                JSONObject fn = tc.getJSONObject("function");
                if (fn != null) {
                    String name = fn.getString("name");
                    if (name != null) {
                        acc.name = name;
                    }
                    String argsFrag = fn.getString("arguments");
                    if (argsFrag != null) {
                        acc.args.append(argsFrag);
                    }
                }
            }
        }

        private StreamChunk nextFromPendingOrDone() {
            return pending.isEmpty() ? StreamChunk.done(completionSeen) : pending.poll();
        }

        /** 标记本轮输出被截断（只记一次，避免同轮重复刷日志） */
        private void markOutputTruncated() {
            if (outputTruncated) {
                return;
            }
            outputTruncated = true;
            log.warn("[LLM] 输出被截断（finish_reason=length，已达 max_tokens 上限）：本轮正文可能为空或不完整，"
                    + "调用方不得把它当作最终回答（先例：推理模型思考吃光预算 → 正文为空 → Agent 无声停下）");
        }

        private void finish() {
            checkCancellation();
            if (finished) return;
            finished = true;
            if (collectToolCalls && !toolCallAccs.isEmpty() && !completionSeen) markOutputTruncated();
            try { flushToolCalls(); }
            catch (InvalidToolCallException invalid) { throw new InvalidToolCallException(toolsRejected); }
            finally { close(); }
        }

        /** 流末聚合输出：tools_rejected 标记 → 各 tool_call 完成块 → done（保持顺序） */
        private void flushToolCalls() {
            if (toolCallsFlushed) return;
            toolCallsFlushed = true;
            if (toolsRejected) {
                pending.add(StreamChunk.toolsRejected());
            }
            if (collectToolCalls && !outputTruncated) {
                List<ToolCall> completeCalls = new ArrayList<>();
                for (ToolCallAcc acc : toolCallAccs.values()) {
                    String argsStr = acc.args.toString();
                    JSONObject args = parseToolArguments(argsStr);
                    String name = acc.name != null ? acc.name : "";
                    if (name.trim().isEmpty()) throw new InvalidToolCallException();
                    completeCalls.add(new ToolCall(acc.id, name, args, argsStr));
                }
                for (ToolCall call : completeCalls) pending.add(StreamChunk.toolCall(call));
            }
            if (outputTruncated) {
                pending.add(StreamChunk.outputTruncated());
            }
            pending.add(StreamChunk.done(completionSeen));
        }

        private void checkCancellation() {
            try {
                if (cancellation != null) cancellation.check();
                RunCancellation.checkCurrent();
            } catch (CancellationException e) {
                close();
                throw e;
            }
        }

        private void close() {
            if (closed) return;
            closed = true;
            try {
                response.close();
            } catch (Exception ignored) {}
        }
    }
}
