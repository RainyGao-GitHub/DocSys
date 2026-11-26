package com.DocSystem.common;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;

import org.apache.poi.xslf.usermodel.XMLSlideShow;
import org.apache.poi.xslf.usermodel.XSLFSlide;
import org.apache.poi.xslf.usermodel.XSLFTextBox;
import org.apache.poi.xslf.usermodel.XSLFTextParagraph;
import org.apache.poi.xssf.usermodel.XSSFCell;
import org.apache.poi.xssf.usermodel.XSSFRow;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.poi.wp.usermodel.HeaderFooterType;
import org.apache.poi.xwpf.usermodel.ParagraphAlignment;
import org.apache.poi.xwpf.usermodel.XWPFAbstractNum;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFNumbering;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFRun;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTAbstractNum;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTFonts;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTLvl;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTNumLvl;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTPPr;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTRPr;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTSectPr;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTStyle;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTStyles;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTTblGrid;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STLineSpacingRule;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STNumberFormat;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STOnOff;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STStyleType;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STTblLayoutType;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

/**
 * Office **写入**引擎（P2，方案 1：POI）。
 *
 * <p><b>职责边界</b>（用户 2026-09-23 裁定）：只做 `docx/xlsx/pptx`；老格式（.doc/.ppt）不写
 * ——各厂家写入一律用新格式，性能更好、架构更简单。本类只负责"把 spec 变成文件字节"，
 * 落盘 / 锁 / 版本提交 / 权限由服务端既有写链路负责（{@code DocController.agentWriteOffice.do}）。</p>
 *
 * <p><b>为什么放在 common</b>：与 {@link OfficeExtract}（读）对称，便于被服务端与护栏共用；
 * 不依赖 Spring。</p>
 *
 * <p>spec 结构（三种类型）：</p>
 * <pre>
 * docx: {"paragraphs":[{"text":"标题","style":"Title"},{"text":"正文"}, "纯字符串也行",
 *                      {"table":[["事项","负责人"],["写方案","张三"]]}]}   // 表格按数组顺序插入
 * xlsx: {"sheet":"Sheet1","rows":[["名称","数量"],["苹果",3]]}
 * pptx: {"slides":[{"title":"标题","bullets":["要点1","要点2"]}]}
 * </pre>
 * <p>spec 里出现不认识的字段一律报 INVALID_PARAM：静默忽略会让模型以为内容已写入。</p>
 */
public class OfficeDocWriter {

    /** 支持写入的后缀（与裁定一致：只新格式） */
    public static final String[] SUPPORTED_EXT = {"docx", "xlsx", "pptx"};

    /** 规模上限（防止一次写入不可控的大文件） */
    public static final int MAX_PARAGRAPHS = 2000;
    public static final int MAX_ROWS = 5000;
    public static final int MAX_COLS = 100;
    public static final int MAX_SHEETS = 20;
    public static final int MAX_SLIDES = 200;
    public static final int MAX_TEXT_CHARS = 200000;
    /** 产出字节上限（10MB） */
    public static final int MAX_BYTES = 10 * 1024 * 1024;

    /** 写入结果：data 非空即成功 */
    public static class Result {
        public byte[] data;
        public String errorCode;
        public String message;
        public List<String> parts = new ArrayList<String>();

        public boolean ok() {
            return data != null;
        }

        static Result fail(String errorCode, String message) {
            Result r = new Result();
            r.errorCode = errorCode;
            r.message = message;
            return r;
        }

        static Result success(byte[] data) {
            Result r = new Result();
            r.data = data;
            return r;
        }
    }

    /** 后缀是否支持写入 */
    public static boolean isSupportedExt(String ext) {
        if (ext == null) {
            return false;
        }
        String e = ext.toLowerCase();
        for (String s : SUPPORTED_EXT) {
            if (s.equals(e)) {
                return true;
            }
        }
        return false;
    }

    /** 支持清单文案（工具描述与错误信息共用） */
    public static String supportedHint() {
        return "docx/xlsx/pptx";
    }

    /**
     * 按 spec 生成一个新的 Office 文件。
     *
     * @param ext  后缀（docx/xlsx/pptx，大小写不敏感）
     * @param spec 内容描述（见类注释）
     * @return 成功时 {@link Result#data} 为完整文件字节
     */
    public static Result create(String ext, JSONObject spec) {
        if (!isSupportedExt(ext)) {
            return Result.fail(ErrorCode.INVALID_PARAM,
                    "不支持的写入格式：" + ext + "（当前支持 " + supportedHint() + "）");
        }
        if (spec == null) {
            spec = new JSONObject();
        }
        String e = ext.toLowerCase();
        try {
            if ("docx".equals(e)) {
                return createDocx(spec);
            }
            if ("xlsx".equals(e)) {
                return createXlsx(spec);
            }
            return createPptx(spec);
        } catch (Exception ex) {
            Log.info(ex);
            return Result.fail(ErrorCode.INTERNAL, "生成 " + e + " 失败：" + ex);
        }
    }

