package com.DocSystem.agent.tool;

/**
 * Tool execution result.
 *
 * <p>携带给 LLM 回灌的文本摘要（{@link #summary}）与结构化数据（{@link #data}）。
 * 文本摘要用于注入对话上下文；结构化数据供上层（审计/指标）使用。</p>
 */
public class ToolResult {

    /** 是否成功执行 */
    public final boolean success;

    /** 注入 LLM 上下文的文本结果（工具执行摘要） */
    public final String summary;

    /** 结构化结果（JSON 对象或 null） */
    public final Object data;

    /** 错误信息（success=false 时使用） */
    public final String error;

    /** 用户在确认弹窗里拒绝了本次调用（工具循环据此停止，不让模型重试） */
    public final boolean rejectedByUser;
    public com.alibaba.fastjson.JSONObject verification;

    /** Exact repository text page, kept off the wire and out of serialized receipts. */
    @com.alibaba.fastjson.annotation.JSONField(serialize = false, deserialize = false)
    public transient String repositoryExcerpt;

    /** Request-local screenshot pixels; never serialize them into events, audit or history. */
    @com.alibaba.fastjson.annotation.JSONField(serialize = false, deserialize = false)
    public transient String imageDataUrl;

    public ToolResult withPngImage(byte[] png) {
        imageDataUrl = "data:image/png;base64," + java.util.Base64.getEncoder().encodeToString(png);
        return this;
    }

    public ToolResult withVerification(com.alibaba.fastjson.JSONObject verification) {
        this.verification = verification;
        return this;
    }

    private ToolResult(boolean success, String summary, Object data, String error, boolean rejectedByUser) {
        this.success = success;
        this.summary = summary;
        this.data = data;
        this.error = error;
        this.rejectedByUser = rejectedByUser;
    }

    public static ToolResult ok(String summary) {
        return new ToolResult(true, summary, null, null, false);
    }

    public static ToolResult ok(String summary, Object data) {
        return new ToolResult(true, summary, data, null, false);
    }

    public static ToolResult error(String message) {
        return new ToolResult(false, null, null, message, false);
    }

    public static ToolResult error(String message, Object data) {
        return new ToolResult(false, null, data, message, false);
    }

    public static ToolResult rejectedByUser() {
        return new ToolResult(false, null, null, "用户拒绝了此操作，未执行。不要重试，也不要换个方式绕过。", true);
    }

    public static ToolResult rejectedByUser(String message) {
        return new ToolResult(false, null, null, message, true);
    }

    @Override
    public String toString() {
        if (success) {
            if (verification != null && "UNVERIFIED".equals(verification.getString("status"))) {
                return (summary == null ? "" : summary) + "\n写入已收到成功回执，但结果核验未通过："
                        + verification.getString("reason") + "。请先只读核对，不要重复写入，也不要宣称已经完整完成。";
            }
            return summary != null ? summary : "(empty result)";
        }
        return "ERROR: " + error;
    }
}
