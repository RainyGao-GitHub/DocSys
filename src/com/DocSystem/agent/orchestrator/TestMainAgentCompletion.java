package com.DocSystem.agent.orchestrator;

import com.DocSystem.agent.client.DocSysClient;
import com.DocSystem.agent.core.AgentContext;
import com.DocSystem.agent.core.AgentResponse;
import com.DocSystem.agent.llm.ResolvedLlmConfig;
import com.DocSystem.agent.orchestrator.reflection.ReflectionConfig;
import com.DocSystem.agent.orchestrator.reflection.ReflectionEngine;
import com.DocSystem.agent.orchestrator.reflection.Replanner;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/** Checks legacy aggregation and both process paths using explicit subtask receipts only. */
public class TestMainAgentCompletion {
    private static int passed;

    public static void main(String[] args) throws Exception {
        MainAgent agent = new MainAgent(new DocSysClient("http://127.0.0.1:1/DocSystem"));
        try {
            Class<?> resultType = Class.forName(MainAgent.class.getName() + "$TaskExecutionResult");
            Constructor<?> constructor = resultType.getDeclaredConstructor(); constructor.setAccessible(true);
            Method add = resultType.getDeclaredMethod("addResult", String.class, AgentResponse.class); add.setAccessible(true);
            Method aggregate = MainAgent.class.getDeclaredMethod("aggregateResults", resultType); aggregate.setAccessible(true);
            for (String pattern : new String[]{"ss", "ff", "sf", "p", "j"}) {
                Object results = constructor.newInstance();
                for (int i = 0; i < pattern.length(); i++) {
                    char kind = pattern.charAt(i);
                    AgentResponse child = kind == 'f' ? AgentResponse.error("failure") : AgentResponse.ok("receipt");
                    if (kind == 'p') child.addMetadata("status", "partial");
                    if (kind == 'j') child.addMetadata("status", "rejected");
                    add.invoke(results, "step" + i, child);
                }
                AgentResponse response = (AgentResponse) aggregate.invoke(agent, results);
                String expected = "ss".equals(pattern) ? null : "ff".equals(pattern) ? "failed"
                        : "j".equals(pattern) ? "rejected" : "partial";
                check("aggregate " + pattern, java.util.Objects.equals(expected, response.getMetadata().get("status")));
                if (pattern.contains("f")) check("failed subtask is not successful", !response.isSuccess());
            }
            Field poolField = MainAgent.class.getDeclaredField("subAgentPool"); poolField.setAccessible(true);
            @SuppressWarnings("unchecked") Map<String, SubAgent> pool = (Map<String, SubAgent>) poolField.get(agent);
            AtomicInteger executions = new AtomicInteger();
            pool.put("list_repos", new SubAgent("list_repos", null) {
                @Override public AgentResponse execute(SubTask task, AgentContext context, DocSysClient client, ResolvedLlmConfig config) {
                    executions.incrementAndGet();
                    return AgentResponse.error("REAL_SUBTASK_FAILURE");
                }
            });
            for (boolean reflection : new boolean[]{false, true}) {
                ReflectionConfig config = new ReflectionConfig(); config.setEnabled(reflection);
                for (Object[] entry : new Object[][]{{"reflectionConfig", config},
                        {"reflectionEngine", new ReflectionEngine(null)}, {"replanner", new Replanner(null)}}) {
                    Field field = MainAgent.class.getDeclaredField((String) entry[0]); field.setAccessible(true); field.set(agent, entry[1]);
                }
                AgentResponse response = agent.process("list-repos", AgentContext.builder().withSessionId("test").build(), null);
                check("process failure, reflection=" + reflection, !response.isSuccess()
                        && "failed".equals(response.getMetadata().get("status"))
                        && response.getMessage().contains("REAL_SUBTASK_FAILURE"));
            }
            check("aggregation does not retry subtasks", executions.get() == 2);
        } finally { agent.shutdown(); }
        System.out.println("TestMainAgentCompletion: " + passed + " passed, 0 failed");
    }

    private static void check(String message, boolean condition) {
        if (!condition) throw new AssertionError(message);
        passed++;
    }
}