    // ==================== docx ====================

    private static final int DOCX_BODY_WIDTH = 11906 - 2880;
    private static final String[] DOCX_STYLES = {
            "Normal", "Title", "Subtitle", "Heading1", "Heading2", "Heading3", "Caption"};

    /**
     * DOCX spec: paragraphs (required), header/footer (strings), pageNumbers (boolean, false).
     * A paragraph is a string or {text OR runs, style, alignment, pageBreakBefore, keepNext,
     * list: "bullet"|"numbered", level: 0..2}. Empty objects produce empty paragraphs.
     * Runs require text and allow boolean bold/italic/underline and color "#RRGGBB".
     * A table item allows only table, headerRow (boolean, true), columnWidths (positive ratios).
     * Short rows are padded; scalar cells retain their text representation, null is empty.
     * Names are case-sensitive; explicit nulls and coercible wrong types are rejected.
     */
    private static Result createDocx(JSONObject spec) throws Exception {
        try {
            validateDocx(spec);
        } catch (IllegalArgumentException ex) {
            return Result.fail(ErrorCode.INVALID_PARAM, ex.getMessage());
        }
        XWPFDocument doc = new XWPFDocument();
        try {
            initDocx(doc);
            if (spec.containsKey("header")) {
                XWPFParagraph p = doc.createHeader(HeaderFooterType.DEFAULT).createParagraph();
                p.setStyle("Normal");
                writeDocxText(p.createRun(), spec.getString("header"));
            }
            if (spec.containsKey("footer") || Boolean.TRUE.equals(spec.get("pageNumbers"))) {
                XWPFParagraph p = doc.createFooter(HeaderFooterType.DEFAULT).createParagraph();
                p.setStyle("Normal");
                if (spec.containsKey("footer")) writeDocxText(p.createRun(), spec.getString("footer"));
                if (Boolean.TRUE.equals(spec.get("pageNumbers"))) {
                    p.setAlignment(ParagraphAlignment.CENTER);
                    if (spec.containsKey("footer") && !spec.getString("footer").isEmpty()) p.createRun().addBreak();
                    p.getCTP().addNewFldSimple().setInstr(" PAGE ");
                }
            }
            String previousList = null;
            BigInteger numId = null;
            for (Object item : spec.getJSONArray("paragraphs")) {
                JSONObject o = item instanceof JSONObject ? (JSONObject) item : null;
                if (o != null && o.containsKey("table")) {
                    writeDocxTable(doc, o);
                    previousList = null;
                    continue;
                }
                XWPFParagraph p = doc.createParagraph();
                p.setStyle(o != null && o.containsKey("style") ? o.getString("style") : "Normal");
                if (o != null) {
                    if (o.containsKey("alignment")) p.setAlignment(ParagraphAlignment.valueOf(
                            o.getString("alignment").toUpperCase(java.util.Locale.ROOT)));
                    if (o.containsKey("pageBreakBefore")) p.setPageBreak(o.getBooleanValue("pageBreakBefore"));
                    if (o.containsKey("keepNext")) p.getCTP().getPPr().addNewKeepNext().setVal(
                            o.getBooleanValue("keepNext") ? STOnOff.TRUE : STOnOff.FALSE);
                }
                String list = o == null ? null : o.getString("list");
                if (list != null) {
                    if (!list.equals(previousList)) numId = newDocxList(doc, list);
                    p.setNumID(numId);
                    p.getCTP().getPPr().getNumPr().addNewIlvl().setVal(
                            BigInteger.valueOf(o.containsKey("level") ? o.getIntValue("level") : 0));
                }
                previousList = list;
                if (o != null && o.containsKey("runs")) {
                    for (Object value : o.getJSONArray("runs")) {
                        JSONObject runSpec = (JSONObject) value;
                        XWPFRun run = p.createRun();
                        if (runSpec.containsKey("bold")) run.setBold(runSpec.getBooleanValue("bold"));
                        if (runSpec.containsKey("italic")) run.setItalic(runSpec.getBooleanValue("italic"));
                        if (runSpec.containsKey("underline")) run.setUnderline(runSpec.getBooleanValue("underline")
                                ? org.apache.poi.xwpf.usermodel.UnderlinePatterns.SINGLE
                                : org.apache.poi.xwpf.usermodel.UnderlinePatterns.NONE);
                        if (runSpec.containsKey("color")) run.setColor(runSpec.getString("color").substring(1));
                        writeDocxText(run, runSpec.getString("text"));
                    }
                } else {
                    writeDocxText(p.createRun(), o == null ? (String) item
                            : o.containsKey("text") ? o.getString("text") : "");
                }
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.write(out);
            Result r = Result.success(out.toByteArray());
            r.parts.add("word/document.xml");
            r.parts.add("word/styles.xml");
            return r;
        } finally {
            doc.close();
        }
    }

    private static void validateDocx(JSONObject spec) {
        String bad = unknownKey(spec, "paragraphs", "pageNumbers", "header", "footer");
        if (bad != null) throw new IllegalArgumentException("docx 的 spec 不支持字段「" + bad
                + "」（表格写成 paragraphs 里的 {\"table\":[[\"表头\"],[\"值\"]]} 项）");
        for (String key : new String[]{"pageNumbers", "header", "footer"}) {
            if (spec.containsKey(key) && !("pageNumbers".equals(key)
                    ? spec.get(key) instanceof Boolean : spec.get(key) instanceof String)) {
                throw new IllegalArgumentException(key + " 类型错误");
            }
        }
        Object paragraphs = spec.get("paragraphs");
        if (!(paragraphs instanceof JSONArray) || ((JSONArray) paragraphs).isEmpty()
                || ((JSONArray) paragraphs).size() > MAX_PARAGRAPHS) {
            throw new IllegalArgumentException("docx 需要非空 paragraphs 数组，段落数上限 " + MAX_PARAGRAPHS);
        }
        long chars = (spec.containsKey("header") ? spec.getString("header").length() : 0)
                + (spec.containsKey("footer") ? spec.getString("footer").length() : 0);
        for (Object item : (JSONArray) paragraphs) {
            if (item instanceof String) {
                chars += ((String) item).length();
            } else if (item instanceof JSONObject) {
                JSONObject o = (JSONObject) item;
                if (o.containsKey("table")) {
                    bad = unknownKey(o, "table", "headerRow", "columnWidths");
                    if (bad != null) throw new IllegalArgumentException("table 不能包含字段「" + bad + "」");
                    if (!(o.get("table") instanceof JSONArray) || o.getJSONArray("table").isEmpty()
                            || o.getJSONArray("table").size() > MAX_ROWS) {
                        throw new IllegalArgumentException("table 必须是非空二维数组，行数上限 " + MAX_ROWS);
                    }
                    int cols = 0;
                    for (Object row : o.getJSONArray("table")) {
                        if (!(row instanceof JSONArray)) throw new IllegalArgumentException("table 每行必须是数组");
                        cols = Math.max(cols, ((JSONArray) row).size());
                        for (Object cell : (JSONArray) row) {
                            if (cell != null && !(cell instanceof String || cell instanceof Number || cell instanceof Boolean)) {
                                throw new IllegalArgumentException("table 单元格只能是字符串、数字、布尔或 null");
                            }
                            if (cell != null) chars += String.valueOf(cell).length();
                        }
                    }
                    if (cols == 0 || cols > MAX_COLS) throw new IllegalArgumentException("table 列数须在 1.." + MAX_COLS);
                    if (o.containsKey("headerRow") && !(o.get("headerRow") instanceof Boolean)) {
                        throw new IllegalArgumentException("headerRow 必须是布尔值");
                    }
                    docxColumnWidths(o, cols);
                } else {
                    bad = unknownKey(o, "text", "style", "runs", "alignment", "pageBreakBefore", "keepNext", "list", "level");
                    if (bad != null) throw new IllegalArgumentException("段落不支持字段「" + bad + "」");
                    if (o.containsKey("text") && o.containsKey("runs")) throw new IllegalArgumentException("text 与 runs 互斥");
                    if (o.containsKey("text")) {
                        if (!(o.get("text") instanceof String)) throw new IllegalArgumentException("text 必须是字符串");
                        chars += o.getString("text").length();
                    }
                    if (o.containsKey("style") && !java.util.Arrays.asList(DOCX_STYLES).contains(o.get("style"))) {
                        throw new IllegalArgumentException("style 只支持 " + java.util.Arrays.toString(DOCX_STYLES));
                    }
                    if (o.containsKey("alignment") && !java.util.Arrays.asList("left", "center", "right", "both").contains(o.get("alignment"))) {
                        throw new IllegalArgumentException("alignment 只支持 left/center/right/both");
                    }
                    for (String key : new String[]{"pageBreakBefore", "keepNext"}) {
                        if (o.containsKey(key) && !(o.get(key) instanceof Boolean)) throw new IllegalArgumentException(key + " 必须是布尔值");
                    }
                    if (o.containsKey("list") && !java.util.Arrays.asList("bullet", "numbered").contains(o.get("list"))) {
                        throw new IllegalArgumentException("list 只支持 bullet/numbered");
                    }
                    if (o.containsKey("level") && (!o.containsKey("list") || !(o.get("level") instanceof Integer)
                            || o.getIntValue("level") < 0 || o.getIntValue("level") > 2)) {
                        throw new IllegalArgumentException("level 需要 list，且必须是 0..2 的整数");
                    }
                    if (o.containsKey("runs")) {
                        if (!(o.get("runs") instanceof JSONArray)) throw new IllegalArgumentException("runs 必须是数组");
                        for (Object value : o.getJSONArray("runs")) {
                            if (!(value instanceof JSONObject)) throw new IllegalArgumentException("runs 每项必须是对象");
                            JSONObject run = (JSONObject) value;
                            bad = unknownKey(run, "text", "bold", "italic", "underline", "color");
                            if (bad != null) throw new IllegalArgumentException("run 不支持字段「" + bad + "」");
                            if (!(run.get("text") instanceof String)) throw new IllegalArgumentException("run.text 必须是字符串");
                            chars += run.getString("text").length();
                            for (String key : new String[]{"bold", "italic", "underline"}) {
                                if (run.containsKey(key) && !(run.get(key) instanceof Boolean)) throw new IllegalArgumentException(key + " 必须是布尔值");
                            }
                            if (run.containsKey("color") && (!(run.get("color") instanceof String)
                                    || !run.getString("color").matches("#[0-9a-fA-F]{6}"))) {
                                throw new IllegalArgumentException("color 必须是 #RRGGBB");
                            }
                        }
                    }
                }
            } else {
                throw new IllegalArgumentException("paragraphs 每项必须是字符串或对象");
            }
            if (chars > MAX_TEXT_CHARS) throw new IllegalArgumentException("文本总量超过上限 " + MAX_TEXT_CHARS + " 字");
        }
    }

    private static void initDocx(XWPFDocument doc) {
        CTSectPr section = doc.getDocument().getBody().addNewSectPr();
        // The bundled POI schemas omit typed page-size and page-margin classes.
        org.w3c.dom.Node sectionNode = section.getDomNode();
        org.w3c.dom.Document xml = sectionNode.getOwnerDocument();
        String ns = "http://schemas.openxmlformats.org/wordprocessingml/2006/main";
        org.w3c.dom.Element size = xml.createElementNS(ns, "w:pgSz");
        size.setAttributeNS(ns, "w:w", "11906");
        size.setAttributeNS(ns, "w:h", "16838");
        size.setAttributeNS(ns, "w:orient", "portrait");
        sectionNode.appendChild(size);
        org.w3c.dom.Element margins = xml.createElementNS(ns, "w:pgMar");
        for (String edge : new String[]{"top", "bottom", "left", "right"}) {
            margins.setAttributeNS(ns, "w:" + edge, "1440");
        }
        margins.setAttributeNS(ns, "w:header", "720");
        margins.setAttributeNS(ns, "w:footer", "720");
        margins.setAttributeNS(ns, "w:gutter", "0");
        sectionNode.appendChild(margins);
        CTStyles styles = CTStyles.Factory.newInstance();
        docxRunDefaults(styles.addNewDocDefaults().addNewRPrDefault().addNewRPr(), 11);
        docxParagraphDefaults(styles.getDocDefaults().addNewPPrDefault().addNewPPr());
        int[] sizes = {11, 24, 12, 16, 13, 12, 10};
        for (int i = 0; i < DOCX_STYLES.length; i++) {
            CTStyle style = styles.addNewStyle();
            style.setStyleId(DOCX_STYLES[i]);
            style.setType(STStyleType.PARAGRAPH);
            style.addNewName().setVal(i >= 3 && i <= 5 ? "Heading " + (i - 2) : DOCX_STYLES[i]);
            if (i == 0) style.setDefault(STOnOff.TRUE);
            else style.addNewBasedOn().setVal("Normal");
            style.addNewNext().setVal("Normal");
            style.addNewQFormat();
            CTRPr run = style.addNewRPr();
            docxRunDefaults(run, sizes[i]);
            if (i == 1 || (i >= 3 && i <= 5)) run.addNewB().setVal(STOnOff.TRUE);
            if (i == 6) run.addNewI().setVal(STOnOff.TRUE);
            CTPPr paragraph = style.addNewPPr();
            docxParagraphDefaults(paragraph);
            if (i == 1) paragraph.addNewKeepNext().setVal(STOnOff.TRUE);
            if (i >= 3 && i <= 5) {
                paragraph.addNewKeepNext().setVal(STOnOff.TRUE);
                paragraph.addNewKeepLines().setVal(STOnOff.TRUE);
                paragraph.addNewOutlineLvl().setVal(BigInteger.valueOf(i - 3));
                paragraph.getSpacing().setBefore(BigInteger.valueOf(240));
            }
        }
        doc.createStyles().setStyles(styles);
    }

    private static void docxRunDefaults(CTRPr run, int points) {
        CTFonts fonts = run.addNewRFonts();
        fonts.setAscii("Arial");
        fonts.setHAnsi("Arial");
        fonts.setCs("Arial");
        fonts.setEastAsia("宋体");
        run.addNewLang().setVal("en-US");
        run.getLang().setEastAsia("zh-CN");
        run.addNewSz().setVal(BigInteger.valueOf(points * 2));
        run.addNewSzCs().setVal(BigInteger.valueOf(points * 2));
        run.addNewColor().setVal("000000");
    }

    private static void docxParagraphDefaults(CTPPr paragraph) {
        paragraph.addNewSpacing().setAfter(BigInteger.valueOf(120));
        paragraph.getSpacing().setLine(BigInteger.valueOf(324));
        paragraph.getSpacing().setLineRule(STLineSpacingRule.AUTO);
        paragraph.addNewWidowControl().setVal(STOnOff.TRUE);
    }

    private static void writeDocxText(XWPFRun run, String text) {
        String[] lines = text.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            if (i > 0) run.addBreak();
            run.setText(lines[i]);
        }
    }

