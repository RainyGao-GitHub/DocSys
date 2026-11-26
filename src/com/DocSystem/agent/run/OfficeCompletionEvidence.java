package com.DocSystem.agent.run;

import com.DocSystem.agent.focus.AgentFocusSupport;
import com.DocSystem.agent.office.WordBodyLength;
import com.DocSystem.agent.tool.OfficeToolFactory;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Pointers into the chronological review evidence for each exact Office file. */
final class OfficeCompletionEvidence {
    // Enabling AutoFilter adds buttons only. Removing a filter or hiding rows can change SUBTOTAL results.
    private static final List<String> CELL_CONTENT_PRESERVING_EDITS = Arrays.asList("freeze_panes", "set_autofilter",
            "set_column_width", "set_row_height", "insert_chart", "add_conditional_format");
    private final Map<JSONObject, JSONObject> files = new LinkedHashMap<>();

    OfficeCompletionEvidence(JSONArray inheritedWrites) {
        for (Object value : inheritedWrites == null ? new JSONArray() : inheritedWrites) {
            JSONObject write = (JSONObject) value;
            String tool = write.getString("name");
            if (!("office_edit".equals(tool) || "write_office".equals(tool))
                    || AgentRunService.isOfficeValidationRejection(write)) continue;
            JSONObject target = target(write.getJSONObject("arguments"));
            if (target != null && !noEffectEdit(tool, write.getJSONObject("arguments"), write.getJSONObject("data"), write.getJSONObject("verification"))) {
                JSONObject file = file(target);
                file.put("writtenBeforeThisSegment", true);
                if (containsSort(write.getJSONObject("arguments"))) file.put("sortedBeforeThisSegment", true);
            }
        }
    }

    void observe(JSONObject item, int step) {
        String tool = item.getString("tool");
        JSONObject target = target(item.getJSONObject("target"));
        if (target == null) return;
        boolean edit = "office_edit".equals(tool), create = "write_office".equals(tool);
        boolean read = "office_read".equals(tool), verify = "office_verify".equals(tool);
        if (!(edit || create || read || verify)) return;
        JSONObject data = item.get("data") instanceof JSONObject ? item.getJSONObject("data") : null;
        JSONObject verification = item.getJSONObject("verification");
        boolean success = item.getBooleanValue("success");
        if (!success && (!edit || !TaskCompletionReview.knownIncompleteOfficeReceipt(item.getJSONObject("arguments"), data, verification))) return;
        if ((read || verify) && verification != null && !"VERIFIED".equals(verification.getString("status"))) return;
        JSONObject file = file(target);
        boolean wrote = create || edit && !noEffectEdit(tool, item.getJSONObject("arguments"), data, verification);
        if (wrote) file.put("lastWriteStep", step);
        JSONObject document = data == null ? null : read ? data
                : (edit || verify) && data.get("document") instanceof JSONObject ? data.getJSONObject("document") : null;
        String name = target.getString("name").toLowerCase(Locale.ROOT);
        if (name.endsWith(".xlsx")) {
            observeSpreadsheet(file, item, document, step, wrote);
            return;
        }
        if (document == null) return;
        if (name.endsWith(".docx") && document.get("elements") instanceof JSONArray && !document.getBooleanValue("truncated")) {
            JSONObject length = WordBodyLength.measure(document.getJSONArray("elements"));
            item.put("wordBodyLength", length);
            if (!file.getBooleanValue("writtenBeforeThisSegment") && !file.containsKey("lastWriteStep")
                    && !file.containsKey("originalWordBodyStep"))
                file.put("originalWordBodyStep", step);
            file.put("latestWholeDocumentStep", step);
            JSONArray tables = new JSONArray();
            for (Object value : document.getJSONArray("elements")) {
                JSONObject element = (JSONObject) value;
                if (!"table".equals(element.getString("type"))) continue;
                JSONObject table = new JSONObject(true);
                table.put("index", element.get("index"));
                table.put("rows", element.get("rows"));
                tables.add(table);
            }
            file.put("latestWordTables", tables);
        } else if (name.endsWith(".pptx") && document.getBooleanValue("full")
                && document.get("slides") instanceof JSONArray && document.getJSONArray("slides").size() == document.getIntValue("slideCount")) {
            file.put("latestWholeDocumentStep", step);
        }
    }

    private static boolean noEffectEdit(String tool, JSONObject args, JSONObject data, JSONObject verification) {
        return "office_edit".equals(tool) && (verification == null || !"WRITE_RECEIPT_UNKNOWN".equals(verification.getString("reason")))
                && OfficeToolFactory.editOutcome(args, data) == OfficeToolFactory.EditOutcome.NO_EFFECT;
    }

