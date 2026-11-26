package com.DocSystem.agent.office;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Build the user-facing receipt from editor events, never from the model's answer. */
public final class OfficeChangeSummary {
    private OfficeChangeSummary() { }

    public static void copyChanges(JSONObject editor, JSONObject receipt) {
        if (editor == null) return;
        JSONArray source = editor.getJSONArray("changes");
        if (source == null) return;
        JSONArray changes = new JSONArray();
        for (Object value : source) {
            if (changes.size() == 100) break;
            JSONObject change = (JSONObject) value;
            JSONObject card = new JSONObject(true);
            for (String key : new String[]{"group", "label", "before", "after"}) {
                String text = change.getString(key);
                if (text != null) card.put(key, text.length() <= 560 ? text : text.substring(0, 560) + "…（已截断）");
            }
            if (change.get("anchor") instanceof JSONObject) card.put("anchor", change.getJSONObject("anchor"));
            changes.add(card);
        }
        receipt.put("changes", changes);
        receipt.put("changesTruncated", source.size() > changes.size() || editor.getBooleanValue("changesTruncated"));
    }

    public static JSONArray fromSteps(JSONArray steps) {
        JSONArray result = new JSONArray();
        if (steps == null) return result;
        for (int i = 0; i < steps.size(); i++) {
            JSONObject step = steps.getJSONObject(i);
            if (!"office_edit".equals(step.getString("name")) || "running".equals(step.getString("status"))
                    || "undone".equals(step.getString("status"))
                    || "not_executed".equals(step.getString("status"))) continue;
            JSONObject args = step.getJSONObject("arguments");
            if (args == null || args.get("vid") == null || !(args.get("name") instanceof String)) continue;
            JSONObject doc = new JSONObject(true);
            doc.put("vid", args.get("vid")); doc.put("path", args.getString("path")); doc.put("name", args.get("name"));
            JSONObject group = null;
            for (Object value : result) if (OfficeTaskScope.sameDocument(doc, ((JSONObject) value).getJSONObject("document"))) {
                group = (JSONObject) value; break;
            }
            if (group == null) {
                group = new JSONObject(true); group.put("document", doc);
                group.put("changes", new JSONArray()); group.put("unfinished", new JSONArray());
                result.add(group);
            }
            JSONObject receipt = step.getJSONObject("data");
            JSONArray changes = receipt == null ? null : receipt.getJSONArray("changes");
            JSONArray ops = args.getJSONArray("ops");
            JSONArray statuses = receipt == null ? null : receipt.getJSONArray("results");
            JSONArray entries = group.getJSONArray("changes");
            if (changes != null) {
                for (Object value : changes) {
                    JSONObject change = new JSONObject(new java.util.LinkedHashMap<>((JSONObject) value));
                    if (!change.containsKey("save")) change.put("save", "unconfirmed");
                    // Consolidate a repeated edit to the same location when the intermediate value is known.
                    int previous = -1;
                    for (int j = entries.size() - 1; j >= 0; j--) {
                        JSONObject candidate = entries.getJSONObject(j);
                        if (sameLocation(candidate, change)) { previous = j; break; }
                    }
                    if (previous >= 0 && Objects.equals(entries.getJSONObject(previous).get("after"), change.get("before"))) {
                        change.put("before", entries.getJSONObject(previous).get("before")); entries.set(previous, change);
                    } else if (entries.size() < 100) entries.add(change);
                    else group.put("truncated", true);
                }
            }
            if (receipt != null && receipt.getBooleanValue("changesTruncated")) group.put("truncated", true);
            if (receipt != null && receipt.getIntValue("applied") > 0 && changes == null) group.put("diffUnavailable", true);
            if ("success".equals(step.getString("status"))) continue;
            JSONArray unfinished = group.getJSONArray("unfinished");
            JSONObject resolution = step.getJSONObject("resolution");
            JSONArray checks = resolution == null ? null : resolution.getJSONArray("operations");
            for (int j = 0; ops != null && j < ops.size() && unfinished.size() < 50; j++) {
                if (!(ops.get(j) instanceof JSONObject)) continue;
                JSONObject operation = ops.getJSONObject(j);
                JSONObject actual = statuses != null && j < statuses.size() ? statuses.getJSONObject(j) : null;
                if (actual != null && "applied".equals(actual.getString("status"))) continue;
                if (checks != null && j < checks.size() && "SATISFIED".equals(checks.getJSONObject(j).getString("status"))) continue;
                JSONObject item = new JSONObject(true);
                item.put("op", operation.getString("op"));
                item.put("status", step.getBooleanValue("rejectedByUser") ? "skipped"
                        : actual == null ? "unknown" : actual.getString("status"));
                if (receipt != null && "NONE_VALIDATION_REJECTION".equals(receipt.getString("sideEffect"))) item.put("status", "failed");
                if (receipt != null && "NONE_BUSINESS_DECISION_BLOCK".equals(receipt.getString("sideEffect"))) item.put("status", "skipped");
                item.put("code", actual != null && actual.getString("code") != null ? actual.get("code") : receipt == null ? null : receipt.get("code"));
                item.put("location", failedLocation(operation));
                if (!unfinished.contains(item)) unfinished.add(item);
            }
            if (unfinished.size() == 50) group.put("truncated", true);
        }
        return result;
    }