    private static BigInteger newDocxList(XWPFDocument doc, String type) {
        XWPFNumbering numbering = doc.getNumbering() == null ? doc.createNumbering() : doc.getNumbering();
        BigInteger abstractId = BigInteger.valueOf("bullet".equals(type) ? 0 : 1);
        if (numbering.getAbstractNum(abstractId) == null) {
            CTAbstractNum definition = CTAbstractNum.Factory.newInstance();
            definition.setAbstractNumId(abstractId);
            org.w3c.dom.Node node = definition.getDomNode();
            String ns = "http://schemas.openxmlformats.org/wordprocessingml/2006/main";
            org.w3c.dom.Element multiLevel = node.getOwnerDocument().createElementNS(ns, "w:multiLevelType");
            multiLevel.setAttributeNS(ns, "w:val", "multilevel");
            node.appendChild(multiLevel);
            for (int i = 0; i < 3; i++) {
                CTLvl level = definition.addNewLvl();
                level.setIlvl(BigInteger.valueOf(i));
                level.addNewStart().setVal(BigInteger.ONE);
                level.addNewNumFmt().setVal("bullet".equals(type) ? STNumberFormat.BULLET : STNumberFormat.DECIMAL);
                level.addNewLvlText().setVal("bullet".equals(type) ? "•" : "%" + (i + 1) + ".");
                level.addNewPPr().addNewInd().setLeft(BigInteger.valueOf(720 * (i + 1)));
                level.getPPr().getInd().setHanging(BigInteger.valueOf(360));
                docxRunDefaults(level.addNewRPr(), 11);
            }
            numbering.addAbstractNum(new XWPFAbstractNum(definition));
        }
        BigInteger id = numbering.addNum(abstractId);
        for (int i = 0; i < 3; i++) {
            CTNumLvl override = numbering.getNum(id).getCTNum().addNewLvlOverride();
            override.setIlvl(BigInteger.valueOf(i));
            override.addNewStartOverride().setVal(BigInteger.ONE);
        }
        return id;
    }

