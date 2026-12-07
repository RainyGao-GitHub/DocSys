package com.DocSystem.agent.office;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

/** Direct regression tests for the user-supplied Office selection contract. */
public final class TestOfficeTaskScope {
    private static int passed;

    public static void main(String[] args) {
        JSONArray valid = JSON.parseArray("[{\"document\":{\"vid\":1,\"path\":\"docs/\",\"name\":\"report.docx\"},"
                + "\"anchor\":{\"paragraph\":2},\"label\":\"Paragraph 2\",\"preview\":\"Old text\"}]");
        JSONArray parsed = OfficeTaskScope.parse(valid);
        check("four-key selection parses", parsed.size() == 1 && parsed.getJSONObject(0).size() == 4);
        check("selection anchors become edit targets", OfficeTaskScope.targets(parsed,
                parsed.getJSONObject(0).getJSONObject("document")).size() == 1);
        check("ordinary edit inside selected document stays scoped",
                !OfficeTaskScope.outsideSelection(parsed, "office_edit", parsed.getJSONObject(0).getJSONObject("document")));
        for (String extension : new String[]{"DOC", "xls", "ppt"}) {
            JSONArray legacy = JSON.parseArray(valid.toJSONString());
            legacy.getJSONObject(0).getJSONObject("document").put("name", "report." + extension);
            check("legacy selection accepted: " + extension, OfficeTaskScope.parse(legacy).size() == 1);
        }
        JSONObject beyond = JSON.parseObject("{vid:1,path:'docs/',name:'report.docx',beyondSelection:true}");
        check("explicit beyondSelection is outside", OfficeTaskScope.outsideSelection(parsed, "office_edit", beyond));
        check("other write is outside", OfficeTaskScope.outsideSelection(parsed, "write_office", beyond));
        check("prompt describes user-directed selection", OfficeTaskScope.prompt(parsed).contains("用户指向的内容")
                && OfficeTaskScope.prompt(parsed).contains("beyondSelection=true"));
        try {
            OfficeTaskScope.parse(JSON.parseArray("[{role:'target',document:{vid:1,path:'docs/',name:'report.docx'},"
                    + "anchor:{paragraph:2},label:'Paragraph 2',preview:'Old text'}]"));
            check("legacy role selection is rejected", false);
        } catch (IllegalArgumentException expected) {
            check("legacy role selection is rejected", true);
        }
        // A Word table selection is one aggregate anchor holding one location per cell paragraph.
        JSONObject cell = JSON.parseObject("{type:'word-location',epoch:'e1',section:'table-cell',object:'paragraph',id:'12',"
                + "identity:'sha256:a',start:1,end:4,table:6,cells:[{row:1,col:0}],index:0,tableIdentity:'sha256:b',reopen:true}");
        JSONArray table = JSON.parseArray("[{document:{vid:1,path:'docs/',name:'report.docx'},"
                + "anchor:{type:'word-ranges',ranges:[{},{},{}]},label:'表格 · 2 格 3 段',preview:'abc'}]");
        table.getJSONObject(0).getJSONObject("anchor").getJSONArray("ranges").set(0, cell);
        table.getJSONObject(0).getJSONObject("anchor").getJSONArray("ranges").set(1, cell.clone());
        table.getJSONObject(0).getJSONObject("anchor").getJSONArray("ranges").set(2, cell.clone());
        JSONArray parsedTable = OfficeTaskScope.parse(table);
        check("table cell selection parses", parsedTable.size() == 1);
        JSONObject tableDoc = parsedTable.getJSONObject(0).getJSONObject("document");
        JSONArray cellTargets = OfficeTaskScope.targets(parsedTable, tableDoc);
        check("table cell anchors pass through as edit targets unchanged",
                cellTargets.size() == 1 && cellTargets.getJSONObject(0).getJSONArray("ranges").size() == 3
                && cellTargets.getJSONObject(0).getJSONArray("ranges").getJSONObject(1).getString("section").equals("table-cell")
                && cellTargets.getJSONObject(0).getJSONArray("ranges").getJSONObject(2).getIntValue("end") == 4
                && cellTargets.getJSONObject(0).getJSONArray("ranges").getJSONObject(0).getJSONArray("cells").size() == 1);
        check("table cell selection stays scoped without beyondSelection",
                !OfficeTaskScope.outsideSelection(parsedTable, "office_edit", tableDoc));
        String tablePrompt = OfficeTaskScope.prompt(parsedTable);
        check("prompt explains table cell anchors", tablePrompt.contains("table-cell") && tablePrompt.contains("cellParagraphId")
                && tablePrompt.contains("elements[anchor.table].cells[row][col].elements[anchor.index]"));
        check("table cell prompt stays out of body only selections",
                !OfficeTaskScope.prompt(parsed).contains("table-cell"));
        JSONArray singleCell = JSON.parseArray("[{document:{vid:1,path:'docs/',name:'report.docx'},anchor:{},"
                + "label:'表格 · 第 2 行第 1 格',preview:'abc'}]");
        singleCell.getJSONObject(0).put("anchor", cell.clone());
        check("single cell location gets the table prompt and one target",
                OfficeTaskScope.prompt(singleCell).contains("cellParagraphId")
                && OfficeTaskScope.targets(singleCell, tableDoc).size() == 1);
        JSONArray noRanges = JSON.parseArray("[{document:{vid:1,path:'docs/',name:'report.docx'},"
                + "anchor:{type:'word-ranges'},label:'正文 · 2 个段落',preview:'abc'}]");
        check("aggregate anchor without ranges does not break the prompt", !OfficeTaskScope.prompt(noRanges).contains("table-cell"));
        System.out.println("TestOfficeTaskScope: " + passed + " passed, 0 failed");
    }

    private static void check(String name, boolean condition) {
        if (!condition) throw new AssertionError(name);
        passed++;
        System.out.println("[PASS] " + name);
    }
}
