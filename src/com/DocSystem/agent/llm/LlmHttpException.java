package com.DocSystem.agent.llm;

import java.io.IOException;

/**
 * Signals an HTTP error response from the LLM API (4xx or 5xx).
 * Extends IOException so Resilience4j's circuit breaker (configured with
 * java.io.IOException in recordExceptions) will record it and trigger
 * the fallback without requiring module-system flags on Java 17+.
 */
public class LlmHttpException extends IOException {

    private final int statusCode;

    /** 流内错误（HTTP 200 后 SSE data 里携带 {"error":...}）：无 HTTP 状态码可用 */
    public static final int STREAM_ERROR = 0;

    public LlmHttpException(int statusCode, String message) {
        super(message);
        this.statusCode = statusCode;
    }

    public int getStatusCode() {
        return statusCode;
    }

    /** 沿 cause 链查找 {@link LlmHttpException}（LLM 传输层会包一层 RuntimeException 再抛出）；找不到返回 null */
    public static LlmHttpException unwrap(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof LlmHttpException) return (LlmHttpException) cause;
        }
        return null;
    }

    /**
     * 是否为大模型接入配置类错误（API Key 无效 / 余额积分不足 / 限流）。
     *
     * <p>这类错误重试任务不会好转（用户必须改配置或充值），调用方应：
     * ① 用 {@link #userHint()} 给用户可操作的提示；② 跳过注定失败的任务收尾复核。</p>
     *
     * <p>除状态码外还做消息关键词识别 —— 部分兼容端点把这类错误以
     * HTTP 200 + 流内 error 载荷返回（statusCode={@link #STREAM_ERROR}），
     * 只能靠 provider 文本分类。</p>
     */
    public boolean isConfigError() {
        if (statusCode == 401 || statusCode == 402 || statusCode == 403 || statusCode == 429) {
            return true;
        }
        return classifyByMessage() != 0;
    }

    /** 面向用户的可操作提示（中文）；无法分类时返回 null（调用方走通用失败文案） */
    public String userHint() {
        int kind = classifyByMessage();
        if (kind == 0) {
            switch (statusCode) {
                case 401: case 403:
                    return "大模型认证失败（HTTP " + statusCode + "）：API Key 无效或无权限，"
                            + "请到模型设置中检查 API Key 后重试";
                case 402:
                    return "大模型账户余额不足（HTTP 402）：请充值或更换模型后重试";
                case 429:
                    return "大模型请求被限流或额度耗尽（HTTP 429）：请稍后重试或更换模型";
                default:
                    return null;
            }
        }
        switch (kind) {
            case KIND_AUTH:    return "大模型认证失败：API Key 无效或无权限，请到模型设置中检查 API Key 后重试";
            case KIND_QUOTA:   return "大模型积分/余额不足：请充值或更换模型后重试";
            case KEY_RATE:     return "大模型请求被限流：请稍后重试或更换模型";
            default:           return null;
        }
    }

    private static final int KIND_AUTH = 1;
    private static final int KIND_QUOTA = 2;
    private static final int KEY_RATE = 3;

    /** 按 provider 错误文本分类；0 = 无法识别 */
    private int classifyByMessage() {
        String text = getMessage();
        if (text == null) return 0;
        String lower = text.toLowerCase();
        if (lower.contains("invalid api key") || lower.contains("invalid_api_key")
                || lower.contains("incorrect api key") || lower.contains("authentication")
                || lower.contains("unauthorized") || lower.contains("api key not valid")
                || lower.contains("无效的api") || lower.contains("鉴权失败") || lower.contains("密钥")) {
            return KIND_AUTH;
        }
        if (lower.contains("insufficient") && (lower.contains("balance") || lower.contains("quota")
                || lower.contains("credit") || lower.contains("积分") || lower.contains("余额")))
            return KIND_QUOTA;
        if (lower.contains("余额不足") || lower.contains("积分不足") || lower.contains("额度不足")
                || lower.contains("欠费") || lower.contains(" arrears")) return KIND_QUOTA;
        if (lower.contains("rate limit") || lower.contains("ratelimit") || lower.contains("too many requests")
                || lower.contains("限流") || lower.contains("并发")) return KEY_RATE;
        return 0;
    }
}
