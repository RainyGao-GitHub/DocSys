package com.DocSystem.agent.decision;

import com.DocSystem.agent.focus.AgentFocusSupport;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.util.Locale;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Maps declared dependencies and the existing Office operation selectors to the same coordinates. */
final class DecisionTargets {
    private static final Pattern A1 = Pattern.compile("([A-Z]{1,3})([1-9][0-9]{0,6})(?::([A-Z]{1,3})([1-9][0-9]{0,6}))?");

    private DecisionTargets() { }

    static JSONObject locator(JSONObject input) {
        if (input == null || positiveInt(input.get("vid"), 1) == null || !(input.get("path") instanceof String)
                || !(input.get("name") instanceof String)) return null;
        String path = AgentFocusSupport.normalizePath(input.getString("path"));
        String name = input.getString("name");
        if (name.trim().isEmpty() || name.indexOf('/') >= 0 || name.indexOf('\\') >= 0
                || ".".equals(name) || "..".equals(name) || path.indexOf('\\') >= 0 || ("/" + path).contains("/../")) return null;
        JSONObject result = new JSONObject(true);
        result.put("vid", input.getIntValue("vid"));
        result.put("path", path);
        result.put("name", name);
        return result;
    }

    static JSONObject observedTarget(JSONObject raw, JSONObject live) {
        JSONObject target = locator(raw);
        if (target == null || !(raw.get("kind") instanceof String)) return null;
        String kind = raw.getString("kind"), name = target.getString("name").toLowerCase(Locale.ROOT);
        target.put("kind", kind);
        if ("document".equals(kind)) return target;
        if (live == null) return null;
        if (name.endsWith(".docx") && ("paragraph".equals(kind) || "table_cell".equals(kind))) {
            String field = "paragraph".equals(kind) ? "paragraph" : "table";
            Integer index = positiveInt(raw.get(field), 0);
            JSONObject element = find(live.getJSONArray("elements"), "index", index);
            if (element == null || !field.equals(element.getString("type")) || element.get("id") == null) return null;
            target.put(field, index);
            target.put("elementId", element.getString("id"));
            if ("table_cell".equals(kind)) {
                Integer row = positiveInt(raw.get("row"), 0), col = positiveInt(raw.get("col"), 0);
                JSONArray rows = element.getJSONArray("rows");
                if (row == null || col == null || rows == null || row >= rows.size()
                        || !(rows.get(row) instanceof JSONArray) || col >= rows.getJSONArray(row).size()) return null;
                target.put("row", row);
                target.put("col", col);
            }
            return target;
        }
        if (name.endsWith(".xlsx") && "range".equals(kind)) {
            JSONObject sheet = live.getJSONObject("sheet");
            int[] region = range(raw.getString("range"));
            int[] observed = range(live.getString("range"));
            if (sheet == null || !Objects.equals(raw.get("sheetId"), sheet.get("id")) || region == null
                    || observed == null || !contains(observed, region)) return null;
            target.put("sheetId", sheet.getString("id"));
            target.put("sheet", sheet.getString("name"));
            target.put("range", raw.getString("range").toUpperCase(Locale.ROOT));
            return target;
        }
        if (name.endsWith(".pptx") && "shape".equals(kind)) {
            JSONObject slide = find(live.getJSONArray("slides"), "id", raw.get("slideId"));
            if (slide == null || find(slide.getJSONArray("shapes"), "id", raw.get("shapeId")) == null) return null;
            target.put("slideId", slide.getString("id"));
            target.put("shapeId", raw.getString("shapeId"));
            return target;
        }
        return null;
    }

    static boolean overlaps(JSONObject target, String tool, JSONObject args, JSONObject live) {
        JSONObject file = locator(args);
        if ("office_edit".equals(tool)) {
            if (!sameFile(target, file)) return false;
            if ("document".equals(target.getString("kind"))) return true;
            if (!(args.get("ops") instanceof JSONArray)) return false;
            for (Object value : args.getJSONArray("ops")) {
                if (value instanceof JSONObject && overlapsOp(target, (JSONObject) value, live)) return true;
            }
            return false;
        }
        switch (tool) {
            case "write_office": case "write_file": case "restore_doc_version":
                return sameFile(target, file);
            case "delete_doc": case "rename_doc":
                return sameFileOrAncestor(target, file);
            case "move_doc": case "copy_doc":
                JSONObject source = fromPrefixed(args, "src", args.getString("srcName"));
                JSONObject destination = fromPrefixed(args, "dst", args.getString("dstName") == null
                        || args.getString("dstName").isEmpty() ? args.getString("srcName") : args.getString("dstName"));
                return ("move_doc".equals(tool) && sameFileOrAncestor(target, source)) || sameFile(target, destination);
            default:
                return false;
        }
    }

    private static JSONObject fromPrefixed(JSONObject args, String prefix, String name) {
        JSONObject file = new JSONObject();
        file.put("vid", args.get("vid"));
        file.put("path", args.get(prefix + "Path"));
        file.put("name", name);
        return locator(file);
    }

    private static boolean sameFile(JSONObject target, JSONObject file) {
        return file != null && target.get("vid").equals(file.get("vid"))
                && target.get("path").equals(file.get("path")) && target.get("name").equals(file.get("name"));
    }

