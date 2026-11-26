package com.DocSystem.agent.run;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import com.DocSystem.agent.llm.StreamChunk;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.DocSystem.agent.core.AgentResponse;
import com.DocSystem.agent.llm.LLMService;
import com.DocSystem.agent.llm.ResolvedLlmConfig;

/** Capture a read-only completion review request from retained run evidence; no tools or writes. */
public class CompletionReviewReplay {
    public static void main(String[] args) throws Exception {
        JSONObject run=JSON.parseObject(new String(Files.readAllBytes(Paths.get(args[0])),StandardCharsets.UTF_8));
        JSONArray evidence=new JSONArray();
        for(Object value:run.getJSONArray("steps")) {
            JSONObject step=(JSONObject)value;
            if(!"success".equals(step.getString("status"))) continue;
            com.DocSystem.agent.tool.ToolCall call=new com.DocSystem.agent.tool.ToolCall(step.getString("name"),step.getJSONObject("arguments"),"");
            com.DocSystem.agent.tool.ToolResult result=com.DocSystem.agent.tool.ToolResult.ok(step.getString("summary"),step.get("data"));
            result.verification=step.getJSONObject("verification");
            evidence.add(TaskCompletionReview.evidence(call,result));
        }
        String answer=run.getString("message");
        if(answer==null) answer=run.getString("answer");
        String settledPrefix="任务状态：部分完成。收尾检查未取得有效结果；已成功的操作和回执保留，请核对原始要求，不要重复执行。";
        if(answer!=null&&answer.startsWith(settledPrefix)) answer=answer.substring(settledPrefix.length()).trim();
        String truncated="收尾检查达到模型输出上限";
        if(answer!=null&&answer.contains(truncated))answer=answer.substring(0,answer.indexOf(truncated)).trim();
        String warning="收尾检查未取得有效结果";
        if(answer!=null&&answer.contains(warning)) answer=answer.substring(0,answer.indexOf(warning)).trim();
        TaskCompletionReview.apply(AgentResponse.ok(answer),run,evidence,null,"agentdev",new LLMService(){
            @Override public Iterator<StreamChunk> streamChatChunks(List<? extends Map<String,?>> messages,ResolvedLlmConfig model) throws java.io.IOException {
                Files.write(Paths.get(args[1]),JSON.toJSONString(messages,com.alibaba.fastjson.serializer.SerializerFeature.DisableCircularReferenceDetect).getBytes(StandardCharsets.UTF_8));
                return java.util.Arrays.asList(StreamChunk.text("{\"complete\":false,\"missing\":[\"Diagnostic capture only\"]}"), StreamChunk.done()).iterator();
            }
        },new ResolvedLlmConfig("http://unused.invalid","capture","","capture"));
        System.out.println("Captured "+evidence.size()+" retained receipts without model calls");
    }
}