    private static String failedLocation(JSONObject op) {
        String address = op.getString("range") == null ? op.getString("cell") : op.getString("range");
        if (address == null) address = op.getString("address");
        if (address != null) return (op.getString("sheet") == null ? "" : op.getString("sheet") + " · ") + address;
        if (op.get("table") instanceof Number) return "正文 · 第 " + (op.getIntValue("table") + 1) + " 个内容块的表格";
        if (op.get("paragraph") instanceof Number && op.get("shapeId") == null)
            return "正文 · 第 " + (op.getIntValue("paragraph") + 1) + " 个内容块";
        if (op.get("slide") instanceof Number) return "第 " + (op.getIntValue("slide") + 1) + " 页";
        return "";
    }

    private static boolean sameLocation(JSONObject a, JSONObject b) {
        if (!Objects.equals(a.get("group"), b.get("group")) || !Objects.equals(a.get("label"), b.get("label"))) return false;
        JSONObject x = a.getJSONObject("anchor"), y = b.getJSONObject("anchor");
        if (x == null || y == null) return false;
        if (x.get("ranges") != null) return Objects.equals(x.get("sheetName"), y.get("sheetName")) && Objects.equals(x.get("ranges"), y.get("ranges"));
        return x.equals(y);
    }

    /** Stamp only actual postconditions proved by this saved version of the document. */
    public static void recordVerification(JSONArray steps, JSONObject saved) {
        if (!"office_verify".equals(saved.getString("name")) || !"success".equals(saved.getString("status"))) return;
        JSONObject verify = saved.getJSONObject("verification"), receipt = saved.getJSONObject("data"), doc = saved.getJSONObject("arguments");
        String evidenceId = saved.getString("id");
        if (verify == null || receipt == null || doc == null || evidenceId == null
                || !"VERIFIED".equals(verify.getString("status")) || !receipt.getBooleanValue("saveAcknowledged")) return;
        boolean repository = "REPOSITORY_FILE".equals(receipt.getString("source")) && receipt.getBooleanValue("repositoryUpdated");
        if (!repository && !"COLLABORATIVE_SNAPSHOT".equals(receipt.getString("source"))) return;
        boolean spreadsheet = doc.getString("name").toLowerCase(java.util.Locale.ROOT).endsWith(".xlsx");
        for (int i = 0; i < steps.size() - 1; i++) {
            JSONObject step = steps.getJSONObject(i);
            if (!"office_edit".equals(step.getString("name")) || "undone".equals(step.getString("status"))
                    || !OfficeTaskScope.sameDocument(doc, step.getJSONObject("arguments"))
                    || !(step.get("data") instanceof JSONObject)) continue;
            JSONObject data = step.getJSONObject("data"), resolution = step.getJSONObject("resolution");
            if (resolution == null || !evidenceId.equals(resolution.getString("evidenceStep"))) continue;
            JSONArray changes = data.getJSONArray("changes"), checks = resolution.getJSONArray("operations");
            if (changes == null || checks == null || checks.isEmpty()) continue;
            // A later edit may supersede an earlier desired value. Only stamp the comparison
            // if this verification proves the original write, not a substituted postcondition.
            JSONArray ops = step.getJSONObject("arguments").getJSONArray("ops");
            boolean proved = ops != null && ops.size() == checks.size();
            for (int j = 0; proved && j < checks.size(); j++) {
                JSONObject check = checks.getJSONObject(j), original = ops.getJSONObject(j), desired = check.getJSONObject("postcondition");
                proved = "SATISFIED".equals(check.getString("status")) && evidenceId.equals(check.getString("evidenceStep"))
                        && !check.getBooleanValue("historical") && desired != null
                        && original.entrySet().stream().allMatch(field -> Objects.equals(field.getValue(), desired.get(field.getKey())))
                        && java.util.Arrays.asList("cellOverrides", "paragraphOverrides").stream().noneMatch(key ->
                            desired.get(key) instanceof JSONObject && !desired.getJSONObject(key).isEmpty());
            }
            if (!proved) continue;
            for (Object value : changes) {
                JSONObject change = (JSONObject) value;
                if (spreadsheet && !coversSheet(verify, change)) continue;
                if (repository || !"repository".equals(change.get("save"))) change.put("save", repository ? "repository" : "snapshot");
            }
        }
    }

    private static boolean coversSheet(JSONObject verified, JSONObject change) {
        JSONObject anchor = change.getJSONObject("anchor");
        JSONArray regions = anchor == null ? null : anchor.getJSONArray("ranges");
        if (regions == null || regions.isEmpty() || !Objects.equals(verified.get("sheet"), anchor.get("sheetName"))) return false;
        int[] box = bounds(verified.getString("range"));
        if (box == null) return false;
        for (Object value : regions) {
            int[] part = bounds(String.valueOf(value));
            if (part == null || box[0] > part[0] || box[1] > part[1] || box[2] < part[2] || box[3] < part[3]) return false;
        }
        return true;
    }

    private static int[] bounds(String value) {
        if (value == null) return null;
        String[] endpoints = value.replace("$", "").split(":", -1);
        if (endpoints.length > 2) return null;
        List<Integer> coordinates = new ArrayList<>(4);
        for (String address : new String[]{endpoints[0], endpoints[endpoints.length - 1]}) {
            java.util.regex.Matcher matcher = java.util.regex.Pattern.compile("([A-Z]{1,3})([1-9][0-9]{0,6})").matcher(address);
            if (!matcher.matches()) return null;
            int col = 0;
            for (char ch : matcher.group(1).toCharArray()) col = col * 26 + ch - 'A' + 1;
            coordinates.add(Integer.parseInt(matcher.group(2))); coordinates.add(col);
        }
        return coordinates.stream().mapToInt(Integer::intValue).toArray();
    }
}
