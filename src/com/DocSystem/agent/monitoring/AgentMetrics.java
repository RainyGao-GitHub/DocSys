package com.DocSystem.agent.monitoring;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.Measurement;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/** In-memory Agent metrics with bounded, non-identifying labels. */
@Component
public class AgentMetrics {
    private final MeterRegistry meterRegistry;
    private final Set<String> activeRuns = ConcurrentHashMap.newKeySet();
    // Export only meters owned here, using our labels rather than registry-wide common tags.
    private final Map<Meter, Map<String, String>> meters = new ConcurrentHashMap<>();

    @Autowired
    public AgentMetrics(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
        Gauge gauge = Gauge.builder("agent.active.runs", activeRuns, Set::size)
                .description("Number of active runs in this process")
                .register(meterRegistry);
        meters.put(gauge, Collections.emptyMap());
    }

    /** Call once a run is accepted. Repeating the same id does not increment the gauge. */
    public void runStarted(String runId) {
        activeRuns.add(java.util.Objects.requireNonNull(runId, "runId"));
    }

    /** Repeated or unknown completions never decrement another run or produce a negative gauge. */
    public void runFinished(String runId) {
        activeRuns.remove(java.util.Objects.requireNonNull(runId, "runId"));
    }

    /** The old client-session removal call does not represent completion of a run. */
    @Deprecated
    public void sessionClosed() { }

    public void recordExecution(String intent, long durationMs, boolean success) {
        Map<String, String> tags = new LinkedHashMap<>();
        tags.put("intent", Arrays.asList("list", "create", "delete", "search", "upload", "chat", "get", "other", "tool_loop")
                .contains(intent) ? intent : "unknown");
        tags.put("success", Boolean.toString(success));
        Timer timer = Timer.builder("agent.execution").description("Agent task execution time")
                .tags("intent", tags.get("intent"), "success", tags.get("success")).register(meterRegistry);
        meters.putIfAbsent(timer, tags);
        timer.record(Math.max(0, durationMs), TimeUnit.MILLISECONDS);
    }

    /** HTTP attempt start until response headers or failure; excludes body consumption and full generation. */
    public void recordLlmRequest(long durationNanos, String outcome) {
        String bounded = Arrays.asList("success", "http_error", "io_error", "cancelled", "error").contains(outcome)
                ? outcome : "error";
        Timer timer = Timer.builder("llm.request")
                .description("LLM HTTP attempt until response headers or failure; excludes response body and generation completion")
                .tag("outcome", bounded).register(meterRegistry);
        meters.putIfAbsent(timer, Collections.singletonMap("outcome", bounded));
        timer.record(Math.max(0, durationNanos), TimeUnit.NANOSECONDS);
    }

    /** Existing call sites may supply extra labels; only bounded labels for known counters are recorded. */
    public void incrementCounter(String name, String... suppliedTags) {
        Map<String, String> supplied = new LinkedHashMap<>();
        for (int i = 0; i + 1 < suppliedTags.length; i += 2) supplied.put(suppliedTags[i], suppliedTags[i + 1]);
        Map<String, String> tags = new LinkedHashMap<>();
        if ("agent.tool.call".equals(name)) {
            tags.put("write", Boolean.toString("true".equals(supplied.get("write"))));
            tags.put("success", Boolean.toString("true".equals(supplied.get("success"))));
        } else if ("agent.tool.loop".equals(name)) {
            tags.put("success", Boolean.toString("true".equals(supplied.get("success"))));
            tags.put("streaming", Boolean.toString("true".equals(supplied.get("streaming"))));
        } else if ("agent.tool.truncated".equals(name)) {
            String reason = supplied.get("reason");
            String path = supplied.get("path");
            tags.put("reason", Arrays.asList("maxTurns", "outputTruncated", "stalled").contains(reason) ? reason : "unknown");
            tags.put("path", Arrays.asList("sync", "streaming").contains(path) ? path : "unknown");
        } else {
            throw new IllegalArgumentException("Unsupported Agent metric");
        }
        List<String> flattened = new ArrayList<>();
        for (Map.Entry<String, String> tag : tags.entrySet()) {
            flattened.add(tag.getKey());
            flattened.add(tag.getValue());
        }
        Counter counter = Counter.builder(name).description(name).tags(flattened.toArray(new String[0])).register(meterRegistry);
        meters.putIfAbsent(counter, tags);
        counter.increment();
    }

    /** Timers use seconds explicitly, independently of the registry's native base unit. */
    public List<Map<String, Object>> snapshot() {
        List<Map<String, Object>> snapshot = new ArrayList<>();
        for (Map.Entry<Meter, Map<String, String>> entry : meters.entrySet()) {
            Meter meter = entry.getKey();
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("name", meter.getId().getName());
            item.put("tags", new LinkedHashMap<>(entry.getValue()));
            item.put("type", meter.getId().getType().name());
            List<Map<String, Object>> measurements = new ArrayList<>();
            if (meter instanceof Timer) {
                Timer timer = (Timer) meter;
                measurements.add(measurement("COUNT", timer.count()));
                measurements.add(measurement("TOTAL_TIME", timer.totalTime(TimeUnit.SECONDS)));
                measurements.add(measurement("MAX", timer.max(TimeUnit.SECONDS)));
            } else {
                for (Measurement value : meter.measure()) {
                    measurements.add(measurement(value.getStatistic().name(), value.getValue()));
                }
            }
            item.put("measurements", measurements);
            snapshot.add(item);
        }
        snapshot.sort(Comparator.comparing((Map<String, Object> item) -> (String) item.get("name"))
                .thenComparing(item -> item.get("tags").toString()));
        return snapshot;
    }

    private static Map<String, Object> measurement(String statistic, double value) {
        Map<String, Object> measurement = new LinkedHashMap<>();
        measurement.put("statistic", statistic);
        measurement.put("value", Double.isFinite(value) ? value : null);
        return measurement;
    }
}