    private static int[] docxColumnWidths(JSONObject o, int cols) {
        JSONArray ratios = null;
        if (o.containsKey("columnWidths")) {
            if (!(o.get("columnWidths") instanceof JSONArray) || o.getJSONArray("columnWidths").size() != cols) {
                throw new IllegalArgumentException("columnWidths 必须是与列数相同的正数比例数组");
            }
            ratios = o.getJSONArray("columnWidths");
        }
        BigDecimal[] values = new BigDecimal[cols];
        BigDecimal total = BigDecimal.ZERO;
        for (int i = 0; i < cols; i++) {
            Object value = ratios == null ? Integer.valueOf(1) : ratios.get(i);
            if (!(value instanceof Number)) throw new IllegalArgumentException("columnWidths 每项必须是正数");
            try {
                values[i] = new BigDecimal(value.toString());
            } catch (NumberFormatException ex) {
                throw new IllegalArgumentException("columnWidths 每项必须是有限正数");
            }
            if (values[i].signum() <= 0) throw new IllegalArgumentException("columnWidths 每项必须是正数");
            total = total.add(values[i]);
        }
        int[] widths = new int[cols];
        BigDecimal cumulative = BigDecimal.ZERO;
        int previous = 0;
        // Reserve one twip per column; distribute the rest by cumulative rounded ratios.
        for (int i = 0; i < cols; i++) {
            cumulative = cumulative.add(values[i]);
            int edge = cumulative.multiply(BigDecimal.valueOf(DOCX_BODY_WIDTH - cols))
                    .divide(total, 0, RoundingMode.HALF_UP).intValue();
            widths[i] = 1 + edge - previous;
            previous = edge;
        }
        return widths;
    }

