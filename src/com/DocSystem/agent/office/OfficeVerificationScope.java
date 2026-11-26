package com.DocSystem.agent.office;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** Identifies character properties requested by acknowledged writes, independently of display text. */
final class OfficeVerificationScope {
    private static final String ALL = "*";
    private final JSONArray edits;
    private final Map<String, Set<String>> fields = new HashMap<>();

    OfficeVerificationScope(JSONObject observation, String format) {
        edits = observation.getJSONArray("roundEdits");
        if (edits == null) return;
        for (Object value : edits) {
            JSONObject edit = (JSONObject) value;
            JSONObject op = edit.getJSONObject("operation"), receipt = edit.getJSONObject("receipt");
            String kind = op.getString("op");
            switch (format) {
                case "docx":
                    if (kind.equals("set_text_format")) add(id(op, receipt, "paragraphId", "cellParagraphId", "paragraph"), op);
                    else if (kind.equals("set_style_format") || kind.equals("create_style")) add("style:" + op.getString("style"), op);
                    else if (kind.equals("set_page_layout")) {
                        add(id(op, receipt, "sectionId", "sectionId", "section"), op);
                        add("pageLayout", op);
                    }
                    break;
                case "pptx":
                    if (op.containsKey("shapeId") || receipt.containsKey("shapeId")) {
                        String shapeId = id(op, receipt, "shapeId", "shapeId", "shape");
                        add(shapeId, op);
                    } else if (kind.equals("set_master_text_style")) add(ALL, op);
                    else if (kind.equals("set_theme_colors")) fields.computeIfAbsent(ALL, key -> new HashSet<>()).add("color");
                    break;
                case "xlsx":
                    String range = op.getString("range");
                    if (range == null) range = op.getString("cell");
                    if (range == null) break;
                    String sheetId = id(op, receipt, "sheetId", "sheetId", "sheet");
                    JSONObject sheet = observation.getJSONObject("sheet");
                    if (!sheetId.equals(sheet.getString("id")) && !("sheet:" + sheet.getString("name")).equals(sheetId)) break;
                    org.apache.poi.ss.util.CellRangeAddress bounds = org.apache.poi.ss.util.CellRangeAddress.valueOf(range.replace("$", ""));
                    for (Object cell : observation.getJSONArray("cells")) {
                        String address = ((JSONObject) cell).getString("address");
                        org.apache.poi.ss.util.CellReference ref = new org.apache.poi.ss.util.CellReference(address);
                        if (bounds.isInRange(ref.getRow(), ref.getCol())) add(address, op);
                    }
                    break;
                default: throw new IllegalArgumentException(format);
            }
        }
    }

    private static String id(JSONObject op, JSONObject receipt, String resolved, String specified, String address) {
        String id = receipt.getString(resolved);
        if (id == null) id = op.getString(specified);
        return id != null ? id : address + ":" + op.getString(address);
    }

    private void add(String id, JSONObject operation) {
        fields.computeIfAbsent(id, key -> new HashSet<>()).addAll(operation.keySet());
    }

    boolean changed(String target, String address, String property) {
        return edits == null || contains(target, property) || contains(address, property) || contains(ALL, property);
    }

    boolean changedObject(String target, String address) {
        return edits == null || fields.containsKey(target) || fields.containsKey(address);
    }

    boolean changedAny(String target, String address, String... properties) {
        if (edits == null) return true;
        for (String property : properties) if (changed(target, address, property)) return true;
        return false;
    }

    private boolean contains(String target, String property) {
        Set<String> values = fields.get(target);
        return values != null && values.contains(property);
    }

    void describe(JSONObject result) {
        if (edits != null) result.put("changedPropertyScope", "ROUND_EDITS");
    }
}
