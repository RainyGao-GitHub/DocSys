package com.DocSystem.agent.office;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.io.ByteArrayInputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.apache.poi.xwpf.model.XWPFHeaderFooterPolicy;
import org.apache.poi.xwpf.usermodel.*;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

/** Compares live DOCX observations with an independent POI parse, without rendering. */
public final class DocumentSnapshotVerifier {
    private static final String W = "http://schemas.openxmlformats.org/wordprocessingml/2006/main";
    private static final String W14 = "http://schemas.microsoft.com/office/word/2010/wordml";
    private static final String MC = "http://schemas.openxmlformats.org/markup-compatibility/2006";
    private static final String PIC = "http://schemas.openxmlformats.org/drawingml/2006/picture";
    private static final String A = "http://schemas.openxmlformats.org/drawingml/2006/main";
    private static final String R = "http://schemas.openxmlformats.org/officeDocument/2006/relationships";
    private static final String WP = "http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing";
    private DocumentSnapshotVerifier() { }

    public static JSONObject verify(JSONObject document, byte[] bytes) throws Exception {
        if (document == null || !(document.get("elements") instanceof JSONArray))
            throw new IllegalArgumentException("A live document body observation is required");
        JSONArray failures = new JSONArray(), unverified = new JSONArray();
        OfficeVerificationScope scope = new OfficeVerificationScope(document, "docx");
        int checked = 0;
        try (XWPFDocument doc = new XWPFDocument(new ByteArrayInputStream(bytes))) {
            JSONArray elements = document.getJSONArray("elements");
            List<IBodyElement> body = doc.getBodyElements();
            if (elements.size() != body.size()) failures.add("正文元素数量与实时状态不一致");
            if (elements.isEmpty()) unverified.add("没有可核验的正文元素");
            Element theme = theme(doc);
            Element styles = doc.getStyles() == null ? null : root(doc.getStyle().getDomNode());
            java.util.Map<String, String> listIds = new java.util.HashMap<>();
            java.util.Map<String, String> savedListIds = new java.util.HashMap<>();
            for (int i = 0; i < Math.min(elements.size(), body.size()); i++) {
                JSONObject observed = elements.getJSONObject(i);
                String label = "正文元素 " + i;
                if (observed.containsKey("index") && observed.getIntValue("index") != i)
                    failures.add(label + " 的索引不一致");
                if (observed.getBooleanValue("unsupported")) { unverified.add(label + " 的类型未覆盖"); continue; }
                IBodyElement actual = body.get(i);
                if ("paragraph".equals(observed.getString("type")) && actual instanceof XWPFParagraph) {
                    paragraph(observed, (XWPFParagraph) actual, styles, "OnlyOffice 7.0.1 build 37".equals(document.getString("formatAdapter")), label, failures, unverified, listIds, savedListIds, theme, java.util.Collections.emptyList(), scope); checked++;
                } else if ("table".equals(observed.getString("type")) && actual instanceof XWPFTable) {
                    table(observed, (XWPFTable) actual, styles, "OnlyOffice 7.0.1 build 37".equals(document.getString("formatAdapter")), label, failures, unverified, listIds, savedListIds, theme, scope); checked++;
                } else failures.add(label + " 类型与实时状态不一致");
            }
            verifyStyles(document.getJSONArray("styleDefinitions"), styles, failures);
            verifyControls(document.getJSONArray("contentControls"), root(doc.getDocument().getBody().getDomNode()), failures, unverified);
            pages(document, doc, body, failures, unverified, scope);
            JSONArray sections = document.getJSONArray("sections");
            if (sections == null || sections.isEmpty() || !sections.getJSONObject(0).containsKey("headerVariants")) {
                XWPFHeaderFooterPolicy policy = doc.getHeaderFooterPolicy();
                for (String key : new String[]{"header", "footer"}) {
                    if (!document.containsKey(key)) { unverified.add("缺少默认" + key + "观察"); continue; }
                    XWPFHeaderFooter part = policy == null ? null : "header".equals(key) ? policy.getDefaultHeader() : policy.getDefaultFooter();
                    String actual = part == null ? "" : paragraphsText(part.getBodyElements(), key, unverified);
                    equal(document.getString(key), actual.replaceAll("^\\n+|\\n+$", ""), key + "文字", failures);
                }
            }
            images(document.getJSONArray("images"), body, failures, unverified);
            references(document, doc, failures, unverified);
            JSONObject tracking = document.getJSONObject("trackChanges");
            Element track = null, parity = null;
            for (org.apache.poi.ooxml.POIXMLDocumentPart part : doc.getRelations()) {
                if (!(part instanceof XWPFSettings)) continue;
                try (java.io.InputStream input = part.getPackagePart().getInputStream()) {
                    Element settings = root(org.apache.xmlbeans.XmlObject.Factory.parse(input).getDomNode());
                    track = child(settings, W, "trackRevisions");
                    parity = child(settings, W, "evenAndOddHeaders");
                }
            }
            if (tracking != null && !Objects.equals(tracking.get("enabled"), track != null && on(track)))
                failures.add("修订开关与实时状态不一致");
            if (document.containsKey("evenAndOddHeaders") && document.getBooleanValue("evenAndOddHeaders") != (parity != null && on(parity)))
                failures.add("奇偶页设置与实时状态不一致");
            JSONObject result = new JSONObject(true);
            result.put("status", !failures.isEmpty() ? "MISMATCH" : unverified.isEmpty() ? "VERIFIED" : "INCOMPLETE");
            result.put("scope", "DOCX_SNAPSHOT_OBSERVED_BODY_FORMAT_PAGE_AND_IMAGES");
            scope.describe(result);
            result.put("checkedElements", checked); result.put("failures", failures); result.put("unverified", unverified);
            result.put("formatScope", "OBSERVED_RUN_AND_PARAGRAPH_PROPERTIES");
            result.put("tableScope", "OBSERVED_CELL_PARAGRAPHS_AND_CHARACTER_FORMAT_STYLE_LOOK_GRID_DIRECT_ROW_HEIGHT_RGB_CELL_SHADING_NOT_BORDERS_OR_TABLE_BACKGROUND");
            result.put("pageScope", "SECTION_LAYOUT_AND_HEADER_FOOTER_TEXT_BOLD_AND_PAGE_FIELDS");
            result.put("imageScope", "OBSERVED_BODY_IMAGE_CONTENT_SHA256_EXTENT_AND_LAYOUT");
            result.put("excludedProperties", new JSONArray(java.util.Arrays.asList(
                    "单元格边框、表格整体背景、主题色及网纹底纹",
                    "水印、文本框、动态域更新及未观察的页眉页脚格式",
                    "修订明细及批注线程的完整性",
                    "实际渲染效果和外部 Word/WPS 的显示一致性")));
            result.put("visualReview", "NOT_PERFORMED");
            return result;
        }
    }

    private static void verifyStyles(JSONArray definitions, Element styles, JSONArray failures) {
        if (definitions == null) return;
        java.util.Map<String, Element> savedByName = new java.util.HashMap<>();
        java.util.Map<String, String> names = new java.util.HashMap<>();
        for (Element style : children(styles, W, "style")) {
            String name = val(child(style, W, "name"));
            if (name != null) savedByName.put(name.toLowerCase(java.util.Locale.ROOT), style);
            names.put(attr(style, W, "styleId"), name);
        }
        for (Object value : definitions) {
            JSONObject observed = (JSONObject) value;
            String name = observed.getString("name"), label = "样式 " + name;
            Element style = savedByName.get(name.toLowerCase(java.util.Locale.ROOT));
            if (style == null) {
                if (observed.getBooleanValue("authored")) failures.add(label + " 在快照中缺失");
                continue;
            }
            Element pr = child(style, W, "pPr");
            compareDecoration(observed, pr, label, failures);
            JSONObject actual = new JSONObject();
            paragraphProperties(actual, pr);
            if (actual.containsKey("line")) actual.putIfAbsent("lineRule", "auto");
            if (child(pr, W, "outlineLvl") != null) actual.put("outlineLevel", number(val(child(pr, W, "outlineLvl"))));
            actual.put("basedOn", names.get(val(child(style, W, "basedOn"))));
            actual.put("nextStyle", names.get(val(child(style, W, "next"))));
            if ("character".equals(attr(style, W, "type"))) actual.put("type", "run");
            else actual.put("type", attr(style, W, "type"));
            compareRequired(observed, actual, label, failures, "type", "basedOn", "nextStyle", "alignment", "left", "right", "firstLine",
                    "before", "after", "line", "lineRule", "keepNext", "keepLines", "pageBreakBefore", "outlineLevel");
        }
    }

    private static void compareRequired(JSONObject observed, JSONObject actual, String label, JSONArray failures, String... fields) {
        for (String key : fields) {
            if (observed.get(key) == null) continue;
            if (observed.get(key) instanceof Number && actual.get(key) instanceof Number) {
                if (Math.abs(observed.getDoubleValue(key) - actual.getDoubleValue(key)) <= 1) continue;
            } else if (observed.getString(key).equalsIgnoreCase(actual.getString(key))) continue;
            failures.add(label + " 的 " + key + " 与实时状态不一致");
        }
    }

    private static void verifyControls(JSONArray controls, Element body, JSONArray failures, JSONArray unverified) {
        if (controls == null) return;
        List<Element> saved = new ArrayList<>();
        collectControls(body, saved);
        for (Object value : controls) {
            JSONObject observed = (JSONObject) value;
            if (!observed.getBooleanValue("body")) { unverified.add("正文之外的内容控件未覆盖"); continue; }
            if (saved.isEmpty()) { failures.add("快照缺少内容控件"); return; }
            Element control = saved.remove(0), pr = child(control, W, "sdtPr");
            String label = "内容控件 " + observed.getString("title");
            Element date = child(pr, W, "date"), checkbox = child(pr, W14, "checkbox");
            Element combo = child(pr, W, "comboBox"), drop = child(pr, W, "dropDownList");
            String type = checkbox != null ? "checkbox" : date != null ? "date" : combo != null ? "comboBox" : drop != null ? "dropDown"
                    : child(pr, W, "text") != null ? "plainText" : "richText";
            if (!"unsupported".equals(observed.getString("type")) && !type.equals(observed.getString("type"))) failures.add(label + " 类型不一致");
            String lock = val(child(pr, W, "lock"));
            String lockName = "sdtContentLocked".equals(lock) ? "bothLocked" : "sdtLocked".equals(lock) ? "controlLocked" : "contentLocked".equals(lock) ? lock : "unlocked";
            equal(observed.getString("lock"), lockName, label + "锁定", failures);
            for (String[] field : new String[][]{{"title","alias"},{"tag","tag"}}) {
                String savedValue = val(child(pr, W, field[1]));
                equal(observed.getString(field[0]), savedValue == null ? "" : savedValue, label + field[0], failures);
            }
            boolean placeholder = child(pr, W, "showingPlcHdr") != null && on(child(pr, W, "showingPlcHdr"));
            if (placeholder != observed.getBooleanValue("showingPlaceholder")) failures.add(label + " 占位状态不一致");
            if (date != null) {
                equal(observed.getString("dateFormat"), val(child(date, W, "dateFormat")), label + "日期格式", failures);
                if (!placeholder) equal(observed.getString("value"), attr(date, W, "fullDate"), label + "日期", failures);
            }
            if (checkbox != null) {
                String checked = attr(child(checkbox, W14, "checked"), W14, "val");
                if (observed.getBooleanValue("value") != java.util.Arrays.asList("1", "true", "on").contains(checked)) failures.add(label + " 勾选状态不一致");
            }
            if (combo != null || drop != null) {
                JSONArray items = new JSONArray();
                for (Element item : children(combo != null ? combo : drop, W, "listItem")) {
                    JSONObject entry = new JSONObject();
                    entry.put("text", attr(item, W, "displayText")); entry.put("value", attr(item, W, "value")); items.add(entry);
                }
                if (!items.equals(observed.getJSONArray("items"))) failures.add(label + " 选项不一致");
            }
            equal(observed.getString("display"), inlineText(child(control, W, "sdtContent")), label + "显示内容", failures);
        }
        if (!saved.isEmpty()) failures.add("快照存在未观察到的内容控件");
    }

