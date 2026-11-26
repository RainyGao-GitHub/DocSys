package com.DocSystem.agent.llm;

import com.alibaba.fastjson.JSONObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.Callable;

/**
 * Token accounting for model calls. Providers report usage in different shapes; this normalizes
 * them and adds each call to the active agent run, so the cost of a task is observable.
 */
public final class LlmUsage {

    private static final Logger log = LoggerFactory.getLogger(LlmUsage.class);
    private static final ThreadLocal<String> PURPOSE = new ThreadLocal<>();
    static final String[] FIELDS = {"promptTokens", "cacheHitTokens", "cacheMissTokens", "completionTokens", "reasoningTokens"};

    private LlmUsage() {}

    /** Labels model calls made by {@code body} on this thread (for example "review"); default is "main". */
    public static <T> T withPurpose(String purpose, Callable<T> body) throws Exception {
        String previous = PURPOSE.get();
        PURPOSE.set(purpose);
        try {
            return body.call();
        } finally {
            if (previous == null) PURPOSE.remove(); else PURPOSE.set(previous);
        }
    }

    /**
     * Converts an OpenAI/DeepSeek {@code usage} object or an Ollama final chunk into
     * promptTokens/cacheHitTokens/cacheMissTokens/completionTokens/reasoningTokens. Returns null when absent.
     */
    public static JSONObject normalize(JSONObject source) {
        if (source == null) return null;
        JSONObject usage = source.getJSONObject("usage");
        JSONObject result = new JSONObject(true);
        if (usage != null) {
            long prompt = usage.getLongValue("prompt_tokens");
            JSONObject promptDetails = usage.getJSONObject("prompt_tokens_details");
            JSONObject completionDetails = usage.getJSONObject("completion_tokens_details");
            long hit = usage.containsKey("prompt_cache_hit_tokens") ? usage.getLongValue("prompt_cache_hit_tokens")
                    : promptDetails != null ? promptDetails.getLongValue("cached_tokens") : 0L;
            long miss = usage.containsKey("prompt_cache_miss_tokens") ? usage.getLongValue("prompt_cache_miss_tokens")
                    : Math.max(0L, prompt - hit);
            result.put("promptTokens", prompt);
            result.put("cacheHitTokens", hit);
            result.put("cacheMissTokens", miss);
            result.put("completionTokens", usage.getLongValue("completion_tokens"));
            result.put("reasoningTokens", completionDetails == null ? 0L : completionDetails.getLongValue("reasoning_tokens"));
            return result;
        }
        if (source.containsKey("prompt_eval_count") || source.containsKey("eval_count")) {
            long prompt = source.getLongValue("prompt_eval_count");
            result.put("promptTokens", prompt);
            result.put("cacheHitTokens", 0L);
            result.put("cacheMissTokens", prompt);
            result.put("completionTokens", source.getLongValue("eval_count"));
            result.put("reasoningTokens", 0L);
            return result;
        }
        return null;
    }

    /** Records one call's usage, when the provider reported it. */
    public static void record(String model, JSONObject providerResponse) {
        JSONObject usage = normalize(providerResponse);
        if (usage == null) return;
        String purpose = PURPOSE.get() == null ? "main" : PURPOSE.get();
        log.info("[LLM][USAGE] purpose={} model={} prompt={} cacheHit={} cacheMiss={} completion={} reasoning={}",
                purpose, com.DocSystem.agent.audit.AuditLogSanitizer.metadata(model),
                usage.get("promptTokens"), usage.get("cacheHitTokens"), usage.get("cacheMissTokens"),
                usage.get("completionTokens"), usage.get("reasoningTokens"));
        com.DocSystem.agent.run.AgentRunService.recordLlmUsage(purpose, usage);
    }

    /** Adds one normalized call into an accumulated {calls, promptTokens, ...} object. */
    public static void accumulate(JSONObject total, JSONObject usage) {
        total.put("calls", total.getLongValue("calls") + 1);
        for (String field : FIELDS) total.put(field, total.getLongValue(field) + usage.getLongValue(field));
    }
}
