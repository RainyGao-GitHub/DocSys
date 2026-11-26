package com.DocSystem.agent.orchestrator;

import com.DocSystem.agent.core.AgentResponse;
import com.DocSystem.agent.llm.*;
import com.DocSystem.agent.run.*;
import com.DocSystem.agent.session.*;
import com.DocSystem.agent.tool.*;
import com.alibaba.fastjson.*;
import java.lang.reflect.*;
import java.util.*;

public class ControlStateProbe {
    static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
    static String padded(String prefix, int length, String tail) {
        char[] middle = new char[length-prefix.length()-tail.length()];
        Arrays.fill(middle, 'x');
        return prefix+new String(middle)+tail;
    }
    static boolean contains(List<Map<String,Object>> messages, String token) {
        for(Map<String,Object> m:messages) if(String.valueOf(m.get("content")).contains(token)) return true;
        return false;
    }
    static LlmTurnResult call(String id, String tool) {
        return LlmTurnResult.toolCalls("", Arrays.asList(new ToolCall(id,tool,new JSONObject(),null)));
    }
    static void retention(int fixedChars, boolean expectFolded) {
        String body=padded("Live Office data:\n",23311,"SHAPE_EXPECTED_TOKEN_AT_TAIL");
        ToolRegistry registry=new ToolRegistry();
        registry.register(ToolDefinition.builder("office_read","read",a->ToolResult.ok(body)).build());
        registry.register(ToolDefinition.builder("search_skills","independent tool",a->ToolResult.ok("No matching skill.")).build());
        int[] turn={0}; boolean[] before={false},after={false},summary={false};
        ToolUseLoop loop=new ToolUseLoop(null,null,(ToolUseLoop.LlmTurnCaller) messages->{
            int t=++turn[0];
            if(t==1) return call("read","office_read");
            if(t==2) {
                before[0]=contains(messages,"SHAPE_EXPECTED_TOKEN_AT_TAIL");
                return call("independent","search_skills");
            }
            after[0]=contains(messages,"SHAPE_EXPECTED_TOKEN_AT_TAIL");
            summary[0]=contains(messages,"[TOOL_RESULT_SUMMARY tool=office_read]");
            return LlmTurnResult.text("Probe finished.");
        },null,registry,false,null);
        loop.setSystemPromptDecorator(base->padded("Fixed system context.",fixedChars,""));
        ToolUseResult result=loop.run("Restyle PPT and add contents.");
        require(result.success && turn[0]==3 && before[0],"fresh read must reach model");
        require(after[0]!=expectFolded && summary[0]==expectFolded,"unexpected compaction");
        System.out.println("PROBE1 fixedChars="+fixedChars+" readChars="+body.length()
            +" turns="+turn[0]+" fullReadBeforeIndependent="+before[0]
            +" fullReadAfterIndependent="+after[0]+" officeReadSummary="+summary[0]);
    }
    static JSONObject event(String type,Object... pairs) {
        JSONObject e=new JSONObject(); e.put("type",type);
        for(int i=0;i<pairs.length;i+=2) e.put((String)pairs[i],pairs[i+1]);
        return e;
    }
    static ToolResult officeResult(JSONObject args,boolean complete) throws Exception {
        JSONArray receipts=new JSONArray();
        JSONArray ops=args.getJSONArray("ops");
        for(int i=0;i<ops.size();i++) {
            JSONObject item=event("unused","index",i,"op",ops.getJSONObject(i).getString("op"),
                "status",complete||i==0?"applied":i==1?"failed":"skipped");
            item.remove("type"); if(!complete&&i==1)item.put("code","CONFLICT"); receipts.add(item);
        }
        JSONObject data=event("unused","results",receipts,"complete",complete);data.remove("type");
        Method m=OfficeToolFactory.class.getDeclaredMethod("editResult",JSONObject.class,JSONObject.class,boolean.class,String.class);
        m.setAccessible(true); return (ToolResult)m.invoke(null,args,data,complete,complete?null:"CONFLICT");
    }
    static void receipt(AgentRunService s,AgentRunService.Run r,String name,JSONObject args,ToolResult result) {
        s.event(r,event("tool_call","name",name,"arguments",args));
        s.event(r,event("tool_result","success",result.success,"summary",result.summary,"error",result.error,
            "data",result.data,"verification",result.verification));
    }
    static void inherited() throws Exception {
        Class<?> test=Class.forName("com.DocSystem.agent.run.TestAgentRunService");
        Constructor<?> ctor=Class.forName("com.DocSystem.agent.run.TestAgentRunService$Repo").getDeclaredConstructor();
        ctor.setAccessible(true);
        SessionService sessions=new SessionService(); sessions.setRepository((SessionRepository)ctor.newInstance());
        sessions.createSession("probe","alice","Detached probe");
        ContinuationStore continuations=new ContinuationStore();continuations.setSessionService(sessions);
        Method factory=test.getDeclaredMethod("service",SessionService.class,ContinuationStore.class);factory.setAccessible(true);
        AgentRunService s=(AgentRunService)factory.invoke(null,sessions,continuations);
        JSONObject target=JSON.parseObject("{vid:1,path:'',name:'probe.pptx'}");
        JSONObject args=JSON.parseObject(target.toJSONString());JSONArray ops=new JSONArray();
        for(int i=0;i<26;i++) ops.add(JSON.parseObject("{op:'set_shape_text_format',slide:0,shapeId:'s"+i+"',expected:'v1',size:28}"));
        args.put("ops",ops);
        ToolRegistry registry=new ToolRegistry();
        registry.register(ToolDefinition.builder("office_edit","edit",a->ToolResult.ok("Applied")).isWrite(true).build());
        registry.register(ToolDefinition.builder("office_read","read",a->ToolResult.ok("Current live document read successfully.",JSON.parseObject("{slides:[],fonts:['Arial']}"))).build());
        AgentRunService.Run old=s.start("probe","alice","Restyle PPT and add contents.");old.registry=registry;
        ToolResult failed;
        s.attachWorker(old);
        try { failed=officeResult(args,false); } finally {s.detachWorker(old);}
        receipt(s,old,"office_edit",args,failed);s.finish(old,AgentResponse.ok("Partial edit."));
        System.out.println("PROBE2 initial="+s.snapshot("probe","alice").getString("status")
            +" applied="+((JSONObject)failed.data).getIntValue("applied")+" reason="+failed.verification.getString("reason"));
        int[] reviews={0};
        LLMService reviewer=new LLMService(){
            @Override public String chat(List<? extends Map<String,?>> m,ResolvedLlmConfig c){reviews[0]++;return "{\"complete\":true,\"missing\":[]}";}
        };
        for(int attempt=1;attempt<=3;attempt++) {
            AgentRunService.Run next=s.start("probe","alice","继续"); next.registry=registry;
            ToolResult read=registry.execute("office_read",target,false);receipt(s,next,"office_read",target,read);
            if(attempt==3) {
                JSONObject repaired=JSON.parseObject(args.toJSONString());
                repaired.getJSONArray("ops").remove(0);
                for(Object v:repaired.getJSONArray("ops")) ((JSONObject)v).put("expected","v2");
                receipt(s,next,"office_edit",repaired,officeResult(repaired,true));
            }
            AgentResponse response=AgentResponse.ok("All requirements complete.");
            JSONArray evidence=new JSONArray();evidence.add(TaskCompletionReview.evidence(new ToolCall("r","office_read",target,null),read));
            TaskCompletionReview.apply(response,s.snapshot("probe","alice"),evidence,null,"alice",reviewer,null);
            JSONObject review=(JSONObject)response.getMetadata().get("completionReview");
            require(review!=null&&"MODEL_REVIEWED".equals(review.getString("status")),"review must return complete");
            s.finish(next,response);
            JSONObject state=s.snapshot("probe","alice");int unresolved=0;
            for(Object v:state.getJSONArray("inheritedWriteReceipts")) {
                JSONObject ver=((JSONObject)v).getJSONObject("verification");
                if(ver!=null&&"WRITE_RECEIPT_UNKNOWN".equals(ver.getString("reason")))unresolved++;
            }
            require("partial".equals(state.getString("status"))&&Boolean.TRUE.equals(response.getMetadata().get("verificationPending"))&&unresolved==1,"old office receipt unexpectedly resolved");
            System.out.println("PROBE2 continuation="+attempt+" readSuccess="+read.success
                +" repairApplied="+(attempt==3)+" review="+review.toJSONString()
                +" verificationPending="+response.getMetadata().get("verificationPending")
                +" status="+state.getString("status")+" unresolvedInherited="+unresolved);
        }
        require(reviews[0]==3,"all review calls must execute");
    }
    public static void main(String[] args) throws Exception {
        com.DocSystem.common.Log.logMask=0;
        System.out.println("CLASS ToolUseLoop="+ToolUseLoop.class.getProtectionDomain().getCodeSource().getLocation());
        System.out.println("CLASS AgentRunService="+AgentRunService.class.getProtectionDomain().getCodeSource().getLocation());
        retention(20000,false);retention(37139,true);inherited();
        System.out.println("ALL_PROBES_PASSED");
    }
}