    private static void collectControls(Element container, List<Element> controls) {
        if (container == null) return;
        if (W.equals(container.getNamespaceURI()) && "sdt".equals(container.getLocalName())) {
            if (child(child(child(container, W, "sdtPr"), W, "docPartObj"), W, "docPartGallery") == null) controls.add(container);
        }
        for (Node node = container.getFirstChild(); node != null; node = node.getNextSibling())
            if (node instanceof Element) collectControls((Element) node, controls);
    }

    private static String inlineText(Element container) {
        StringBuilder text = new StringBuilder();
        if (container == null) return "";
        for (Node node = container.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (!(node instanceof Element) || !W.equals(node.getNamespaceURI())) continue;
            switch (node.getLocalName()) {
                case "t": text.append(xmlText((Element) node)); break;
                case "tab": text.append('\t'); break;
                case "br": case "cr": text.append('\n'); break;
                case "r": case "hyperlink": case "sdt": case "sdtContent": case "p": case "smartTag": case "ins": case "del":
                    text.append(inlineText((Element) node)); break;
                default: break;
            }
        }
        return text.toString();
    }

    private static void paragraph(JSONObject observed, XWPFParagraph p, Element styles, boolean pinnedDefaults, String label,
            JSONArray failures, JSONArray unverified, java.util.Map<String, String> listIds, java.util.Map<String, String> savedListIds, Element theme, List<Element> tableStyles, OfficeVerificationScope scope) {
        boolean verifyColor = scope.changed(observed.getString("id"), "paragraph:" + observed.getString("index"), "color")
                || scope.changed("style:" + observed.getString("style"), null, "color");
        String text = paragraphText(p);
        equal(observed.getString("text"), text, label + "文字", failures);
        Element pr = child(root(p.getCTP().getDomNode()), W, "pPr");
        List<Element> paragraphStyles = styleChain(styles, p.getStyleID(), "paragraph", label, unverified);
        List<Element> styleChain = new ArrayList<>(tableStyles); styleChain.addAll(paragraphStyles);
        JSONObject props = new JSONObject();
        props.put("alignment", "left"); props.put("left", 0); props.put("right", 0); props.put("firstLine", 0);
        props.put("before", 0); props.put("after", 0); props.put("line", 240); props.put("lineRule", "auto");
        props.put("keepNext", false); props.put("keepLines", false); props.put("pageBreakBefore", false);
        Element defaults = child(styles, W, "docDefaults");
        paragraphProperties(props, child(child(defaults, W, "pPrDefault"), W, "pPr"));
        for (Element style : styleChain) paragraphProperties(props, child(style, W, "pPr"));
        JSONObject list = observed.getJSONObject("list");
        Element level = null;
        String numIdValue = null, levelValue = null;
        List<Element> paragraphSources = new ArrayList<>();
        paragraphSources.add(child(child(defaults, W, "pPrDefault"), W, "pPr"));
        for (Element style : styleChain) paragraphSources.add(child(style, W, "pPr"));
        paragraphSources.add(pr);
        for (Element source : paragraphSources) {
            Element numPr = child(source, W, "numPr");
            if (val(child(numPr, W, "numId")) != null) numIdValue = val(child(numPr, W, "numId"));
            if (val(child(numPr, W, "ilvl")) != null) levelValue = val(child(numPr, W, "ilvl"));
        }
        java.math.BigInteger numId = numIdValue == null || "0".equals(numIdValue) ? null : new java.math.BigInteger(numIdValue);
        int levelIndex = levelValue == null ? 0 : Integer.parseInt(levelValue);
        String startOverride = null;
        XWPFNumbering numbering = p.getDocument().getNumbering();
        if (numId != null && numbering != null && numbering.getNum(numId) != null) {
            XWPFAbstractNum definition = numbering.getAbstractNum(numbering.getAbstractNumID(numId));
            if (definition != null) for (Element candidate : children(root(definition.getCTAbstractNum().getDomNode()), W, "lvl"))
                if (Integer.toString(levelIndex).equals(attr(candidate, W, "ilvl"))) level = candidate;
            for (Element override : children(root(numbering.getNum(numId).getCTNum().getDomNode()), W, "lvlOverride")) {
                if (!Integer.toString(levelIndex).equals(attr(override, W, "ilvl"))) continue;
                if (child(override, W, "lvl") != null) level = child(override, W, "lvl");
                startOverride = val(child(override, W, "startOverride"));
            }
            paragraphProperties(props, child(level, W, "pPr"));
        }
        paragraphProperties(props, pr);
        compare(observed, props, new String[]{"alignment", "left", "right", "firstLine", "before", "after", "line", "lineRule",
                "keepNext", "keepLines", "pageBreakBefore"}, label, failures, unverified, 1.0);
        compareDecoration(observed, pr, label, failures);
        Element selected = paragraphStyles.isEmpty() ? null : paragraphStyles.get(paragraphStyles.size() - 1);
        String styleName = val(child(selected, W, "name"));
        if (observed.get("style") != null) {
            if (styleName == null && !(p.getStyleID() == null && paragraphStyles.isEmpty() && observed.getBooleanValue("implicitDefault")))
                unverified.add(label + " 的样式名称无法解析");
            else if (styleName != null) equal(observed.getString("style"), styleName, label + "样式", failures);
        }
        if (observed.get("heading") != null && styleName != null) {
            int heading = styleName.matches("Heading [1-9]") ? Integer.parseInt(styleName.substring(8)) : 0;
            if (observed.getIntValue("heading") != heading) failures.add(label + "标题级别不一致");
        }
        if (list != null || numId != null) {
            if (observed.containsKey("list") && (list == null) != (numId == null))
                failures.add(label + " 的编号启用状态与实时观察不一致");
            else if (list == null || level == null || list.getString("format") == null || "unsupported".equals(list.getString("format")))
                unverified.add(label + " 的编号定义未完整覆盖");
            else {
                String observedId = list.getString("id");
                if (observedId == null) unverified.add(label + " 缺少编号列表关联观察");
                else {
                    String actualId = numId.toString();
                    String priorSaved = listIds.putIfAbsent(observedId, actualId);
                    String priorObserved = savedListIds.putIfAbsent(actualId, observedId);
                    if (priorSaved != null && !priorSaved.equals(actualId) || priorObserved != null && !priorObserved.equals(observedId))
                        failures.add(label + " 的编号列表关联与实时状态不一致");
                }
                JSONObject savedList = new JSONObject(); savedList.put("level", levelIndex);
                savedList.put("format", val(child(level, W, "numFmt"))); savedList.put("text", val(child(level, W, "lvlText")));
                String start = val(child(level, W, "start"));
                savedList.put("start", startOverride != null ? number(startOverride) : start == null ? 1 : number(start));
                String suffix = val(child(level, W, "suff")); savedList.put("suffix", suffix == null ? "tab" : suffix);
                compare(list, savedList, new String[]{"level", "format", "text", "start", "suffix"}, label + "编号", failures, unverified, 0);
            }
        }
        JSONArray runs = observed.getJSONArray("runs");
        if (runs == null) { unverified.add(label + " 缺少字符格式观察"); return; }
        StringBuilder expectedText = new StringBuilder();
        for (Object entry : runs) {
            JSONObject run = (JSONObject) entry;
            if (run.getString("text") == null) { failures.add(label + "字符观察缺少文字"); continue; }
            int start = expectedText.length(); expectedText.append(normalized(run.getString("text")));
            if ((run.containsKey("start") && run.getIntValue("start") != start)
                    || (run.containsKey("end") && run.getIntValue("end") != expectedText.length()))
                failures.add(label + "字符观察偏移不一致");
        }
        if (!expectedText.toString().equals(normalized(text))) {
            unverified.add(label + " 的 run 文字未完整覆盖段落，无法比较字符位置格式"); return;
        }
        int offset = 0;
        JSONArray hyperlinks = new JSONArray();
        org.openxmlformats.schemas.wordprocessingml.x2006.main.CTHyperlink previousLink = null;
        for (XWPFRun actual : p.getRuns()) {
            String value = normalized(runText(actual));
            int end = offset + value.length(), expectedOffset = 0;
            if (actual instanceof XWPFHyperlinkRun) {
                XWPFHyperlinkRun link = (XWPFHyperlinkRun) actual;
                if (previousLink == link.getCTHyperlink()) hyperlinks.getJSONObject(hyperlinks.size() - 1).put("end",end);
                else {
                    JSONObject current = new JSONObject(true);
                    current.put("start",offset);current.put("end",end);
                    XWPFHyperlink resolved = link.getHyperlink(p.getDocument());
                    current.put("target",resolved == null ? "" : resolved.getURL());
                    current.put("anchor",link.getAnchor() == null ? "" : link.getAnchor());
                    if (link.getHyperlinkId() != null && resolved == null) unverified.add(label + " 的超链接关系无法解析");
                    hyperlinks.add(current);
                }
                previousLink = link.getCTHyperlink();
            } else previousLink = null;
            JSONObject format = runFormat(actual, styles, styleChain, pinnedDefaults, false, label, unverified, theme);
            for (Object entry : runs) {
                JSONObject run = (JSONObject) entry;
                int expectedEnd = expectedOffset + normalized(run.getString("text")).length();
                if (expectedEnd > offset && expectedOffset < end) {
                    compareRun(run.getJSONObject("format"), format, label + "字符 " + expectedOffset, failures, unverified, scope,
                            observed.getString("id"), "paragraph:" + observed.getString("index"));
                    if (run.getJSONObject("directFormat") != null)
                        compareRun(run.getJSONObject("directFormat"), runFormat(actual, styles, styleChain, pinnedDefaults, true, label, unverified, theme),
                                label + "直接字符格式 " + expectedOffset, failures, unverified, scope,
                                observed.getString("id"), "paragraph:" + observed.getString("index"));
                }
                expectedOffset = expectedEnd;
            }
            offset = end;
            Element raw = root(actual.getCTR().getDomNode());
            if (child(raw, W, "instrText") != null && !xmlText(child(raw, W, "instrText")).trim().matches("(?i)^(REF|PAGEREF)\\s.*"))
                unverified.add(label + " 的其他域指令和更新状态未覆盖");
        }
        if (offset != normalized(text).length()) unverified.add(label + " 存在非普通 run 内容，字符格式未完整比较");
        if (observed.get("hyperlinks") instanceof JSONArray) {
            if (!hyperlinks.equals(observed.getJSONArray("hyperlinks"))) failures.add(label + " 的超链接范围或目标不一致");
        } else if (!hyperlinks.isEmpty()) unverified.add(label + " 缺少超链接目标观察");
        if (text.isEmpty()) {
            JSONObject mark = new JSONObject(); runProperties(mark, child(pr, W, "rPr"), false, theme);
            if (observed.getJSONObject("paragraphMarkFormat") != null)
                compareEmptyDirect(observed.getJSONObject("paragraphMarkFormat"), mark, label + "段落结束符直接格式", failures, unverified, scope,
                        observed.getString("id"), "paragraph:" + observed.getString("index"));
            else unverified.add(label + " 缺少段落结束符格式观察");
            List<XWPFRun> savedRuns = p.getRuns();
            int count = savedRuns.size();
            if (count == runs.size() + 1 && observed.getJSONObject("emptyEndRunDirectFormat") != null) {
                // The pinned exporter emits its final paragraph-end run as an extra empty OOXML run.
                XWPFRun endRun = savedRuns.get(count - 1);
                compareEmptyDirect(observed.getJSONObject("emptyEndRunDirectFormat"),
                        runFormat(endRun, styles, styleChain, pinnedDefaults, true, label, unverified, theme),
                        label + "末尾空 run 格式", failures, unverified, scope,
                        observed.getString("id"), "paragraph:" + observed.getString("index"));
                count--;
            }
            if (count == 0 && runs.size() == 1) {
                JSONObject effective = baseRunFormat(styles, styleChain, pinnedDefaults, theme); effective.putAll(mark);
                compareRun(runs.getJSONObject(0).getJSONObject("format"), effective, label + "空段落字符格式", failures, unverified, scope,
                        observed.getString("id"), "paragraph:" + observed.getString("index"));
                compareEmptyDirect(runs.getJSONObject(0).getJSONObject("directFormat"), mark, label + "生成空 run 格式", failures, unverified, scope,
                        observed.getString("id"), "paragraph:" + observed.getString("index"));
            } else if (count != runs.size()) unverified.add(label + " 的空 run 数量无法与观察对应");
            else for (int i = 0; i < count; i++) {
                JSONObject run = runs.getJSONObject(i); XWPFRun saved = savedRuns.get(i);
                compareRun(run.getJSONObject("format"), runFormat(saved, styles, styleChain, pinnedDefaults, false, label, unverified, theme),
                        label + "空 run " + i + "字符格式", failures, unverified, scope,
                        observed.getString("id"), "paragraph:" + observed.getString("index"));
                if (run.getJSONObject("directFormat") != null)
                    compareEmptyDirect(run.getJSONObject("directFormat"), runFormat(saved, styles, styleChain, pinnedDefaults, true, label, unverified, theme),
                            label + "空 run " + i + "直接格式", failures, unverified, scope,
                            observed.getString("id"), "paragraph:" + observed.getString("index"));
            }
        }
        if (observed.getJSONObject("defaultFormat") != null) {
            JSONObject format = baseRunFormat(styles, styleChain, pinnedDefaults, theme);
            compareRun(observed.getJSONObject("defaultFormat"), format, label + "默认字符格式", failures, unverified, scope,
                    observed.getString("id"), "paragraph:" + observed.getString("index"));
        }
        if (observed.get("images") != null) {
            int imageCount = 0;
            for (XWPFRun run : p.getRuns()) for (Element drawing : activeDrawings(root(run.getCTR().getDomNode()), unverified))
                imageCount += descendants(drawing, PIC, "pic").size();
            if (observed.getIntValue("images") != imageCount) failures.add(label + "图片数量不一致");
        }
    }

