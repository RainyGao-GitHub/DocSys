package com.DocSystem.agent.orchestrator;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.DocSystem.agent.tool.ToolResult;

/** Replay captured receipts without a model or writes to the original documents. */
public class OfficeMemoryReplay {
    public static void main(String[] args) throws Exception {
        JSONObject run = JSON.parseObject(new String(Files.readAllBytes(Paths.get(args[0])), StandardCharsets.UTF_8));
        TranscriptCompactor.OfficeWorkingSet state = new TranscriptCompactor.OfficeWorkingSet();
        JSONArray rows = new JSONArray(); int step = 0;
        for (Object item : run.getJSONArray("steps")) {
            JSONObject receipt = (JSONObject) item; step++;
            ToolResult result = "success".equals(receipt.getString("status")) ? ToolResult.ok("Captured", receipt.get("data"))
                    : ToolResult.error("Captured failure",receipt.get("data"));
            state.observe(receipt.getString("name"), receipt.getJSONObject("arguments"), result);
            String context = state.modelContext();
            JSONObject row = new JSONObject(true); row.put("step",step); row.put("tool",receipt.getString("name"));
            row.put("contextChars",context.length());
            if (!context.isEmpty()) row.put("entries",JSON.parseArray(context.substring(context.indexOf(10)+1)));
            rows.add(row);
        }
        Files.write(Paths.get(args[1]),rows.toJSONString().getBytes(StandardCharsets.UTF_8));
        System.out.println("Replayed " + step + " captured steps");
    }
}