    private static boolean sameFileOrAncestor(JSONObject target, JSONObject file) {
        return sameFile(target, file) || (file != null && target.get("vid").equals(file.get("vid"))
                && target.getString("path").startsWith(file.getString("path") + file.getString("name") + "/"));
    }

    private static boolean overlapsOp(JSONObject target, JSONObject op, JSONObject live) {
        String operation = op.getString("op");
        if (operation == null) return false;
        switch (target.getString("kind")) {
            case "paragraph": case "table_cell":
                return overlapsWord(target, op, operation, live);
            case "range":
                return overlapsSheet(target, op, operation, live);
            case "shape":
                return target.get("shapeId").equals(op.get("shapeId"))
                        || (("delete_slide".equals(operation) || "duplicate_slide".equals(operation))
                            && target.get("slideId").equals(op.get("slideId")));
            default:
                return false;
        }
    }

    private static boolean overlapsWord(JSONObject target, JSONObject op, String operation, JSONObject live) {
        boolean cell = "table_cell".equals(target.getString("kind"));
        JSONObject element = live == null ? null : find(live.getJSONArray("elements"), "id", target.get("elementId"));
        int index = element == null ? target.getIntValue(cell ? "table" : "paragraph") : element.getIntValue("index");
        Integer paragraph = positiveInt(op.get("paragraph"), 0);
        if (paragraph != null) {
            if ("insert_paragraph".equals(operation) || "insert_table".equals(operation)
                    || "delete_paragraph".equals(operation) || "insert_page_break".equals(operation)) return paragraph <= index;
            return !cell && paragraph == index;
        }
        Integer table = positiveInt(op.get("table"), 0);
        if (table == null) return false;
        if ("delete_table".equals(operation)) return table <= index;
        if (!cell || table != index) return false;
        if ("set_table_cell_text".equals(operation)) {
            return Objects.equals(target.get("row"), op.get("row")) && Objects.equals(target.get("col"), op.get("col"));
        }
        if ("insert_table_row".equals(operation) || "delete_table_row".equals(operation)) {
            return op.get("row") instanceof Number && op.getIntValue("row") <= target.getIntValue("row");
        }
        if ("insert_table_column".equals(operation) || "delete_table_column".equals(operation)) {
            return op.get("col") instanceof Number && op.getIntValue("col") <= target.getIntValue("col");
        }
        return false;
    }

    private static boolean overlapsSheet(JSONObject target, JSONObject op, String operation, JSONObject live) {
        JSONObject current = live == null ? null : find(live.getJSONArray("sheets"), "name", target.get("sheet"));
        Object id = current == null ? target.get("sheetId") : current.get("id");
        if (!Objects.equals(id, op.get("sheetId")) && !Objects.equals(target.get("sheet"), op.get("sheet"))) return false;
        int[] blocked = range(target.getString("range"));
        if ("delete_rows".equals(operation) || "insert_rows".equals(operation)) return op.get("row") instanceof Number && op.getIntValue("row") <= blocked[3];
        if ("insert_columns".equals(operation) || "delete_columns".equals(operation)) return op.get("column") instanceof Number && op.getIntValue("column") <= blocked[2];
        if ("sort_range".equals(operation) || "rename_sheet".equals(operation)) return "rename_sheet".equals(operation) || overlapsRange(blocked, op.getString("range"));
        return overlapsRange(blocked, op.getString(op.containsKey("cell") ? "cell" : "range"));
    }

    private static boolean overlapsRange(int[] blocked, String address) {
        int[] changed = range(address);
        return changed != null && blocked[0] <= changed[2] && blocked[2] >= changed[0]
                && blocked[1] <= changed[3] && blocked[3] >= changed[1];
    }

    private static JSONObject find(JSONArray items, String key, Object value) {
        if (items == null || value == null) return null;
        for (Object item : items) {
            if (item instanceof JSONObject && value.toString().equals(((JSONObject) item).getString(key))) return (JSONObject) item;
        }
        return null;
    }

    private static Integer positiveInt(Object value, int min) {
        if (!(value instanceof Number)) return null;
        Number n = (Number) value;
        int i = n.intValue();
        return i >= min && n.doubleValue() == i ? i : null;
    }

    private static int[] range(String value) {
        if (value == null) return null;
        Matcher m = A1.matcher(value.toUpperCase(Locale.ROOT));
        if (!m.matches()) return null;
        int left = column(m.group(1)), top = Integer.parseInt(m.group(2));
        int right = m.group(3) == null ? left : column(m.group(3));
        int bottom = m.group(4) == null ? top : Integer.parseInt(m.group(4));
        if (left > right || right > 16384 || top > bottom || bottom > 1048576) return null;
        return new int[] {left, top, right, bottom};
    }

    private static int column(String letters) {
        int result = 0;
        for (int i = 0; i < letters.length(); i++) result = result * 26 + letters.charAt(i) - 'A' + 1;
        return result;
    }

    private static boolean contains(int[] outer, int[] inner) {
        return outer[0] <= inner[0] && outer[1] <= inner[1] && outer[2] >= inner[2] && outer[3] >= inner[3];
    }
}