    private static void compareEmptyDirect(JSONObject observed, JSONObject actual, String label, JSONArray failures, JSONArray unverified,
            OfficeVerificationScope scope, String target, String address) {
        compareRun(observed, actual, label, failures, unverified, scope, target, address);
        if (observed != null) for (String key : observed.keySet())
            if (observed.get(key) == null && actual.get(key) != null) failures.add(label + " 的 " + key + " 从未声明变为直接格式");
    }

    private static Element theme(XWPFDocument doc) throws Exception {
        for (org.apache.poi.openxml4j.opc.PackageRelationship relation : doc.getPackagePart().getRelationshipsByType(R + "/theme")) {
            org.apache.poi.openxml4j.opc.PackagePart part = doc.getPackagePart().getRelatedPart(relation);
            try (java.io.InputStream input = part.getInputStream()) {
                javax.xml.parsers.DocumentBuilderFactory factory = javax.xml.parsers.DocumentBuilderFactory.newInstance();
                factory.setNamespaceAware(true);
                factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
                factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
                factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
                return factory.newDocumentBuilder().parse(input).getDocumentElement();
            }
        }
        return null;
    }

    private static String themeFont(Element theme, String family) {
        Element latin = child(child(child(child(theme, A, "themeElements"), A, "fontScheme"), A, family), A, "latin");
        return latin == null ? null : latin.getAttribute("typeface");
    }

    private static JSONObject baseRunFormat(Element styles, List<Element> chain, boolean pinnedDefaults, Element theme) {
        JSONObject format = new JSONObject();
        format.put("bold", false); format.put("italic", false); format.put("underline", false);
        format.put("verticalAlign", "baseline");
        for (String k : new String[]{"strike", "dstrike", "caps", "smallCaps"}) format.put(k, false);
        format.put("characterSpacing", 0);
        format.put("highlight", "none");
        // Pinned SDK Xf.bq()/Uk.bq() define these before XML defaults and style inheritance.
        if (pinnedDefaults) { format.put("font", "Times New Roman"); format.put("size", 10); }
        runProperties(format, child(child(child(styles, W, "docDefaults"), W, "rPrDefault"), W, "rPr"), false, theme);
        // Pinned SDK Xf.qc merges explicit booleans, including false, across style inheritance.
        for (Element style : chain) runProperties(format, child(style, W, "rPr"),
                !pinnedDefaults && !"table".equals(attr(style,W,"type")) && !"tblStylePr".equals(style.getLocalName()), theme);
        return format;
    }


    private static JSONObject runFormat(XWPFRun run, Element styles, List<Element> chain, boolean pinnedDefaults, boolean direct,
            String label, JSONArray unverified, Element theme) {
        JSONObject format = direct ? new JSONObject() : baseRunFormat(styles, chain, pinnedDefaults, theme);
        Element pr = child(root(run.getCTR().getDomNode()), W, "rPr");
        if (!direct) for (Element style : styleChain(styles, val(child(pr, W, "rStyle")), "character", label, unverified))
            runProperties(format, child(style, W, "rPr"), !pinnedDefaults, theme);
        runProperties(format, pr, false, theme);
        return format;
    }

    private static void runProperties(JSONObject format, Element pr, boolean toggle, Element themeRoot) {
        if (pr == null) return;
        Element spacing = child(pr, W, "spacing");
        if (spacing != null) format.put("characterSpacing", number(val(spacing)) / 20);
        for (String k : new String[]{"strike", "dstrike", "caps", "smallCaps"}) {
            Element flag = child(pr, W, k);
            if (flag != null && (!toggle || on(flag))) format.put(k, toggle ? !format.getBooleanValue(k) : on(flag));
        }
        String verticalAlign = val(child(pr, W, "vertAlign"));
        if (verticalAlign != null) format.put("verticalAlign", verticalAlign);
        for (String[] names : new String[][]{{"bold", "b"}, {"italic", "i"}, {"underline", "u"}}) {
            Element property = child(pr, W, names[1]);
            if (property == null) continue;
            boolean value = "u".equals(names[1]) ? !"none".equals(val(property)) : on(property);
            if (toggle && !"u".equals(names[1])) { if (value) format.put(names[0], !format.getBooleanValue(names[0])); }
            else format.put(names[0], value);
        }
        Element fonts = child(pr, W, "rFonts");
        if (fonts != null) {
            String font = attr(fonts, W, "ascii");
            if (font == null) font = attr(fonts, W, "hAnsi");
            String theme = attr(fonts, W, "asciiTheme");
            if (theme == null) theme = attr(fonts, W, "hAnsiTheme");
            if (theme != null) {
                font = null;
                if (themeRoot != null) {
                    if ("majorAscii".equals(theme) || "majorHAnsi".equals(theme)) font = themeFont(themeRoot, "majorFont");
                    if ("minorAscii".equals(theme) || "minorHAnsi".equals(theme)) font = themeFont(themeRoot, "minorFont");
                }
            }
            format.put("font", font);
            format.put("fontTheme", theme);
        }
        Element size = child(pr, W, "sz");
        if (size != null) format.put("size", number(val(size)) / 2);
        Element color = child(pr, W, "color");
        if (color != null) {
            String theme = attr(color, W, "themeColor");
            format.put("color", theme == null ? rgb(val(color)) : null);
            format.remove("colorSource");
            if (theme != null) {
                JSONObject source = new JSONObject(); source.put("theme", theme);
                String slot = theme;
                if ("dark1".equals(slot)) slot = "dk1";
                if ("dark2".equals(slot)) slot = "dk2";
                if ("light1".equals(slot)) slot = "lt1";
                if ("light2".equals(slot)) slot = "lt2";
                if ("hyperlink".equals(slot)) slot = "hlink";
                if ("followedHyperlink".equals(slot)) slot = "folHlink";
                Element base = child(child(child(themeRoot, A, "themeElements"), A, "clrScheme"), A, slot);
                Element srgb = child(base, A, "srgbClr"), system = child(base, A, "sysClr");
                source.put("base", rgb(srgb != null ? srgb.getAttribute("val") : system != null ? system.getAttribute("lastClr") : null));
                JSONArray modifiers = new JSONArray();
                for (String key : new String[]{"themeTint", "themeShade"}) if (attr(color, W, key) != null) {
                    JSONObject modifier = new JSONObject(); modifier.put("name", "themeTint".equals(key) ? "wordTint" : "wordShade");
                    modifier.put("value", Integer.parseInt(attr(color, W, key), 16)); modifiers.add(modifier);
                }
                source.put("modifiers", modifiers); format.put("colorSource", source);
                if (modifiers.isEmpty()) format.put("color", source.getString("base"));
            }
        }
        Element highlight = child(pr, W, "highlight");
        if (highlight != null) {
            String[] names = {"black", "blue", "cyan", "green", "magenta", "red", "yellow", "white", "darkBlue", "darkCyan", "darkGreen", "darkMagenta", "darkRed", "darkYellow", "darkGray", "lightGray"};
            String[] colors = {"000000", "0000FF", "00FFFF", "00FF00", "FF00FF", "FF0000", "FFFF00", "FFFFFF", "000080", "008080", "008000", "800080", "800000", "808000", "808080", "C0C0C0"};
            format.put("highlight", "none".equals(val(highlight)) ? "none" : null);
            for (int i = 0; i < names.length; i++) if (names[i].equals(val(highlight))) format.put("highlight", "#" + colors[i]);
        }
    }

