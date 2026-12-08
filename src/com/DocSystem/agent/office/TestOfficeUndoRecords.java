package com.DocSystem.agent.office;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.nio.charset.StandardCharsets;

/** Direct tests for the round undo-record storage contract. */
public final class TestOfficeUndoRecords {
    private static int passed;

    public static void main(String[] args) {
        JSONObject valid = JSON.parseObject("{kind:'word-undo-v1',restores:[],inverses:[],blockers:[{label:'列表格式'}]}");
        check("capture extracts the undo payload",
                OfficeUndoRecords.capture(JSON.parseObject("{undo:" + valid.toJSONString() + ",applied:2}")).equals(valid));
        JSONObject sheet = JSON.parseObject("{kind:'spreadsheet-undo-v1',restores:[{address:'A1'}],inverses:[],blockers:[]}");
        check("capture accepts spreadsheet undo payloads",
                OfficeUndoRecords.capture(JSON.parseObject("{undo:" + sheet.toJSONString() + "}")).equals(sheet));
        JSONObject deck = JSON.parseObject("{kind:'presentation-undo-v1',restores:[],inverses:[{shapeId:7}],blockers:[]}");
        check("capture accepts presentation undo payloads",
                OfficeUndoRecords.capture(JSON.parseObject("{undo:" + deck.toJSONString() + "}")).equals(deck));
        check("capture rejects another kind",
                OfficeUndoRecords.capture(JSON.parseObject("{undo:{kind:'vector-undo-v1',restores:[],inverses:[],blockers:[]}}")) == null);
        check("capture rejects a payload without arrays",
                OfficeUndoRecords.capture(JSON.parseObject("{undo:{kind:'word-undo-v1'}}")) == null);
        check("capture tolerates a reply without undo", OfficeUndoRecords.capture(new JSONObject()) == null);
        check("capture tolerates a null reply", OfficeUndoRecords.capture(null) == null);

        JSONObject file = JSON.parseObject("{target:{vid:1,path:'',name:'report.docx'}}");
        check("append stores batches in call order", OfficeUndoRecords.append(file, valid)
                && OfficeUndoRecords.append(file, valid) && file.getJSONArray("undoBatches").size() == 2);
        check("append accumulates the byte budget",
                file.getLongValue("undoBytes") == 2 * valid.toJSONString().getBytes(StandardCharsets.UTF_8).length);
        JSONObject huge = JSON.parseObject("{kind:'word-undo-v1',restores:[{text:'" + repeat('x', 600 * 1024) + "'}],inverses:[],blockers:[]}");
        check("append enforces the round budget",
                !OfficeUndoRecords.append(file, huge) && file.getBooleanValue("undoTruncated")
                        && file.getJSONArray("undoBatches").isEmpty());
        check("a truncated file refuses further batches", !OfficeUndoRecords.append(file, valid));

        JSONObject summary = OfficeUndoRecords.fileSummary(JSON.parseObject(
                "{target:{vid:1,path:'',name:'report.docx'},undoBatches:[{},{}]}"));
        check("word file with batches is undoable", summary.getBooleanValue("undoable") && summary.getIntValue("batches") == 2);
        summary = OfficeUndoRecords.fileSummary(JSON.parseObject("{target:{vid:1,path:'',name:'report.xlsx'},undoBatches:[{}]}"));
        check("excel files with batches are undoable", summary.getBooleanValue("undoable") && summary.getIntValue("batches") == 1);
        summary = OfficeUndoRecords.fileSummary(JSON.parseObject("{target:{vid:1,path:'',name:'deck.pptx'},undoBatches:[{}]}"));
        check("powerpoint files with batches are undoable", summary.getBooleanValue("undoable") && summary.getIntValue("batches") == 1);
        summary = OfficeUndoRecords.fileSummary(JSON.parseObject("{target:{vid:1,path:'',name:'notes.txt'},undoBatches:[{}]}"));
        check("other formats are not undoable", !summary.getBooleanValue("undoable") && summary.getString("reason").contains("Word/Excel/PPT"));
        summary = OfficeUndoRecords.fileSummary(JSON.parseObject("{target:{vid:1,path:'',name:'report.docx'}}"));
        check("word file without batches reports no records", !summary.getBooleanValue("undoable"));
        summary = OfficeUndoRecords.fileSummary(JSON.parseObject(
                "{target:{vid:1,path:'',name:'report.docx'},undoTruncated:true,undoBatches:[]}"));
        check("truncated files report the budget reason", !summary.getBooleanValue("undoable") && summary.getString("reason").contains("上限"));

        System.out.println("TestOfficeUndoRecords: " + passed + " passed, 0 failed");
    }

    private static String repeat(char value, int count) {
        StringBuilder result = new StringBuilder(count);
        for (int i = 0; i < count; i++) result.append(value);
        return result.toString();
    }

    private static void check(String name, boolean condition) {
        if (!condition) throw new AssertionError(name);
        passed++;
        System.out.println("[PASS] " + name);
    }
}
