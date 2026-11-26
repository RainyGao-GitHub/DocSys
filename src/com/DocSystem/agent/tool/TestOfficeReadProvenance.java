package com.DocSystem.agent.tool;

import com.DocSystem.agent.client.DocSysClient;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import java.util.Map;

/** Repository reads must remain distinguishable from collaborative snapshot evidence. */
public class TestOfficeReadProvenance {
    public static void main(String[] args) throws Exception {
        final JSONObject content = JSON.parseObject("{status:'ok',data:{size:20,docText:'Repository quantity: 12'}}");
        final JSONObject structure = JSON.parseObject("{status:'ok',data:{extension:'xlsx',indexBase:0,items:[{kind:'cell',value:12}]}}");
        DocSysClient client = new DocSysClient("http://unused.invalid") {
            @Override public Map<String,Object> getDoc(Integer vid, Long id, String path, String name, String commit) { return content; }
            @Override public Map<String,Object> getDocStructure(Integer vid, String path, String name, String commit, Integer offset, Integer limit) { return structure; }
        };
        ToolDefinition tool = DocSysToolFactory.getDoc(client);
        int passed = 0;
        for (String name : new String[]{"book.xlsx", "note.DOCX", "deck.pptx"}) {
            for (String view : new String[]{"text", "structure"}) {
                for (String commit : new String[]{null, "abc123"}) {
                    JSONObject request = JSON.parseObject("{vid:1,path:''}");
                    request.put("name",name);request.put("view",view);
                    if (commit != null) request.put("commitId",commit);
                    ToolResult result = tool.executor.execute(request);
                    JSONObject data = (JSONObject)result.data;
                    if (!result.success || !(commit == null ? "REPOSITORY_FILE" : "REPOSITORY_REVISION").equals(data.getString("source"))
                            || !Boolean.FALSE.equals(data.get("liveEditorObserved"))
                            || (commit != null && !commit.equals(data.getString("commitId")))
                            || !result.summary.contains(commit == null ? "不含仍在协同编辑中的新增量" : "指定历史版本"))
                        throw new AssertionError("Read source missing: " + name + " " + view + " " + commit);
                    if ("structure".equals(view)) {
                        if (data.getJSONArray("items").getJSONObject(0).getIntValue("value") != 12) throw new AssertionError("Structure changed");
                    } else if (!result.summary.contains("Repository quantity: 12")) throw new AssertionError("Text lost");
                    passed++;
                }
            }
        }
        if (structure.getJSONObject("data").containsKey("source")) throw new AssertionError("Response mutated");
        ToolResult text = tool.executor.execute(JSON.parseObject("{vid:1,path:'',name:'plain.md'}"));
        if (text.data != null || text.summary.contains("数据来源")) throw new AssertionError("Unrelated text changed");
        content.put("status","fail");content.put("errorCode","NO_PERMISSION");
        ToolResult denied = tool.executor.execute(JSON.parseObject("{vid:1,path:'',name:'book.xlsx'}"));
        if (denied.success || denied.data != null || !denied.error.contains("NO_PERMISSION")) throw new AssertionError("Failure became provenance evidence");
        System.out.println("TestOfficeReadProvenance: " + (passed + 3) + " passed, 0 failed");
    }
}