    private static void compareDecoration(JSONObject observed, Element pr, String label, JSONArray failures) {
        Element shd = child(pr, W, "shd");
        String fill = "clear".equals(val(shd)) ? rgb(attr(shd, W, "fill")) : "none";
        if (observed.getString("fill") != null && !observed.getString("fill").equalsIgnoreCase(fill))
            failures.add(label + " 的段落底纹不一致");
        JSONObject expected = observed.getJSONObject("borders");
        if (expected != null) for (String side : new String[]{"top", "bottom", "left", "right", "between"}) {
            Element edge = child(child(pr, W, "pBdr"), W, side);
            JSONObject border = expected.getJSONObject(side);
            String style = val(edge);
            boolean none = style == null || "none".equals(style) || "nil".equals(style);
            if (border == null || "none".equals(border.getString("style"))) {
                if (!none) failures.add(label + " 的段落边框多出 " + side);
            } else if (!border.getString("style").equals(style)
                    || !(Math.abs(border.getDoubleValue("width") * 8 - number(attr(edge, W, "sz"))) < 0.01)
                    || border.getString("color") != null && !border.getString("color").equalsIgnoreCase(rgb(attr(edge, W, "color"))))
                failures.add(label + " 的段落边框不一致 " + side);
        }
        JSONArray tabs = observed.getJSONArray("tabs");
        if (tabs == null) return;
        List<Element> stops = children(child(pr, W, "tabs"), W, "tab");
        if (tabs.size() != stops.size()) failures.add(label + " 的制表位数量不一致");
        for (int i = 0; i < Math.min(tabs.size(), stops.size()); i++) {
            Element stop = stops.get(i);
            JSONObject tab = tabs.getJSONObject(i);
            String leader = attr(stop, W, "leader");
            if (tab.getIntValue("position") != number(attr(stop, W, "pos"))
                    || !Objects.equals(tab.getString("alignment"), val(stop))
                    || !Objects.equals(tab.getString("leader"), leader == null ? "none" : leader))
                failures.add(label + " 的制表位不一致 " + i);
        }
    }

    private static void paragraphProperties(JSONObject props, Element pr) {
        if (pr == null) return;
        Element align = child(pr, W, "jc");
        if (align != null) props.put("alignment", val(align));
        Element indent = child(pr, W, "ind");
        for (String key : new String[]{"left", "right", "firstLine"})
            if (attr(indent, W, key) != null) props.put(key, number(attr(indent, W, key)));
        if (attr(indent, W, "hanging") != null) props.put("firstLine", -number(attr(indent, W, "hanging")));
        Element spacing = child(pr, W, "spacing");
        for (String key : new String[]{"before", "after", "line"})
            if (attr(spacing, W, key) != null) props.put(key, number(attr(spacing, W, key)));
        if (attr(spacing, W, "lineRule") != null) props.put("lineRule", attr(spacing, W, "lineRule"));
        for (String key : new String[]{"keepNext", "keepLines", "pageBreakBefore"})
            if (child(pr, W, key) != null) props.put(key, on(child(pr, W, key)));
    }

    private static List<Element> styleChain(Element styles, String id, String type, String label, JSONArray unverified) {
        List<Element> chain = new ArrayList<>();
        Element style = null;
        if (id == null) {
            for (Element candidate : children(styles, W, "style"))
                if (type.equals(attr(candidate, W, "type")) && java.util.Arrays.asList("1", "true", "on").contains(attr(candidate, W, "default"))) style = candidate;
        } else for (Element candidate : children(styles, W, "style")) if (id.equals(attr(candidate, W, "styleId"))) style = candidate;
        if (id != null && style == null) unverified.add(label + " 引用的样式无法解析：" + id);
        Set<String> visited = new HashSet<>();
        while (style != null) {
            String current = attr(style, W, "styleId");
            if (!visited.add(current)) { unverified.add(label + " 的样式继承存在循环"); break; }
            chain.add(0, style);
            String parent = val(child(style, W, "basedOn")); style = null;
            if (parent != null) {
                for (Element candidate : children(styles, W, "style")) if (parent.equals(attr(candidate, W, "styleId"))) style = candidate;
                if (style == null) unverified.add(label + " 的父样式无法解析：" + parent);
            }
        }
        return chain;
    }

    private static void compareRun(JSONObject observed, JSONObject actual, String label, JSONArray failures, JSONArray unverified,
            OfficeVerificationScope scope, String target, String address) {
        if (observed == null) { unverified.add(label + " 缺少字符格式观察"); return; }
        boolean verifyColor = scope.changed(target, address, "color");
        if (observed.containsKey("verticalAlign") && !Objects.equals(observed.get("verticalAlign"), actual.get("verticalAlign")))
            failures.add(label + " 的上下标与实时状态不一致");
        actual.put("strikethrough", actual.getBooleanValue("dstrike") ? "double" : actual.getBooleanValue("strike") ? "single" : "none");
        actual.put("capitalization", actual.getBooleanValue("caps") ? "allCaps" : actual.getBooleanValue("smallCaps") ? "smallCaps" : "none");
        actual.putIfAbsent("characterSpacing", 0);
        compare(observed, actual, new String[]{"strikethrough", "capitalization", "characterSpacing"}, label, failures, unverified, 0.01);
        for (String key : observed.keySet())
            if (observed.get(key) != null && !java.util.Arrays.asList("bold", "italic", "underline", "font", "fontTheme", "size", "color", "colorSource", "highlight", "verticalAlign", "strikethrough", "capitalization", "characterSpacing").contains(key))
                unverified.add(label + " 的字符属性尚未覆盖：" + key);
        JSONObject source = observed.getJSONObject("colorSource"), saved = actual.getJSONObject("colorSource");
        if (source != null && verifyColor) {
            if (saved == null) failures.add(label + " 的主题颜色引用丢失");
            else {
                compare(source, saved, new String[]{"theme", "base"}, label + "主题色", failures, unverified, 0);
                if (!Objects.equals(source.getJSONArray("modifiers"), saved.getJSONArray("modifiers")))
                    failures.add(label + " 的主题颜色变换不一致");
            }
        }
        if (scope.changed(target, address, "font") && observed.getString("fontTheme") != null
                && !Objects.equals(observed.getString("fontTheme"), actual.getString("fontTheme")))
            failures.add(label + " 的主题字体引用不一致");
        if (verifyColor && source == null) compare(observed, actual, new String[]{"color"}, label, failures, unverified, 0.01);
        compare(observed, actual, new String[]{"bold", "italic", "underline", "font", "size", "highlight"}, label, failures, unverified, 0.01,
                key -> scope.changed(target, address, key));
    }

    private static void compare(JSONObject observed, JSONObject actual, String[] keys, String label,
            JSONArray failures, JSONArray unverified, double tolerance) {
        compare(observed, actual, keys, label, failures, unverified, tolerance, key -> true);
    }

    private static void compare(JSONObject observed, JSONObject actual, String[] keys, String label,
            JSONArray failures, JSONArray unverified, double tolerance, java.util.function.Predicate<String> included) {
        for (String key : keys) {
            if (observed.get(key) == null) continue;
            if (!included.test(key)) continue;
            if (actual.get(key) == null) { unverified.add(label + " 的 " + key + " 无法从快照可靠解析"); continue; }
            boolean same;
            if (observed.get(key) instanceof Number && actual.get(key) instanceof Number) {
                double expected = observed.getDoubleValue(key), saved = actual.getDoubleValue(key);
                same = Double.isFinite(expected) && Double.isFinite(saved) && Math.abs(expected - saved) <= tolerance;
            } else same = observed.getString(key).equalsIgnoreCase(actual.getString(key));
            if (!same) failures.add(label + " 的 " + key + " 与实时状态不一致");
        }
    }

    private static List<Element> tableStyleSources(List<Element> chain, XWPFTable table, int row, int column, String label, JSONArray unverified) {
        List<Element> result = new ArrayList<>(chain);
        Element props = child(root(table.getCTTbl().getDomNode()), W, "tblPr"), look = child(props, W, "tblLook");
        int bits = val(look) == null ? 0 : Integer.parseInt(val(look), 16);
        String[] flags = {"firstRow","lastRow","firstColumn","lastColumn","noHBand","noVBand"};
        int[] masks = {0x20,0x40,0x80,0x100,0x200,0x400}; boolean[] enabled = new boolean[6];
        for (int i=0;i<flags.length;i++) {
            String explicit = attr(look,W,flags[i]);
            enabled[i] = explicit == null ? (bits & masks[i]) != 0 : !("0".equals(explicit)||"false".equals(explicit)||"off".equals(explicit));
        }
        int rowBand=1,columnBand=1;
        List<Element> sources = new ArrayList<>(chain); sources.add(props);
        for (Element source : sources) {
            Element p = source == props ? props : child(source,W,"tblPr");
            if (val(child(p,W,"tblStyleRowBandSize")) != null) rowBand=(int)number(val(child(p,W,"tblStyleRowBandSize")));
            if (val(child(p,W,"tblStyleColBandSize")) != null) columnBand=(int)number(val(child(p,W,"tblStyleColBandSize")));
        }
        if (rowBand < 1 || columnBand < 1) { unverified.add(label + " 表格条纹尺寸无效"); return result; }
        boolean lastRow=enabled[1]&&row==table.getNumberOfRows()-1;
        Element repeatHeader = child(child(root(table.getRow(row).getCtRow().getDomNode()), W, "trPr"), W, "tblHeader");
        boolean headerStyled = enabled[0] && (row == 0 || repeatHeader != null && on(repeatHeader));
        boolean firstCol=enabled[2]&&column==0,lastCol=enabled[3]&&column==table.getRow(row).getTableCells().size()-1;
        boolean firstColumnFormatted = false;
        // The pinned editor offsets bands only for nonempty first-column formatting in the selected style.
        if (enabled[2] && !chain.isEmpty()) for (Element rule : children(chain.get(chain.size()-1), W, "tblStylePr")) {
            if (!"firstCol".equals(attr(rule, W, "type"))) continue;
            for (String group : new String[]{"tcPr", "pPr", "rPr"}) {
                Element properties = child(rule, W, group);
                for (Node property = properties == null ? null : properties.getFirstChild(); property != null; property = property.getNextSibling()) {
                    if (!(property instanceof Element) || !W.equals(property.getNamespaceURI())) continue;
                    if (java.util.Arrays.asList("tcBorders", "tcMar", "pBdr", "spacing", "ind", "rFonts", "lang").contains(property.getLocalName())
                            && !property.hasAttributes() && !property.hasChildNodes()) continue;
                    firstColumnFormatted = true;
                }
            }
        }
        List<String> conditions = new ArrayList<>(); conditions.add("wholeTable");
        if (!enabled[4]) conditions.add(Math.floorDiv(row-(enabled[0]?1:0),rowBand)%2==0?"band1Horz":"band2Horz");
        if (!enabled[5]) conditions.add(Math.floorDiv(column-(firstColumnFormatted?1:0),columnBand)%2==0?"band1Vert":"band2Vert");
        // Pinned Word cell.hab applies physical corners independently of look flags, in this order.
        if (lastCol) conditions.add("lastCol"); if (firstCol) conditions.add("firstCol");
        if (lastRow) conditions.add("lastRow"); if (headerStyled) conditions.add("firstRow");
        if (row==table.getNumberOfRows()-1&&column==table.getRow(row).getTableCells().size()-1) conditions.add("seCell");
        if (row==table.getNumberOfRows()-1&&column==0) conditions.add("swCell");
        if (row==0&&column==table.getRow(row).getTableCells().size()-1) conditions.add("neCell");
        if (row==0&&column==0) conditions.add("nwCell");
        for (String condition : conditions) for (Element style : chain) for (Element rule : children(style,W,"tblStylePr"))
            if (condition.equals(attr(rule,W,"type"))) result.add(rule);
        return result;
    }

