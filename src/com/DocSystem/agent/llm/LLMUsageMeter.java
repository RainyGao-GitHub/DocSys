package com.DocSystem.agent.llm;

/**
 * 全局大模型的用量米尺（ThreadLocal）。
 *
 * <p>一次 Agent 运行（流式或非流式）可能发起多次 LLM 调用且都在同一工作线程上消费，
 * {@code LLMService} 在构建请求体/产出分片时把字符量记入当前线程的米尺，
 * {@code AgentController} 在运行结束时取走总量并折算 token 交给额度系统计量。</p>
 *
 * <p>折算规则（脚本感知估算）：CJK 字符 ≈ 1 token/字，其余 ≈ 0.25 token/字符。
 * 优先用 provider 的 usage 帧的场景不经过本类（流内 usage 已由 LlmUsage 记录审计）。</p>
 */
public final class LLMUsageMeter {

    public static final class Totals {
        public long requestChars;
        public long requestCjk;
        public long responseChars;
        public long responseCjk;
    }

    private static final ThreadLocal<Totals> CURRENT = new ThreadLocal<Totals>();

    private LLMUsageMeter() {
    }

    /** 开始计量（同线程重复调用会重置） */
    public static Totals begin() {
        Totals t = new Totals();
        CURRENT.set(t);
        return t;
    }

    /** 结束并取走总量（未开始时返回 null） */
    public static Totals end() {
        Totals t = CURRENT.get();
        CURRENT.remove();
        return t;
    }

    /** 记录一次请求的字符量（LLMService 构建请求体后调用） */
    public static void addRequest(String json) {
        add(json, true);
    }

    /** 记录一次响应产出的文本（LLMService 流分片/非流式结果处调用） */
    public static void addResponse(String text) {
        add(text, false);
    }

    private static void add(String s, boolean isRequest) {
        if (s == null || s.isEmpty()) {
            return;
        }
        Totals t = CURRENT.get();
        if (t == null) {
            return;
        }
        long cjk = 0;
        for (int i = 0; i < s.length(); i++) {
            if (Character.UnicodeScript.of(s.charAt(i)) == Character.UnicodeScript.HAN) {
                cjk++;
            }
        }
        if (isRequest) {
            t.requestChars += s.length();
            t.requestCjk += cjk;
        } else {
            t.responseChars += s.length();
            t.responseCjk += cjk;
        }
    }

    /** 字符量 → token 估算：CJK 1:1，其余 4:1，向上取整 */
    public static long estimateTokens(Totals t) {
        if (t == null || (t.requestChars + t.responseChars) == 0) {
            return 0;
        }
        double tokens = (t.requestCjk + t.responseCjk)
                + (t.requestChars - t.requestCjk + t.responseChars - t.responseCjk) * 0.25;
        return (long) Math.ceil(tokens);
    }

    public static long estimateTokensIn(Totals t) {
        if (t == null || t.requestChars == 0) {
            return 0;
        }
        return (long) Math.ceil(t.requestCjk + (t.requestChars - t.requestCjk) * 0.25);
    }

    public static long estimateTokensOut(Totals t) {
        if (t == null || t.responseChars == 0) {
            return 0;
        }
        return (long) Math.ceil(t.responseCjk + (t.responseChars - t.responseCjk) * 0.25);
    }
}
