package com.DocSystem.agent.tool;

import java.util.List;
import java.io.ByteArrayInputStream;
import java.math.BigInteger;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.xpath.XPathConstants;
import javax.xml.xpath.XPathFactory;
import org.w3c.dom.Document;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTStyle;

import com.DocSystem.common.ErrorCode;
import com.DocSystem.common.OfficeDocWriter;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;

/**
 * P2 护栏：Office **写入**引擎（{@link OfficeDocWriter}）。
 *
 * <p>不连服务端、不碰仓库：只验证"spec → 文件字节"这一层的三件事：
 * ① 三种类型都能生成且能被 POI **回读**出内容（自有结构校验）；
 * ② 产物是有效的该格式包（魔数自检 {@code looksValid}，与读取侧 {@code detectOfficeActualFormat} 同源）；
 * ③ **坏输入一律明确失败**（空 spec / 缺字段 / 超限 / 老格式 / 非法 JSON），绝不产出半成品字节。</p>
 */
public class TestOfficeDocWriter {

    private static int pass = 0;
    private static int fail = 0;

    public static void main(String[] args) throws Exception {
        supportedExt();
        docx();
        docxTable();
        docxFormatting();
        docxLists();
        docxTableFormatting();
        docxInvalidParams();
        xlsx();
        pptx();
        rejects();
        rejectsUnknownFields();
        System.out.println("\n======== TestOfficeDocWriter: " + pass + " passed, " + fail + " failed ========");
        if (fail > 0) {
            System.exit(1);
        }
    }

    private static void supportedExt() {
        check("docx supported", OfficeDocWriter.isSupportedExt("docx"));
        check("xlsx supported", OfficeDocWriter.isSupportedExt("XLSX"));
        check("pptx supported", OfficeDocWriter.isSupportedExt("pptx"));
        check("doc NOT supported (裁定：老格式只读)", !OfficeDocWriter.isSupportedExt("doc"));
        check("xls NOT supported", !OfficeDocWriter.isSupportedExt("xls"));
        check("ppt NOT supported", !OfficeDocWriter.isSupportedExt("ppt"));
        check("txt NOT supported", !OfficeDocWriter.isSupportedExt("txt"));
        check("null NOT supported", !OfficeDocWriter.isSupportedExt(null));
        check("hint lists three", OfficeDocWriter.supportedHint().contains("docx")
                && OfficeDocWriter.supportedHint().contains("xlsx") && OfficeDocWriter.supportedHint().contains("pptx"));
    }

    // ---------- docx ----------

    private static void docx() throws Exception {
        JSONObject spec = JSON.parseObject("{\"paragraphs\":["
                + "{\"text\":\"P2 标题\",\"style\":\"Title\"},"
                + "\"P2 正文第一行\\n第二行\","
                + "{\"text\":\"P2 尾段\"}]}");
        OfficeDocWriter.Result r = OfficeDocWriter.create("docx", spec);
        check("docx create ok", r.ok(), r.message);
        if (!r.ok()) {
            return;
        }
        check("docx magic valid", OfficeDocWriter.looksValid(r.data, "docx"));
        String text = OfficeDocWriter.readBackText(r.data, "docx");
        check("docx readback has title", text.contains("P2 标题"), text);
        check("docx readback has body both lines", text.contains("第二行"), text);
        check("docx readback has tail", text.contains("P2 尾段"), text);
        check("docx parts reported", r.parts.contains("word/document.xml"));
    }