    private static void observeSpreadsheet(JSONObject file, JSONObject item, JSONObject document, int step, boolean wrote) {
        String tool = item.getString("tool");
        JSONObject arguments = item.getJSONObject("arguments");
        if (wrote && ("write_office".equals(tool) || changesCellEvidence(arguments))) {
            file.put("lastCellChangeStep", step);
            // A formula can depend on another sheet. Invalidate value evidence across the workbook.
            file.remove("spreadsheetSheets");
        }
        if (wrote && "office_edit".equals(tool) && containsSort(arguments)) file.put("lastSortStep", step);
        if (document == null || !(document.get("sheet") instanceof JSONObject) || !(document.get("cells") instanceof JSONArray)
                || !(document.get("range") instanceof String)) return;
        JSONObject sheet = document.getJSONObject("sheet");
        String sheetId = sheet.getString("id");
        if (sheetId == null || sheet.getString("name") == null) return;
        JSONObject sheets = file.getJSONObject("spreadsheetSheets");
        if (sheets == null) { sheets = new JSONObject(true); file.put("spreadsheetSheets", sheets); }
        JSONObject observations = sheets.getJSONObject(sheetId);
        if (observations == null) { observations = new JSONObject(true); sheets.put(sheetId, observations); }
        observations.put("name", sheet.getString("name"));
        if (document.get("structure") instanceof JSONObject) observations.put("latestStructureStep", step);
        JSONArray regions = observations.getJSONArray("regions");
        if (regions == null) { regions = new JSONArray(); observations.put("regions", regions); }
        JSONObject region = new JSONObject(true);
        region.put("step", step);
        region.put("range", document.getString("range"));
        region.put("truncated", document.getBooleanValue("truncated"));
        if (Boolean.FALSE.equals(document.get("truncated")) && "office_read".equals(tool) && arguments != null && arguments.get("range") == null)
            region.put("wholeUsedRange", true);
        // The editor can return old cached results immediately after sorting rows, even with updated formulas and inputs.
        boolean needsFormulaReadback = "office_edit".equals(tool)
                && (file.containsKey("lastSortStep") || file.getBooleanValue("sortedBeforeThisSegment"));
        if (needsFormulaReadback) region.put("formulaValuesNeedReadback", true);
        for (int i = regions.size() - 1; i >= 0; i--) {
            JSONObject older = regions.getJSONObject(i);
            if (region.getString("range").equals(older.getString("range"))
                    && (!region.getBooleanValue("truncated") || older.getBooleanValue("truncated"))
                    && (!needsFormulaReadback || older.getBooleanValue("formulaValuesNeedReadback"))
                    && (!older.getBooleanValue("wholeUsedRange") || region.getBooleanValue("wholeUsedRange"))) regions.remove(i);
        }
        regions.add(0, region);
    }

    private static boolean changesCellEvidence(JSONObject arguments) {
        JSONArray operations = arguments == null ? null : arguments.getJSONArray("ops");
        if (operations == null || operations.isEmpty()) return true;
        for (Object operation : operations) {
            if (!(operation instanceof JSONObject) || !CELL_CONTENT_PRESERVING_EDITS.contains(((JSONObject) operation).getString("op"))) return true;
        }
        return false;
    }

    private static boolean containsSort(JSONObject arguments) {
        JSONArray operations = arguments == null ? null : arguments.getJSONArray("ops");
        if (operations != null) for (Object operation : operations) {
            if (operation instanceof JSONObject && "sort_range".equals(((JSONObject) operation).getString("op"))) return true;
        }
        return false;
    }

    JSONArray files() {
        JSONArray result = new JSONArray();
        result.addAll(files.values());
        return result;
    }

    private JSONObject file(JSONObject target) {
        return files.computeIfAbsent(target, key -> {
            JSONObject entry = new JSONObject(true);
            entry.put("target", key);
            return entry;
        });
    }

    private static JSONObject target(JSONObject arguments) {
        if (arguments == null || arguments.getString("name") == null) return null;
        String name = arguments.getString("name"), lowerCase = name.toLowerCase(Locale.ROOT);
        if (!(lowerCase.endsWith(".docx") || lowerCase.endsWith(".pptx") || lowerCase.endsWith(".xlsx"))) return null;
        JSONObject target = new JSONObject(true);
        target.put("vid", arguments.getIntValue("vid"));
        target.put("path", AgentFocusSupport.normalizePath(arguments.getString("path")));
        target.put("name", name);
        return target;
    }
}