    private static void table(JSONObject observed, XWPFTable table, Element styles, boolean pinnedDefaults, String label, JSONArray failures, JSONArray unverified,
            java.util.Map<String,String> listIds, java.util.Map<String,String> savedListIds, Element theme, OfficeVerificationScope scope) {
        JSONArray rows = observed.getJSONArray("rows");
        if (rows == null) { unverified.add(label + " 缺少表格文字观察"); return; }
        if (rows.size() != table.getNumberOfRows()) failures.add(label + " 表格行数不一致");
        JSONArray heights = observed.getJSONArray("rowHeights");
        if (heights == null) unverified.add(label + " 缺少行高规则观察");
        else {
            if (heights.size() != table.getNumberOfRows()) failures.add(label + " 行高观察数量不一致");
            for (int r = 0; r < Math.min(heights.size(), table.getNumberOfRows()); r++) {
                JSONObject height = heights.getJSONObject(r);
                String rowLabel = label + " 第 " + r + " 行高";
                if (height == null || !(height.get("twips") instanceof Number)
                        || !java.util.Arrays.asList("auto", "atLeast", "exact").contains(height.getString("rule"))) {
                    unverified.add(rowLabel + " 观察不完整"); continue;
                }
                Element pr = child(root(table.getRow(r).getCtRow().getDomNode()), W, "trPr");
                List<Element> savedHeights = children(pr, W, "trHeight");
                if (savedHeights.size() > 1) { unverified.add(rowLabel + " 存在多个声明"); continue; }
                Element saved = savedHeights.isEmpty() ? null : savedHeights.get(0);
                String rule = attr(saved, W, "hRule"), value = val(saved);
                if (saved != null && rule == null && value != null && number(value) != 0) {
                    unverified.add(rowLabel + " 文件有高度但未明确声明规则，无法消除阅读器差异"); continue;
                }
                if (rule == null) rule = "auto";
                if (!java.util.Arrays.asList("auto", "atLeast", "exact").contains(rule) || (!"auto".equals(rule) && value == null)) {
                    unverified.add(rowLabel + " 文件声明不完整"); continue;
                }
                equal(height.getString("rule"), rule, rowLabel + "规则", failures);
                if (!"auto".equals(rule) && (!Double.isFinite(height.getDoubleValue("twips"))
                        || height.getDoubleValue("twips") < 0 || Math.abs(height.getDoubleValue("twips") - number(value)) > 1))
                    failures.add(rowLabel + "数值不一致（twips）");
            }
        }
        for (int r = 0; r < Math.min(rows.size(), table.getNumberOfRows()); r++) {
            JSONArray cells = rows.getJSONArray(r); List<XWPFTableCell> actual = table.getRow(r).getTableCells();
            if (cells.size() != actual.size()) failures.add(label + " 第 " + r + " 行列数不一致");
            for (int c = 0; c < Math.min(cells.size(), actual.size()); c++)
                equal(cells.getString(c), paragraphsText(actual.get(c).getBodyElements(), label, unverified), label + "单元格 " + r + ":" + c, failures);
        }
        JSONArray contents = observed.getJSONArray("cells");
        List<Element> tableStyles = styleChain(styles, table.getStyleID(), "table", label, unverified);
        if (contents == null) unverified.add(label + " 缺少单元格段落及字符格式观察");
        else {
            if (contents.size() != table.getNumberOfRows()) failures.add(label + " 单元格内容行数不一致");
            for (int r = 0; r < Math.min(contents.size(), table.getNumberOfRows()); r++) {
                JSONArray observedCells = contents.getJSONArray(r); List<XWPFTableCell> savedCells = table.getRow(r).getTableCells();
                if (observedCells.size() != savedCells.size()) failures.add(label + " 单元格内容列数不一致");
                for (int c = 0; c < Math.min(observedCells.size(), savedCells.size()); c++) {
                    String cellLabel = label + " 单元格 " + r + ":" + c;
                    JSONArray elements = observedCells.getJSONObject(c).getJSONArray("elements");
                    List<IBodyElement> saved = savedCells.get(c).getBodyElements();
                    if (elements == null) { unverified.add(cellLabel + " 缺少内容观察"); continue; }
                    if (elements.size() != saved.size()) failures.add(cellLabel + " 内容元素数量不一致");
                    List<Element> effective = tableStyleSources(tableStyles, table, r, c, cellLabel, unverified);
                    JSONObject shading = observedCells.getJSONObject(c).getJSONObject("shading");
                    if (shading == null || !shading.containsKey("direct") || !shading.containsKey("effective"))
                        unverified.add(cellLabel + " 缺少底纹观察");
                    else {
                        Element directShade = child(child(root(savedCells.get(c).getCTTc().getDomNode()), W, "tcPr"), W, "shd");
                        Element effectiveShade = null;
                        for (Element source : effective) {
                            Element inheritedShade = child(child(source, W, "tcPr"), W, "shd");
                            if (inheritedShade != null) effectiveShade = inheritedShade;
                        }
                        if (directShade != null) effectiveShade = directShade;
                        cellShading(shading.getJSONObject("direct"), directShade, true, cellLabel + "直接底纹", failures, unverified);
                        cellShading(shading.getJSONObject("effective"), effectiveShade, false, cellLabel + "有效单元格底纹", failures, unverified);
                    }
                    cellLayout(observedCells.getJSONObject(c), savedCells.get(c), effective, cellLabel, failures, unverified);
                    for (int i = 0; i < Math.min(elements.size(), saved.size()); i++) {
                        JSONObject element = elements.getJSONObject(i); String entryLabel = cellLabel + " 元素 " + i;
                        if ("paragraph".equals(element.getString("type")) && saved.get(i) instanceof XWPFParagraph)
                            paragraph(element, (XWPFParagraph)saved.get(i), styles, pinnedDefaults, entryLabel, failures, unverified, listIds, savedListIds, theme, effective, scope);
                        else if ("table".equals(element.getString("type")) && saved.get(i) instanceof XWPFTable)
                            table(element, (XWPFTable)saved.get(i), styles, pinnedDefaults, entryLabel, failures, unverified, listIds, savedListIds, theme, scope);
                        else if (element.getBooleanValue("unsupported")) unverified.add(entryLabel + " 类型未覆盖");
                        else failures.add(entryLabel + " 类型与文件不一致");
                    }
                }
            }
        }
        if (observed.get("style") != null) {
            List<Element> chain = styleChain(styles, table.getStyleID(), "table", label, unverified);
            String name = chain.isEmpty() ? null : val(child(chain.get(chain.size() - 1), W, "name"));
            if (name == null) unverified.add(label + " 的表格样式无法解析");
            else equal(observed.getString("style"), name, label + "表格样式", failures);
        }
        Element raw = root(table.getCTTbl().getDomNode());
        JSONObject look = observed.getJSONObject("look");
        if (look != null) {
            Element saved = child(child(raw, W, "tblPr"), W, "tblLook");
            JSONObject actual = new JSONObject();
            String encoded = val(saved);
            int bits = encoded == null ? 0 : Integer.parseInt(encoded, 16);
            String[] keys = {"firstColumn", "headerRow", "lastColumn", "lastRow", "bandedRows", "bandedColumns"};
            String[] attributes = {"firstColumn", "firstRow", "lastColumn", "lastRow", "noHBand", "noVBand"};
            int[] masks = {0x80, 0x20, 0x100, 0x40, 0x200, 0x400};
            for (int i = 0; i < keys.length; i++) {
                String explicit = attr(saved, W, attributes[i]);
                boolean value = explicit == null ? (bits & masks[i]) != 0
                        : !("0".equals(explicit) || "false".equals(explicit) || "off".equals(explicit));
                actual.put(keys[i], i >= 4 ? !value : value);
            }
            if (saved == null && (table.getStyleID() != null || !tableStyles.isEmpty() || observed.get("style") != null))
                unverified.add(label + " 缺少可解析的表格条件样式 look");
            else if (saved != null) compare(look, actual, keys, label + "表格 look", failures, unverified, 0);
        }
        JSONObject grid = observed.getJSONObject("grid");
        if (grid != null) {
            List<Element> columns = children(child(raw, W, "tblGrid"), W, "gridCol");
            JSONArray widths = grid.getJSONArray("columnWidths");
            if (widths == null) unverified.add(label + " 缺少列宽观察");
            else {
                if (widths.size() != columns.size()) failures.add(label + " 表格网格列数不一致");
                for (int i = 0; i < Math.min(widths.size(), columns.size()); i++) {
                    String width = attr(columns.get(i), W, "w");
                    if (width == null) unverified.add(label + " 第 " + i + " 列宽无法解析");
                    else if (!Double.isFinite(widths.getDoubleValue(i)) || Math.abs(widths.getDoubleValue(i) - number(width)) > 1)
                        failures.add(label + " 第 " + i + " 列宽不一致（twips）");
                }
            }
            boolean rectangular = true;
            JSONArray cells = grid.getJSONArray("cells");
            if (cells == null) unverified.add(label + " 缺少网格合并属性观察");
            else {
                if (cells.size() != table.getNumberOfRows()) failures.add(label + " 网格行数不一致");
                List<java.util.Map<Integer, JSONObject>> savedGrid = new ArrayList<>();
                for (XWPFTableRow savedRow : table.getRows()) {
                    java.util.Map<Integer, JSONObject> entries = new java.util.LinkedHashMap<>();
                    savedGrid.add(entries);
                    String before = val(child(child(root(savedRow.getCtRow().getDomNode()), W, "trPr"), W, "gridBefore"));
                    int column = before == null ? 0 : (int) number(before);
                    for (XWPFTableCell savedCell : savedRow.getTableCells()) {
                        Element pr = child(root(savedCell.getCTTc().getDomNode()), W, "tcPr");
                        Element span = child(pr, W, "gridSpan"), merge = child(pr, W, "vMerge");
                        int gridSpan = span == null ? 1 : (int) number(val(span));
                        boolean continuation = merge != null && !"restart".equals(val(merge));
                        JSONObject cell = new JSONObject();
                        cell.put("gridColumn", column); cell.put("gridSpan", gridSpan);
                        cell.put("verticalMerge", continuation ? "continue" : "none");
                        cell.put("rowSpan", continuation ? 0 : 1);
                        entries.put(column, cell); column += gridSpan;
                    }
                }
                for (int r = 0; r < savedGrid.size(); r++) {
                    java.util.Map<Integer, JSONObject> savedRow = savedGrid.get(r);
                    if (savedRow.size() != columns.size()) rectangular = false;
                    JSONArray row = r < cells.size() ? cells.getJSONArray(r) : null;
                    if (row != null && row.size() != savedRow.size()) failures.add(label + " 网格单元格数不一致");
                    int c = 0;
                    for (JSONObject cell : savedRow.values()) {
                        int span = cell.getIntValue("gridSpan"), column = cell.getIntValue("gridColumn"), height = cell.getIntValue("rowSpan");
                        if (height > 0) for (int next = r + 1; next < savedGrid.size(); next++) {
                            JSONObject lower = savedGrid.get(next).get(column);
                            if (lower == null || lower.getIntValue("rowSpan") != 0 || lower.getIntValue("gridSpan") != span) break;
                            height++;
                        }
                        cell.put("rowSpan", height);
                        if (height > 1) cell.put("verticalMerge", "restart");
                        if (span != 1 || height != 1) rectangular = false;
                        if (row != null && c < row.size()) compare(row.getJSONObject(c), cell,
                                new String[]{"gridColumn", "gridSpan", "rowSpan", "verticalMerge"}, label + "网格 " + r + ":" + c, failures, unverified, 0);
                        c++;
                    }
                }
                if (grid.get("rectangular") != null && grid.getBooleanValue("rectangular") != rectangular)
                    failures.add(label + " 的矩形网格标记不一致");
            }
        }
    }