    private static void writeDocxTable(XWPFDocument doc, JSONObject o) {
        JSONArray rows = o.getJSONArray("table");
        int cols = 0;
        for (Object row : rows) cols = Math.max(cols, ((JSONArray) row).size());
        int[] widths = docxColumnWidths(o, cols);
        boolean header = !Boolean.FALSE.equals(o.get("headerRow"));
        XWPFTable table = doc.createTable(rows.size(), cols);
        table.setWidth(DOCX_BODY_WIDTH);
        // Declare the conditional-style flags instead of relying on editor defaults.
        org.w3c.dom.Node tableProperties = table.getCTTbl().getTblPr().getDomNode();
        org.w3c.dom.Element look = tableProperties.getOwnerDocument().createElementNS(
                "http://schemas.openxmlformats.org/wordprocessingml/2006/main", "w:tblLook");
        look.setAttributeNS("http://schemas.openxmlformats.org/wordprocessingml/2006/main", "w:val", header ? "0420" : "0400");
        tableProperties.appendChild(look);
        table.getCTTbl().getTblPr().addNewTblLayout().setType(STTblLayoutType.FIXED);
        table.setCellMargins(120, 120, 120, 120);
        table.setTopBorder(XWPFTable.XWPFBorderType.SINGLE, 4, 0, "B8C2CC");
        table.setBottomBorder(XWPFTable.XWPFBorderType.SINGLE, 4, 0, "B8C2CC");
        table.setLeftBorder(XWPFTable.XWPFBorderType.SINGLE, 4, 0, "B8C2CC");
        table.setRightBorder(XWPFTable.XWPFBorderType.SINGLE, 4, 0, "B8C2CC");
        table.setInsideHBorder(XWPFTable.XWPFBorderType.SINGLE, 4, 0, "B8C2CC");
        table.setInsideVBorder(XWPFTable.XWPFBorderType.SINGLE, 4, 0, "B8C2CC");
        CTTblGrid grid = CTTblGrid.Factory.newInstance();
        for (int width : widths) grid.addNewGridCol().setW(BigInteger.valueOf(width));
        table.getCTTbl().setTblGrid(grid);
        for (int ri = 0; ri < rows.size(); ri++) {
            table.getRow(ri).setCantSplitRow(true);
            if (header && ri == 0) table.getRow(ri).setRepeatHeader(true);
            JSONArray cells = rows.getJSONArray(ri);
            for (int ci = 0; ci < cols; ci++) {
                XWPFTableCell cell = table.getRow(ri).getCell(ci);
                cell.setWidth(String.valueOf(widths[ci]));
                cell.setVerticalAlignment(XWPFTableCell.XWPFVertAlign.CENTER);
                int bodyRow = ri - (header ? 1 : 0);
                cell.setColor(header && ri == 0 ? "DCE6F1" : bodyRow % 2 == 0 ? "FFFFFF" : "F3F6FA");
                XWPFParagraph p = cell.getParagraphs().get(0);
                p.setStyle("Normal");
                p.setSpacingAfter(0);
                XWPFRun run = p.createRun();
                if (header && ri == 0) run.setBold(true);
                Object value = ci < cells.size() ? cells.get(ci) : null;
                writeDocxText(run, value == null ? "" : String.valueOf(value));
            }
        }
    }

