package com.DocSystem.agent.office;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.io.ByteArrayInputStream;
import java.awt.Color;
import java.awt.geom.Rectangle2D;
import java.util.List;
import org.w3c.dom.Node;
import org.apache.poi.sl.usermodel.PaintStyle;
import org.apache.poi.common.usermodel.fonts.FontGroup;
import org.apache.poi.xslf.usermodel.XMLSlideShow;
import org.apache.poi.xslf.usermodel.XSLFShape;
import org.apache.poi.xslf.usermodel.XSLFSheet;
import org.apache.poi.xslf.usermodel.XSLFSlideMaster;
import org.apache.poi.xslf.usermodel.XSLFTheme;
import org.apache.poi.xslf.usermodel.XSLFSimpleShape;
import org.apache.poi.xslf.usermodel.XSLFGroupShape;
import org.apache.poi.xslf.usermodel.XSLFConnectorShape;
import org.apache.poi.xslf.usermodel.XSLFGraphicFrame;
import org.apache.poi.xslf.usermodel.XSLFPictureShape;
import org.apache.poi.xslf.usermodel.XSLFTable;
import org.apache.poi.xslf.usermodel.XSLFTableCell;
import org.apache.poi.xslf.usermodel.XSLFTextParagraph;
import org.apache.poi.xslf.usermodel.XSLFTextRun;
import org.apache.poi.xslf.usermodel.XSLFTextShape;
import org.openxmlformats.schemas.drawingml.x2006.main.CTRegularTextRun;
import org.openxmlformats.schemas.drawingml.x2006.main.CTFontCollection;
import org.openxmlformats.schemas.drawingml.x2006.main.CTFontScheme;
import org.openxmlformats.schemas.drawingml.x2006.main.CTTextCharacterProperties;
import org.openxmlformats.schemas.drawingml.x2006.main.CTTextParagraphProperties;

/** Compares observed slide objects in stacking order with independently parsed snapshot bytes. */
public final class PresentationSnapshotVerifier {
    private PresentationSnapshotVerifier() { }