    private static void cellLayout(JSONObject observed, XWPFTableCell cell, List<Element> styles,
            String label, JSONArray failures, JSONArray unverified) {
        Element pr = child(root(cell.getCTTc().getDomNode()), W, "tcPr");
        if (observed.containsKey("verticalAlignment")) {
            String alignment = val(child(pr, W, "vAlign"));
            if (alignment == null) for (int i = styles.size() - 1; i >= 0 && alignment == null; i--)
                alignment = val(child(child(styles.get(i), W, "tcPr"), W, "vAlign"));
            equal(observed.getString("verticalAlignment"), alignment == null ? "top" : alignment, label + "纵向对齐", failures);
        }
        JSONObject borders = observed.getJSONObject("borders");
        if (borders == null) return;
        Element saved = child(pr, W, "tcBorders");
        for (String side : new String[]{"left", "right", "top", "bottom"}) {
            JSONObject expected = borders.getJSONObject(side);
            Element edge = child(saved, W, side);
            if (expected == null && edge == null) continue;
            String edgeLabel = label + "边框 " + side;
            if (expected == null || edge == null) { failures.add(edgeLabel + " 直接边框声明不一致"); continue; }
            String style = val(edge);
            if ("nil".equals(style)) style = "none";
            equal(expected.getString("style"), style, edgeLabel + "线型", failures);
            if ("none".equals(style)) continue;
            String width = attr(edge, W, "sz"), color = attr(edge, W, "color");
            if (width == null || Math.abs(expected.getDoubleValue("width") * 8 - number(width)) > 0.001)
                failures.add(edgeLabel + " 宽度与实时状态不一致");
            if (attr(edge, W, "themeColor") != null) unverified.add(edgeLabel + " 的主题色尚未覆盖");
            else if (!expected.getString("color").equalsIgnoreCase(color == null || "auto".equals(color) ? "auto" : "#" + color))
                failures.add(edgeLabel + " 颜色与实时状态不一致");
        }
    }

    private static void cellShading(JSONObject observed, Element saved, boolean direct, String label, JSONArray failures, JSONArray unverified) {
        if (observed == null) {
            if (direct && saved != null) failures.add(label + " 从未声明变为直接设置");
            else if (!direct) unverified.add(label + " 缺少有效属性");
            return;
        }
        String pattern = observed.getString("pattern");
        if (Boolean.FALSE.equals(observed.get("supported")) || !java.util.Arrays.asList("nil", "clear", "solid").contains(pattern)) {
            unverified.add(label + " 的主题或网纹尚未覆盖"); return;
        }
        if (saved == null && direct) { failures.add(label + " 直接声明丢失"); return; }
        String actualPattern = saved == null ? "nil" : val(saved);
        if (!java.util.Arrays.asList("nil", "clear", "solid").contains(actualPattern)) {
            unverified.add(label + " 的文件网纹无法解析"); return;
        }
        equal(pattern, actualPattern, label + "类型", failures);
        if (!pattern.equals(actualPattern) || "nil".equals(pattern)) return;
        String colorKey = "clear".equals(pattern) ? "fill" : "color";
        String themeKey = "clear".equals(pattern) ? "themeFill" : "themeColor";
        if (attr(saved, W, themeKey) != null) { unverified.add(label + " 的主题色尚未覆盖"); return; }
        String color = attr(saved, W, colorKey);
        color = color == null || "auto".equals(color) ? "auto" : rgb(color);
        if (color == null || observed.getString("color") == null) unverified.add(label + " 颜色无法解析");
        else if (!color.equalsIgnoreCase(observed.getString("color"))) failures.add(label + " 颜色与实时状态不一致");
    }

    private static void pages(JSONObject document, XWPFDocument doc, List<IBodyElement> body, JSONArray failures, JSONArray unverified,
            OfficeVerificationScope scope) {
        List<Element> sections = new ArrayList<>();
        List<Integer> ends = new ArrayList<>();
        List<org.openxmlformats.schemas.wordprocessingml.x2006.main.CTSectPr> nativeSections = new ArrayList<>();
        for (int i = 0; i < body.size(); i++) if (body.get(i) instanceof XWPFParagraph) {
            Element section = child(child(root(((XWPFParagraph) body.get(i)).getCTP().getDomNode()), W, "pPr"), W, "sectPr");
            if (section != null) {
                sections.add(section); ends.add(i);
                nativeSections.add(((XWPFParagraph) body.get(i)).getCTP().getPPr().getSectPr());
            }
        }
        sections.add(child(root(doc.getDocument().getBody().getDomNode()), W, "sectPr"));
        ends.add(body.size() - 1);
        nativeSections.add(doc.getDocument().getBody().getSectPr());
        JSONArray observed = document.getJSONArray("sections");
        if (observed == null) {
            JSONObject legacy = document.getJSONObject("pageLayout");
            if (sections.size() == 1 && legacy != null && legacy.getBooleanValue("supported")) page(legacy, sections.get(0), failures, unverified);
            else if (scope.changedAny(null, "pageLayout", "width", "height", "left", "right", "top", "bottom", "orientation", "columnCount", "columnSpacing", "columnSeparator", "titlePage"))
                unverified.add("缺少逐节页面设置观察");
            return;
        }
        if (observed.size() != sections.size()) failures.add("分节数量与实时状态不一致");
        java.util.Map<String, XWPFHeaderFooter> inherited = new java.util.HashMap<>();
        for (int i = 0; i < Math.min(sections.size(), observed.size()); i++) {
            JSONObject state = observed.getJSONObject(i);
            Element section = sections.get(i), cols = child(section, W, "cols");
            if (state.getIntValue("last") != ends.get(i)) failures.add("第 " + (i + 1) + " 节的边界不一致");
            page(state, section, failures, unverified);
            equal(state.getString("orientation"), java.util.Optional.ofNullable(attr(child(section, W, "pgSz"), W, "orient")).orElse("portrait"), "页面方向", failures);
            equal(state.getString("breakType"), java.util.Optional.ofNullable(val(child(section, W, "type"))).orElse("nextPage"), "分节符", failures);
            equal(state.getString("columnCount"), java.util.Optional.ofNullable(attr(cols, W, "num")).orElse("1"), "栏数", failures);
            equal(state.getString("columnSpacing"), java.util.Optional.ofNullable(attr(cols, W, "space")).orElse("720"), "栏距", failures);
            boolean separator = java.util.Arrays.asList("1", "true", "on").contains(attr(cols, W, "sep"));
            if (state.getBooleanValue("columnSeparator") != separator) failures.add("栏间线不一致");
            Element title = child(section, W, "titlePg");
            if (state.containsKey("titlePage") && state.getBooleanValue("titlePage") != (title != null && on(title)))
                failures.add("第 " + (i + 1) + " 节首页设置不一致");
            if (state.containsKey("headerVariants")) {
                XWPFHeaderFooterPolicy policy = new XWPFHeaderFooterPolicy(doc, nativeSections.get(i));
                verifyRegions(state, policy, inherited, "第 " + (i + 1) + " 节", failures);
            }
        }
    }

    private static void verifyRegions(JSONObject state, XWPFHeaderFooterPolicy policy, java.util.Map<String, XWPFHeaderFooter> inherited,
            String label, JSONArray failures) {
        for (String region : new String[]{"header", "footer"}) {
            for (String variant : new String[]{"default", "title", "even"}) {
                org.openxmlformats.schemas.wordprocessingml.x2006.main.STHdrFtr.Enum type = "default".equals(variant) ? XWPFHeaderFooterPolicy.DEFAULT
                        : "title".equals(variant) ? XWPFHeaderFooterPolicy.FIRST : XWPFHeaderFooterPolicy.EVEN;
                String key = region + variant, target = label + " " + key;
                XWPFHeaderFooter direct = "header".equals(region) ? policy.getHeader(type) : policy.getFooter(type);
                if (direct != null) inherited.put(key, direct);
                XWPFHeaderFooter part = inherited.get(key);
                JSONArray expected = state.getJSONObject(region + "Variants").getJSONObject(variant).getJSONArray("paragraphs");
                JSONArray expectedFields = state.getJSONObject(region + "Fields").getJSONArray(variant);
                JSONArray seen = new JSONArray(), fields = new JSONArray();
                List<IBodyElement> elements = part == null ? java.util.Collections.emptyList() : part.getBodyElements();
                for (int i = 0; i < elements.size(); i++) {
                    if (!(elements.get(i) instanceof XWPFParagraph)) continue;
                    XWPFParagraph paragraph = (XWPFParagraph) elements.get(i);
                    Element node = root(paragraph.getCTP().getDomNode());
                    StringBuilder text = new StringBuilder(), bold = new StringBuilder();
                    JSONArray instructions = new JSONArray();
                    regionContent(node, 0, false, text, bold, instructions);
                    JSONObject value = new JSONObject();
                    value.put("index", i); value.put("text", text.toString()); value.put("bold", bold.toString()); seen.add(value);
                    if (!instructions.isEmpty()) {
                        JSONObject field = new JSONObject(); field.put("paragraph", i); field.put("fields", instructions); fields.add(field);
                    }
                }
                if (expected.size() == seen.size()) {
                    for (int i = 0; i < expected.size(); i++) {
                        JSONObject a = expected.getJSONObject(i), b = seen.getJSONObject(i);
                        for (String property : new String[]{"index", "text", "bold"})
                            if (a.containsKey(property) && !Objects.equals(a.get(property), b.get(property)))
                                failures.add(target + " 段落 " + i + " 的 " + property + " 不一致");
                    }
                } else failures.add(target + " 段落数量不一致");
                JSONArray projection = new JSONArray();
                for (Object item : expectedFields) {
                    JSONObject source = (JSONObject) item, field = new JSONObject();
                    field.put("paragraph", source.get("paragraph")); field.put("fields", source.get("fields")); projection.add(field);
                }
                if (!projection.equals(fields)) failures.add(target + " 的页码域不一致");
            }
        }
    }

