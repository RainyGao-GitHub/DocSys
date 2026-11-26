package com.DocSystem.agent.llm;

/**
 * 流式响应分片 —— 携带类型（text / reasoning / done）与内容。
 *
 * <p>T7 流式体验升级：LLM 流式输出逐 token 到达时，reasoning（思考过程）与
 * content（正文）必须分离，前端才能把 reasoning 以灰色小字展示、正文实时追加。</p>
 *
 * <p>类型说明：</p>
 * <ul>
 *   <li>{@link #TYPE_TEXT}：正文分片（最终回答 / 工具调用中间文本）</li>
 *   <li>{@link #TYPE_REASONING}：思考过程分片（OpenAI 兼容流 reasoning_content/reasoning）</li>
 *   <li>{@link #TYPE_OUTPUT_TRUNCATED}：**输出被截断**标记（`finish_reason=length`，正文可能为空/不完整）</li>
 *   <li>{@link #TYPE_DONE}：流结束标记（保证迭代器末尾必有）</li>
 * </ul>
 */
public final class StreamChunk {

    public static final String TYPE_TEXT = "text";
    public static final String TYPE_REASONING = "reasoning";
    public static final String TYPE_DONE = "done";
    /** T10：原生 tool_call 完成块（流结束后、done 前逐个到达） */
    public static final String TYPE_TOOL_CALL = "tool_call";
    /** T10：端点拒绝 tools（已去 tools 重试；本轮后续分片来自无 tools 请求） */
    public static final String TYPE_TOOLS_REJECTED = "tools_rejected";
    /**
     * 输出被截断标记（2026-10-08）：`finish_reason=length` —— 达到 max_tokens 上限。
     * 推理模型最常见：reasoning 吃光预算，正文（content）为空或只有半截。
     * 到达顺序在 done 之前；调用方**不应**把这种轮的正文当最终回答。
     */
    public static final String TYPE_OUTPUT_TRUNCATED = "output_truncated";

    /** 分片类型（text/reasoning/tool_call/done） */
    public final String type;

    /** 分片内容（done 时为 ""） */
    public final String content;

    /** tool_call 分片携带的完整调用（其余类型为 null） */
    public final com.DocSystem.agent.tool.ToolCall toolCall;

    /** True on a done chunk when the provider confirmed completion. */
    public final boolean streamComplete;

    private StreamChunk(String type, String content) {
        this(type, content, false);
    }

    private StreamChunk(String type, String content, boolean streamComplete) {
        this.type = type;
        this.content = content != null ? content : "";
        this.toolCall = null;
        this.streamComplete = streamComplete;
    }

    private StreamChunk(com.DocSystem.agent.tool.ToolCall toolCall) {
        this.type = TYPE_TOOL_CALL;
        this.content = "";
        this.toolCall = toolCall;
        this.streamComplete = false;
    }

    public static StreamChunk text(String content) {
        return new StreamChunk(TYPE_TEXT, content);
    }

    public static StreamChunk reasoning(String content) {
        return new StreamChunk(TYPE_REASONING, content);
    }

    public static StreamChunk done() {
        return done(true);
    }

    static StreamChunk done(boolean complete) {
        return new StreamChunk(TYPE_DONE, "", complete);
    }

    /** T10：原生 tool_call 完成块（name/arguments 已完整） */
    public static StreamChunk toolCall(com.DocSystem.agent.tool.ToolCall call) {
        return new StreamChunk(call);
    }

    /** T10：端点拒绝 tools 标记块（先于 text/tool_call/done 到达） */
    public static StreamChunk toolsRejected() {
        return new StreamChunk(TYPE_TOOLS_REJECTED, "");
    }

    /** 输出被截断标记块（`finish_reason=length`；先于 done 到达） */
    public static StreamChunk outputTruncated() {
        return new StreamChunk(TYPE_OUTPUT_TRUNCATED, "");
    }

    public boolean isText() { return TYPE_TEXT.equals(type); }
    public boolean isReasoning() { return TYPE_REASONING.equals(type); }
    public boolean isDone() { return TYPE_DONE.equals(type); }
    public boolean isToolCall() { return TYPE_TOOL_CALL.equals(type); }
    public boolean isToolsRejected() { return TYPE_TOOLS_REJECTED.equals(type); }
    public boolean isOutputTruncated() { return TYPE_OUTPUT_TRUNCATED.equals(type); }

    @Override
    public String toString() {
        return "StreamChunk{" + type + ":" + (content != null && content.length() > 40
                ? content.substring(0, 40) + "..." : content) + "}";
    }
}