    public static JSONObject verify(JSONObject document, byte[] bytes) throws Exception {
        if (document == null || !(document.get("slides") instanceof JSONArray)
                || !Boolean.TRUE.equals(document.get("full"))) throw new IllegalArgumentException("A full live presentation is required");
        JSONArray failures = new JSONArray();
        JSONArray unverified = new JSONArray();
        OfficeVerificationScope scope = new OfficeVerificationScope(document, "pptx");
        int checkedShapes = 0;
        int checkedImages = 0, checkedTables = 0, checkedEmptyShapes = 0, checkedCharts = 0;
        try (XMLSlideShow ppt = new XMLSlideShow(new ByteArrayInputStream(bytes))) {
            JSONArray slides = document.getJSONArray("slides");
            JSONObject size = document.getJSONObject("size");
            if (size != null) {
                org.openxmlformats.schemas.presentationml.x2006.main.CTSlideSize saved = ppt.getCTPresentation().getSldSz();
                if (saved == null || saved.getCx() != Math.round(size.getDoubleValue("width") * 12700)
                        || saved.getCy() != Math.round(size.getDoubleValue("height") * 12700))
                    failures.add("幻灯片尺寸与实时状态不一致");
            }
            JSONObject themeColors = document.getJSONObject("themeColors");
            JSONObject themeFonts = document.getJSONObject("themeFonts");
            if (themeColors != null || themeFonts != null) {
                java.util.Set<XSLFTheme> checked = new java.util.LinkedHashSet<>();
                JSONArray savedNames = new JSONArray(), savedFonts = new JSONArray();
                for (org.apache.poi.xslf.usermodel.XSLFSlide slide : ppt.getSlides()) {
                    XSLFTheme theme = slide.getTheme();
                    if (theme == null || !checked.add(theme)) continue;
                    org.openxmlformats.schemas.drawingml.x2006.main.CTBaseStyles elements = theme.getXmlObject().getThemeElements();
                    savedNames.add(elements.getClrScheme().getName());
                    org.openxmlformats.schemas.drawingml.x2006.main.CTFontScheme scheme = elements.getFontScheme();
                    JSONObject fonts = new JSONObject(); fonts.put("name", theme.getXmlObject().getName());
                    fonts.put("majorLatin", typeface(scheme.getMajorFont().getLatin()));
                    fonts.put("majorEastAsia", typeface(scheme.getMajorFont().getEa()));
                    fonts.put("minorLatin", typeface(scheme.getMinorFont().getLatin()));
                    fonts.put("minorEastAsia", typeface(scheme.getMinorFont().getEa()));
                    savedFonts.add(fonts);
                }
                if (themeColors != null && !savedNames.equals(themeColors.getJSONArray("names"))) failures.add("主题配色与实时状态不一致");
                if (themeFonts != null && !savedFonts.equals(themeFonts.getJSONArray("themes"))) failures.add("主题字体与实时状态不一致");
            }
            JSONArray masters = document.getJSONArray("masters");
            if (masters != null) verifyMasters(masters, ppt.getSlideMasters(), failures, unverified);
            if (slides.isEmpty()) unverified.add("没有可核验的幻灯片");
            if (document.containsKey("slideCount") && document.getIntValue("slideCount") != slides.size())
                failures.add("实时幻灯片读取不完整");
            if (ppt.getSlides().size() != slides.size()) failures.add("幻灯片数量与实时编辑器不一致");
            for (int s = 0; s < Math.min(slides.size(), ppt.getSlides().size()); s++) {
                JSONObject observed = slides.getJSONObject(s);
                if (observed.containsKey("hidden") && observed.getBooleanValue("hidden") == ppt.getSlides().get(s).getXmlObject().getShow())
                    failures.add("第 " + (s + 1) + " 页放映可见性与实时状态不一致");
                JSONObject layout = slides.getJSONObject(s).getJSONObject("layout");
                if (layout != null && !java.util.Objects.equals(layout.getString("name"), ppt.getSlides().get(s).getSlideLayout().getName()))
                    failures.add("第 " + (s + 1) + " 页版式与实时状态不一致");
                JSONObject notes = slides.getJSONObject(s).getJSONObject("notes");
                if (notes != null) {
                    java.util.List<String> savedNotes = new java.util.ArrayList<>();
                    JSONArray savedOtherNotes = new JSONArray();
                    org.apache.poi.xslf.usermodel.XSLFNotes pageNotes = ppt.getSlides().get(s).getNotes();
                    if (!notes.getBooleanValue("supported")) unverified.add("第 " + (s + 1) + " 页讲者备注存在未覆盖内容");
                    if (pageNotes != null) for (XSLFShape noteShape : pageNotes.getShapes()) {
                        if (noteShape.isPlaceholder() && noteShape.getPlaceholder() != org.apache.poi.sl.usermodel.Placeholder.BODY) continue;
                        if (!(noteShape instanceof XSLFTextShape)) { unverified.add("第 " + (s + 1) + " 页讲者备注存在非文字对象"); continue; }
                        String text = ((XSLFTextShape) noteShape).getText();
                        if (noteShape.isPlaceholder()) savedNotes.add(text);
                        else savedOtherNotes.add(normalized(text));
                    }
                    JSONArray otherNotes = notes.getJSONArray("otherText");
                    if (notes.getString("text") == null || !normalized(notes.getString("text")).equals(normalized(String.join("\n", savedNotes)))
                            || !(otherNotes == null ? savedOtherNotes.isEmpty() : savedOtherNotes.equals(otherNotes)))
                        failures.add("第 " + (s + 1) + " 页讲者备注文字与实时状态不一致");
                }
                JSONObject background = slides.getJSONObject(s).getJSONObject("background");
                if (background != null && !backgroundPaintMatches(background, ppt.getSlides().get(s), "第 " + (s+1) + " 页背景", unverified))
                    failures.add("第 " + (s+1) + " 页背景颜色或透明度不一致");
                if (background != null && background.get("fill") != null) {
                    Color fill = ppt.getSlides().get(s).getBackground() == null ? null
                            : ppt.getSlides().get(s).getBackground().getFillColor();
                    if (!sameColor(background.getString("fill"), fill)) failures.add("第 " + (s + 1) + " 页背景与实时状态不一致");
                }
                JSONArray shapes = slides.getJSONObject(s).getJSONArray("shapes");
                List<XSLFShape> actual = new java.util.ArrayList<>();
                flatten(ppt.getSlides().get(s).getShapes(), actual);
                if (actual.size() != shapes.size()) { failures.add("第 " + (s + 1) + " 页对象数量不一致"); continue; }
                for (int i = 0; i < shapes.size(); i++) {
                    JSONObject expected = shapes.getJSONObject(i);
                    String id = expected.getString("id");
                    String label = "第 " + (s + 1) + " 页对象 " + i;
                    XSLFShape actualShape = actual.get(i);
                    if (!structureMatches(shapes, actual, i)) failures.add(label + " 的组合关系与实时状态不一致");
                    Rectangle2D bounds = bounds(actualShape);
                    String[] axes = {"x", "y", "width", "height"};
                    double[] values = bounds == null ? null : new double[]{bounds.getX(), bounds.getY(), bounds.getWidth(), bounds.getHeight()};
                    for (int a = 0; a < axes.length; a++) {
                        if (expected.get(axes[a]) == null) continue;
                        if (bounds == null) {
                            if (scope.changed(id, null, axes[a])) unverified.add(label + " 的 " + axes[a] + " 无法解析");
                            continue;
                        }
                        double value = expected.getDoubleValue(axes[a]);
                        if (!Double.isFinite(value) || Math.abs(value - values[a]) > 0.001)
                            failures.add(label + " 的 " + axes[a] + " 与实时状态不一致（单位 pt）");
                    }
                    if (expected.get("rotation") != null) {
                        Double rotation = actualShape instanceof XSLFSimpleShape ? ((XSLFSimpleShape) actualShape).getRotation()
                                : actualShape instanceof XSLFGraphicFrame ? ((XSLFGraphicFrame) actualShape).getRotation()
                                : actualShape instanceof XSLFGroupShape ? ((XSLFGroupShape) actualShape).getRotation() : null;
                        double value = expected.getDoubleValue("rotation");
                        if (rotation == null) {
                            if (scope.changed(id, null, "rotation")) unverified.add(label + " 的旋转无法解析");
                        }
                        else if (!Double.isFinite(value) || Math.abs(((value - rotation) % 360 + 540) % 360 - 180) > 0.001)
                            failures.add(label + " 的旋转角度与实时状态不一致");
                    }
                    org.w3c.dom.Node xml = actualShape.getXmlObject().getDomNode();
                    String preset = expected.getString("shapeType");
                    if (preset != null && actualShape instanceof XSLFSimpleShape) {
                        org.w3c.dom.Node geometry = paintElement(xml, "spPr", "prstGeom");
                        if (!preset.equals(attribute(geometry, "prst", null))) failures.add(label + " 的形状类型与实时状态不一致");
                    }
                    for (String axis : new String[]{"flipH", "flipV"}) if (expected.containsKey(axis)
                            && expected.getBooleanValue(axis) != flipped(actualShape, "flipH".equals(axis)))
                        failures.add(label + " 的翻转方向与实时状态不一致");
                    if (expected.getJSONObject("start") != null && (!lineMatches(expected, actualShape, bounds, xml)))
                        failures.add(label + " 的线端点或箭头与实时状态不一致");
                    JSONObject style = expected.getJSONObject("style");
                    if (style != null && actualShape instanceof XSLFSimpleShape) {
                        XSLFSimpleShape simple = (XSLFSimpleShape) actualShape;
                        Node spPr = paintElement(simple.getXmlObject().getDomNode(), "spPr");
                        Node line = paintElement(spPr, "ln");
                        if (style.getJSONObject("fillPaint") != null && expected.getJSONObject("start") == null
                                && !shapePaintMatches(style.getJSONObject("fillPaint"), simple.getFillStyle().getPaint(), spPr,
                                        simple.getSheet(), label + "填充", unverified))
                            failures.add(label + " 的填充颜色或透明度不一致");
                        if (style.getString("lineDash") != null && !style.getString("lineDash").equals(attribute(paintElement(line, "prstDash"), "val", "solid")))
                            failures.add(label + " 的描边线型不一致");
                        if (!decorationMatches(style, line, "start", "headEnd") || !decorationMatches(style, line, "end", "tailEnd"))
                            failures.add(label + " 的箭头类型或大小不一致");
                        if (style.containsKey("shadow") && !shadowMatches(style.getJSONObject("shadow"), paintElement(spPr, "effectLst", "outerShdw"), label, unverified))
                            failures.add(label + " 的外阴影不一致");
                        if (style.getJSONObject("linePaint") != null && !paintMatches(style.getJSONObject("linePaint"), simple.getStrokeStyle().getPaint(),
                                paintElement(simple.getXmlObject().getDomNode(), "spPr", "ln", "solidFill"), label + "描边", unverified))
                            failures.add(label + " 的描边颜色或透明度不一致");
                        if (expected.getJSONObject("start") == null && style.get("fill") != null && !sameColor(style.getString("fill"), simple.getFillColor()))
                            failures.add(label + " 的填充与实时状态不一致");
                        if (style.get("lineColor") != null && !sameColor(style.getString("lineColor"), simple.getLineColor()))
                            failures.add(label + " 的描边颜色与实时状态不一致");
                        if (style.get("lineWidth") != null && (!Double.isFinite(style.getDoubleValue("lineWidth"))
                                || Math.abs(style.getDoubleValue("lineWidth") - simple.getLineWidth()) > 0.01))
                            failures.add(label + " 的描边宽度与实时状态不一致（单位 pt）");
                    } else if (style != null && !"chart".equals(expected.getString("type")) && (style.get("fill") != null || style.get("lineColor") != null
                            || style.get("lineWidth") != null)) unverified.add(label + " 的形状样式无法解析");
                    if (expected.containsKey("hyperlink")) {
                        Node nv = xml.getFirstChild();
                        Node link = paintElement(nv, "cNvPr", "hlinkClick");
                        if (!java.util.Objects.equals(linkDestination(expected.getJSONObject("hyperlink")), savedHyperlink(link, actualShape.getSheet())))
                            failures.add(label + " 的对象超链接目标不一致");
                    }
                    if ("chart".equals(expected.getString("type"))) {
                        JSONObject chart = expected.getJSONObject("chart");
                        if (chart == null || "unsupported".equals(chart.getString("chartType"))) unverified.add(label + " 的图表类型未覆盖");
                        else if (chartMatches(chart, actualShape)) checkedCharts++;
                        else failures.add(label + " 的图表、数据或内嵌工作簿不一致");
                        continue;
                    }
                    if ("image".equals(expected.getString("type"))) {
                        if (!(actualShape instanceof XSLFPictureShape)) failures.add(label + " 不是图片");
                        else if (expected.getString("imageHash") == null) unverified.add(label + " 缺少图片内容摘要");
                        else {
                            XSLFPictureShape picture = (XSLFPictureShape) actualShape;
                            if (picture.getPictureData() == null) unverified.add(label + " 的图片内容无法解析");
                            else {
                                if (!pictureHash(picture).equals(expected.getString("imageHash"))) failures.add(label + " 图片内容与实时状态不一致");
                                else checkedImages++;
                            }
                        }
                        continue;
                    }
                    if ("table".equals(expected.getString("type"))) {
                        if (!(actualShape instanceof XSLFTable)) failures.add(label + " 不是表格");
                        else if (tableMatches(expected.getJSONObject("table"), (XSLFTable) actualShape, label, unverified)) checkedTables++;
                        else failures.add(label + " 的表格内容、尺寸或格式与实时状态不一致");
                        continue;
                    }
                    if ("group".equals(expected.getString("type"))) continue;
                    if ("shape".equals(expected.getString("type")) && preset != null && !expected.containsKey("text")
                            && !expected.getBooleanValue("unsupported") && actualShape instanceof XSLFSimpleShape) {
                        if (actualShape instanceof XSLFTextShape && !((XSLFTextShape) actualShape).getText().isEmpty())
                            failures.add(label + " 出现未观察到的文字");
                        else checkedEmptyShapes++;
                        continue;
                    }
                    if (expected.getBooleanValue("unsupported") || !expected.containsKey("text")) {
                        if (scope.changedObject(id, null)) unverified.add(label + " 的内容未覆盖");
                        continue;
                    }
                    if (!(actual.get(i) instanceof XSLFTextShape)) { failures.add(label + " 不是文本对象"); continue; }
                    XSLFTextShape shape = (XSLFTextShape) actual.get(i);
                    boolean matches = textMatches(expected, shape, label, unverified, scope.changed(expected.getString("id"), null, "color"));
                    if (!matches) failures.add(label + " 的文字或文字格式与实时状态不一致");
                    else checkedShapes++;
                }
            }
            JSONObject result = new JSONObject(true);
            if (checkedShapes + checkedImages + checkedTables + checkedEmptyShapes + checkedCharts == 0) unverified.add("没有完成核验的文稿对象");
            result.put("status", !failures.isEmpty() ? "MISMATCH" : unverified.isEmpty() ? "VERIFIED" : "INCOMPLETE");
            result.put("scope", "PPTX_SNAPSHOT_TEXT_AND_FORMAT");
            scope.describe(result);
            result.put("slideCount", ppt.getSlides().size()); result.put("checkedTextShapes", checkedShapes);
            result.put("checkedImages", checkedImages); result.put("checkedTables", checkedTables);
            result.put("checkedEmptyShapes", checkedEmptyShapes); result.put("checkedCharts", checkedCharts);
            result.put("objectScope", "OBSERVED_STACKING_ORDER_GROUP_MEMBERS_PRESET_LINE_ENDS_ROTATION_FLIPS_IMAGES_AND_TABLE_CELLS");
            result.put("unverified", unverified);
            result.put("formatScope", "OBSERVED_RUN_PARAGRAPH_AND_TEXT_BOX_PROPERTIES");
            result.put("geometryScope", "OBSERVED_SHAPE_BOUNDS_PT_TOLERANCE_0.001");
            result.put("shapeStyleScope", "OBSERVED_FILL_STROKE_ARROW_SHADOW_AND_BACKGROUND");
            result.put("listScope", "OBSERVED_LIST_TYPE_LEVEL_NUMBER_SCHEME_START_AND_BULLET_CHARACTER");
            result.put("notesScope", "OBSERVED_SPEAKER_TEXT_NOT_FORMATTING_OR_DYNAMIC_PLACEHOLDERS");
            result.put("failures", failures); result.put("visualReview", "NOT_PERFORMED");
            result.put("excludedProperties", new JSONArray(java.util.Arrays.asList(
                    "动画、切换效果及复杂母版行为",
                    "图片型项目符号及未观察的编号字体、颜色和尺寸",
                    "讲者备注的格式和动态占位符",
                    "渐变路径细节、图片裁剪与平铺参数、非 RGB 复杂填充的颜色来源及继承的颜色变换顺序",
                    "实际渲染效果及外部 PowerPoint/WPS 的显示一致性")));
            return result;
        }
    }

