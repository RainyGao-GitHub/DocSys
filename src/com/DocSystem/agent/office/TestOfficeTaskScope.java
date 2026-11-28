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
        System.out.println("TestOfficeTaskScope: " + passed + " passed, 0 failed");
    }

    private static void check(String name, boolean condition) {
        if (!condition) throw new AssertionError(name);
        passed++;
        System.out.println("[PASS] " + name);
    }
}