    private static int regionContent(Element node, int depth, boolean isBold, StringBuilder text, StringBuilder bold, JSONArray fields) {
        if (!W.equals(node.getNamespaceURI())) return depth;
        switch (node.getLocalName()) {
            case "del": case "drawing": case "pict": return depth;
            case "r":
                Element property = child(child(node, W, "rPr"), W, "b");
                isBold = property != null && on(property);
                break;
            case "fldSimple":
                observePageField(attr(node, W, "instr"), fields);
                return depth;
            case "fldChar":
                String type = attr(node, W, "fldCharType");
                return "begin".equals(type) ? depth + 1 : "end".equals(type) ? depth - 1 : depth;
            case "instrText": observePageField(xmlText(node), fields); return depth;
            case "t":
                if (depth == 0) {
                    String value = xmlText(node);
                    text.append(value);
                    for (int i = value.codePointCount(0, value.length()); i > 0; i--) bold.append(isBold ? '1' : '0');
                }
                return depth;
            default: break;
        }
        for (Node child = node.getFirstChild(); child != null; child = child.getNextSibling())
            if (child instanceof Element) depth = regionContent((Element) child, depth, isBold, text, bold, fields);
        return depth;
    }

    private static void observePageField(String instruction, JSONArray fields) {
        String name = instruction == null ? "" : instruction.trim().split("\\s+", 2)[0].toUpperCase(java.util.Locale.ROOT);
        if ("PAGE".equals(name) || "NUMPAGES".equals(name)) fields.add(name);
    }

    private static void page(JSONObject observed, Element section, JSONArray failures, JSONArray unverified) {
        Element size = child(section, W, "pgSz"), margins = child(section, W, "pgMar");
        JSONObject actual = new JSONObject();
        for (String[] pair : new String[][]{{"width", "w"}, {"height", "h"}})
            if (attr(size, W, pair[1]) != null) actual.put(pair[0], number(attr(size, W, pair[1])));
        for (String key : new String[]{"left", "top", "right", "bottom"})
            if (attr(margins, W, key) != null) actual.put(key, number(attr(margins, W, key)));
        compare(observed, actual, new String[]{"width", "height", "left", "top", "right", "bottom"}, "页面", failures, unverified, 1.0);
    }

    private static void images(JSONArray observed, List<IBodyElement> body, JSONArray failures, JSONArray unverified) throws Exception {
        JSONArray actual = new JSONArray();
        for (int i = 0; i < body.size(); i++) {
            JSONObject location = new JSONObject(); location.put("element", i);
            collectImages(body.get(i), location, actual, unverified);
        }
        if (observed == null) { if (!actual.isEmpty()) unverified.add("图片缺少内容 hash 和尺寸观察"); return; }
        if (observed.size() != actual.size()) failures.add("正文图片数量与实时状态不一致");
        for (int i = 0; i < Math.min(observed.size(), actual.size()); i++) {
            JSONObject expected = observed.getJSONObject(i), saved = actual.getJSONObject(i);
            String label = "正文图片 " + i;
            if (!"mm".equals(expected.getString("unit"))) { unverified.add(label + " 的尺寸单位未覆盖"); continue; }
            JSONObject location = expected.getJSONObject("location"), savedLocation = saved.getJSONObject("location");
            if (location == null) unverified.add(label + " 缺少位置观察");
            else for (String key : new String[]{"element", "table", "row", "col", "cellElement", "imageIndex"})
                if (!Objects.equals(location.get(key), savedLocation.get(key))) failures.add(label + " 的 " + key + " 位置不一致");
            if (expected.get("contentHash") == null) unverified.add(label + " 缺少内容 hash");
            else if (saved.get("contentHash") == null) unverified.add(label + " 的图片字节无法解析");
            else equal(expected.getString("contentHash"), saved.getString("contentHash"), label + "内容 hash", failures);
            compare(expected, saved, new String[]{"width", "height"}, label, failures, unverified, 0.001);
            if (expected.get("width") == null || expected.get("height") == null) unverified.add(label + " 缺少完整尺寸观察");
            if (!expected.getBooleanValue("supported")) unverified.add(label + " 的复合图片对象未覆盖");
            if (expected.containsKey("wrap")) equal(expected.getString("wrap"), saved.getString("wrap"), label + "环绕", failures);
            for (String key : new String[]{"positionH", "positionV", "crop"}) {
                JSONObject observedLayout = expected.getJSONObject(key), savedLayout = saved.getJSONObject(key);
                if (observedLayout == null) continue;
                if (savedLayout == null) { failures.add(label + " 缺少 " + key); continue; }
                for (String field : observedLayout.keySet()) {
                    if (observedLayout.get(field) instanceof Number) compare(observedLayout, savedLayout, new String[]{field}, label, failures, unverified, 0.001);
                    else equal(observedLayout.getString(field), savedLayout.getString(field), label + " " + key, failures);
                }
            }
        }
    }

    private static void collectImages(IBodyElement element, JSONObject location, JSONArray images, JSONArray unverified) throws Exception {
        if (element instanceof XWPFParagraph) {
            int index = 0;
            for (XWPFRun run : ((XWPFParagraph) element).getRuns()) {
                List<Element> drawings = activeDrawings(root(run.getCTR().getDomNode()), unverified);
                for (Element drawing : drawings) {
                    List<Element> pictures = descendants(drawing, PIC, "pic");
                    List<Element> extents = descendants(drawing, WP, "extent");
                    if (pictures.size() != 1 || extents.size() != 1) {
                        unverified.add("正文存在未覆盖的绘图、图表或组合图片"); continue;
                    }
                    JSONObject saved = new JSONObject(), position = new JSONObject(); position.putAll(location);
                    position.put("imageIndex", index++); saved.put("location", position);
                    List<Element> blips = descendants(pictures.get(0), A, "blip");
                    String id = blips.size() == 1 ? attr(blips.get(0), R, "embed") : null;
                    org.apache.poi.ooxml.POIXMLDocumentPart part = id == null ? null : run.getParent().getPart().getRelationById(id);
                    if (part instanceof XWPFPictureData) {
                        byte[] digest = MessageDigest.getInstance("SHA-256").digest(((XWPFPictureData) part).getData());
                        StringBuilder hash = new StringBuilder(); for (byte value : digest) hash.append(String.format("%02x", value & 255));
                        saved.put("contentHash", hash.toString());
                    }
                    saved.put("width", number(attr(extents.get(0), null, "cx")) / 36000);
                    saved.put("height", number(attr(extents.get(0), null, "cy")) / 36000);
                    Element anchor = child(drawing, WP, "anchor");
                    String wrap = "inline";
                    if (anchor != null) {
                        wrap = java.util.Arrays.asList("1", "true").contains(anchor.getAttribute("behindDoc")) ? "behind" : "inFront";
                        for (String[] mode : new String[][]{{"Square", "square"}, {"Tight", "tight"}, {"Through", "through"}, {"TopAndBottom", "topBottom"}})
                            if (child(anchor, WP, "wrap" + mode[0]) != null) wrap = mode[1];
                        for (String key : new String[]{"positionH", "positionV"}) {
                            Element placement = child(anchor, WP, key);
                            if (placement == null) continue;
                            JSONObject value = new JSONObject();
                            value.put("relativeTo", attr(placement, null, "relativeFrom"));
                            Element align = child(placement, WP, "align"), offset = child(placement, WP, "posOffset");
                            if (align != null) value.put("align", align.getTextContent());
                            if (offset != null) value.put("offset", number(offset.getTextContent()) / 36000);
                            saved.put(key, value);
                        }
                    }
                    saved.put("wrap", wrap);
                    Element fill = child(pictures.get(0), PIC, "blipFill"), crop = child(fill, A, "srcRect");
                    JSONObject cropState = new JSONObject();
                    for (String key : new String[]{"left", "top", "right", "bottom"}) {
                        String raw = attr(crop, null, key.substring(0, 1));
                        cropState.put(key, raw == null ? 0 : number(raw) / 1000);
                    }
                    saved.put("crop", cropState);
                    images.add(saved);
                }
            }
        } else if (element instanceof XWPFTable) {
            XWPFTable table = (XWPFTable) element;
            for (int r = 0; r < table.getNumberOfRows(); r++) for (int c = 0; c < table.getRow(r).getTableCells().size(); c++) {
                List<IBodyElement> content = table.getRow(r).getCell(c).getBodyElements();
                for (int p = 0; p < content.size(); p++) {
                    JSONObject position = new JSONObject(); position.putAll(location);
                    position.put("table", location.get("element")); position.put("row", r); position.put("col", c); position.put("cellElement", p);
                    collectImages(content.get(p), position, images, unverified);
                }
            }
        }
    }

    private static List<Element> activeDrawings(Element root, JSONArray unverified) {
        List<Element> result = new ArrayList<>();
        for (Node node = root == null ? null : root.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (!(node instanceof Element)) continue;
            Element element = (Element) node;
            if (W.equals(element.getNamespaceURI()) && "drawing".equals(element.getLocalName())) result.add(element);
            else if (MC.equals(element.getNamespaceURI()) && "AlternateContent".equals(element.getLocalName())) {
                Element selected = null;
                for (Element choice : children(element, MC, "Choice")) {
                    String requires = choice.getAttribute("Requires");
                    boolean supported = !requires.isEmpty();
                    for (String prefix : requires.split("\\s+")) {
                        String namespace = null;
                        for (Node parent = choice; parent != null; parent = parent.getParentNode())
                            if (parent instanceof Element && ((Element) parent).hasAttributeNS("http://www.w3.org/2000/xmlns/", prefix)) {
                                namespace = ((Element) parent).getAttributeNS("http://www.w3.org/2000/xmlns/", prefix); break;
                            }
                        if (!"http://schemas.microsoft.com/office/word/2010/wordprocessingGroup".equals(namespace)
                                && !"http://schemas.microsoft.com/office/word/2010/wordprocessingShape".equals(namespace)
                                && !W.equals(namespace) && !A.equals(namespace) && !PIC.equals(namespace)) supported = false;
                    }
                    if (supported) { selected = choice; break; }
                }
                if (selected == null) unverified.add("图片 AlternateContent 没有可解析的 DrawingML 分支");
                else result.addAll(activeDrawings(selected, unverified));
            }
        }
        return result;
    }
    private static List<Element> descendants(Element element, String ns, String name) {
        List<Element> result = new ArrayList<>();
        org.w3c.dom.NodeList nodes = element.getElementsByTagNameNS(ns, name);
        for (int i = 0; i < nodes.getLength(); i++) result.add((Element) nodes.item(i));
        return result;
    }