    private static String typeface(org.openxmlformats.schemas.drawingml.x2006.main.CTTextFont font) {
        return font == null ? "" : font.getTypeface();
    }

    private static void verifyMasters(JSONArray observed, List<XSLFSlideMaster> saved, JSONArray failures, JSONArray unverified) throws Exception {
        if (observed.size() != saved.size()) { failures.add("幻灯片母版数量与实时状态不一致"); return; }
        for (int i = 0; i < saved.size(); i++) {
            JSONObject master = observed.getJSONObject(i);
            XSLFSlideMaster actual = saved.get(i);
            org.w3c.dom.Node root = actual.getXmlObject().getDomNode();
            String label = "第 " + (i + 1) + " 个幻灯片母版";
            if (!master.getString("name").equals(attribute(paintElement(root, "cSld"), "name", ""))) failures.add(label + "名称不一致");
            for (String kind : new String[]{"title", "body"}) {
                JSONObject style = master.getJSONObject("styles").getJSONObject(kind);
                org.w3c.dom.Node props = paintElement(root, "txStyles", kind + "Style", "lvl1pPr", "defRPr");
                String size = attribute(props, "sz", null), bold = attribute(props, "b", null);
                String color = attribute(paintElement(props, "solidFill", "srgbClr"), "val", "");
                if (style.get("size") != null && (size == null || Math.abs(Double.parseDouble(size) / 100 - style.getDoubleValue("size")) > .01)
                        || style.get("bold") != null && (bold == null || style.getBooleanValue("bold") != ("1".equals(bold) || "true".equals(bold)))
                        || style.get("color") != null && !style.getString("color").equalsIgnoreCase("#" + color)) failures.add(label + "的" + kind + "默认格式不一致");
            }
            if (!backgroundPaintMatches(master.getJSONObject("background"), actual, label + "背景", unverified)) failures.add(label + "背景样式不一致");
            String fill = master.getJSONObject("background").getString("fill");
            if (fill != null && !sameColor(fill, actual.getBackground() == null ? null : actual.getBackground().getFillColor())) failures.add(label + "背景不一致");
            JSONArray objects = master.getJSONArray("objects");
            List<XSLFShape> shapes = actual.getShapes();
            if (objects.size() != shapes.size()) { failures.add(label + "的对象数量不一致"); continue; }
            for (int j = 0; j < shapes.size(); j++) {
                JSONObject object = objects.getJSONObject(j);
                if (!object.getBooleanValue("editable")) continue;
                XSLFShape shape = shapes.get(j);
                Rectangle2D box = bounds(shape);
                if (box == null || Math.abs(box.getX() - object.getDoubleValue("x")) > .001
                        || Math.abs(box.getY() - object.getDoubleValue("y")) > .001
                        || Math.abs(box.getWidth() - object.getDoubleValue("width")) > .001
                        || Math.abs(box.getHeight() - object.getDoubleValue("height")) > .001) failures.add(label + "的对象位置或大小不一致");
                if ("image".equals(object.getString("type"))) {
                    if (!(shape instanceof XSLFPictureShape) || ((XSLFPictureShape) shape).getPictureData() == null
                            || !java.util.Objects.equals(object.getString("imageHash"), pictureHash((XSLFPictureShape) shape))) failures.add(label + "的图片内容不一致");
                }
            }
        }
    }

    private static String pictureHash(XSLFPictureShape picture) throws Exception {
        return imageHash(picture.getPictureData().getData());
    }

    private static String imageHash(byte[] bytes) throws Exception {
        byte[] digest = java.security.MessageDigest.getInstance("SHA-256").digest(bytes);
        StringBuilder hash = new StringBuilder();
        for (byte value : digest) hash.append(String.format("%02x", value & 255));
        return hash.toString();
    }

    private static void flatten(List<XSLFShape> source, List<XSLFShape> target) {
        for (XSLFShape shape : source) {
            target.add(shape);
            if (shape instanceof XSLFGroupShape) flatten(((XSLFGroupShape) shape).getShapes(), target);
        }
    }

    private static boolean structureMatches(JSONArray observed, List<XSLFShape> saved, int index) {
        JSONObject expected = observed.getJSONObject(index);
        XSLFShape shape = saved.get(index);
        if ("group".equals(expected.getString("type")) != (shape instanceof XSLFGroupShape)) return false;
        String parent = shape.getParent() instanceof XSLFGroupShape
                ? observed.getJSONObject(saved.indexOf(shape.getParent())).getString("id") : null;
        if (!java.util.Objects.equals(parent, expected.getString("groupId"))) return false;
        if (!(shape instanceof XSLFGroupShape)) return true;
        JSONArray members = new JSONArray();
        for (XSLFShape member : ((XSLFGroupShape) shape).getShapes()) members.add(observed.getJSONObject(saved.indexOf(member)).getString("id"));
        return members.equals(expected.getJSONArray("memberIds"));
    }

    private static Rectangle2D bounds(XSLFShape shape) {
        return shape instanceof XSLFSimpleShape ? ((XSLFSimpleShape) shape).getAnchor()
                : shape instanceof XSLFGroupShape ? ((XSLFGroupShape) shape).getAnchor()
                : shape instanceof XSLFGraphicFrame ? ((XSLFGraphicFrame) shape).getAnchor() : null;
    }

    private static String attribute(org.w3c.dom.Node node, String name, String fallback) {
        org.w3c.dom.Node value = node == null ? null : node.getAttributes().getNamedItem(name);
        return value == null ? fallback : value.getNodeValue();
    }

    private static boolean flipped(XSLFShape shape, boolean horizontal) {
        if (shape instanceof XSLFSimpleShape) return horizontal ? ((XSLFSimpleShape) shape).getFlipHorizontal() : ((XSLFSimpleShape) shape).getFlipVertical();
        if (shape instanceof XSLFGroupShape) return horizontal ? ((XSLFGroupShape) shape).getFlipHorizontal() : ((XSLFGroupShape) shape).getFlipVertical();
        return shape instanceof XSLFGraphicFrame && (horizontal ? ((XSLFGraphicFrame) shape).getFlipHorizontal() : ((XSLFGraphicFrame) shape).getFlipVertical());
    }

    private static void orient(java.awt.geom.Point2D point, XSLFShape shape, Rectangle2D box, double degrees) {
        double cx = box.getCenterX(), cy = box.getCenterY();
        point.setLocation(flipped(shape, true) ? 2 * cx - point.getX() : point.getX(), flipped(shape, false) ? 2 * cy - point.getY() : point.getY());
        java.awt.geom.AffineTransform.getRotateInstance(Math.toRadians(degrees), cx, cy).transform(point, point);
    }

    private static boolean lineMatches(JSONObject observed, XSLFShape shape, Rectangle2D box, org.w3c.dom.Node xml) {
        if (!(shape instanceof XSLFSimpleShape) || box == null || "straightConnector1".equals(observed.getString("shapeType"))
                && !(shape instanceof XSLFConnectorShape)) return false;
        for (String side : new String[]{"start", "end"}) {
            boolean start = "start".equals(side);
            org.w3c.dom.Node decoration = paintElement(xml, "spPr", "ln", start ? "headEnd" : "tailEnd");
            if (!attribute(decoration, "type", "none").equals(observed.getString(side + "Arrow"))) return false;
            java.awt.geom.Point2D point = new java.awt.geom.Point2D.Double(start ? box.getMinX() : box.getMaxX(), start ? box.getMinY() : box.getMaxY());
            orient(point, shape, box, ((XSLFSimpleShape) shape).getRotation());
            for (XSLFShape child = shape; child.getParent() instanceof XSLFGroupShape; ) {
                XSLFGroupShape group = (XSLFGroupShape) child.getParent();
                Rectangle2D outer = group.getAnchor(), inner = group.getInteriorAnchor();
                point.setLocation(outer.getX() + (point.getX() - inner.getX()) * (inner.getWidth() == 0 ? 1 : outer.getWidth() / inner.getWidth()),
                        outer.getY() + (point.getY() - inner.getY()) * (inner.getHeight() == 0 ? 1 : outer.getHeight() / inner.getHeight()));
                orient(point, group, outer, group.getRotation());
                child = group;
            }
            JSONObject expected = observed.getJSONObject(side);
            if (!(Math.abs(point.getX() - expected.getDoubleValue("x")) <= 0.001
                    && Math.abs(point.getY() - expected.getDoubleValue("y")) <= 0.001)) return false;
        }
        return true;
    }

