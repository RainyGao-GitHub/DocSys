package com.DocSystem.agent.run;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.alibaba.fastjson.serializer.SerializerFeature;

/** Replay actual disposable-editor receipts through reconciliation without executing any writes. */
public class OfficeReceiptReplay {
    private static JSONObject read(Path folder,String name) throws Exception {
        return JSON.parseObject(new String(Files.readAllBytes(folder.resolve(name+".json")),StandardCharsets.UTF_8));
    }
    public static void main(String[] args) throws Exception {
        Path folder=Paths.get(args[0]);JSONObject before=read(folder,"before"),rejected=read(folder,"rejected"),edited=read(folder,"edited");
        JSONObject target=JSON.parseObject("{vid:1,path:'',name:'disposable.xlsx'}");
        JSONObject quantity=null;for(Object value:before.getJSONArray("cells")) if("D4".equals(((JSONObject)value).getString("address")))quantity=(JSONObject)value;
        if(quantity==null)throw new AssertionError("Missing source cell");
        JSONObject op=JSON.parseObject("{op:'set_cell_value',sheet:'费用台账',cell:'D4',value:15}");
        String expected=quantity.getString("expected");op.put("expected",expected.substring(0,expected.length()-4));
        JSONObject arguments=new JSONObject(target);JSONArray ops=new JSONArray();ops.add(op);arguments.put("ops",ops);
        JSONObject step=JSON.parseObject("{id:'rejected',name:'office_edit',status:'failed',verification:{status:'UNVERIFIED',reason:'WRITE_PARTIALLY_APPLIED'}}");
        step.put("arguments",arguments);step.put("data",rejected);
        JSONObject state=JSON.parseObject("{steps:[]}");state.getJSONArray("steps").add(step);
        AgentRunService.reconcileOffice(state,step);
        if(AgentRunService.isRecoveredOfficeWrite(step))throw new AssertionError("Rejected write passed without repair");
        JSONObject source=JSON.parseObject("{id:'later-read',name:'office_read',status:'success'}");source.put("arguments",target);source.put("data",edited);
        state.getJSONArray("steps").add(source);AgentRunService.reconcileOffice(state,source);
        if(!AgentRunService.isRecoveredOfficeWrite(step))throw new AssertionError("Actual repair did not reconcile: "+step.get("resolution"));
        JSONObject report=new JSONObject(true);report.put("scope","ACTUAL_EDITOR_RECEIPTS_OFFLINE_RECONCILIATION_NO_MODEL");report.put("repaired",step.get("resolution"));
        for(Object value:edited.getJSONArray("cells"))if("D4".equals(((JSONObject)value).getString("address")))((JSONObject)value).put("value",18);
        AgentRunService.reconcileOffice(state,source);
        if(AgentRunService.isRecoveredOfficeWrite(step))throw new AssertionError("Later human change was ignored");
        report.put("laterConflict",step.get("resolution"));report.put("passed",true);
        Files.write(Paths.get(args[1]),JSON.toJSONString(report,SerializerFeature.WriteMapNullValue).getBytes(StandardCharsets.UTF_8));
        System.out.println("Actual rejected target, repaired readback and later conflict passed");
    }
}
