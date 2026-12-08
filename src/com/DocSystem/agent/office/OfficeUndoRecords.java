package com.DocSystem.agent.office;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * Undo batches captured from editor exec receipts and stored on the round's file entries.
 * One batch per exec call, in call order; replaying them newest-first restores the round.
 */
public final class OfficeUndoRecords {
    private OfficeUndoRecords() { }

    /** Undo payloads live in the session metadata, so keep them bounded per round. */
    public static final int MAX_BYTES = 512 * 1024;

    /** Undo payload kinds produced by the editor plugins, one per document family. */
    private static final Set<String> KINDS = new HashSet<>(Arrays.asList(
            "word-undo-v1", "spreadsheet-undo-v1", "presentation-undo-v1"));

    /** Extracts an undo payload from a worker exec reply; null when absent or malformed. */
    public static JSONObject capture(JSONObject data) {
        if (data == null) return null;
        JSONObject undo = data.getJSONObject("undo");
        if (undo == null || !KINDS.contains(undo.getString("kind"))) return null;
        if (!(undo.get("restores") instanceof JSONArray) || !(undo.get("inverses") instanceof JSONArray)
                || !(undo.get("blockers") instanceof JSONArray)) return null;
        return undo;
    }

    /**
     * Appends one exec batch to the file entry, enforcing the per-round budget.
     * A half-recorded round cannot be replayed safely, so exceeding the budget drops
     * everything recorded so far and flags the file as not undoable.
     */
    public static boolean append(JSONObject file, JSONObject batch) {
        if (file.getBooleanValue("undoTruncated")) return false;
        JSONArray batches = file.getJSONArray("undoBatches");
        if (batches == null) file.put("undoBatches", batches = new JSONArray());
        long used = file.getLongValue("undoBytes");
        long size = JSON.toJSONString(batch).getBytes(StandardCharsets.UTF_8).length;
        if (used + size > MAX_BYTES) {
            file.put("undoTruncated", true);
            file.put("undoBatches", new JSONArray());
            file.put("undoBytes", 0);
            return false;
        }
        batches.add(batch);
        file.put("undoBytes", used + size);
        return true;
    }

    /** Per-file undo availability for the round list shown in the chat panel. */
    public static JSONObject fileSummary(JSONObject file) {
        JSONObject summary = new JSONObject(true);
        String name = file.getJSONObject("target").getString("name");
        String lower = name.toLowerCase();
        summary.put("name", name);
        if (!lower.endsWith(".docx") && !lower.endsWith(".doc") && !lower.endsWith(".xlsx") && !lower.endsWith(".pptx")) {
            summary.put("undoable", false);
            summary.put("reason", "暂只支持 Word/Excel/PPT 文件的撤销");
        } else if (file.getBooleanValue("undoTruncated")) {
            summary.put("undoable", false);
            summary.put("reason", "撤销记录超出存储上限，本轮无法撤销");
        } else {
            JSONArray batches = file.getJSONArray("undoBatches");
            if (batches == null || batches.isEmpty()) {
                summary.put("undoable", false);
                summary.put("reason", "本轮没有撤销记录");
            } else {
                summary.put("undoable", true);
                summary.put("batches", batches.size());
            }
        }
        return summary;
    }
}