    private static boolean tableMatches(JSONObject expected, XSLFTable actual, String label, JSONArray unverified) {
        if (expected == null || expected.getJSONArray("rows") == null
                || expected.getIntValue("rowCount") != actual.getNumberOfRows()
                || expected.getIntValue("columnCount") != actual.getNumberOfColumns()) return false;
        JSONArray widths = expected.getJSONArray("columnWidths"), rows = expected.getJSONArray("rows");
        if (rows.size() != actual.getNumberOfRows()) return false;
        if (widths != null) {
            if (widths.size() != actual.getNumberOfColumns()) return false;
            for (int c = 0; c < widths.size(); c++) if (widths.get(c) != null
                    && Math.abs(widths.getDoubleValue(c) - actual.getColumnWidth(c)) > 0.01) return false;
        }
        for (int r = 0; r < rows.size(); r++) {
            JSONObject row = rows.getJSONObject(r); JSONArray cells = row.getJSONArray("cells");
            if (cells == null || cells.size() != actual.getRows().get(r).getCells().size()) return false;
            if (row.get("height") != null && Math.abs(row.getDoubleValue("height") - actual.getRowHeight(r)) > 0.01) return false;
            for (int c = 0; c < cells.size(); c++) {
                JSONObject cell = cells.getJSONObject(c); XSLFTableCell saved = actual.getCell(r, c);
                String cellLabel = label + " 单元格 " + r + "," + c;
                if (saved == null) return false;
                org.w3c.dom.Node tc = saved.getXmlObject().getDomNode();
                if (cell.containsKey("gridSpan")) {
                    if (cell.getIntValue("gridSpan") != saved.getGridSpan() || cell.getIntValue("rowSpan") != saved.getRowSpan()
                            || cell.getBooleanValue("hMerge") != positiveAttribute(tc, "hMerge")
                            || cell.getBooleanValue("vMerge") != positiveAttribute(tc, "vMerge")) return false;
                } else if (saved.getGridSpan() > 1 || saved.getRowSpan() > 1 || saved.isMerged()) {
                    unverified.add(cellLabel + " 的合并关系未覆盖");
                }
                if (cell.getBooleanValue("hMerge")) {
                    if (!saved.getText().isEmpty()) return false;
                } else if (!textMatches(cell, saved, cellLabel, unverified)) return false;
                if (cell.containsKey("borders") && !tableBordersMatch(cell.getJSONObject("borders"), saved, tc, cellLabel, unverified)) return false;
                if (cell.get("fill") != null || cell.getJSONObject("fillPaint") != null) {
                    org.w3c.dom.Node properties = saved.getXmlObject().getDomNode();
                    boolean noFill = false;
                    for (org.w3c.dom.Node child = properties.getFirstChild(); child != null; child = child.getNextSibling())
                        if ("tcPr".equals(child.getLocalName())) for (org.w3c.dom.Node paint = child.getFirstChild(); paint != null; paint = paint.getNextSibling())
                            if ("noFill".equals(paint.getLocalName())) noFill = true;
                    // POI's table-style resolver can return a theme fill even with explicit a:noFill.
                    if (cell.getJSONObject("fillPaint") != null && !paintMatches(cell.getJSONObject("fillPaint"), noFill ? null : saved.getFillStyle().getPaint(),
                            paintElement(properties, "tcPr", "solidFill"), cellLabel + "底色",unverified)) return false;
                    if (cell.get("fill") != null && !sameColor(cell.getString("fill"), noFill ? null : saved.getFillColor())) return false;
                }
                String alignment = saved.getVerticalAlignment() == null ? null : saved.getVerticalAlignment().name().toLowerCase(java.util.Locale.ROOT);
                if ("middle".equals(alignment)) alignment = "center";
                if (cell.get("verticalAlignment") != null && !cell.getString("verticalAlignment").equals(alignment)) return false;
            }
        }
        return true;
    }

    private static boolean positiveAttribute(org.w3c.dom.Node node, String name) {
        String value = attribute(node, name, "0");
        return "1".equals(value) || "true".equals(value);
    }

    private static boolean tableBordersMatch(JSONObject expected, XSLFTableCell cell, org.w3c.dom.Node tc,
            String label, JSONArray unverified) {
        String[] names = {"left", "top", "right", "bottom"}, tags = {"lnL", "lnT", "lnR", "lnB"};
        for (int i = 0; i < names.length; i++) {
            JSONObject border = expected.getJSONObject(names[i]);
            org.w3c.dom.Node line = paintElement(tc, "tcPr", tags[i]);
            if (border == null) {
                if (line != null) return false;
                continue;
            }
            if (line == null) return false;
            org.apache.poi.sl.usermodel.TableCell.BorderEdge side = org.apache.poi.sl.usermodel.TableCell.BorderEdge.valueOf(names[i]);
            JSONObject paint = border.getJSONObject("paint");
            if (paint != null && "none".equals(paint.getString("kind"))) {
                if (paintElement(line, "noFill") == null) return false;
                continue;
            }
            if (Math.round(border.getDoubleValue("width") * 12700) != Long.parseLong(attribute(line, "w", "12700"))
                    || !border.getString("dash").equals(attribute(paintElement(line, "prstDash"), "val", "solid"))) return false;
            if (paint != null) {
                org.apache.poi.sl.usermodel.StrokeStyle stroke = cell.getBorderStyle(side);
                if (!paintMatches(paint, stroke == null ? null : stroke.getPaint(), paintElement(line, "solidFill"), label + "边框", unverified)) return false;
            } else if (border.getString("color") != null && !sameColor(border.getString("color"), cell.getBorderColor(side))) return false;
        }
        return true;
    }

    private static final String CHART_NS = "http://schemas.openxmlformats.org/drawingml/2006/chart";
    private static final String REL_NS = "http://schemas.openxmlformats.org/officeDocument/2006/relationships";

    private static java.util.List<Node> chartChildren(Node node, String name) {
        java.util.List<Node> result = new java.util.ArrayList<>();
        for (Node child = node == null ? null : node.getFirstChild(); child != null; child = child.getNextSibling()) {
            if (name.equals(child.getLocalName()) && CHART_NS.equals(child.getNamespaceURI())) result.add(child);
        }
        return result;
    }

    private static Node chartChild(Node node, String name) {
        java.util.List<Node> children = chartChildren(node, name);
        return children.isEmpty() ? null : children.get(0);
    }

    private static String relatedId(Node node) {
        Node id = node.getAttributes().getNamedItemNS(REL_NS, "id");
        return id == null ? "" : id.getNodeValue();
    }

    private static JSONObject savedHyperlink(Node link, XSLFSheet sheet) {
        if (link == null) return null;
        JSONObject result = new JSONObject();
        org.apache.poi.openxml4j.opc.PackageRelationship relation = sheet.getPackagePart().getRelationship(relatedId(link));
        String action = attribute(link, "action", "");
        if (relation != null && relation.getTargetMode() == org.apache.poi.openxml4j.opc.TargetMode.EXTERNAL
                && (REL_NS + "/hyperlink").equals(relation.getRelationshipType())) {
            result.put("url", relation.getTargetURI().toString());
        } else if (relation != null && "ppaction://hlinksldjump".equals(action) && (REL_NS + "/slide").equals(relation.getRelationshipType())) {
            int index = sheet.getSlideShow().getSlides().indexOf(sheet.getRelationById(relatedId(link)));
            if (index >= 0) result.put("targetSlide", index);
        } else if (action.startsWith("ppaction://hlinkshowjump")) result.put("url", action);
        return result;
    }

    private static JSONObject linkDestination(JSONObject link) {
        if (link == null) return null;
        JSONObject result = new JSONObject();
        for (String key : new String[]{"url", "targetSlide"}) if (link.containsKey(key)) result.put(key, link.get(key));
        return result;
    }

    private static boolean hyperlinkRunsMatch(JSONArray expected, XSLFTextParagraph paragraph, XSLFSheet sheet) {
        if (expected == null) return true;
        int offset = 0, index = 0;
        for (XSLFTextRun run : paragraph.getTextRuns()) {
            int length = run.getRawText() == null ? 0 : normalized(run.getRawText()).length();
            if (length == 0) continue;
            JSONObject actual = savedHyperlink(paintElement(run.getXmlObject().getDomNode(), "rPr", "hlinkClick"), sheet);
            int limit = offset + length;
            while (offset < limit) {
                JSONObject link = index < expected.size() ? expected.getJSONObject(index) : null;
                boolean linked = link != null && offset >= link.getIntValue("start");
                if (!java.util.Objects.equals(actual, linked ? linkDestination(link) : null)) return false;
                offset = link == null ? limit : Math.min(limit, link.getIntValue(linked ? "end" : "start"));
                if (linked && offset == link.getIntValue("end")) index++;
            }
        }
        return index == expected.size();
    }