    /** 表格作为 paragraphs 的一项：按数组顺序落在两段之间，单元格文字齐全，短行补空格 */
    private static void docxTable() throws Exception {
        JSONObject spec = JSON.parseObject("{\"paragraphs\":[\"表前段\","
                + "{\"table\":[[\"事项\",\"负责人\"],[\"写方案\",\"张三\"],[\"只有一列\"],[\"数量\",3]]},"
                + "\"表后段\"]}");
        OfficeDocWriter.Result r = OfficeDocWriter.create("docx", spec);
        check("docx table create ok", r.ok(), r.message);
        if (!r.ok()) {
            return;
        }
        String xml = null;
        try (java.util.zip.ZipInputStream zip = new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(r.data))) {
            java.util.zip.ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (!"word/document.xml".equals(entry.getName())) continue;
                java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                int count;
                while ((count = zip.read(buffer)) != -1) output.write(buffer, 0, count);
                xml = output.toString("UTF-8");
                break;
            }
        }
        if (xml == null) throw new AssertionError("Missing document.xml");
        int before = xml.indexOf("表前段");
        int tbl = xml.indexOf("<w:tbl>");
        int after = xml.indexOf("表后段");
        check("docx table placed between paragraphs", before >= 0 && tbl > before && after > tbl,
                before + "/" + tbl + "/" + after);
        check("docx table has 4 rows", countOf(xml, "<w:tr>") == 4, String.valueOf(countOf(xml, "<w:tr>")));
        check("docx table has 8 cells (2 cols, short row padded)", countOf(xml, "<w:tc>") == 8,
                String.valueOf(countOf(xml, "<w:tc>")));
        check("docx table cell text", xml.contains("负责人") && xml.contains("张三") && xml.contains(">3<"));
    }

    private static void docxFormatting() throws Exception {
        JSONObject spec = JSON.parseObject("{\"header\":\"页眉\\n第二行\",\"footer\":\"页脚\",\"pageNumbers\":true,\"paragraphs\":["
                + "{\"text\":\"标题\",\"style\":\"Title\"},"
                + "{\"text\":\"小标题\",\"style\":\"Heading2\"},"
                + "{\"runs\":[{\"text\":\"  中 & <文>\\n\\n\",\"bold\":true,\"italic\":true,\"underline\":true,\"color\":\"#1a2B3c\"},"
                + "{\"text\":\"English 尾行\\n\",\"bold\":false,\"italic\":false,\"underline\":false}],"
                + "\"alignment\":\"both\",\"pageBreakBefore\":true,\"keepNext\":false}]}");
        OfficeDocWriter.Result result = OfficeDocWriter.create("docx", spec);
        check("docx formatting create", result.ok(), result.message);
        if (!result.ok()) return;
        try (XWPFDocument doc = new XWPFDocument(new ByteArrayInputStream(result.data))) {
            String[] names = {"Normal", "Title", "Subtitle", "Heading1", "Heading2", "Heading3", "Caption"};
            int[] sizes = {22, 48, 24, 32, 26, 24, 20};
            for (int i = 0; i < names.length; i++) {
                CTStyle style = doc.getStyles().getStyle(names[i]).getCTStyle();
                check("style definition " + names[i], style.getRPr().getSz().getVal().intValue() == sizes[i]
                        && java.util.Arrays.equals(new byte[]{0, 0, 0}, (byte[]) style.getRPr().getColor().getVal()));
                check("CJK and Latin fonts " + names[i], "Arial".equals(style.getRPr().getRFonts().getAscii())
                        && "Arial".equals(style.getRPr().getRFonts().getHAnsi())
                        && "宋体".equals(style.getRPr().getRFonts().getEastAsia()));
                if (i >= 3 && i <= 5) check("heading outline and keepNext " + names[i],
                        style.getPPr().isSetKeepNext() && style.getPPr().getOutlineLvl().getVal().intValue() == i - 3
                        && ("Heading " + (i - 2)).equals(style.getName().getVal()));
            }
            check("Title keeps following paragraph", doc.getStyles().getStyle("Title").getCTStyle().getPPr().isSetKeepNext());
            CTStyle normal = doc.getStyles().getStyle("Normal").getCTStyle();
            check("normal 1.35 line spacing and 6pt after with widow", normal.getPPr().getSpacing().getLine().intValue() == 324
                    && normal.getPPr().getSpacing().getAfter().intValue() == 120 && normal.getPPr().isSetWidowControl());
            List<XWPFParagraph> ps = doc.getParagraphs();
            check("styles applied", "Title".equals(ps.get(0).getStyle()) && "Heading2".equals(ps.get(1).getStyle())
                    && "Normal".equals(ps.get(2).getStyle()));
            check("run content and all newlines preserved", "  中 & <文>\n\nEnglish 尾行\n".equals(ps.get(2).getText()), ps.get(2).getText());
            check("run emphasis preserved", ps.get(2).getRuns().get(0).isBold() && ps.get(2).getRuns().get(0).isItalic()
                    && !ps.get(2).getRuns().get(1).isBold());
        }
        Document xml = xmlPart(result.data, "word/document.xml");
        check("A4 portrait and 25.4mm margins", has(xml, "/document/body/sectPr/pgSz[@w='11906' and @h='16838' and @orient='portrait']")
                && has(xml, "/document/body/sectPr/pgMar[@top='1440' and @bottom='1440' and @left='1440' and @right='1440']"));
        check("paragraph layout flags", has(xml, "/document/body/p[3]/pPr[jc/@val='both' and pageBreakBefore/@val='true' and keepNext/@val='false']"));
        check("run color underline and preserved spaces", has(xml, "/document/body/p[3]/r[1]/rPr[color/@val='1a2B3c' and u/@val='single']")
                && has(xml, "/document/body/p[3]/r[2]/rPr/u[@val='none']")
                && has(xml, "/document/body/p[3]/r[1]/t[@space='preserve']"));
        check("header text and break", has(xmlPart(result.data, "word/header1.xml"), "/hdr/p/r[t='页眉' and br and t='第二行']"));
        check("footer PAGE is a field", has(xmlPart(result.data, "word/footer1.xml"), "/ftr/p[fldSimple/@instr=' PAGE ' and r/t='页脚']"));
        check("header footer relationships present", has(xml, "/document/body/sectPr/headerReference[@type='default' and @id]")
                && has(xml, "/document/body/sectPr/footerReference[@type='default' and @id]"));
        OfficeDocWriter.Result plain = OfficeDocWriter.create("docx", JSON.parseObject("{\"paragraphs\":[\"正文\"]}"));
        check("page numbers absent by default", part(plain.data, "word/footer1.xml") == null);
        OfficeDocWriter.Result footer = OfficeDocWriter.create("docx", JSON.parseObject("{\"paragraphs\":[\"正文\"],\"footer\":\"固定文字\",\"pageNumbers\":false}"));
        check("plain footer without PAGE", has(xmlPart(footer.data, "word/footer1.xml"), "/ftr[p/r/t='固定文字' and not(p/fldSimple)]"));
    }

    private static void docxLists() throws Exception {
        OfficeDocWriter.Result result = OfficeDocWriter.create("docx", JSON.parseObject("{\"paragraphs\":["
                + "{\"text\":\"一\",\"list\":\"numbered\"},{\"text\":\"二级\",\"list\":\"numbered\",\"level\":1},"
                + "{\"text\":\"三级\",\"list\":\"numbered\",\"level\":2},\"分隔\","
                + "{\"text\":\"重启\",\"list\":\"numbered\"},"
                + "{\"text\":\"点\",\"list\":\"bullet\"},{\"text\":\"子点\",\"list\":\"bullet\",\"level\":2},"
                + "{\"text\":\"切回\",\"list\":\"numbered\"},{\"table\":[[\"分隔表\"]]},"
                + "{\"text\":\"表后重启\",\"list\":\"numbered\"}]}"));
        check("docx native list create", result.ok(), result.message);
        if (!result.ok()) return;
        try (XWPFDocument doc = new XWPFDocument(new ByteArrayInputStream(result.data))) {
            List<XWPFParagraph> p = doc.getParagraphs();
            BigInteger first = p.get(0).getNumID();
            check("continuous list shares numId across levels", first != null && first.equals(p.get(1).getNumID()) && first.equals(p.get(2).getNumID()));
            check("levels 0..2 are native ilvl", p.get(0).getNumIlvl().intValue() == 0 && p.get(1).getNumIlvl().intValue() == 1
                    && p.get(2).getNumIlvl().intValue() == 2);
            check("nonlist paragraph has no numbering", p.get(3).getNumID() == null);
            check("plain paragraph restarts numbering", !first.equals(p.get(4).getNumID()));
            check("type switch starts new list", !p.get(4).getNumID().equals(p.get(5).getNumID())
                    && p.get(5).getNumID().equals(p.get(6).getNumID()) && !p.get(6).getNumID().equals(p.get(7).getNumID()));
            check("table breaks list sequence", !p.get(7).getNumID().equals(p.get(8).getNumID()));
            check("list text unchanged without fake prefixes", "一".equals(p.get(0).getText()) && "子点".equals(p.get(6).getText()));
        }
        Document xml = xmlPart(result.data, "word/numbering.xml");
        check("three-level decimal and bullet definitions", has(xml, "/numbering[count(abstractNum)=2 and count(abstractNum/lvl)=6]" )
                && has(xml, "/numbering/abstractNum/lvl[numFmt/@val='bullet' and lvlText/@val='•']")
                && has(xml, "/numbering/abstractNum/lvl[@ilvl='2' and numFmt/@val='decimal' and lvlText/@val='%3.']"));
        check("each new numbered sequence starts at one", has(xml, "/numbering[count(num)=5 and count(num/lvlOverride[startOverride/@val='1'])=15]"));
    }

    private static void docxTableFormatting() throws Exception {
        OfficeDocWriter.Result result = OfficeDocWriter.create("docx", JSON.parseObject("{\"paragraphs\":["
                + "{\"table\":[[\"H1\",\"H2\"],[\"A\\nB\"],[true,null]],\"columnWidths\":[1,3]},"
                + "{\"table\":[[\"普通首行\",\"值\"],[\"次行\",2]],\"headerRow\":false}]}"));
        check("docx table formatting create", result.ok(), result.message);
        if (!result.ok()) return;
        Document xml = xmlPart(result.data, "word/document.xml");
        check("table conditional flags match header option", has(xml, "/document/body/tbl[1]/tblPr/tblLook[@val='0420']")
                && has(xml, "/document/body/tbl[2]/tblPr/tblLook[@val='0400']"));
        check("table fixed full body width", has(xml, "/document/body/tbl[1]/tblPr[tblW/@w='9026' and tblW/@type='dxa' and tblLayout/@type='fixed']"));
        check("proportional grid and tcW agree on every row", has(xml, "/document/body/tbl[1][tblGrid/gridCol[1]/@w='2257' and tblGrid/gridCol[2]/@w='6769'"
                + " and count(tr/tc[1]/tcPr/tcW[@w='2257' and @type='dxa'])=3 and count(tr/tc[2]/tcPr/tcW[@w='6769' and @type='dxa'])=3]"));
        check("default equal widths", has(xml, "/document/body/tbl[2]/tblGrid[count(gridCol[@w='4513'])=2]"));
        check("repeat only header row and no exact heights", has(xml, "/document/body/tbl[1][tr[1]/trPr/tblHeader and count(tr/trPr/tblHeader)=1 and not(tr/trPr/trHeight)]"));
        check("all table rows prevent page splits without fixed heights", has(xml,
                "/document/body[count(tbl/tr)=5 and count(tbl/tr[trPr/cantSplit[@val='true' or @val='1' or @val='on' or not(@val)]])=5"
                + " and not(tbl/tr/trPr/trHeight)]"));
        check("table cells centered vertically with compact paragraphs", has(xml,
                "/document/body/tbl[count(tr/tc)=count(tr/tc[tcPr/vAlign/@val='center' and p/pPr/spacing/@after='0'])]"));
        check("6pt padding and thin grey borders", has(xml, "/document/body/tbl[1]/tblPr[tblCellMar/top/@w='120' and tblCellMar/bottom/@w='120'"
                + " and tblCellMar/left/@w='120' and tblCellMar/right/@w='120' and count(tblBorders/*[@color='B8C2CC' and @sz='4' and @val='single'])=6]"));
        check("blue grey header with bold text and alternate body fills", has(xml, "/document/body/tbl[1][tr[1]/tc/tcPr/shd/@fill='DCE6F1'"
                + " and tr[1]/tc/p/r/rPr/b/@val='true' and tr[2]/tc/tcPr/shd/@fill='FFFFFF' and tr[3]/tc/tcPr/shd/@fill='F3F6FA']"));
        check("headerRow false has no header treatment", has(xml, "/document/body/tbl[2][not(tr/trPr/tblHeader) and not(tr[1]/tc/p/r/rPr/b)"
                + " and tr[1]/tc/tcPr/shd/@fill='FFFFFF' and tr[2]/tc/tcPr/shd/@fill='F3F6FA']"));
        try (XWPFDocument doc = new XWPFDocument(new ByteArrayInputStream(result.data))) {
            check("table cells preserve newlines and pad short rows", "A\nB".equals(doc.getTables().get(0).getRow(1).getCell(0).getText())
                    && "".equals(doc.getTables().get(0).getRow(1).getCell(1).getText())
                    && "true".equals(doc.getTables().get(0).getRow(2).getCell(0).getText()));
        }
    }

    private static void docxInvalidParams() {
        String[] specs = {
                "{\"paragraphs\":{}}", "{\"paragraphs\":[null]}", "{\"paragraphs\":[3]}",
                "{\"paragraphs\":[{\"text\":null}]}", "{\"paragraphs\":[{\"text\":1}]}",
                "{\"paragraphs\":[{\"style\":\"Custom\"}]}", "{\"paragraphs\":[{\"style\":null}]}",
                "{\"paragraphs\":[{\"alignment\":\"justify\"}]}", "{\"paragraphs\":[{\"pageBreakBefore\":\"true\"}]}",
                "{\"paragraphs\":[{\"keepNext\":1}]}", "{\"paragraphs\":[{\"list\":\"decimal\"}]}",
                "{\"paragraphs\":[{\"level\":0}]}", "{\"paragraphs\":[{\"list\":\"bullet\",\"level\":3}]}",
                "{\"paragraphs\":[{\"list\":\"bullet\",\"level\":-1}]}", "{\"paragraphs\":[{\"list\":\"bullet\",\"level\":1.0}]}",
                "{\"paragraphs\":[{\"list\":\"bullet\",\"level\":\"1\"}]}",
                "{\"paragraphs\":[{\"text\":\"a\",\"runs\":[]}]}", "{\"paragraphs\":[{\"runs\":{}}]}",
                "{\"paragraphs\":[{\"runs\":[\"x\"]}]}", "{\"paragraphs\":[{\"runs\":[{}]}]}",
                "{\"paragraphs\":[{\"runs\":[{\"text\":\"a\",\"unknown\":true}]}]}",
                "{\"paragraphs\":[{\"runs\":[{\"text\":\"a\",\"bold\":1}]}]}",
                "{\"paragraphs\":[{\"runs\":[{\"text\":\"a\",\"italic\":null}]}]}",
                "{\"paragraphs\":[{\"runs\":[{\"text\":\"a\",\"underline\":\"single\"}]}]}",
                "{\"paragraphs\":[{\"runs\":[{\"text\":\"a\",\"color\":\"112233\"}]}]}",
                "{\"paragraphs\":[{\"runs\":[{\"text\":\"a\",\"color\":\"#abcdex\"}]}]}",
                "{\"paragraphs\":[{\"headerRow\":false}]}", "{\"paragraphs\":[{\"columnWidths\":[1]}]}",
                "{\"paragraphs\":[{\"table\":[[\"x\"]],\"runs\":[]}]}",
                "{\"paragraphs\":[{\"table\":[[\"x\"]],\"alignment\":\"center\"}]}",
                "{\"paragraphs\":[{\"table\":[[\"x\"]],\"headerRow\":null}]}",
                "{\"paragraphs\":[{\"table\":[[{}]]}]}",
                "{\"paragraphs\":[{\"table\":[[\"x\",\"y\"]],\"columnWidths\":[1]}]}",
                "{\"paragraphs\":[{\"table\":[[\"x\"]],\"columnWidths\":[0]}]}",
                "{\"paragraphs\":[{\"table\":[[\"x\"]],\"columnWidths\":[-1]}]}",
                "{\"paragraphs\":[{\"table\":[[\"x\"]],\"columnWidths\":[\"1\"]}]}",
                "{\"paragraphs\":[{\"table\":[[\"x\"]],\"columnWidths\":null}]}",
                "{\"paragraphs\":[\"x\"],\"header\":1}", "{\"paragraphs\":[\"x\"],\"footer\":null}",
                "{\"paragraphs\":[\"x\"],\"pageNumbers\":\"true\"}"
        };
        for (String spec : specs) {
            OfficeDocWriter.Result r = OfficeDocWriter.create("docx", JSON.parseObject(spec));
            check("docx invalid spec " + spec, !r.ok() && ErrorCode.INVALID_PARAM.equals(r.errorCode), r.message);
        }
        JSONObject large = JSON.parseObject("{\"paragraphs\":[{\"runs\":[{\"text\":\"a\"}]}],\"header\":\"h\"}");
        char[] chars = new char[OfficeDocWriter.MAX_TEXT_CHARS];
        java.util.Arrays.fill(chars, 'x');
        large.put("footer", new String(chars));
        OfficeDocWriter.Result r = OfficeDocWriter.create("docx", large);
        check("headers footers and runs count toward text limit", !r.ok() && ErrorCode.INVALID_PARAM.equals(r.errorCode));
    }

    private static byte[] part(byte[] data, String name) throws Exception {
        try (java.util.zip.ZipInputStream zip = new java.util.zip.ZipInputStream(new ByteArrayInputStream(data))) {
            java.util.zip.ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (!name.equals(entry.getName())) continue;
                java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                int count;
                while ((count = zip.read(buffer)) != -1) out.write(buffer, 0, count);
                return out.toByteArray();
            }
        }
        return null;
    }

    private static Document xmlPart(byte[] data, String name) throws Exception {
        byte[] content = part(data, name);
        if (content == null) throw new AssertionError("Missing " + name);
        // Ignore namespace prefixes for compact assertions against generated OOXML only.
        String xml = new String(content, "UTF-8").replaceAll("(<[/]?)[A-Za-z0-9]+:", "$1")
                .replaceAll(" [A-Za-z0-9]+:([A-Za-z]+)=", " $1=");
        return DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(new ByteArrayInputStream(xml.getBytes("UTF-8")));
    }

    private static boolean has(Document xml, String expression) throws Exception {
        return (Boolean) XPathFactory.newInstance().newXPath().evaluate("boolean(" + expression + ")", xml, XPathConstants.BOOLEAN);
    }

    private static int countOf(String s, String needle) {
        int n = 0;
        for (int i = s.indexOf(needle); i >= 0; i = s.indexOf(needle, i + needle.length())) {
            n++;
        }
        return n;
    }

    // ---------- xlsx ----------

    private static void xlsx() throws Exception {
        JSONObject spec = JSON.parseObject("{\"sheet\":\"预算\",\"rows\":["
                + "[\"名称\",\"数量\"],[\"苹果\",3],[\"合计\",true],[\"空\",null]]}");
        OfficeDocWriter.Result r = OfficeDocWriter.create("xlsx", spec);
        check("xlsx create ok", r.ok(), r.message);
        if (!r.ok()) {
            return;
        }
        check("xlsx magic valid", OfficeDocWriter.looksValid(r.data, "xlsx"));
        String text = OfficeDocWriter.readBackText(r.data, "xlsx");
        check("xlsx readback header", text.contains("名称") && text.contains("数量"), text);
        check("xlsx readback chinese cell", text.contains("苹果"), text);
        check("xlsx readback number as int", text.contains("3"), text);
        check("xlsx sheet named", text.length() > 0);
    }

    // ---------- pptx ----------

    private static void pptx() throws Exception {
        JSONObject spec = JSON.parseObject("{\"slides\":["
                + "{\"title\":\"第一页标题\",\"bullets\":[\"要点一\",\"要点二\"]},"
                + "{\"title\":\"第二页标题\",\"bullets\":[\"只有一个要点\"]}]}");
        OfficeDocWriter.Result r = OfficeDocWriter.create("pptx", spec);
        check("pptx create ok", r.ok(), r.message);
        if (!r.ok()) {
            return;
        }
        check("pptx magic valid", OfficeDocWriter.looksValid(r.data, "pptx"));
        String text = OfficeDocWriter.readBackText(r.data, "pptx");
        check("pptx readback slide1 title", text.contains("第一页标题"), text);
        check("pptx readback bullets", text.contains("要点一") && text.contains("要点二"), text);
        check("pptx readback slide2", text.contains("第二页标题"), text);
        try (org.apache.poi.xslf.usermodel.XMLSlideShow deck = new org.apache.poi.xslf.usermodel.XMLSlideShow(new java.io.ByteArrayInputStream(r.data))) {
            check("pptx wide canvas", deck.getPageSize().equals(new java.awt.Dimension(960, 540)));
            check("pptx default palette", java.awt.Color.decode("#F4F8FB").equals(deck.getSlides().get(0).getBackground().getFillColor()));
        }
        spec.put("theme", JSON.parseObject("{font:'WenQuanYi Zen Hei',background:'#102840',foreground:'#FFFFFF'}"));
        r = OfficeDocWriter.create("pptx", spec);
        check("pptx custom theme accepted", r.ok(), r.message);
        try (org.apache.poi.xslf.usermodel.XMLSlideShow deck = new org.apache.poi.xslf.usermodel.XMLSlideShow(new java.io.ByteArrayInputStream(r.data))) {
            check("pptx custom palette", java.awt.Color.decode("#102840").equals(deck.getSlides().get(0).getBackground().getFillColor()));
            org.apache.poi.xslf.usermodel.XSLFTextBox title = (org.apache.poi.xslf.usermodel.XSLFTextBox) deck.getSlides().get(0).getShapes().get(1);
            check("pptx custom font", title.getTextParagraphs().stream().flatMap(q -> q.getTextRuns().stream())
                    .anyMatch(run -> "第一页标题".equals(run.getRawText()) && "WenQuanYi Zen Hei".equals(run.getFontFamily())));
        }
    }

    // ---------- 坏输入一律拒绝 ----------

    private static void rejects() {
        check("doc ext rejected", !OfficeDocWriter.create("doc", JSON.parseObject("{}")).ok());
        check("null spec docx rejected", !OfficeDocWriter.create("docx", null).ok());
        check("docx without paragraphs rejected", !OfficeDocWriter.create("docx", JSON.parseObject("{}")).ok());
        check("docx empty paragraphs rejected",
                !OfficeDocWriter.create("docx", JSON.parseObject("{\"paragraphs\":[]}")).ok());
        check("xlsx without rows rejected", !OfficeDocWriter.create("xlsx", JSON.parseObject("{}")).ok());
        check("xlsx bad row rejected",
                !OfficeDocWriter.create("xlsx", JSON.parseObject("{\"rows\":[\"notarray\"]}")).ok());
        check("pptx without slides rejected", !OfficeDocWriter.create("pptx", JSON.parseObject("{}")).ok());

        // 参数错误码统一 INVALID_PARAM（调用方据此修正入参而不是重试）
        OfficeDocWriter.Result r = OfficeDocWriter.create("docx", JSON.parseObject("{}"));
        check("invalid param code", ErrorCode.INVALID_PARAM.equals(r.errorCode), String.valueOf(r.errorCode));
        check("failure message not empty", r.message != null && !r.message.isEmpty());

        // 超限：段落数
        StringBuilder sb = new StringBuilder("{\"paragraphs\":[");
        for (int i = 0; i <= OfficeDocWriter.MAX_PARAGRAPHS; i++) {
            if (i > 0) sb.append(',');
            sb.append("\"x\"");
        }
        sb.append("]}");
        check("too many paragraphs rejected", !OfficeDocWriter.create("docx", JSON.parseObject(sb.toString())).ok());

        // 超限：文本总量
        StringBuilder big = new StringBuilder("{\"paragraphs\":[\"");
        for (int i = 0; i < OfficeDocWriter.MAX_TEXT_CHARS + 10; i++) big.append('a');
        big.append("\"]}");
        check("too much text rejected", !OfficeDocWriter.create("docx", JSON.parseObject(big.toString())).ok());

        // looksValid 对损坏字节说 false
        check("looksValid false on junk", !OfficeDocWriter.looksValid("junk".getBytes(), "docx"));
        check("looksValid false on null", !OfficeDocWriter.looksValid(null, "docx"));
        check("looksValid false on cross-format", !OfficeDocWriter.looksValid(new byte[]{'P', 'K', 3, 4}, "docx"));
    }

    /** 不认识的字段一律报 INVALID_PARAM（静默忽略会让模型以为写进去了） */
    private static void rejectsUnknownFields() {
        String[][] cases = {
                {"docx", "{\"paragraphs\":[\"a\"],\"tables\":[{\"rows\":[[\"x\"]]}]}", "tables"},
                {"docx", "{\"paragraphs\":[{\"text\":\"a\",\"unknownField\":true}]}", "unknownField"},
                {"docx", "{\"paragraphs\":[{\"text\":\"a\",\"table\":[[\"x\"]]}]}", "table"},
                {"docx", "{\"paragraphs\":[{\"table\":[\"x\",\"y\"]}]}", "table"},
                {"docx", "{\"paragraphs\":[{\"table\":[]}]}", "table"},
                {"xlsx", "{\"rows\":[[\"a\"]],\"headers\":[\"h\"]}", "headers"},
                {"pptx", "{\"slides\":[{\"title\":\"t\"}],\"theme\":\"dark\"}", "theme"},
                {"pptx", "{\"slides\":[{\"title\":\"t\",\"notes\":\"n\"}]}", "notes"}};
        for (String[] c : cases) {
            OfficeDocWriter.Result r = OfficeDocWriter.create(c[0], JSON.parseObject(c[1]));
            check(c[0] + " rejects " + c[1], !r.ok() && ErrorCode.INVALID_PARAM.equals(r.errorCode)
                    && r.message != null && r.message.contains(c[2]), r.message);
        }
        OfficeDocWriter.Result hint = OfficeDocWriter.create("docx", JSON.parseObject(cases[0][1]));
        check("docx unknown-field message shows table syntax", hint.message != null
                && hint.message.contains("{\"table\":"), hint.message);
    }

    // ---------- helpers ----------

    private static void check(String name, boolean cond) {
        check(name, cond, null);
    }

    private static void check(String name, boolean cond, String detail) {
        if (cond) {
            pass++;
            System.out.println("[PASS] " + name);
        } else {
            fail++;
            System.out.println("[FAIL] " + name + (detail == null || detail.isEmpty() ? "" : "  -> " + detail));
        }
    }

    @SuppressWarnings("unused")
    private static List<String> unused(List<String> l) {
        return l;
    }
}