    private static String paragraphsText(List<IBodyElement> elements, String label, JSONArray unverified) {
        StringBuilder result = new StringBuilder();
        int index = 0;
        for (IBodyElement element : elements) {
            if (index++ > 0) result.append('\n');
            if (element instanceof XWPFParagraph) result.append(paragraphText((XWPFParagraph) element));
            else if (element instanceof XWPFTable) {
                XWPFTable table = (XWPFTable) element;
                for (int r=0;r<table.getNumberOfRows();r++) {
                    if(r>0) result.append('\n');
                    List<XWPFTableCell> cells=table.getRow(r).getTableCells();
                    for(int c=0;c<cells.size();c++) {
                        if(c>0) result.append('\t');
                        result.append(paragraphsText(cells.get(c).getBodyElements(),label,unverified));
                    }
                }
            }
            else unverified.add(label + " 存在非段落内容，未完整比较");
        }
        return result.toString();
    }
    private static void references(JSONObject document, XWPFDocument saved, JSONArray failures, JSONArray unverified) {
        JSONObject actual = new JSONObject();
        for (String key : new String[]{"notes", "bookmarks", "crossReferences"}) actual.put(key, new JSONArray());
        java.util.Map<String, JSONObject> bookmarkStarts = new java.util.HashMap<>();
        java.util.Set<Integer> footnotes = new HashSet<>(), endnotes = new HashSet<>();
        List<IBodyElement> body = saved.getBodyElements();
        for (int index = 0; index < body.size(); index++) {
            JSONObject location = new JSONObject(); location.put("element", index);
            referenceElement(body.get(index), location, saved, actual, bookmarkStarts, footnotes, endnotes, failures);
        }
        if (!bookmarkStarts.isEmpty()) failures.add("保存文件有未闭合的书签");
        if (saved.getFootnotes() != null && saved.getFootnotes().stream().filter(n -> normalNote(n)).count() != footnotes.size()
                || saved.getEndnotes() != null && saved.getEndnotes().stream().filter(n -> normalNote(n)).count() != endnotes.size())
            failures.add("保存文件有未引用的脚注或尾注");
        for (String key : actual.keySet()) {
            JSONArray expected = document.getJSONArray(key);
            JSONArray observed = actual.getJSONArray(key);
            if (expected == null) {
                if (!observed.isEmpty()) unverified.add("缺少 " + key + " 观察");
                continue;
            }
            List<JSONObject> normalized = new ArrayList<>();
            for (Object item : expected) {
                JSONObject value = (JSONObject) item;
                JSONObject semantic = new JSONObject();
                for (String field : new String[]{"name", "kind", "instruction", "text", "location", "endLocation"}) {
                    if (!value.containsKey(field)) continue;
                    if (value.get(field) instanceof JSONObject) {
                        JSONObject where = new JSONObject(); where.putAll(value.getJSONObject(field)); where.remove("paragraphId");
                        semantic.put(field, where);
                    } else if (value.get(field) != null) semantic.put(field, value.get(field));
                }
                normalized.add(semantic);
            }
            if (normalized.size() != observed.size() || !normalized.stream().allMatch(observed::remove))
                failures.add(key + " 的内容或锚点与实时状态不一致");
        }
    }

    private static boolean normalNote(XWPFAbstractFootnoteEndnote note) {
        String type = attr(root(note.getCTFtnEdn().getDomNode()), W, "type");
        return type == null || "normal".equals(type);
    }

    private static void referenceElement(IBodyElement element, JSONObject location, XWPFDocument saved, JSONObject result,
            java.util.Map<String, JSONObject> bookmarkStarts, Set<Integer> footnotes, Set<Integer> endnotes, JSONArray failures) {
        if (element instanceof XWPFTable) {
            List<XWPFTableRow> rows = ((XWPFTable) element).getRows();
            for (int r = 0; r < rows.size(); r++) {
                List<XWPFTableCell> cells = rows.get(r).getTableCells();
                for (int c = 0; c < cells.size(); c++) {
                    List<IBodyElement> contents = cells.get(c).getBodyElements();
                    for (int i = 0; i < contents.size(); i++) {
                        JSONObject cell = new JSONObject(); cell.putAll(location);
                        cell.put("row", r); cell.put("col", c); cell.put("cellElement", i);
                        referenceElement(contents.get(i), cell, saved, result, bookmarkStarts, footnotes, endnotes, failures);
                    }
                }
            }
        } else if (element instanceof XWPFParagraph) {
            Element paragraph = root(((XWPFParagraph) element).getCTP().getDomNode());
            String visible = paragraphText((XWPFParagraph) element);
            org.w3c.dom.NodeList nodes = paragraph.getElementsByTagNameNS(W, "*");
            java.util.Deque<JSONObject> fields = new java.util.ArrayDeque<>();
            int offset = 0;
            for (int i = 0; i < nodes.getLength(); i++) {
                Element node = (Element) nodes.item(i);
                String tag = node.getLocalName(), id = attr(node, W, "id");
                if ("t".equals(tag)) offset += xmlText(node).length();
                else if ("tab".equals(tag) || "br".equals(tag) || "cr".equals(tag)) offset++;
                else if ("bookmarkStart".equals(tag)) {
                    JSONObject entry = new JSONObject(); entry.put("name", attr(node, W, "name"));
                    entry.put("location", at(location, "start", offset)); bookmarkStarts.put(id, entry);
                } else if ("bookmarkEnd".equals(tag)) {
                    JSONObject entry = bookmarkStarts.remove(id);
                    if (entry == null) { failures.add("保存文件有未配对的书签结束标记"); continue; }
                    JSONObject start = entry.getJSONObject("location");
                    if (location.equals(withoutOffset(start, "start")) && offset <= visible.length())
                        entry.put("text", visible.substring(start.getIntValue("start"), offset));
                    entry.put("endLocation", at(location, "offset", offset)); result.getJSONArray("bookmarks").add(entry);
                } else if ("footnoteReference".equals(tag) || "endnoteReference".equals(tag)) {
                    int key = Integer.parseInt(id);
                    boolean footnote = "footnoteReference".equals(tag);
                    XWPFAbstractFootnoteEndnote note = footnote ? saved.getFootnoteByID(key) : saved.getEndnoteByID(key);
                    if (note == null) { failures.add("保存文件的注释锚点无法解析"); continue; }
                    (footnote ? footnotes : endnotes).add(key);
                    JSONObject value = new JSONObject(); value.put("location", at(location, "offset", offset));
                    value.put("kind", footnote ? "footnote" : "endnote");
                    value.put("text", note.getParagraphs().stream().map(DocumentSnapshotVerifier::paragraphText).collect(java.util.stream.Collectors.joining("\n")));
                    result.getJSONArray("notes").add(value);
                } else if ("fldChar".equals(tag)) {
                    String type = attr(node, W, "fldCharType");
                    if ("begin".equals(type)) {
                        JSONObject field = new JSONObject(); field.put("start", offset); field.put("instruction", ""); fields.push(field);
                    } else if ("end".equals(type) && !fields.isEmpty()) {
                        JSONObject field = fields.pop();
                        String instruction = field.getString("instruction").trim();
                        if (!instruction.matches("(?i)^(REF|PAGEREF)\\s.*")) continue;
                        int start = field.getIntValue("start"); field.remove("start");
                        JSONObject span = at(location, "start", start); span.put("end", offset);
                        field.put("instruction", instruction); field.put("location", span);
                        if (offset <= visible.length()) field.put("text", visible.substring(start, offset));
                        result.getJSONArray("crossReferences").add(field);
                    }
                } else if ("instrText".equals(tag) && !fields.isEmpty()) {
                    JSONObject field = fields.peek(); field.put("instruction", field.getString("instruction") + xmlText(node));
                }
            }
        }
    }

    private static JSONObject at(JSONObject location, String key, int offset) {
        JSONObject result = new JSONObject(); result.putAll(location); result.put(key, offset); return result;
    }

    private static JSONObject withoutOffset(JSONObject span, String key) {
        JSONObject result = new JSONObject(); result.putAll(span); result.remove(key); return result;
    }

    private static String xmlText(Element element) {
        StringBuilder result = new StringBuilder();
        for (Node node = element.getFirstChild(); node != null; node = node.getNextSibling())
            if (node.getNodeType() == Node.TEXT_NODE) result.append(node.getNodeValue());
        return result.toString();
    }

    private static String runText(XWPFRun run) {
        Element raw = root(run.getCTR().getDomNode());
        if (!run.isSmallCaps() && !run.isCapitalized() && child(raw, W, "footnoteReference") == null && child(raw, W, "endnoteReference") == null
                && child(raw, W, "footnoteRef") == null && child(raw, W, "endnoteRef") == null) return run.text();
        // POI renders caps and adds a synthetic footnote label. Read the original text and controls.
        StringBuilder result = new StringBuilder();
        for (Node node = raw.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (!(node instanceof Element) || !W.equals(node.getNamespaceURI())) continue;
            switch (node.getLocalName()) {
                case "t": result.append(xmlText((Element) node)); break;
                case "tab": result.append('\t'); break;
                case "br": case "cr": result.append('\n'); break;
                default: break;
            }
        }
        return result.toString();
    }

    private static String paragraphText(XWPFParagraph p) {
        Element paragraph = root(p.getCTP().getDomNode());
        if (paragraph.getElementsByTagNameNS(W, "sdt").getLength() > 0) return inlineText(paragraph);
        StringBuilder result = new StringBuilder(); for (XWPFRun run : p.getRuns()) result.append(runText(run)); return result.toString();
    }
    private static void equal(String expected, String actual, String label, JSONArray failures) {
        if (expected == null || actual == null || !normalized(expected).equals(normalized(actual))) failures.add(label + "与实时状态不一致");
    }
    private static String normalized(String text) { return text.replace("\r\n", "\n").replace('\r', '\n'); }
    private static double number(String value) { return value == null ? Double.NaN : Double.parseDouble(value); }
    private static String rgb(String value) { return value != null && value.matches("(?i)[0-9a-f]{6}") ? "#" + value : null; }
    private static boolean on(Element element) { String value = val(element); return value == null || !("0".equals(value) || "false".equals(value) || "off".equals(value)); }
    private static String val(Element element) { return attr(element, W, "val"); }
    private static String attr(Element element, String ns, String name) {
        if (element == null || !element.hasAttributeNS(ns, name)) return null;
        return element.getAttributeNS(ns, name);
    }
    private static Element root(Node node) {
        if (node instanceof Element) return (Element) node;
        for (Node item = node == null ? null : node.getFirstChild(); item != null; item = item.getNextSibling())
            if (item instanceof Element) return (Element) item;
        return null;
    }
    private static Element child(Element element, String ns, String name) {
        List<Element> found = children(element, ns, name); return found.isEmpty() ? null : found.get(0);
    }
    private static List<Element> children(Element element, String ns, String name) {
        List<Element> result = new ArrayList<>();
        for (Node node = element == null ? null : element.getFirstChild(); node != null; node = node.getNextSibling())
            if (node instanceof Element && ns.equals(node.getNamespaceURI()) && name.equals(node.getLocalName())) result.add((Element) node);
        return result;
    }
}