    private static boolean chartMatches(JSONObject observed, XSLFShape frame) throws Exception {
        Node data = paintElement(frame.getXmlObject().getDomNode(), "graphic", "graphicData");
        Node ref = chartChild(data, "chart");
        if (ref == null || !(frame.getSheet().getRelationById(relatedId(ref)) instanceof org.apache.poi.xslf.usermodel.XSLFChart)) return false;
        org.apache.poi.xslf.usermodel.XSLFChart chart = (org.apache.poi.xslf.usermodel.XSLFChart) frame.getSheet().getRelationById(relatedId(ref));
        Node root = chart.getCTChart().getDomNode(), area = chartChild(root, "plotArea");
        String type = observed.getString("chartType");
        String plotName = "column".equals(type) ? "barChart" : type + "Chart";
        Node plot = chartChild(area, plotName);
        if (plot == null) return false;
        if ("column".equals(type) && (!"col".equals(attribute(chartChild(plot, "barDir"), "val", ""))
                || !"clustered".equals(attribute(chartChild(plot, "grouping"), "val", "clustered")))) return false;
        if ("line".equals(type) && !"standard".equals(attribute(chartChild(plot, "grouping"), "val", "standard"))) return false;
        if (!java.util.Objects.equals(observed.getString("title"), chartTitle(chartChild(root, "title")))) return false;
        Node legend = chartChild(root, "legend");
        String position = legend == null ? "none" : attribute(chartChild(legend, "legendPos"), "val", "b");
        switch (position) {
            case "l": position = "left"; break;
            case "r": position = "right"; break;
            case "t": position = "top"; break;
            case "b": position = "bottom"; break;
        }
        if (!"other".equals(observed.getString("legend")) && !position.equals(observed.getString("legend"))) return false;
        Node catAxis = chartChild(area, "catAx"), valAxis = chartChild(area, "valAx");
        if (!java.util.Objects.equals(observed.getString("xAxisTitle"), chartTitle(chartChild(catAxis, "title")))
                || !java.util.Objects.equals(observed.getString("yAxisTitle"), chartTitle(chartChild(valAxis, "title")))) return false;
        JSONArray series = observed.getJSONArray("series");
        List<Node> saved = chartChildren(plot, "ser");
        if (saved.size() != series.size()) return false;
        boolean labels = chartLabels(plot);
        if (!chart.getCTChartSpace().isSetExternalData()) return false;
        String workbookId = chart.getCTChartSpace().getExternalData().getId();
        org.apache.poi.openxml4j.opc.PackagePart part = chart.getPackagePart();
        org.apache.poi.openxml4j.opc.PackageRelationship workbookRelation = part.getRelationship(workbookId);
        if (workbookRelation == null || !(REL_NS + "/package").equals(workbookRelation.getRelationshipType())) return false;
        try (org.apache.poi.xssf.usermodel.XSSFWorkbook workbook = new org.apache.poi.xssf.usermodel.XSSFWorkbook(part.getRelatedPart(workbookRelation).getInputStream())) {
            for (int i = 0; i < series.size(); i++) {
                JSONObject wanted = series.getJSONObject(i); Node actual = saved.get(i);
                labels |= chartLabels(actual);
                Node color = paintElement(chartChild(actual, "spPr"), "solidFill", "srgbClr");
                if ("line".equals(type)) color = paintElement(chartChild(actual, "spPr"), "ln", "solidFill", "srgbClr");
                if (wanted.getString("color") != null && !wanted.getString("color").equalsIgnoreCase("#" + attribute(color, "val", ""))) return false;
                if (!chartCells(workbook, chartChild(actual, "tx"), java.util.Collections.singletonList(wanted.getString("name")), false)
                        || !chartCells(workbook, chartChild(actual, "cat"), wanted.getJSONArray("categories"), false)
                        || !chartCells(workbook, chartChild(actual, "val"), wanted.getJSONArray("values"), true)) return false;
            }
        }
        return labels == observed.getBooleanValue("dataLabels");
    }

    private static boolean chartLabels(Node plot) {
        Node labels = chartChild(plot, "dLbls");
        for (String field : new String[]{"showVal", "showCatName", "showSerName", "showLegendKey", "showBubbleSize"}) {
            String value = attribute(chartChild(labels, field), "val", "0");
            if ("1".equals(value) || "true".equals(value)) return true;
        }
        return false;
    }

