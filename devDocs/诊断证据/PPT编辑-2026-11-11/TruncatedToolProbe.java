package com.DocSystem.agent.orchestrator;

import com.DocSystem.agent.orchestrator.ToolUseLoop;
import com.DocSystem.agent.llm.LlmTurnResult;
import com.DocSystem.agent.llm.StreamChunk;
import com.DocSystem.agent.tool.ToolCall;
import com.DocSystem.agent.tool.ToolRegistry;
import com.alibaba.fastjson.JSONObject;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public class TruncatedToolProbe {
    public static void main(String[] args) throws Exception {
        for (boolean nativeCall : new boolean[]{false, true}) {
            ToolUseLoop.StreamingTurnCaller caller = messages -> {
                List<StreamChunk> chunks = new ArrayList<>();
                if (nativeCall) chunks.add(StreamChunk.toolCall(
                    new ToolCall("probe", "office_edit", new JSONObject(), "{\"vid\":")));
                chunks.add(StreamChunk.outputTruncated());
                chunks.add(StreamChunk.done());
                return chunks.iterator();
            };
            ToolUseLoop loop = new ToolUseLoop(null, null, null, caller, new ToolRegistry(), false, null);
            Method method = ToolUseLoop.class.getDeclaredMethod("runStreamingTurn", List.class, ToolUseLoop.StreamSink.class);
            method.setAccessible(true);
            LlmTurnResult result = (LlmTurnResult) method.invoke(loop, new ArrayList<Map<String,Object>>(), null);
            System.out.println("nativeCall=" + nativeCall + " inputTruncated=true outputTruncated="
                + result.outputTruncated + " nativeCalls=" + result.nativeToolCalls.size());
            if (result.outputTruncated == nativeCall) throw new AssertionError("Observed behavior changed");
        }
    }
}