    // ==================== xlsx ====================

    private static Result createXlsx(JSONObject spec) throws Exception {
        String unknown = unknownKey(spec, "sheet", "rows");
        if (unknown != null) {
            return Result.fail(ErrorCode.INVALID_PARAM, "xlsx 的 spec 不支持字段「" + unknown + "」（只认 sheet/rows）");
        }
        JSONArray rows = spec.getJSONArray("rows");
        if (rows == null || rows.isEmpty()) {
            return Result.fail(ErrorCode.INVALID_PARAM, "xlsx 需要 rows（二维数组，非空）");
        }
        String sheetName = spec.getString("sheet");
        if (sheetName == null || sheetName.trim().isEmpty()) {
            sheetName = "Sheet1";
        }
        if (rows.size() > MAX_ROWS) {
            return Result.fail(ErrorCode.INVALID_PARAM, "行数超过上限 " + MAX_ROWS);
        }

        XSSFWorkbook wb = new XSSFWorkbook();
        try {
            XSSFSheet sheet = wb.createSheet(sheetName.trim());
            int totalChars = 0;
            for (int ri = 0; ri < rows.size(); ri++) {
                Object rowObj = rows.get(ri);
                if (!(rowObj instanceof JSONArray)) {
                    return Result.fail(ErrorCode.INVALID_PARAM, "第 " + (ri + 1) + " 行不是数组");
                }
                JSONArray cells = (JSONArray) rowObj;
                if (cells.size() > MAX_COLS) {
                    return Result.fail(ErrorCode.INVALID_PARAM, "第 " + (ri + 1) + " 行列数超过上限 " + MAX_COLS);
                }
                XSSFRow row = sheet.createRow(ri);
                for (int ci = 0; ci < cells.size(); ci++) {
                    Object v = cells.get(ci);
                    XSSFCell cell = row.createCell(ci);
                    if (v == null) {
                        continue;
                    }
                    if (v instanceof Number) {
                        cell.setCellValue(((Number) v).doubleValue());
                    } else if (v instanceof Boolean) {
                        cell.setCellValue(((Boolean) v).booleanValue());
                    } else {
                        String s = String.valueOf(v);
                        totalChars += s.length();
                        if (totalChars > MAX_TEXT_CHARS) {
                            return Result.fail(ErrorCode.INVALID_PARAM,
                                    "文本总量超过上限 " + MAX_TEXT_CHARS + " 字");
                        }
                        cell.setCellValue(s);
                    }
                }
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            wb.write(out);
            Result r = Result.success(out.toByteArray());
            r.parts.add("xl/worksheets/sheet1.xml");
            return r;
        } finally {
            wb.close();
        }
    }

    // ==================== pptx ====================

    private static Result createPptx(JSONObject spec) throws Exception {
        String unknown = unknownKey(spec, "slides", "theme");
        if (unknown != null) return Result.fail(ErrorCode.INVALID_PARAM, "pptx 不支持字段「" + unknown + "」");
        JSONArray slides = spec.getJSONArray("slides");
        if (slides == null || slides.isEmpty() || slides.size() > MAX_SLIDES) {
            return Result.fail(ErrorCode.INVALID_PARAM, "pptx 需要 1–" + MAX_SLIDES + " 页 slides");
        }
        if (spec.containsKey("theme") && !(spec.get("theme") instanceof JSONObject)) {
            return Result.fail(ErrorCode.INVALID_PARAM, "theme 必须是对象");
        }
        JSONObject theme = spec.getJSONObject("theme");
        if (theme == null) theme = new JSONObject();
        Object fontValue = theme.getOrDefault("font", "Microsoft YaHei");
        String font = fontValue instanceof String ? ((String) fontValue).trim() : "";
        java.awt.Color accent = pptColor(theme, "accent", "#176B75");
        java.awt.Color background = pptColor(theme, "background", "#F4F8FB");
        java.awt.Color foreground = pptColor(theme, "foreground", "#142840");
        if (unknownKey(theme, "font", "accent", "background", "foreground") != null || font.isEmpty()
                || font.length() > 80 || accent == null || background == null || foreground == null) {
            return Result.fail(ErrorCode.INVALID_PARAM, "theme 仅支持 font/accent/background/foreground，颜色需为 #RRGGBB");
        }
        try (XMLSlideShow ppt = new XMLSlideShow()) {
            ppt.setPageSize(new java.awt.Dimension(960, 540));
            int totalChars = 0;
            for (int i = 0; i < slides.size(); i++) {
                if (!(slides.get(i) instanceof JSONObject)) return Result.fail(ErrorCode.INVALID_PARAM, "幻灯片必须是对象");
                JSONObject item = slides.getJSONObject(i);
                String bad = unknownKey(item, "title", "bullets");
                if (bad != null) return Result.fail(ErrorCode.INVALID_PARAM, "第 " + (i + 1) + " 页不支持字段「" + bad + "」（只认 title/bullets）");
                String title = item.getString("title");
                JSONArray bullets = item.getJSONArray("bullets");
                if (title != null && title.codePointCount(0, title.length()) > 44 || bullets != null && bullets.size() > 5) {
                    return Result.fail(ErrorCode.INVALID_PARAM, "第 " + (i + 1) + " 页标题最多44字、要点最多5条，请拆页或精简");
                }
                XSLFSlide slide = ppt.createSlide();
                slide.getBackground().setFillColor(background);
                org.apache.poi.xslf.usermodel.XSLFAutoShape bar = slide.createAutoShape();
                bar.setShapeType(org.apache.poi.sl.usermodel.ShapeType.RECT);
                bar.setAnchor(new java.awt.Rectangle(52, 135, 72, 5));
                bar.setFillColor(accent);
                bar.setLineColor(null);
                if (title != null && !title.trim().isEmpty()) {
                    totalChars += title.length();
                    XSLFTextBox box = slide.createTextBox();
                    box.setAnchor(new java.awt.Rectangle(52, 36, 856, 92));
                    pptRun(box.addNewTextParagraph(), title.trim(), font, foreground, i == 0 ? 36 : 32, true);
                }
                if (bullets != null && !bullets.isEmpty()) {
                    XSLFTextBox body = slide.createTextBox();
                    body.setAnchor(new java.awt.Rectangle(52, 166, 856, 346));
                    for (Object bullet : bullets) {
                        if (!(bullet instanceof String) || ((String) bullet).codePointCount(0, ((String) bullet).length()) > 70) {
                            return Result.fail(ErrorCode.INVALID_PARAM, "第 " + (i + 1) + " 页每条要点需要文字且最多70字");
                        }
                        String value = (String) bullet;
                        totalChars += value.length();
                        XSLFTextParagraph paragraph = body.addNewTextParagraph();
                        paragraph.setBullet(true);
                        paragraph.setBulletFontColor(accent);
                        paragraph.setLeftMargin(24.0);
                        paragraph.setIndent(-18.0);
                        paragraph.setSpaceAfter(14.0);
                        pptRun(paragraph, value, font, foreground, 22, false);
                    }
                }
                if (totalChars > MAX_TEXT_CHARS) return Result.fail(ErrorCode.INVALID_PARAM, "文本总量超过上限 " + MAX_TEXT_CHARS + " 字");
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ppt.write(out);
            Result result = Result.success(out.toByteArray());
            result.parts.add("ppt/slides/*");
            return result;
        }
    }

    private static java.awt.Color pptColor(JSONObject theme, String key, String fallback) {
        Object value = theme.getOrDefault(key, fallback);
        return value instanceof String && ((String) value).matches("#[0-9a-fA-F]{6}") ? java.awt.Color.decode((String) value) : null;
    }

    private static void pptRun(XSLFTextParagraph paragraph, String text, String font, java.awt.Color color, double size, boolean bold) {
        org.apache.poi.xslf.usermodel.XSLFTextRun run = paragraph.addNewTextRun();
        run.setText(text);
        run.setFontFamily(font, org.apache.poi.common.usermodel.fonts.FontGroup.LATIN);
        run.setFontFamily(font, org.apache.poi.common.usermodel.fonts.FontGroup.EAST_ASIAN);
        run.setFontColor(color);
        run.setFontSize(size);
        run.setBold(bold);
    }

    /**
     * 产出字节是否是该格式的**有效 OOXML 包**：文件头必须是 zip，且包内顶层目录能认出类型
     * （{@link FileUtil#detectOoxmlFormat}，**不做后缀兜底**）。供服务端落盘前自检——
     * “文件头是 PK”不等于“是个合法 docx”。
     */
    public static boolean looksValid(byte[] data, String ext) {
        if (data == null || data.length < 4) {
            return false;
        }
        //先看文件头，避免为垃圾字节白落一次临时文件
        if (!((data[0] & 0xFF) == 0x50 && (data[1] & 0xFF) == 0x4B
                && (data[2] & 0xFF) == 0x03 && (data[3] & 0xFF) == 0x04)) {
            return false;
        }
        java.io.File tmp = null;
        try {
            tmp = java.io.File.createTempFile("officedocwrite", "." + ext);
            FileUtil.saveDataToFile(data, tmp.getAbsolutePath());
            return ext != null && ext.equalsIgnoreCase(FileUtil.detectOoxmlFormat(tmp.getAbsolutePath()));
        } catch (Exception e) {
            Log.info(e);
            return false;
        } finally {
            if (tmp != null) {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
            }
        }
    }

    /** 返回 o 里第一个不在 allowed 中的字段名；都认识返回 null */
    private static String unknownKey(JSONObject o, String... allowed) {
        List<String> ok = java.util.Arrays.asList(allowed);
        for (String k : o.keySet()) {
            if (!ok.contains(k)) {
                return k;
            }
        }
        return null;
    }

    /** 供探针/护栏用：把 POI 生成的字节放回 POI 读一遍（结构自检） */
    public static String readBackText(byte[] data, String ext) throws Exception {
        ByteArrayInputStream in = new ByteArrayInputStream(data);
        try {
            if ("docx".equalsIgnoreCase(ext)) {
                XWPFDocument d = new XWPFDocument(in);
                try {
                    StringBuilder sb = new StringBuilder();
                    for (XWPFParagraph p : d.getParagraphs()) {
                        sb.append(p.getText()).append('\n');
                    }
                    return sb.toString();
                } finally {
                    d.close();
                }
            }
            if ("xlsx".equalsIgnoreCase(ext)) {
                XSSFWorkbook wb = new XSSFWorkbook(in);
                try {
                    StringBuilder sb = new StringBuilder();
                    XSSFSheet sh = wb.getSheetAt(0);
                    for (int ri = 0; ri <= sh.getLastRowNum(); ri++) {
                        XSSFRow row = sh.getRow(ri);
                        if (row == null) {
                            continue;
                        }
                        for (int ci = 0; ci < row.getLastCellNum(); ci++) {
                            XSSFCell c = row.getCell(ci);
                            sb.append(c == null ? "" : cellText(c)).append(ci + 1 == row.getLastCellNum() ? '\n' : '\t');
                        }
                    }
                    return sb.toString();
                } finally {
                    wb.close();
                }
            }
            XMLSlideShow ppt = new XMLSlideShow(in);
            try {
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < ppt.getSlides().size(); i++) {
                    for (org.apache.poi.xslf.usermodel.XSLFShape sh : ppt.getSlides().get(i).getShapes()) {
                        if (sh instanceof org.apache.poi.xslf.usermodel.XSLFTextShape) {
                            String t = ((org.apache.poi.xslf.usermodel.XSLFTextShape) sh).getText();
                            if (t != null && !t.trim().isEmpty()) {
                                sb.append(t.replace('\n', ' ')).append('\n');
                            }
                        }
                    }
                }
                return sb.toString();
            } finally {
                ppt.close();
            }
        } finally {
            in.close();
        }
    }

    private static String cellText(XSSFCell c) {
        switch (c.getCellType()) {
            case NUMERIC:
                double v = c.getNumericCellValue();
                return (v == Math.floor(v) && !Double.isInfinite(v)) ? String.valueOf((long) v) : String.valueOf(v);
            case BOOLEAN:
                return String.valueOf(c.getBooleanCellValue());
            case FORMULA:
                return c.getCellFormula();
            default:
                return c.getStringCellValue();
        }
    }
}