    private static String chartTitle(Node title) {
        if (title == null) return null;
        Node rich = chartChild(chartChild(title, "tx"), "rich");
        if (!(rich instanceof org.w3c.dom.Element)) return "";
        org.w3c.dom.NodeList runs = ((org.w3c.dom.Element) rich).getElementsByTagNameNS("http://schemas.openxmlformats.org/drawingml/2006/main", "t");
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < runs.getLength(); i++) text.append(nodeText(runs.item(i)));
        return text.toString();
    }

    private static String nodeText(Node node) {
        if (node == null) return "";
        StringBuilder text = new StringBuilder();
        for (Node child = node.getFirstChild(); child != null; child = child.getNextSibling()) {
            if (child.getNodeType() == Node.TEXT_NODE) text.append(child.getNodeValue());
        }
        return text.toString();
    }

    private static boolean chartCells(org.apache.poi.xssf.usermodel.XSSFWorkbook book, Node field, List<?> expected, boolean numeric) {
        Node ref = chartChild(field, numeric ? "numRef" : "strRef");
        if (!numeric && ref == null) ref = chartChild(field, "numRef");
        Node cache = chartChild(ref, "strCache");
        if (cache == null) cache = chartChild(ref, "numCache");
        String formula = nodeText(chartChild(ref, "f"));
        if (formula.isEmpty() || expected == null) return false;
        List<Node> points = chartChildren(cache, "pt");
        org.apache.poi.ss.util.CellReference[] cells = new org.apache.poi.ss.util.AreaReference(formula, org.apache.poi.ss.SpreadsheetVersion.EXCEL2007).getAllReferencedCells();
        if (points.size() != expected.size() || cells.length != expected.size()) return false;
        org.apache.poi.xssf.usermodel.XSSFSheet sheet = book.getSheet(cells[0].getSheetName());
        if (sheet == null) return false;
        for (int i = 0; i < expected.size(); i++) {
            org.apache.poi.xssf.usermodel.XSSFRow row = sheet.getRow(cells[i].getRow());
            org.apache.poi.xssf.usermodel.XSSFCell cell = row == null ? null : row.getCell(cells[i].getCol());
            if (cell == null || !Integer.toString(i).equals(attribute(points.get(i), "idx", ""))) return false;
            String cached = nodeText(chartChild(points.get(i), "v"));
            if (numeric) {
                if (!(expected.get(i) instanceof Number) || cell.getCellType() != org.apache.poi.ss.usermodel.CellType.NUMERIC) return false;
                double value = ((Number) expected.get(i)).doubleValue();
                if (value != cell.getNumericCellValue() || value != Double.parseDouble(cached)) return false;
            } else if (!java.util.Objects.equals(expected.get(i), cached)
                    || cell.getCellType() != org.apache.poi.ss.usermodel.CellType.STRING || !cached.equals(cell.getStringCellValue())) return false;
        }
        return true;
    }

    private static boolean textMatches(JSONObject expected, XSLFTextShape shape, String label, JSONArray unverified) {
        return textMatches(expected, shape, label, unverified, true);
    }

    private static boolean textMatches(JSONObject expected, XSLFTextShape shape, String label, JSONArray unverified, boolean verifyColor) {
        JSONArray paragraphs = expected.getJSONArray("paragraphs");
        List<XSLFTextParagraph> saved = shape.getTextParagraphs();
        if (paragraphs == null || saved.size() != paragraphs.size()) return false;
        boolean matches = textBoxMatches(expected.getJSONObject("textBox"), shape);
        XSLFTheme theme = shape.getSheet().getTheme();
        int fontScale = Integer.parseInt(attribute(paintElement(shape.getXmlObject().getDomNode(),
                "txBody", "bodyPr", "normAutofit"), "fontScale", "100000"));
        StringBuilder shapeText = new StringBuilder();
        if (paragraphs.isEmpty()) unverified.add(label + " 没有可比较的段落");
        for (int p = 0; p < paragraphs.size(); p++) {
            JSONObject before = paragraphs.getJSONObject(p); XSLFTextParagraph after = saved.get(p);
            String text = before.getString("text");
            if (p > 0) shapeText.append('\n');
            shapeText.append(text);
            if (text == null || !normalized(text).equals(normalized(after.getText()))) { matches = false; break; }
            String paragraphLabel = label + " 段落 " + p;
            if (!paragraphPropertiesMatch(before, after) || !hyperlinkRunsMatch(before.getJSONArray("hyperlinks"), after, shape.getSheet())) matches = false;
            String list = before.getString("list");
            if (list != null) {
                CTTextParagraphProperties listProperties = after.getXmlObject().getPPr();
                if (!hasListType(listProperties)) {
                    org.apache.xmlbeans.XmlObject[] local = shape.getXmlObject().selectPath(
                            "declare namespace p='http://schemas.openxmlformats.org/presentationml/2006/main'; "
                            + "declare namespace a='http://schemas.openxmlformats.org/drawingml/2006/main'; "
                            + "./p:txBody/a:lstStyle/a:lvl" + (after.getIndentLevel() + 1) + "pPr");
                    listProperties = local.length == 1 && local[0] instanceof CTTextParagraphProperties ? (CTTextParagraphProperties) local[0] : null;
                }
                boolean hasBullet = hasListType(listProperties) ? !listProperties.isSetBuNone() : after.isBullet();
                org.apache.poi.sl.usermodel.AutoNumberingScheme scheme = !hasBullet ? null : hasListType(listProperties)
                        ? listProperties.isSetBuAutoNum() ? org.apache.poi.sl.usermodel.AutoNumberingScheme.forOoxmlID(listProperties.getBuAutoNum().getType().intValue()) : null
                        : after.getAutoNumberingScheme();
                if ("none".equals(list)) {
                    if (hasBullet) matches = false;
                } else if ("bullet".equals(list)) {
                    if (!hasBullet || scheme != null) matches = false;
                    if (before.getString("bulletCharacter") != null && !before.getString("bulletCharacter").equals(after.getBulletCharacter())) matches = false;
                } else if ("numbered".equals(list)) {
                    JSONObject numbering = before.getJSONObject("numbering");
                    if (scheme == null) matches = false;
                    else if (numbering == null || numbering.getString("scheme") == null || !numbering.containsKey("start")
                            || "unsupported".equals(numbering.getString("scheme"))) unverified.add(paragraphLabel + " 的编号定义缺少完整观察");
                    else {
                        String name = scheme.name().replace("ParenRight", "ParenR");
                        int start = hasListType(listProperties) && listProperties.isSetBuAutoNum()
                                ? listProperties.getBuAutoNum().isSetStartAt() ? listProperties.getBuAutoNum().getStartAt() : 1
                                : after.getAutoNumberingStartAt() == null ? 1 : after.getAutoNumberingStartAt();
                        if (!name.equals(numbering.getString("scheme")) || start != numbering.getIntValue("start")) matches = false;
                    }
                } else unverified.add(paragraphLabel + " 的列表类型未覆盖：" + list);
            }
            if (before.containsKey("level") && before.getIntValue("level") != after.getIndentLevel()) matches = false;
            String alignment = before.getString("alignment");
            if (alignment != null) {
                if (after.getTextAlign() == null) { matches = false; continue; }
                String savedAlignment = after.getTextAlign().name().toLowerCase(java.util.Locale.ROOT);
                if ("justify".equals(savedAlignment)) savedAlignment = "both";
                if (!alignment.equals(savedAlignment)) matches = false;
            }
            JSONArray runs = before.getJSONArray("runs");
            if (runs == null) { matches = false; continue; }
            StringBuilder observedText = new StringBuilder();
            boolean validRuns = true;
            for (Object entry : runs) {
                JSONObject run = (JSONObject) entry;
                String value = run.getString("text");
                if (value == null) { validRuns = false; continue; }
                observedText.append(normalized(value));
                JSONObject format = run.getJSONObject("format");
                boolean observed = false;
                if (format != null) for (String key : new String[]{"bold", "italic", "font", "fontEastAsia", "fontComplexScript", "size", "color",
                        "underlineStyle", "strikethrough", "baseline", "characterSpacing"})
                    if (format.get(key) != null) observed = true;
                if (!observed) unverified.add(label + " 的文字格式缺少有效观察");
            }
            if (!validRuns || !observedText.toString().equals(normalized(text))) { matches = false; continue; }
            if (text.isEmpty()) {
                if (runs.isEmpty()) unverified.add(paragraphLabel + " 没有空段落格式观察");
                XSLFTextRun empty = after.getXmlObject().isSetEndParaRPr() || after.getTextRuns().isEmpty() ? new ParagraphEndRun(after)
                        : after.getTextRuns().get(after.getTextRuns().size() - 1);
                for (Object entry : runs) {
                    JSONObject observed = ((JSONObject) entry).getJSONObject("format");
                    if (observed == null) continue;
                    if (!verifyColor) observed = withoutColor(observed);
                    if (!characterPropertiesMatch(observed, empty) || !fontSlotsMatch(observed, empty, theme)) matches = false;
                    JSONObject available = new JSONObject();
                    available.put("bold", empty.isBold()); available.put("italic", empty.isItalic());
                    available.put("size", authoredFontSize(empty, fontScale));
                    PaintStyle paint = empty.getFontColor();
                    if (paint instanceof PaintStyle.SolidPaint) {
                        Color color = ((PaintStyle.SolidPaint) paint).getSolidColor().getColor();
                        if (color != null) available.put("color", String.format("#%02x%02x%02x", color.getRed(), color.getGreen(), color.getBlue()));
                    }
                    for (String key : new String[]{"bold", "italic", "size", "color"}) {
                        if (observed.get(key) == null) continue;
                        if ("color".equals(key) && available.get(key) != null) {
                            if (!colorMatches(observed, empty, paragraphLabel, unverified)) matches = false;
                            continue;
                        }
                        if (available.get(key) == null) {
                            unverified.add(paragraphLabel + " 的空段落 " + key + " 无法从快照解析；文字及其余已观察属性已比较");
                        } else if ("size".equals(key)) {
                            if (Math.abs(observed.getDoubleValue(key) - available.getDoubleValue(key)) > 0.05) matches = false;
                        } else if (!observed.getString(key).equalsIgnoreCase(available.getString(key))) matches = false;
                    }
                }
                continue;
            }
            int offset = 0;
            for (XSLFTextRun run : after.getTextRuns()) {
                String value = run.getRawText();
                if (value == null || value.isEmpty()) continue;
                value = normalized(value);
                int end = offset + value.length(), expectedOffset = 0;
                for (Object entry : runs) {
                    JSONObject expectedRun = (JSONObject) entry;
                    String expectedText = normalized(expectedRun.getString("text"));
                    int expectedEnd = expectedOffset + expectedText.length();
                    if (expectedEnd > offset && expectedOffset < end && !sameFormat(verifyColor ? expectedRun.getJSONObject("format") : withoutColor(expectedRun.getJSONObject("format")), run, fontScale, paragraphLabel, unverified, theme)) matches = false;
                    expectedOffset = expectedEnd;
                }
                offset = end;
            }
            if (offset != normalized(text).length()) matches = false;
        }
        if (expected.getString("text") == null
                || !normalized(expected.getString("text")).equals(normalized(shapeText.toString()))) matches = false;
        return matches;
    }

    private static JSONObject withoutColor(JSONObject format) {
        if (format == null || !format.containsKey("color")) return format;
        JSONObject copy = new JSONObject(new java.util.LinkedHashMap<>(format));
        copy.remove("color"); copy.remove("colorSource");
        return copy;
    }

    private static boolean textBoxMatches(JSONObject expected, XSLFTextShape shape) {
        if (expected == null) return true;
        String anchor = shape.getVerticalAlignment().name().toLowerCase(java.util.Locale.ROOT);
        Node body = paintElement(shape.getXmlObject().getDomNode(), "txBody", "bodyPr");
        // POI defaults to NORMAL even when the DrawingML has no autofit mode.
        String autofit = paintElement(body, "normAutofit") != null ? "shrink"
                : paintElement(body, "spAutoFit") != null ? "resize" : "none";
        return java.util.Objects.equals(anchor, expected.getString("anchor"))
                && java.util.Objects.equals(autofit, expected.getString("autofit"))
                && shape.getWordWrap() == expected.getBooleanValue("wrap")
                && within(expected, "left", shape.getLeftInset(), 0.001)
                && within(expected, "right", shape.getRightInset(), 0.001)
                && within(expected, "top", shape.getTopInset(), 0.001)
                && within(expected, "bottom", shape.getBottomInset(), 0.001);
    }

    private static boolean within(JSONObject expected, String key, double observed, double tolerance) {
        return expected.get(key) == null || Math.abs(expected.getDoubleValue(key) - observed) <= tolerance;
    }

    private static boolean paragraphPropertiesMatch(JSONObject expected, XSLFTextParagraph paragraph) {
        JSONObject line = expected.getJSONObject("lineSpacing");
        if (line != null && !lineSpacingMatches(line, paragraph)) return false;
        if (expected.get("spaceBefore") != null && !pointsSpacingMatches(expected, "spaceBefore", paragraph.getSpaceBefore())) return false;
        if (expected.get("spaceAfter") != null && !pointsSpacingMatches(expected, "spaceAfter", paragraph.getSpaceAfter())) return false;
        Double indent = paragraph.getIndent();
        return within(expected, "firstLineIndent", indent == null ? 0 : indent, 0.001);
    }

    private static boolean lineSpacingMatches(JSONObject expected, XSLFTextParagraph paragraph) {
        boolean multiple = expected.containsKey("multiple");
        long amount = Math.round(expected.getDoubleValue(multiple ? "multiple" : "points") * (multiple ? 100000 : 100));
        Node local = paintElement(paragraph.getXmlObject().getDomNode(), "pPr", "lnSpc");
        if (local != null)
            return Long.toString(amount).equals(attribute(paintElement(local, multiple ? "spcPct" : "spcPts"), "val", ""));

        Double inherited = paragraph.getLineSpacing();
        if (inherited == null) return multiple && amount == 100000;
        if (!multiple) return inherited <= 0 && Math.round(-inherited * 100) == amount;
        // POI applies autofit to percentage spacing, while the live read reports the authored value.
        Node fit = paintElement(paragraph.getParentShape().getXmlObject().getDomNode(), "txBody", "bodyPr", "normAutofit");
        String reduction = attribute(fit, "lnSpcReduction", "0");
        double fraction = reduction.endsWith("%") ? Double.parseDouble(reduction.substring(0, reduction.length() - 1)) / 100
                : Double.parseDouble(reduction) / 100000;
        return inherited >= 0 && Math.abs(inherited * 1000 - amount * (1 - fraction)) < 0.5;
    }

    private static boolean pointsSpacingMatches(JSONObject expected, String key, Double saved) {
        // POI returns percentages as positive values and points as negative values. Both units can express zero.
        double spacing = saved == null ? 0 : saved;
        return spacing <= 0 && Math.round(-spacing * 100) == Math.round(expected.getDoubleValue(key) * 100);
    }

    private static boolean characterPropertiesMatch(JSONObject expected, XSLFTextRun run) {
        org.w3c.dom.Node props = paintElement(run.getXmlObject().getDomNode(), "rPr");
        String underline = attribute(props, "u", paintElement(props, "hlinkClick") == null ? "none" : "sng");
        if ("sng".equals(underline)) underline = "single";
        if ("dbl".equals(underline)) underline = "double";
        if (expected.get("underlineStyle") != null && !underline.equals(expected.getString("underlineStyle"))) return false;
        String strike = attribute(props, "strike", "noStrike");
        if (expected.get("strikethrough") != null && !strike.equals("single".equals(expected.getString("strikethrough"))
                ? "sngStrike" : "double".equals(expected.getString("strikethrough")) ? "dblStrike" : "noStrike")) return false;
        int offset = Integer.parseInt(attribute(props, "baseline", "0"));
        String baseline = offset < 0 ? "subscript" : offset > 0 ? "superscript" : "normal";
        return (expected.get("baseline") == null || baseline.equals(expected.getString("baseline")))
                && within(expected, "characterSpacing", Double.parseDouble(attribute(props, "spc", "0")) / 100, 0.005);
    }

    private static boolean hasListType(CTTextParagraphProperties properties) {
        return properties != null && (properties.isSetBuNone() || properties.isSetBuChar()
                || properties.isSetBuAutoNum() || properties.isSetBuBlip());
    }

    private static boolean sameColor(String expected, Color actual) {
        if ("none".equals(expected)) return actual == null;
        return actual != null && String.format("#%02x%02x%02x", actual.getRed(), actual.getGreen(), actual.getBlue())
                .equalsIgnoreCase(expected);
    }

    /** Resolve paragraph-end properties through POI's normal paragraph/theme inheritance. */
    private static final class ParagraphEndRun extends XSLFTextRun {
        ParagraphEndRun(XSLFTextParagraph paragraph) { super(endRun(paragraph), paragraph); }
        private static CTRegularTextRun endRun(XSLFTextParagraph paragraph) {
            CTRegularTextRun run = CTRegularTextRun.Factory.newInstance();
            run.setT("");
            if (paragraph.getXmlObject().isSetEndParaRPr()) run.setRPr(paragraph.getXmlObject().getEndParaRPr());
            CTTextCharacterProperties properties = run.isSetRPr() ? run.getRPr() : run.addNewRPr();
            CTTextCharacterProperties defaults = paragraph.getXmlObject().isSetPPr()
                    ? paragraph.getXmlObject().getPPr().getDefRPr() : null;
            if (defaults != null) {
                if (!properties.isSetB() && defaults.isSetB()) properties.setB(defaults.getB());
                if (!properties.isSetI() && defaults.isSetI()) properties.setI(defaults.getI());
                if (!properties.isSetSz() && defaults.isSetSz()) properties.setSz(defaults.getSz());
                if (!properties.isSetLatin() && defaults.isSetLatin()) properties.setLatin(defaults.getLatin());
                if (!properties.isSetEa() && defaults.isSetEa()) properties.setEa(defaults.getEa());
                if (!properties.isSetCs() && defaults.isSetCs()) properties.setCs(defaults.getCs());
                if (!properties.isSetSolidFill() && !properties.isSetGradFill() && !properties.isSetNoFill()
                        && !properties.isSetPattFill() && !properties.isSetBlipFill() && !properties.isSetGrpFill()) {
                    if (defaults.isSetSolidFill()) properties.setSolidFill(defaults.getSolidFill());
                    else if (defaults.isSetGradFill()) properties.setGradFill(defaults.getGradFill());
                    else if (defaults.isSetNoFill()) properties.setNoFill(defaults.getNoFill());
                }
            }
            return run;
        }
    }

    private static String normalized(String text) {
        return text.replace("\r\n", "\n").replace('\r', '\n').replace('\u000b', '\n');
    }

    private static Double authoredFontSize(XSLFTextRun run, int scale) {
        Double size = run.getFontSize();
        // POI multiplies the authored size by fontScale. The editor reports the authored size.
        return size == null || scale <= 0 ? size : size * 100000 / scale;
    }

    private static boolean sameFormat(JSONObject expected, XSLFTextRun actual, int fontScale, String label, JSONArray unverified, XSLFTheme theme) {
        if (expected == null || !characterPropertiesMatch(expected, actual)) return false;
        if (expected.get("bold") != null && expected.getBooleanValue("bold") != actual.isBold()) return false;
        if (expected.get("italic") != null && expected.getBooleanValue("italic") != actual.isItalic()) return false;
        if (expected.get("size") != null) {
            Double size = authoredFontSize(actual, fontScale);
            if (size == null || Math.abs(expected.getDoubleValue("size") - size) > 0.05) return false;
        }
        if (!fontSlotsMatch(expected, actual, theme)) return false;
        if (expected.get("color") != null) {
            if (!colorMatches(expected, actual, label, unverified)) return false;
        }
        return true;
    }

    private static org.w3c.dom.Node paintElement(org.w3c.dom.Node parent, String... path) {
        for (String name : path) {
            org.w3c.dom.Node found = null;
            for (org.w3c.dom.Node node = parent == null ? null : parent.getFirstChild(); node != null; node = node.getNextSibling()) {
                if (name.equals(node.getLocalName()) && ("http://schemas.openxmlformats.org/drawingml/2006/main".equals(node.getNamespaceURI())
                        || "http://schemas.openxmlformats.org/presentationml/2006/main".equals(node.getNamespaceURI()))) { found = node; break; }
            }
            parent = found;
        }
        return parent;
    }

    private static boolean backgroundPaintMatches(JSONObject state, XSLFSheet sheet, String label, JSONArray unverified) throws Exception {
        JSONObject observed = state.getJSONObject("fillPaint");
        if (observed == null) return true;
        org.apache.poi.xslf.usermodel.XSLFBackground background = sheet.getBackground();
        return shapePaintMatches(observed, background.getFillStyle().getPaint(), paintElement(background.getXmlObject().getDomNode(), "bgPr"),
                background.getSheet(), label, unverified);
    }

    private static boolean shapePaintMatches(JSONObject observed, PaintStyle paint, Node props, XSLFSheet sheet,
            String label, JSONArray unverified) throws Exception {
        String kind = observed.getString("kind");
        switch (kind) {
            case "picture": {
                Node fill = paintElement(props, "blipFill");
                Node blip = paintElement(fill, "blip");
                if (blip == null) return false;
                Node embed = blip.getAttributes().getNamedItemNS("http://schemas.openxmlformats.org/officeDocument/2006/relationships", "embed");
                if (embed == null || observed.getString("imageHash") == null) return false;
                org.apache.poi.ooxml.POIXMLDocumentPart part = sheet.getRelationById(embed.getNodeValue());
                if (!(part instanceof org.apache.poi.xslf.usermodel.XSLFPictureData)) return false;
                return observed.getString("imageHash").equals(imageHash(((org.apache.poi.xslf.usermodel.XSLFPictureData) part).getData()))
                        && observed.getString("mode").equals(paintElement(fill, "tile") == null ? "stretch" : "tile");
            }
            case "linear": case "radial": {
                Node fill = paintElement(props, "gradFill"), stops = paintElement(fill, "gsLst");
                if (stops == null) return false;
                Node linear = paintElement(fill, "lin");
                if ("linear".equals(kind)) {
                    if (linear == null || !unitsMatch(observed, "angle", linear, "ang", 60000)) return false;
                } else if (paintElement(fill, "path") == null) return false;
                JSONArray expected = observed.getJSONArray("stops");
                int i = 0;
                for (Node stop = stops.getFirstChild(); stop != null; stop = stop.getNextSibling()) {
                    if (stop.getNodeType() != Node.ELEMENT_NODE) continue;
                    if (i == expected.size()) return false;
                    JSONObject entry = expected.getJSONObject(i++);
                    if (!unitsMatch(entry, "position", stop, "pos", 1000)
                            || !directColorMatches(entry.getJSONObject("paint"), stop, label, unverified)) return false;
                }
                return i == expected.size();
            }
            case "pattern": {
                Node fill = paintElement(props, "pattFill");
                return observed.getString("pattern").equals(attribute(fill, "prst", ""))
                        && directColorMatches(observed.getJSONObject("foreground"), paintElement(fill, "fgClr"), label, unverified)
                        && directColorMatches(observed.getJSONObject("background"), paintElement(fill, "bgClr"), label, unverified);
            }
            default: return paintMatches(observed, paint, paintElement(props, "solidFill"), label, unverified);
        }
    }

    private static boolean unitsMatch(JSONObject expected, String field, Node node, String attribute, int scale) {
        return Math.round(expected.getDoubleValue(field) * scale) == Long.parseLong(attribute(node, attribute, "0"));
    }

    private static boolean directColorMatches(JSONObject observed, Node parent, String label, JSONArray unverified) {
        if (observed == null || !"solid".equals(observed.getString("kind"))) {
            unverified.add(label + " 的颜色来源无法独立核对"); return true;
        }
        Node rgb = paintElement(parent, "srgbClr");
        if (rgb == null) { unverified.add(label + " 的非 RGB 颜色来源无法独立核对"); return parent != null; }
        if (!observed.getString("base").equalsIgnoreCase("#" + attribute(rgb, "val", ""))) return false;
        java.util.Map<String, Integer> expected = new java.util.LinkedHashMap<>(), actual = new java.util.LinkedHashMap<>();
        for (Object entry : observed.getJSONArray("modifiers")) {
            JSONObject mod = (JSONObject) entry;
            expected.put(mod.getString("name"), mod.getIntValue("value"));
        }
        for (Node mod = rgb.getFirstChild(); mod != null; mod = mod.getNextSibling()) {
            if (mod.getNodeType() == Node.ELEMENT_NODE) actual.put(mod.getLocalName(), Integer.parseInt(attribute(mod, "val", "0")));
        }
        if (java.util.Objects.equals(expected.get("alpha"), 100000)) expected.remove("alpha");
        if (java.util.Objects.equals(actual.get("alpha"), 100000)) actual.remove("alpha");
        return new java.util.ArrayList<>(expected.entrySet()).equals(new java.util.ArrayList<>(actual.entrySet()));
    }

    private static boolean decorationMatches(JSONObject style, Node line, String side, String tag) {
        String type = style.getString(side + "Arrow");
        Node arrow = paintElement(line, tag);
        if (type != null && !type.equals(attribute(arrow, "type", "none"))) return false;
        JSONObject size = style.getJSONObject(side + "ArrowSize");
        return size == null || size.getString("width").equals(attribute(arrow, "w", "med"))
                && size.getString("length").equals(attribute(arrow, "len", "med"));
    }

    private static boolean shadowMatches(JSONObject shadow, Node node, String label, JSONArray unverified) {
        if (shadow == null) return node == null;
        return node != null && unitsMatch(shadow, "blur", node, "blurRad", 12700)
                && unitsMatch(shadow, "distance", node, "dist", 12700) && unitsMatch(shadow, "angle", node, "dir", 60000)
                && directColorMatches(shadow.getJSONObject("paint"), node, label + "外阴影", unverified);
    }

    private static boolean paintMatches(JSONObject observed, PaintStyle paint, org.w3c.dom.Node solidFill, String label, JSONArray unverified) {
        if ("unsupported".equals(observed.getString("kind"))) { unverified.add(label + " 的复杂填充尚未覆盖"); return true; }
        if ("none".equals(observed.getString("kind"))) return paint == null;
        if (!"solid".equals(observed.getString("kind")) || observed.getString("base") == null || observed.getJSONArray("modifiers") == null) {
            unverified.add(label + " 缺少完整颜色观察"); return true;
        }
        if (!(paint instanceof PaintStyle.SolidPaint)) return false;
        org.apache.poi.sl.usermodel.ColorStyle color = ((PaintStyle.SolidPaint)paint).getSolidColor();
        if (observed.getString("system") != null) {
            org.w3c.dom.Node system = paintElement(solidFill, "sysClr");
            if (solidFill == null) unverified.add(label + " 的继承系统颜色来源尚未覆盖");
            else if (system == null || !observed.getString("system").equals(((org.w3c.dom.Element)system).getAttribute("val"))) return false;
        }
        if (!sameColor(observed.getString("base"), color.getColor())) return false;
        String[] names = {"alpha", "hueOff", "hueMod", "satOff", "satMod", "lumOff", "lumMod", "shade", "tint"};
        int[] values = {color.getAlpha(), color.getHueOff(), color.getHueMod(), color.getSatOff(), color.getSatMod(),
                color.getLumOff(), color.getLumMod(), color.getShade(), color.getTint()};
        JSONObject modifiers = new JSONObject(); int ordered = 0;
        for (Object entry : observed.getJSONArray("modifiers")) {
            JSONObject modifier = (JSONObject)entry; String name = modifier.getString("name");
            if (!java.util.Arrays.asList(names).contains(name) || modifiers.containsKey(name)) unverified.add(label + " 的颜色变换尚未覆盖：" + name);
            if (!"alpha".equals(name)) ordered++;
            modifiers.put(name,modifier.getIntValue("value"));
        }
        for (int i=0;i<names.length;i++) {
            int expected = modifiers.containsKey(names[i]) ? modifiers.getIntValue(names[i]) : -1;
            // Explicit 100% opacity is equivalent to an omitted alpha transform.
            if ("alpha".equals(names[i])) { if (expected == -1) expected=100000; if (values[i] == -1) values[i]=100000; }
            if (expected != values[i]) return false;
        }
        if (ordered > 1) {
            java.util.List<String> observedOrder = new java.util.ArrayList<>(), savedOrder = new java.util.ArrayList<>();
            for (Object entry : observed.getJSONArray("modifiers")) {
                String name = ((JSONObject)entry).getString("name");
                if (!"alpha".equals(name)) observedOrder.add(name);
            }
            if (solidFill != null) for (org.w3c.dom.Node base = solidFill.getFirstChild(); base != null; base = base.getNextSibling())
                for (org.w3c.dom.Node modifier = base.getFirstChild(); modifier != null; modifier = modifier.getNextSibling())
                    if (modifier.getNodeType() == org.w3c.dom.Node.ELEMENT_NODE && !"alpha".equals(modifier.getLocalName()))
                        savedOrder.add(modifier.getLocalName());
            if (solidFill == null) unverified.add(label + " 的继承颜色变换顺序尚未覆盖");
            else if (!observedOrder.equals(savedOrder)) return false;
        }
        return true;
    }

    private static boolean colorMatches(JSONObject observed, XSLFTextRun run, String label, JSONArray unverified) {
        PaintStyle paint = run.getFontColor();
        if (!(paint instanceof PaintStyle.SolidPaint)) return false;
        org.apache.poi.sl.usermodel.ColorStyle color = ((PaintStyle.SolidPaint) paint).getSolidColor();
        JSONObject source = observed.getJSONObject("colorSource");
        if (source == null) return sameColor(observed.getString("color"), color.getColor())
                && color.getAlpha() == -1 && color.getHueOff() == -1 && color.getHueMod() == -1
                && color.getSatOff() == -1 && color.getSatMod() == -1 && color.getLumOff() == -1
                && color.getLumMod() == -1 && color.getShade() == -1 && color.getTint() == -1;
        // Compare source colors and transforms, avoiding different renderer HSL quantization.
        if (!sameColor(source.getString("base"), color.getColor())) return false;
        JSONObject expected = new JSONObject();
        for (Object entry : source.getJSONArray("modifiers")) {
            JSONObject modifier = (JSONObject) entry;
            String name = modifier.getString("name");
            if (expected.containsKey(name)) unverified.add(label + " 的重复颜色变换未覆盖：" + name);
            expected.put(name, modifier.getIntValue("value"));
        }
        String[] names = {"alpha", "hueOff", "hueMod", "satOff", "satMod", "lumOff", "lumMod", "shade", "tint"};
        int[] values = {color.getAlpha(), color.getHueOff(), color.getHueMod(), color.getSatOff(), color.getSatMod(),
                color.getLumOff(), color.getLumMod(), color.getShade(), color.getTint()};
        for (String name : expected.keySet()) if (!java.util.Arrays.asList(names).contains(name))
            unverified.add(label + " 的颜色变换未覆盖：" + name);
        for (int i = 0; i < names.length; i++) {
            int value = expected.containsKey(names[i]) ? expected.getIntValue(names[i]) : -1;
            if (value != values[i]) return false;
        }
        // Alpha commutes with RGB transforms; the order of the remaining operations is significant.
        java.util.List<String> observedOrder = new java.util.ArrayList<>();
        for (Object entry : source.getJSONArray("modifiers")) {
            String name = ((JSONObject) entry).getString("name");
            if (!"alpha".equals(name)) observedOrder.add(name);
        }
        if (observedOrder.size() > 1) {
            org.w3c.dom.Node xml = run.getXmlObject().getDomNode();
            java.util.List<String> savedOrder = new java.util.ArrayList<>();
            for (org.w3c.dom.Node pr = xml.getFirstChild(); pr != null; pr = pr.getNextSibling())
                if ("rPr".equals(pr.getLocalName())) for (org.w3c.dom.Node fill = pr.getFirstChild(); fill != null; fill = fill.getNextSibling())
                    if ("solidFill".equals(fill.getLocalName())) for (org.w3c.dom.Node base = fill.getFirstChild(); base != null; base = base.getNextSibling())
                        for (org.w3c.dom.Node modifier = base.getFirstChild(); modifier != null; modifier = modifier.getNextSibling())
                            if (modifier.getNodeType() == org.w3c.dom.Node.ELEMENT_NODE && !"alpha".equals(modifier.getLocalName()))
                                savedOrder.add(modifier.getLocalName());
            if (savedOrder.isEmpty()) unverified.add(label + " 的继承颜色变换顺序未覆盖");
            else if (!observedOrder.equals(savedOrder)) return false;
        }
        return true;
    }

    private static boolean fontSlotsMatch(JSONObject expected, XSLFTextRun run, XSLFTheme theme) {
        JSONObject sources = expected.getJSONObject("fontSource");
        org.w3c.dom.Node direct = paintElement(run.getXmlObject().getDomNode(), "rPr");
        FontGroup[] groups = {FontGroup.LATIN, FontGroup.EAST_ASIAN, FontGroup.COMPLEX_SCRIPT};
        String[] keys = {"font", "fontEastAsia", "fontComplexScript"};
        String[] slots = {"latin", "ea", "cs"};
        for (int i = 0; i < keys.length; i++) {
            String value = expected.getString(keys[i]);
            String source = sources == null ? null : sources.getString(keys[i]);
            String local = attribute(paintElement(direct, slots[i]), "typeface", "");
            if (source != null && !local.isEmpty() && !local.equals(source)) return false;
            if (value != null) {
                String saved = run.getFontFamily(groups[i]);
                // POI returns null for an empty DrawingML theme slot.
                // The editor resolves that slot through the theme's minor Latin font.
                if ((saved == null || saved.isEmpty()) && source != null && source.startsWith("+m")) {
                    CTFontScheme scheme = theme.getXmlObject().getThemeElements().getFontScheme();
                    CTFontCollection collection = source.startsWith("+mj-") ? scheme.getMajorFont() : scheme.getMinorFont();
                    saved = typeface(source.endsWith("-ea") ? collection.getEa()
                            : source.endsWith("-cs") ? collection.getCs() : collection.getLatin());
                    if (saved.isEmpty()) saved = typeface(scheme.getMinorFont().getLatin());
                    if (saved.isEmpty()) saved = "Arial";
                }
                if (!value.equals(saved)) return false;
            }
        }
        return true;
    }
}
