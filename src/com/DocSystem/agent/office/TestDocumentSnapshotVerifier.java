package com.DocSystem.agent.office;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.security.MessageDigest;
import java.util.Base64;
import org.apache.poi.xwpf.usermodel.*;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.*;

/** Snapshot fixtures are produced by POI, independently of the adapter under test. */
public class TestDocumentSnapshotVerifier {
    private static int checks;
    public static void main(String[] args) throws Exception {
        if (args.length > 0) {
            if (args.length < 2 || args.length > 3 || args.length == 3 && !"--negative-tests".equals(args[2]))
                throw new IllegalArgumentException("Usage: TestDocumentSnapshotVerifier read.json snapshot.docx [--negative-tests]");
            JSONObject document = JSON.parseObject(new String(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(args[0])), java.nio.charset.StandardCharsets.UTF_8));
            byte[] saved = java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(args[1]));
            JSONObject result = OfficeVerificationProcess.verify("docx", document, saved);
            System.out.println(result.toJSONString());
            if (!"VERIFIED".equals(result.getString("status"))) throw new AssertionError("Real adapter snapshot did not verify");
            if (args.length == 3) realNegativeTests(document, saved);
            return;
        }
        try (XWPFDocument doc = new XWPFDocument()) {
            XWPFStyles styles = doc.createStyles();
            CTStyle normal = CTStyle.Factory.newInstance(); normal.setStyleId("Normal"); normal.setType(STStyleType.PARAGRAPH);
            normal.setDefault(STOnOff.TRUE); normal.addNewName().setVal("Normal");
            CTRPr defaults = normal.addNewRPr(); defaults.addNewRFonts().setAscii("Arial"); defaults.addNewSz().setVal(BigInteger.valueOf(24));
            defaults.addNewColor().setVal("123456"); styles.addStyle(new XWPFStyle(normal));
            XWPFParagraph p = doc.createParagraph(); p.setStyle("Normal"); p.setAlignment(ParagraphAlignment.CENTER);
            p.setIndentationLeft(120); p.setIndentationHanging(60); p.setSpacingBefore(80); p.setSpacingAfter(100);
            p.setSpacingBetween(1.5); p.setPageBreak(true);
            XWPFRun r1 = p.createRun(); r1.setText("你"); r1.setBold(true);
            XWPFRun r2 = p.createRun(); r2.setText("好🙂"); r2.setBold(true);
            XWPFTable table = doc.createTable(1, 2); table.getRow(0).getCell(0).setText("甲"); table.getRow(0).getCell(1).setText("乙");
            CTSectPr section = doc.getDocument().getBody().addNewSectPr();
            section.set(org.apache.xmlbeans.XmlObject.Factory.parse("<xml-fragment xmlns:w='http://schemas.openxmlformats.org/wordprocessingml/2006/main'>"
                    + "<w:pgSz w:w='11906' w:h='16838'/><w:pgMar w:left='1440' w:right='1440' w:top='720' w:bottom='720'/></xml-fragment>"));
            JSONObject state = JSON.parseObject("{elements:[{index:0,type:'paragraph',text:'你好🙂',style:'Normal',heading:0,alignment:'center',"
                    + "left:120,right:0,firstLine:-60,before:80,after:100,line:360,lineRule:'auto',keepNext:false,keepLines:false,pageBreakBefore:true,images:0,"
                    + "defaultFormat:{font:'Arial',size:12,color:'#123456'},runs:[{start:0,end:4,text:'你好🙂',format:{font:'Arial',size:12,color:'#123456',bold:true,italic:false,underline:false}}]},"
                    + "{index:1,type:'table',rows:[['甲','乙']]}],images:[],header:'',footer:'',pageLayout:{supported:true,width:11906,height:16838,left:1440,right:1440,top:720,bottom:720}}");
            table.getCTTbl().set(org.apache.xmlbeans.XmlObject.Factory.parse("<xml-fragment xmlns:w='http://schemas.openxmlformats.org/wordprocessingml/2006/main'>"
                    + "<w:tblPr><w:tblLook w:val='04A0'/></w:tblPr><w:tblGrid><w:gridCol w:w='2000'/><w:gridCol w:w='3000'/></w:tblGrid>"
                    + "<w:tr><w:tc><w:p><w:r><w:t>甲</w:t></w:r></w:p></w:tc><w:tc><w:p><w:r><w:t>乙</w:t></w:r></w:p></w:tc></w:tr></xml-fragment>"));
            JSONObject observedTable = state.getJSONArray("elements").getJSONObject(1);
            observedTable.put("rowHeights", JSON.parseArray("[{rule:'auto',twips:0}]"));
            observedTable.put("look", JSON.parseObject("{firstColumn:true,headerRow:true,lastColumn:false,lastRow:false,bandedRows:true,bandedColumns:false}"));
            observedTable.put("grid", JSON.parseObject("{rectangular:true,columnWidths:[2000,3000],cells:[[{gridSpan:1,verticalMerge:'none'},{gridSpan:1,verticalMerge:'none'}]]}"));
            JSONArray contents=new JSONArray(), cellRow=new JSONArray();
            for(String value:new String[]{"甲","乙"}) {
                JSONObject cell=new JSONObject(),para=JSON.parseObject("{type:'paragraph',runs:[]}");para.put("text",value);
                JSONObject run=new JSONObject();run.put("text",value);run.put("format",JSON.parseObject("{font:'Arial',size:12,color:'#123456'}"));para.getJSONArray("runs").add(run);
                JSONArray elements=new JSONArray();elements.add(para);cell.put("elements",elements);
                cell.put("shading", JSON.parseObject("{direct:null,effective:{pattern:'nil'}}"));cellRow.add(cell);
            }
            contents.add(cellRow);observedTable.put("cells",contents);
            // A lost decoration must be a mismatch even if the paragraph text is identical.
            JSONObject decorated = state.getJSONArray("elements").getJSONObject(0);
            decorated.put("tabs", JSON.parseArray("[{position:8505,alignment:'right',leader:'underscore'}]"));
            decorated.getJSONArray("runs").getJSONObject(0).getJSONObject("format").put("strikethrough", "single");
            JSONObject loss = DocumentSnapshotVerifier.verify(state, bytes(doc));
            require("MISMATCH".equals(loss.getString("status")) && loss.getJSONArray("failures").toJSONString().contains("制表位")
                    && loss.getJSONArray("failures").toJSONString().contains("strikethrough"), "Missing native formatting is detected");
            decorated.remove("tabs");
            decorated.getJSONArray("runs").getJSONObject(0).getJSONObject("format").remove("strikethrough");
            byte[] bytes = bytes(doc);
            status(state, bytes, "VERIFIED", "Matching body, run merge, inherited font, hanging indent and page");
            state.put("trackChanges", JSON.parseObject("{enabled:true}"));
            status(state, bytes, "MISMATCH", "Missing saved revision setting");
            doc.setTrackRevisions(true);
            status(state, bytes(doc), "VERIFIED", "Saved revision setting matches");
            doc.setTrackRevisions(false);
            state.getJSONObject("trackChanges").put("enabled", false);
            status(state, bytes(doc), "VERIFIED", "Explicit false revision flag is disabled");
            XWPFFootnote footnote = doc.createFootnote();
            footnote.createParagraph().createRun().setText("年度报告");
            CTR anchor = p.createRun().getCTR();
            anchor.addNewFootnoteReference().setId(footnote.getId());
            state.put("notes", JSON.parseArray("[{kind:'footnote',text:'年度报告',location:{element:0,offset:4}}]"));
            status(state, bytes(doc), "VERIFIED", "Footnote mark is outside visible body text");
            state.getJSONArray("notes").getJSONObject(0).getJSONObject("location").put("offset", 1);
            status(state, bytes(doc), "MISMATCH", "Wrong footnote anchor is detected");
            state.getJSONArray("notes").getJSONObject(0).getJSONObject("location").put("offset", 4);
            state.getJSONArray("notes").getJSONObject(0).put("text", "另一份报告");
            status(state, bytes(doc), "MISMATCH", "Wrong footnote text is detected");
            anchor.removeFootnoteReference(0);
            p.removeRun(p.getRuns().size() - 1);
            doc.removeFootnote(0);
            state.remove("notes");
            state.remove("trackChanges");
            CTTcPr cellProperties = table.getCTTbl().getTrArray(0).getTcArray(1).addNewTcPr();
            cellProperties.set(org.apache.xmlbeans.XmlObject.Factory.parse("<xml-fragment xmlns:w='http://schemas.openxmlformats.org/wordprocessingml/2006/main'><w:shd w:val='clear' w:fill='DDEEFF'/></xml-fragment>"));
            cellRow.getJSONObject(1).put("shading", JSON.parseObject("{direct:{pattern:'clear',color:'#ddeeff'},effective:{pattern:'clear',color:'#ddeeff'}}"));
            status(state, bytes(doc), "VERIFIED", "RGB cell shading matches");
            cellProperties.set(org.apache.xmlbeans.XmlObject.Factory.parse("<xml-fragment xmlns:w='http://schemas.openxmlformats.org/wordprocessingml/2006/main'><w:shd w:val='clear' w:fill='FF0000'/></xml-fragment>"));
            status(state, bytes(doc), "MISMATCH", "Real cell fill change fails");
            cellProperties.unsetShd();status(state, bytes(doc), "MISMATCH", "Removed cell fill fails");
            cellRow.getJSONObject(1).put("shading", JSON.parseObject("{direct:null,effective:{pattern:'nil'}}"));
            cellRow.getJSONObject(1).remove("shading");status(state, bytes(doc), "INCOMPLETE", "Missing cell fill observation is incomplete");
            cellRow.getJSONObject(1).put("shading", JSON.parseObject("{direct:null,effective:{pattern:'nil'}}"));
            CTTrPr rowProperties = table.getCTTbl().getTrArray(0).addNewTrPr();
            CTHeight rowHeight = rowProperties.addNewTrHeight(); rowHeight.setVal(BigInteger.valueOf(720)); rowHeight.setHRule(STHeightRule.AT_LEAST);
            observedTable.put("rowHeights", JSON.parseArray("[{rule:'atLeast',twips:720}]"));
            status(state, bytes(doc), "VERIFIED", "Minimum row height");
            rowHeight.setVal(BigInteger.valueOf(800));
            status(state, bytes(doc), "MISMATCH", "Changed minimum row height");
            rowHeight.setVal(BigInteger.valueOf(720)); rowHeight.setHRule(STHeightRule.EXACT);
            status(state, bytes(doc), "MISMATCH", "Changed row height rule");
            observedTable.getJSONArray("rowHeights").getJSONObject(0).put("rule", "exact");
            status(state, bytes(doc), "VERIFIED", "Exact row height");
            rowHeight.unsetHRule();
            status(state, bytes(doc), "INCOMPLETE", "Missing exported rule cannot verify");
            rowProperties.removeTrHeight(0);
            observedTable.remove("rowHeights");
            status(state, bytes(doc), "INCOMPLETE", "Missing row observation cannot verify");
            observedTable.put("rowHeights", JSON.parseArray("[{rule:'auto',twips:0}]"));
            observedTable.getJSONObject("grid").getJSONArray("columnWidths").set(1, 3003);
            status(state, bytes, "MISMATCH", "Wrong table grid width"); observedTable.getJSONObject("grid").getJSONArray("columnWidths").set(1, 3000);
            observedTable.getJSONObject("look").put("bandedRows", false);
            status(state, bytes, "MISMATCH", "Wrong table conditional style flag"); observedTable.getJSONObject("look").put("bandedRows", true);
            table.getCTTbl().getTblPr().unsetTblLook();
            status(state, bytes(doc), "VERIFIED", "Absent look has no effect without a table style");
            CTStyle tableStyle = CTStyle.Factory.newInstance(); tableStyle.setStyleId("NamedTable"); tableStyle.setType(STStyleType.TABLE);
            tableStyle.addNewName().setVal("Named Table"); styles.addStyle(new XWPFStyle(tableStyle));
            table.getCTTbl().getTblPr().addNewTblStyle().setVal("NamedTable");
            status(state, bytes(doc), "INCOMPLETE", "Applied style still requires look evidence");
            table.getCTTbl().getTblPr().unsetTblStyle();
            CTStyle defaultTable = CTStyle.Factory.newInstance(); defaultTable.setStyleId("DefaultTable"); defaultTable.setType(STStyleType.TABLE);
            defaultTable.setDefault(STOnOff.TRUE); defaultTable.addNewName().setVal("Default Table"); styles.addStyle(new XWPFStyle(defaultTable));
            status(state, bytes(doc), "INCOMPLETE", "Default table style still requires look evidence");
            table.getCTTbl().getTblPr().set(org.apache.xmlbeans.XmlObject.Factory.parse("<xml-fragment xmlns:w='http://schemas.openxmlformats.org/wordprocessingml/2006/main'><w:tblLook w:val='04A0'/></xml-fragment>"));
            observedTable.getJSONObject("grid").getJSONArray("cells").getJSONArray(0).getJSONObject(1).put("verticalMerge", "continue");
            status(state, bytes, "MISMATCH", "Wrong vertical merge"); observedTable.getJSONObject("grid").getJSONArray("cells").getJSONArray(0).getJSONObject(1).put("verticalMerge", "none");
            JSONObject cellFormat=cellRow.getJSONObject(1).getJSONArray("elements").getJSONObject(0).getJSONArray("runs").getJSONObject(0).getJSONObject("format");
            cellFormat.put("color","#FF0000");status(state,bytes,"MISMATCH","Cell character color loss is detected");cellFormat.put("color","#123456");
            JSONObject layoutCell = cellRow.getJSONObject(1);
            layoutCell.put("verticalAlignment", "center");
            status(state, bytes, "MISMATCH", "Lost explicit cell vertical alignment");
            layoutCell.remove("verticalAlignment");
            layoutCell.put("borders", JSON.parseObject("{bottom:{style:'single',width:1.5,color:'#1F4E79'}}"));
            status(state, bytes, "MISMATCH", "Lost explicit cell bottom border");
            layoutCell.remove("borders");
            observedTable.remove("cells");status(state,bytes,"INCOMPLETE","No cell formatting observation cannot fully verify");observedTable.put("cells",contents);
            JSONObject observed = state.getJSONArray("elements").getJSONObject(0);
            JSONObject format = observed.getJSONArray("runs").getJSONObject(0).getJSONObject("format");
            r1.setSubscript(VerticalAlign.SUPERSCRIPT);
            r2.setSubscript(VerticalAlign.SUPERSCRIPT);
            format.put("verticalAlign", "superscript");
            status(state, bytes(doc), "VERIFIED", "Saved superscript matches live formatting");
            r2.setSubscript(VerticalAlign.SUBSCRIPT);
            status(state, bytes(doc), "MISMATCH", "Superscript changed to subscript in the saved file");
            format.remove("verticalAlign");
            for (String key : new String[]{"bold", "italic", "underline", "font", "size", "color"}) {
                Object old = format.get(key); format.put(key, old instanceof Boolean ? !(Boolean) old : old instanceof Number ? 14 : "different");
                status(state, bytes, "MISMATCH", "Stale run " + key); format.put(key, old);
            }
            for (String key : new String[]{"left", "right", "firstLine", "before", "after", "line", "alignment", "lineRule", "keepNext", "keepLines", "pageBreakBefore"}) {
                Object old = observed.get(key); observed.put(key, old instanceof Boolean ? !(Boolean) old : old instanceof Number ? ((Number) old).intValue() + 5 : "different");
                status(state, bytes, "MISMATCH", "Stale paragraph " + key); observed.put(key, old);
            }
            observed.put("text", "旧内容"); status(state, bytes, "MISMATCH", "Stale body"); observed.put("text", "你好🙂");
            state.getJSONArray("elements").getJSONObject(1).getJSONArray("rows").getJSONArray(0).set(1, "旧");
            status(state, bytes, "MISMATCH", "Stale table text"); state.getJSONArray("elements").getJSONObject(1).getJSONArray("rows").getJSONArray(0).set(1, "乙");
            state.getJSONObject("pageLayout").put("left", 1443); status(state, bytes, "MISMATCH", "Stale page margin"); state.getJSONObject("pageLayout").put("left", 1440);
            format.put("highlight", "#FFFF00"); status(state, bytes, "MISMATCH", "Missing observed highlight is a mismatch"); format.remove("highlight");
            state.getJSONObject("pageLayout").put("supported", false); status(state, bytes, "INCOMPLETE", "Unsupported multi-section observation"); state.getJSONObject("pageLayout").put("supported", true);
            observed.getJSONArray("runs").getJSONObject(0).put("directFormat", JSON.parseObject("{bold:true}"));
            status(state, bytes, "VERIFIED", "Observed direct run property");
            observed.getJSONArray("runs").getJSONObject(0).getJSONObject("directFormat").put("bold", false);
            status(state, bytes, "MISMATCH", "Wrong direct run property");
            observed.getJSONArray("runs").getJSONObject(0).remove("directFormat");
            // One saved run can overlap multiple observed runs without losing per-character comparison.
            JSONArray runs = observed.getJSONArray("runs"); JSONObject first = runs.getJSONObject(0); first.put("text", "你"); first.put("end", 1);
            JSONObject second = JSON.parseObject(first.toJSONString()); second.put("text", "好🙂"); second.put("start", 1); second.put("end", 4); runs.add(second);
            status(state, bytes, "VERIFIED", "Split observed runs"); second.getJSONObject("format").put("bold", false);
            status(state, bytes, "MISMATCH", "Formatting at a later offset"); second.getJSONObject("format").put("bold", true);
            require(runs.size() == 2, "Verifier must not mutate observation");
            // PNG content digest and geometry are bound to a specific body paragraph.
            byte[] png = Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aS1sAAAAASUVORK5CYII=");
            p.createRun().addPicture(new ByteArrayInputStream(png), XWPFDocument.PICTURE_TYPE_PNG, "image.png", 360000, 720000);
            observed.put("images", 1);
            JSONObject image = JSON.parseObject("{location:{element:0,imageIndex:0},unit:'mm',width:10,height:20,supported:true}");
            StringBuilder hash = new StringBuilder(); for (byte b : MessageDigest.getInstance("SHA-256").digest(png)) hash.append(String.format("%02x", b & 255));
            image.put("contentHash", hash.toString()); state.getJSONArray("images").add(image); bytes = bytes(doc);
            status(state, bytes, "VERIFIED", "Picture bytes and millimeter dimensions");
            image.put("width", 11); status(state, bytes, "MISMATCH", "Wrong image size"); image.put("width", 10);
            image.put("contentHash", "different"); status(state, bytes, "MISMATCH", "Wrong image content hash"); image.put("contentHash", hash.toString());
            image.getJSONObject("location").put("element", 1); status(state, bytes, "MISMATCH", "Image owner position"); image.getJSONObject("location").put("element", 0);
            image.put("wrap", "inline");
            status(state, bytes, "VERIFIED", "Native inline placement matches");
            image.put("wrap", "square");
            status(state, bytes, "MISMATCH", "Saved inline image cannot satisfy floating wrap");
            image.put("wrap", "inline");
            JSONObject layout = JSON.parseObject("{last:1,width:11906,height:16838,left:1440,right:1440,top:720,bottom:720,orientation:'portrait',breakType:'nextPage',columnCount:2,columnSpacing:720,columnSeparator:false}");
            state.put("sections", new JSONArray(java.util.Collections.singletonList(layout)));
            status(state, bytes, "MISMATCH", "Dropped section columns are detected");
            state.remove("sections");
            state.remove("images"); status(state, bytes, "INCOMPLETE", "Missing image observation cannot pass");
        }
        testParagraphEndDefaults();
        testNumberingInheritance();
        testThemeProperties();
        testDefaultStyleLexicalValues();
        testStyleParagraphProperties();
        testHyperlinks();
        testTableConditions();
        testTableShadingInheritance();
        testCrossingTableBands();
        testRepeatedHeaderStyle();
        testPinnedStyleBooleans();
        testTableCornerPrecedence();
        testHighlightPresence();
        testHeaderVariants();
        System.out.println("TestDocumentSnapshotVerifier: " + checks + " checks passed");
    }
    private static void testHeaderVariants() throws Exception {
        try (XWPFDocument doc = new XWPFDocument()) {
            doc.createParagraph().createRun().setText("Contract");
            doc.getDocument().getBody().addNewSectPr();
            XWPFHeader header = doc.createHeader(org.apache.poi.wp.usermodel.HeaderFooterType.EVEN);
            XWPFRun name = header.createParagraph().createRun(); name.setText("Confidential"); name.setBold(true);
            JSONObject state = JSON.parseObject("{elements:[{type:'paragraph',text:'Contract',runs:[{text:'Contract'}]}],images:[],"
                    + "sections:[{last:0,orientation:'portrait',breakType:'nextPage',columnCount:1,columnSpacing:720,"
                    + "headerVariants:{default:{paragraphs:[]},title:{paragraphs:[]},even:{paragraphs:[{index:0,text:'Confidential',bold:'111111111111'}]}},"
                    + "footerVariants:{default:{paragraphs:[]},title:{paragraphs:[]},even:{paragraphs:[]}},"
                    + "headerFields:{default:[],title:[],even:[]},footerFields:{default:[],title:[],even:[]}}]}");
            require(DocumentSnapshotVerifier.verify(state, bytes(doc)).getJSONArray("failures").isEmpty(), "Even header text and bold match");
            name.setBold(false);
            require(DocumentSnapshotVerifier.verify(state, bytes(doc)).getJSONArray("failures").stream().anyMatch(f -> f.toString().contains("headereven") && f.toString().contains("bold")),
                    "Lost bold in an even header fails verification");
        }
    }

    private static void testHighlightPresence() throws Exception {
        try (XWPFDocument doc = new XWPFDocument()) {
            doc.createStyles().addStyle(new XWPFStyle(CTStyle.Factory.parse("<xml-fragment xmlns:w='http://schemas.openxmlformats.org/wordprocessingml/2006/main' w:type='paragraph' w:styleId='Review'><w:name w:val='Review'/><w:rPr><w:highlight w:val='yellow'/></w:rPr></xml-fragment>")));
            XWPFParagraph p = doc.createParagraph(); XWPFRun run = p.createRun(); run.setText("Budget");
            JSONObject state = JSON.parseObject("{elements:[{type:'paragraph',text:'Budget',runs:[{text:'Budget',format:{highlight:'none'}}]}],images:[],header:'',footer:'',pageLayout:{supported:false}}");
            JSONObject observed = state.getJSONArray("elements").getJSONObject(0).getJSONArray("runs").getJSONObject(0).getJSONObject("format");
            require(DocumentSnapshotVerifier.verify(state,bytes(doc)).getJSONArray("failures").isEmpty(),"Default run has no highlight");
            run.getCTR().addNewRPr().set(CTRPr.Factory.parse("<xml-fragment xmlns:w='http://schemas.openxmlformats.org/wordprocessingml/2006/main'><w:highlight w:val='yellow'/></xml-fragment>"));
            status(state,bytes(doc),"MISMATCH","Unexpected saved highlight is detected");
            observed.put("highlight","#FFFF00");
            require(DocumentSnapshotVerifier.verify(state,bytes(doc)).getJSONArray("failures").isEmpty(),"Direct highlight matches");
            p.setStyle("Review");
            run.getCTR().getRPr().set(CTRPr.Factory.parse("<xml-fragment xmlns:w='http://schemas.openxmlformats.org/wordprocessingml/2006/main'><w:shd w:val='clear' w:fill='00FFFF'/></xml-fragment>"));
            require(OfficeVerificationProcess.verify("docx",state,bytes(doc)).getJSONArray("failures").isEmpty(),"Character shading does not cancel inherited highlight");
            run.getCTR().getRPr().addNewHighlight().setVal(STHighlightColor.NONE);
            status(state,bytes(doc),"MISMATCH","Explicit none removes inherited highlight");
            observed.put("highlight","none");
            require(DocumentSnapshotVerifier.verify(state,bytes(doc)).getJSONArray("failures").isEmpty(),"Explicit none matches");
            run.getCTR().getRPr().unsetHighlight();
            status(state,bytes(doc),"MISMATCH","Lost explicit none reveals inherited highlight");
        }
    }

    private static void testPinnedStyleBooleans() throws Exception {
        try (XWPFDocument doc = new XWPFDocument()) {
            XWPFStyles styles = doc.createStyles();
            for (String[] spec : new String[][]{
                    {"table", "TableBI", "", "1"}, {"paragraph", "ParentBI", "", "1"},
                    {"paragraph", "ChildBI", "ParentBI", "1"}, {"paragraph", "CancelBI", "ParentBI", "0"},
                    {"character", "CharBI", "", "1"}, {"character", "ChildCharBI", "CharBI", "1"},
                    {"character", "CancelCharBI", "CharBI", "0"}}) {
                styles.addStyle(new XWPFStyle(CTStyle.Factory.parse("<xml-fragment xmlns:w='http://schemas.openxmlformats.org/wordprocessingml/2006/main' w:type='" + spec[0] + "' w:styleId='" + spec[1] + "'><w:name w:val='" + spec[1] + "'/>"
                        + (spec[2].isEmpty() ? "" : "<w:basedOn w:val='" + spec[2] + "'/>")
                        + "<w:rPr><w:b w:val='" + spec[3] + "'/><w:i w:val='" + spec[3] + "'/></w:rPr></xml-fragment>")));
            }
            XWPFTable table = doc.createTable(1, 1); table.setStyleID("TableBI");
            XWPFParagraph p = table.getRow(0).getCell(0).getParagraphs().get(0); p.setStyle("ParentBI");
            XWPFRun run = p.createRun(); run.setText("Owner");
            JSONObject state = JSON.parseObject("{formatAdapter:'OnlyOffice 7.0.1 build 37',elements:[{type:'table',rows:[['Owner']],cells:[[{elements:[{type:'paragraph',text:'Owner',defaultFormat:{bold:true,italic:true},runs:[{text:'Owner',format:{bold:true,italic:true}}]}]}]]}],images:[],header:'',footer:'',pageLayout:{supported:false}}");
            JSONObject observed = state.getJSONArray("elements").getJSONObject(0).getJSONArray("cells").getJSONArray(0).getJSONObject(0).getJSONArray("elements").getJSONObject(0);
            JSONObject format = observed.getJSONArray("runs").getJSONObject(0).getJSONObject("format");
            require(DocumentSnapshotVerifier.verify(state, bytes(doc)).getJSONArray("failures").isEmpty(), "Table and paragraph bold remain enabled");
            p.setStyle("ChildBI");
            require(DocumentSnapshotVerifier.verify(state, bytes(doc)).getJSONArray("failures").isEmpty(), "Repeated paragraph style booleans remain enabled");
            run.getCTR().addNewRPr().addNewRStyle().setVal("ChildCharBI");
            require(OfficeVerificationProcess.verify("docx", state, bytes(doc)).getJSONArray("failures").isEmpty(), "Character inheritance overrides paragraph and table booleans");
            run.getCTR().getRPr().getRStyle().setVal("CancelCharBI");
            status(state, bytes(doc), "MISMATCH", "Saved character style cancellation is detected");
            format.put("bold", false); format.put("italic", false);
            require(DocumentSnapshotVerifier.verify(state, bytes(doc)).getJSONArray("failures").isEmpty(), "Explicit false character style overrides parent");
            run.getCTR().getRPr().unsetRStyle(); p.setStyle("CancelBI");
            observed.put("defaultFormat", JSON.parseObject("{bold:false,italic:false}"));
            require(DocumentSnapshotVerifier.verify(state, bytes(doc)).getJSONArray("failures").isEmpty(), "Explicit false paragraph style overrides parent and table");
            p.setStyle("ChildBI"); observed.put("defaultFormat", JSON.parseObject("{bold:true,italic:true}"));
            run.setBold(false); run.setItalic(false);
            require(DocumentSnapshotVerifier.verify(state, bytes(doc)).getJSONArray("failures").isEmpty(), "Direct false still overrides inherited style");
            run.setBold(true);
            status(state, bytes(doc), "MISMATCH", "Saved direct bold change is detected");
        }
    }

    private static void testTableConditions() throws Exception {
        try(XWPFDocument doc=new XWPFDocument()) {
            doc.createStyles().addStyle(new XWPFStyle(CTStyle.Factory.parse("<xml-fragment xmlns:w='http://schemas.openxmlformats.org/wordprocessingml/2006/main' w:type='table' w:styleId='Action'><w:name w:val='Action'/><w:tblStylePr w:type='band2Horz'><w:rPr><w:i/><w:color w:val='FF0000'/></w:rPr></w:tblStylePr><w:tblStylePr w:type='firstRow'><w:rPr><w:i/><w:b/></w:rPr></w:tblStylePr><w:tblStylePr w:type='firstCol'><w:rPr><w:i/></w:rPr></w:tblStylePr></xml-fragment>")));
            XWPFTable table=doc.createTable(1,1);table.setStyleID("Action");table.getCTTbl().getTblPr().set(org.apache.xmlbeans.XmlObject.Factory.parse("<xml-fragment xmlns:w='http://schemas.openxmlformats.org/wordprocessingml/2006/main'><w:tblStyle w:val='Action'/><w:tblLook w:val='04A0'/></xml-fragment>"));table.getRow(0).getCell(0).setText("Owner");
            JSONObject state=JSON.parseObject("{formatAdapter:'OnlyOffice 7.0.1 build 37',elements:[{type:'table',rows:[['Owner']],cells:[[{elements:[{type:'paragraph',text:'Owner',runs:[{text:'Owner',format:{italic:true,bold:true,color:'#FF0000'}}]}]}]]}],images:[],header:'',footer:'',pageLayout:{supported:false}}");
            JSONObject result=OfficeVerificationProcess.verify("docx",state,bytes(doc));
            require(result.getJSONArray("failures").isEmpty(),"Table conditional booleans override rather than toggle: "+result);
            JSONObject format=state.getJSONArray("elements").getJSONObject(0).getJSONArray("cells").getJSONArray(0).getJSONObject(0).getJSONArray("elements").getJSONObject(0).getJSONArray("runs").getJSONObject(0).getJSONObject("format");
            format.put("italic",false);status(state,bytes(doc),"MISMATCH","Table conditional italic mismatch");
        }
    }

    private static void testTableShadingInheritance() throws Exception {
        try (XWPFDocument doc = new XWPFDocument()) {
            doc.createStyles().addStyle(new XWPFStyle(CTStyle.Factory.parse("<xml-fragment xmlns:w='http://schemas.openxmlformats.org/wordprocessingml/2006/main' w:type='table' w:styleId='Action'><w:name w:val='Action'/><w:tcPr><w:shd w:val='clear' w:fill='FFFFFF'/></w:tcPr><w:tblStylePr w:type='firstRow'><w:tcPr><w:shd w:val='clear' w:fill='DDEEFF'/></w:tcPr></w:tblStylePr></xml-fragment>")));
            XWPFTable table = doc.createTable(1,1);table.setStyleID("Action");table.getRow(0).getCell(0).setText("Owner");
            table.getCTTbl().getTblPr().set(org.apache.xmlbeans.XmlObject.Factory.parse("<xml-fragment xmlns:w='http://schemas.openxmlformats.org/wordprocessingml/2006/main'><w:tblStyle w:val='Action'/><w:tblLook w:val='04A0'/></xml-fragment>"));
            JSONObject state=JSON.parseObject("{elements:[{type:'table',rows:[['Owner']],rowHeights:[{rule:'auto',twips:0}],cells:[[{shading:{direct:null,effective:{pattern:'clear',color:'#ddeeff'}},elements:[{type:'paragraph',text:'Owner',runs:[{text:'Owner',format:{}}]}]}]]}],images:[],header:'',footer:'',pageLayout:{supported:false}}");
            JSONObject result = OfficeVerificationProcess.verify("docx",state,bytes(doc));
            require(result.getJSONArray("failures").isEmpty() && result.getJSONArray("unverified").size()==1,
                    "Header conditional shading is inherited: " + result);
            CTTcPr properties=table.getRow(0).getCell(0).getCTTc().addNewTcPr();
            properties.set(org.apache.xmlbeans.XmlObject.Factory.parse("<xml-fragment xmlns:w='http://schemas.openxmlformats.org/wordprocessingml/2006/main'><w:shd w:val='nil'/></xml-fragment>"));
            status(state,bytes(doc),"MISMATCH","Direct no-fill overrides conditional style");
            state.getJSONArray("elements").getJSONObject(0).getJSONArray("cells").getJSONArray(0).getJSONObject(0).put("shading",JSON.parseObject("{direct:{pattern:'nil'},effective:{pattern:'nil'}}"));
            result=OfficeVerificationProcess.verify("docx",state,bytes(doc));
            require(result.getJSONArray("failures").isEmpty(),"Explicit no-fill matches");
        }
    }

    private static void testCrossingTableBands() throws Exception {
        try (XWPFDocument doc = new XWPFDocument()) {
            doc.createStyles().addStyle(new XWPFStyle(CTStyle.Factory.parse("<xml-fragment xmlns:w='http://schemas.openxmlformats.org/wordprocessingml/2006/main' w:type='table' w:styleId='Cross'><w:name w:val='Cross'/><w:tblStylePr w:type='band1Horz'><w:pPr><w:jc w:val='left'/></w:pPr><w:rPr><w:color w:val='FF0000'/></w:rPr><w:tcPr><w:shd w:val='clear' w:fill='DDEEFF'/></w:tcPr></w:tblStylePr><w:tblStylePr w:type='band1Vert'><w:pPr><w:jc w:val='center'/></w:pPr><w:rPr><w:color w:val='007000'/></w:rPr><w:tcPr><w:shd w:val='clear' w:fill='FFF2CC'/></w:tcPr></w:tblStylePr></xml-fragment>")));
            XWPFTable table = doc.createTable(1,1); table.getRow(0).getCell(0).setText("Owner");
            table.getCTTbl().getTblPr().set(org.apache.xmlbeans.XmlObject.Factory.parse("<xml-fragment xmlns:w='http://schemas.openxmlformats.org/wordprocessingml/2006/main'><w:tblStyle w:val='Cross'/><w:tblLook w:val='0000'/></xml-fragment>"));
            JSONObject state = JSON.parseObject("{elements:[{type:'table',rows:[['Owner']],rowHeights:[{rule:'auto',twips:0}],cells:[[{shading:{direct:null,effective:{pattern:'clear',color:'#fff2cc'}},elements:[{type:'paragraph',text:'Owner',alignment:'center',runs:[{text:'Owner',format:{color:'#007000'}}]}]}]]}],images:[],header:'',footer:'',pageLayout:{supported:false}}");
            JSONObject result = OfficeVerificationProcess.verify("docx",state,bytes(doc));
            require(result.getJSONArray("failures").isEmpty() && result.getJSONArray("unverified").size()==1,
                    "Column bands override row bands for shading, paragraphs and characters: " + result);
            JSONObject cell = state.getJSONArray("elements").getJSONObject(0).getJSONArray("cells").getJSONArray(0).getJSONObject(0);
            table.getCTTbl().getTblPr().set(org.apache.xmlbeans.XmlObject.Factory.parse("<xml-fragment xmlns:w='http://schemas.openxmlformats.org/wordprocessingml/2006/main'><w:tblStyle w:val='Cross'/><w:tblLook w:val='0080'/></xml-fragment>"));
            result = OfficeVerificationProcess.verify("docx",state,bytes(doc));
            require(result.getJSONArray("failures").isEmpty(), "First-column flag without formatting does not offset bands: " + result);
            CTStyle conditional = doc.getStyles().getStyle("Cross").getCTStyle();
            String originalStyle = conditional.xmlText();
            CTStyles savedStyles = CTStyles.Factory.newInstance(); savedStyles.addNewStyle();
            String firstColumn = "<w:tblStylePr xmlns:w='http://schemas.openxmlformats.org/wordprocessingml/2006/main' w:type='firstCol'><w:tcPr><w:tcBorders/></w:tcPr><w:pPr/><w:rPr/></w:tblStylePr>";
            conditional.set(CTStyle.Factory.parse(originalStyle.replace("</xml-fragment>", firstColumn + "</xml-fragment>")));
            require(conditional.xmlText().contains("firstCol"), "Fixture contains an actual first-column rule");
            savedStyles.setStyleArray(0, conditional); doc.getStyles().setStyles(savedStyles);
            result = OfficeVerificationProcess.verify("docx",state,bytes(doc));
            require(result.getJSONArray("failures").isEmpty(), "Empty first-column formatting does not offset bands: " + result);
            firstColumn = "<w:tblStylePr xmlns:w='http://schemas.openxmlformats.org/wordprocessingml/2006/main' w:type='firstCol'><w:rPr><w:b/></w:rPr></w:tblStylePr>";
            conditional.set(CTStyle.Factory.parse(originalStyle.replace("</xml-fragment>", firstColumn + "</xml-fragment>")));
            savedStyles.setStyleArray(0, conditional); doc.getStyles().setStyles(savedStyles);
            status(state,bytes(doc),"MISMATCH","Nonempty first-column formatting still changes band origin");
            conditional.set(CTStyle.Factory.parse(originalStyle));
            savedStyles.setStyleArray(0, conditional); doc.getStyles().setStyles(savedStyles);
            cell.getJSONObject("shading").getJSONObject("effective").put("color","#ddeeff");
            status(state,bytes(doc),"MISMATCH","Row-band color cannot replace winning column color");
            cell.getJSONObject("shading").getJSONObject("effective").put("color","#fff2cc");
            table.getRow(0).getCell(0).getCTTc().addNewTcPr().set(org.apache.xmlbeans.XmlObject.Factory.parse("<xml-fragment xmlns:w='http://schemas.openxmlformats.org/wordprocessingml/2006/main'><w:shd w:val='clear' w:fill='FF0000'/></xml-fragment>"));
            status(state,bytes(doc),"MISMATCH","Direct fill damage still overrides crossing bands");
        }
    }

    private static void testRepeatedHeaderStyle() throws Exception {
        try (XWPFDocument doc = new XWPFDocument()) {
            doc.createStyles().addStyle(new XWPFStyle(CTStyle.Factory.parse("<xml-fragment xmlns:w='http://schemas.openxmlformats.org/wordprocessingml/2006/main' w:type='table' w:styleId='Header'><w:name w:val='Header'/><w:tcPr><w:shd w:val='clear' w:fill='FFFFFF'/></w:tcPr><w:tblStylePr w:type='firstRow'><w:rPr><w:color w:val='007000'/></w:rPr><w:tcPr><w:shd w:val='clear' w:fill='DDEEFF'/></w:tcPr></w:tblStylePr><w:tblStylePr w:type='nwCell'><w:tcPr><w:shd w:val='clear' w:fill='FFF2CC'/></w:tcPr></w:tblStylePr></xml-fragment>")));
            XWPFTable table = doc.createTable(2,1);
            table.getRow(0).getCell(0).setText("Group");table.getRow(1).getCell(0).setText("Column");
            table.getCTTbl().getTblPr().set(org.apache.xmlbeans.XmlObject.Factory.parse("<xml-fragment xmlns:w='http://schemas.openxmlformats.org/wordprocessingml/2006/main'><w:tblStyle w:val='Header'/><w:tblLook w:val='04A0'/></xml-fragment>"));
            CTTrPr row = table.getRow(1).getCtRow().addNewTrPr();
            row.set(org.apache.xmlbeans.XmlObject.Factory.parse("<xml-fragment xmlns:w='http://schemas.openxmlformats.org/wordprocessingml/2006/main'><w:tblHeader/></xml-fragment>"));
            JSONObject state = JSON.parseObject("{elements:[{type:'table',rows:[['Group'],['Column']],rowHeights:[{rule:'auto',twips:0},{rule:'auto',twips:0}],cells:[[{shading:{direct:null,effective:{pattern:'clear',color:'#fff2cc'}},elements:[{type:'paragraph',text:'Group',runs:[{text:'Group',format:{color:'#007000'}}]}]}],[{shading:{direct:null,effective:{pattern:'clear',color:'#ddeeff'}},elements:[{type:'paragraph',text:'Column',runs:[{text:'Column',format:{color:'#007000'}}]}]}]]}],images:[],header:'',footer:'',pageLayout:{supported:false}}");
            JSONObject result = OfficeVerificationProcess.verify("docx",state,bytes(doc));
            require(result.getJSONArray("failures").isEmpty() && result.getJSONArray("unverified").size()==1,
                    "Repeated row gets header style but not first-row corner: "+result);
            row.set(org.apache.xmlbeans.XmlObject.Factory.parse("<xml-fragment xmlns:w='http://schemas.openxmlformats.org/wordprocessingml/2006/main'><w:tblHeader w:val='false'/></xml-fragment>"));
            status(state,bytes(doc),"MISMATCH","Disabled repetition cannot retain header style");
            row.set(org.apache.xmlbeans.XmlObject.Factory.parse("<xml-fragment xmlns:w='http://schemas.openxmlformats.org/wordprocessingml/2006/main'><w:tblHeader/></xml-fragment>"));
            table.getCTTbl().getTblPr().set(org.apache.xmlbeans.XmlObject.Factory.parse("<xml-fragment xmlns:w='http://schemas.openxmlformats.org/wordprocessingml/2006/main'><w:tblStyle w:val='Header'/><w:tblLook w:val='0680'/></xml-fragment>"));
            status(state,bytes(doc),"MISMATCH","Disabled header look still suppresses header style");
        }
    }

    private static void testTableCornerPrecedence() throws Exception {
        String[][] corners = {{"nwCell","DDEEFF"},{"neCell","FFF2CC"},{"swCell","E2EFDA"},{"seCell","F4CCCC"}};
        String[][] edges = {{"firstCol","DDEEFF"},{"lastCol","FFF2CC"},{"firstRow","DDEEFF"},{"lastRow","FFF2CC"}};
        for (int[] shape : new int[][]{{2,2,1},{2,1,0},{1,2,0},{1,1,1}}) try (XWPFDocument doc = new XWPFDocument()) {
            boolean cornerRules = shape[2] == 1;
            StringBuilder xml = new StringBuilder("<xml-fragment xmlns:w='http://schemas.openxmlformats.org/wordprocessingml/2006/main' w:type='table' w:styleId='Corners'><w:name w:val='Corners'/>");
            for (String[] rule : cornerRules ? corners : edges) xml.append("<w:tblStylePr w:type='").append(rule[0])
                    .append("'><w:tcPr><w:shd w:val='clear' w:fill='").append(rule[1])
                    .append("'/></w:tcPr></w:tblStylePr>");
            xml.append("</xml-fragment>");
            doc.createStyles().addStyle(new XWPFStyle(CTStyle.Factory.parse(xml.toString())));
            XWPFTable table = doc.createTable(shape[0], shape[1]);
            table.getCTTbl().getTblPr().set(org.apache.xmlbeans.XmlObject.Factory.parse("<xml-fragment xmlns:w='http://schemas.openxmlformats.org/wordprocessingml/2006/main'><w:tblStyle w:val='Corners'/><w:tblLook w:val='" + (cornerRules ? "0600" : shape[0] == 1 ? "0660" : "0780") + "'/></xml-fragment>"));
            JSONObject state = JSON.parseObject("{formatAdapter:'OnlyOffice 7.0.1 build 37',elements:[{type:'table',rows:[],cells:[]}],images:[],header:'',footer:'',pageLayout:{supported:false}}");
            JSONObject observed = state.getJSONArray("elements").getJSONObject(0);
            for (int r=0;r<shape[0];r++) {
                JSONArray texts = new JSONArray(), cells = new JSONArray();
                for (int c=0;c<shape[1];c++) {
                    table.getRow(r).getCell(c).setText("Owner"); texts.add("Owner");
                    String color = cornerRules ? corners[(r==0?0:2)+(c==0?0:1)][1] : "DDEEFF";
                    cells.add(JSON.parseObject("{shading:{direct:null,effective:{pattern:'clear',color:'#"+color+"'}},elements:[{type:'paragraph',text:'Owner',runs:[{text:'Owner',format:{}}]}]}"));
                }
                observed.getJSONArray("rows").add(texts); observed.getJSONArray("cells").add(cells);
            }
            JSONObject result = OfficeVerificationProcess.verify("docx",state,bytes(doc));
            require(result.getJSONArray("failures").isEmpty(), "Physical corners and overlapping edge precedence "+java.util.Arrays.toString(shape)+": "+result);
            table.getRow(0).getCell(0).setColor("000000");
            status(state,bytes(doc),"MISMATCH","Changed saved corner shading is detected");
        }
    }

    private static void testStyleParagraphProperties() throws Exception {
        try (XWPFDocument doc = new XWPFDocument()) {
            XWPFStyles styles = doc.createStyles();
            CTStyle style = CTStyle.Factory.newInstance();
            style.setStyleId("Clause"); style.setType(STStyleType.PARAGRAPH); style.addNewName().setVal("Clause");
            style.addNewPPr().addNewSpacing().setAfter(BigInteger.valueOf(120));
            styles.addStyle(new XWPFStyle(style));
            doc.createParagraph().createRun().setText("Clause text");
            JSONObject state = JSON.parseObject("{elements:[{type:'paragraph',text:'Clause text',runs:[{text:'Clause text'}]}],"
                    + "styleDefinitions:[{name:'Clause',type:'paragraph',after:120,authored:true}],header:'',footer:''}");
            byte[] saved = bytes(doc);
            require(OfficeVerificationProcess.verify("docx", state, saved).getJSONArray("failures").isEmpty(), "Saved style paragraph spacing matches");
            state.getJSONArray("styleDefinitions").getJSONObject(0).put("after", 240);
            status(state, saved, "MISMATCH", "Changing only the style's paragraph spacing must fail verification");
        }
    }

    private static void testDefaultStyleLexicalValues() throws Exception {
        for (String value : new String[]{"true","1","on","false","0","off"}) try (XWPFDocument doc=new XWPFDocument()) {
            XWPFStyles styles=doc.createStyles();
            CTStyle normal=CTStyle.Factory.parse("<xml-fragment xmlns:w='http://schemas.openxmlformats.org/wordprocessingml/2006/main' w:type='paragraph' w:default='"+value+"' w:styleId='Body'><w:name w:val='Body'/><w:rPr><w:sz w:val='28'/></w:rPr></xml-fragment>");
            styles.addStyle(new XWPFStyle(normal));doc.createParagraph().createRun().setText("Text");
            boolean selected=java.util.Arrays.asList("true","1","on").contains(value);
            JSONObject state=JSON.parseObject("{formatAdapter:'OnlyOffice 7.0.1 build 37',elements:[{type:'paragraph',text:'Text',runs:[{text:'Text',format:{size:"+(selected?14:10)+"}}]}],images:[],header:'',footer:'',pageLayout:{supported:false}}");
            require(OfficeVerificationProcess.verify("docx",state,bytes(doc)).getJSONArray("failures").isEmpty(),"Default lexical value "+value);
            if (!selected) {
                JSONObject paragraph = state.getJSONArray("elements").getJSONObject(0);
                paragraph.put("style", "Default Normal"); paragraph.put("implicitDefault", true);
                JSONObject checked = OfficeVerificationProcess.verify("docx",state,bytes(doc));
                require(!checked.getJSONArray("unverified").toString().contains("样式名称"), "Implicit default has no authored style name");
                paragraph.remove("implicitDefault");
                require(OfficeVerificationProcess.verify("docx",state,bytes(doc)).getJSONArray("unverified").toString().contains("样式名称"), "Unresolved authored style remains incomplete");
                paragraph.remove("style");
            }
            state.getJSONArray("elements").getJSONObject(0).getJSONArray("runs").getJSONObject(0).getJSONObject("format").put("size",selected?10:14);
            status(state,bytes(doc),"MISMATCH","Default style true/false cannot be interchanged "+value);
        }
    }

    private static void testHyperlinks() throws Exception {
        try (XWPFDocument doc=new XWPFDocument()) {
            XWPFParagraph paragraph=doc.createParagraph();paragraph.createRun().setText("Before");
            String id=doc.getPackagePart().addExternalRelationship("https://example.com/api?a=1&b=2","http://schemas.openxmlformats.org/officeDocument/2006/relationships/hyperlink").getId();
            org.openxmlformats.schemas.wordprocessingml.x2006.main.CTHyperlink link=paragraph.getCTP().addNewHyperlink();link.setId(id);
            link.addNewR().addNewT().setStringValue("Order　");link.addNewR().addNewT().setStringValue("API");
            paragraph.createRun().setText("After");
            JSONObject state=JSON.parseObject("{formatAdapter:'OnlyOffice 7.0.1 build 37',elements:[{type:'paragraph',text:'BeforeOrder　APIAfter',runs:[{text:'BeforeOrder　APIAfter',format:{size:10}}],"
                    + "hyperlinks:[{start:6,end:15,target:'https://example.com/api?a=1&b=2',anchor:''}]}],images:[],header:'',footer:'',pageLayout:{supported:false}}");
            JSONObject result=OfficeVerificationProcess.verify("docx",state,bytes(doc));
            require(result.getJSONArray("failures").isEmpty()&&result.getJSONArray("unverified").size()==1,"Link runs and target are independently checked: "+result);
            JSONObject observed=state.getJSONArray("elements").getJSONObject(0).getJSONArray("hyperlinks").getJSONObject(0);
            observed.put("target","https://example.com/wrong");status(state,bytes(doc),"MISMATCH","Changed hyperlink target fails");
            observed.put("target","https://example.com/api?a=1&b=2");observed.put("end",14);status(state,bytes(doc),"MISMATCH","Link span change fails");
            observed.put("end",15);link.unsetId();link.setAnchor("Budget");observed.put("target","");observed.put("anchor","Budget");
            require(OfficeVerificationProcess.verify("docx",state,bytes(doc)).getJSONArray("failures").isEmpty(),"Internal link anchor matches");
            observed.put("anchor","Other");status(state,bytes(doc),"MISMATCH","Changed internal anchor fails");
        }
    }

    private static void testParagraphEndDefaults() throws Exception {
        try (XWPFDocument doc = new XWPFDocument()) {
            XWPFParagraph p = doc.createParagraph();
            p.getCTP().addNewPPr().addNewRPr().set(CTParaRPr.Factory.parse(
                    "<xml-fragment xmlns:w='http://schemas.openxmlformats.org/wordprocessingml/2006/main'>"
                    + "<w:rFonts w:ascii='Arial'/><w:b/><w:sz w:val='27'/></xml-fragment>"));
            JSONObject state = JSON.parseObject("{formatAdapter:'OnlyOffice 7.0.1 build 37',elements:[{type:'paragraph',text:'',"
                    + "defaultFormat:{font:'Times New Roman',size:10,bold:false},paragraphMarkFormat:{font:'Arial',size:13.5,bold:true},emptyEndRunDirectFormat:{font:null,size:null,bold:null},"
                    + "runs:[{text:'',format:{font:'Arial',size:13.5,bold:true},directFormat:{font:'Arial',size:13.5,bold:true}}]}],"
                    + "images:[],header:'',footer:'',pageLayout:{supported:false}}");
            JSONObject result = OfficeVerificationProcess.verify("docx", state, bytes(doc));
            require(result.getJSONArray("failures").isEmpty(), "Paragraph end formatting must not replace paragraph defaults");
            XWPFRun empty = p.createRun(); empty.setFontFamily("Arial"); empty.getCTR().getRPr().addNewSz().setVal(BigInteger.valueOf(27)); empty.setBold(true);
            XWPFRun end = p.createRun();
            result = OfficeVerificationProcess.verify("docx", state, bytes(doc));
            require(result.getJSONArray("failures").isEmpty() && result.getJSONArray("unverified").size()==1,
                    "Empty authored run and generated end run are compared separately: " + result);
            empty.setFontSize(14); status(state, bytes(doc), "MISMATCH", "Empty run real size loss detected"); empty.getCTR().getRPr().getSz().setVal(BigInteger.valueOf(27));
            p.getCTP().getPPr().getRPr().getSz().setVal(BigInteger.valueOf(30));
            status(state, bytes(doc), "MISMATCH", "Paragraph mark size loss detected independently"); p.getCTP().getPPr().getRPr().getSz().setVal(BigInteger.valueOf(27));
            end.setBold(true); status(state, bytes(doc), "MISMATCH", "Extra end run cannot hide new direct formatting"); end.getCTR().unsetRPr();
            state.getJSONArray("elements").getJSONObject(0).getJSONArray("runs").getJSONObject(0).getJSONObject("format").put("size", 14);
            status(state, bytes(doc), "MISMATCH", "Real paragraph-end size change is detected");
        }
    }
    private static void testThemeProperties() throws Exception {
        try (XWPFDocument doc = new XWPFDocument()) {
            String theme = "<a:theme xmlns:a='http://schemas.openxmlformats.org/drawingml/2006/main' name='Test'><a:themeElements>"
                    + "<a:clrScheme name='Test'><a:accent1><a:srgbClr val='4F81BD'/></a:accent1>"
                    + "<a:dk1><a:sysClr val='windowText' lastClr='224466'/></a:dk1></a:clrScheme>"
                    + "<a:fontScheme name='Test'><a:majorFont><a:latin typeface='Arial'/><a:ea typeface=''/><a:cs typeface=''/></a:majorFont>"
                    + "<a:minorFont><a:latin typeface='Carlito'/><a:ea typeface=''/><a:cs typeface=''/></a:minorFont></a:fontScheme>"
                    + "<a:fmtScheme name='Test'/></a:themeElements></a:theme>";
            org.apache.poi.openxml4j.opc.PackagePart part = doc.getPackage().createPart(
                    org.apache.poi.openxml4j.opc.PackagingURIHelper.createPartName("/word/theme/theme1.xml"),
                    "application/vnd.openxmlformats-officedocument.theme+xml");
            try (java.io.OutputStream out = part.getOutputStream()) { out.write(theme.getBytes(java.nio.charset.StandardCharsets.UTF_8)); }
            doc.getPackagePart().addRelationship(part.getPartName(), org.apache.poi.openxml4j.opc.TargetMode.INTERNAL,
                    "http://schemas.openxmlformats.org/officeDocument/2006/relationships/theme");
            XWPFRun run = doc.createParagraph().createRun(); run.setText("预算");
            run.getCTR().addNewRPr().set(CTRPr.Factory.parse("<xml-fragment xmlns:w='http://schemas.openxmlformats.org/wordprocessingml/2006/main'>"
                    + "<w:rFonts w:ascii='Courier New' w:asciiTheme='majorHAnsi'/><w:color w:val='FF0000' w:themeColor='accent1' w:themeTint='80'/>"
                    + "</xml-fragment>"));
            JSONObject state = JSON.parseObject("{elements:[{index:0,type:'paragraph',text:'预算',runs:[{text:'预算',format:{font:'Arial',fontTheme:'majorHAnsi',"
                    + "color:'#a6c0dd',colorSource:{theme:'accent1',base:'#4f81bd',modifiers:[{name:'wordTint',value:128}]}}}]}],"
                    + "images:[],header:'',footer:'',pageLayout:{supported:false}}");
            JSONObject format = state.getJSONArray("elements").getJSONObject(0).getJSONArray("runs").getJSONObject(0).getJSONObject("format");
            JSONObject result = OfficeVerificationProcess.verify("docx", state, bytes(doc));
            require(result.getJSONArray("failures").isEmpty() && result.getJSONArray("unverified").size() == 1,
                    "Theme references override literal font/color caches and resolve independently");
            for (String key : new String[]{"theme", "base"}) {
                JSONObject source = format.getJSONObject("colorSource"); Object old = source.get(key); source.put(key, "changed");
                status(state, bytes(doc), "MISMATCH", "Theme color " + key + " mismatch"); source.put(key, old);
            }
            format.getJSONObject("colorSource").getJSONArray("modifiers").getJSONObject(0).put("value", 127);
            status(state, bytes(doc), "MISMATCH", "One tint unit difference is detected");
            format.getJSONObject("colorSource").getJSONArray("modifiers").getJSONObject(0).put("value", 128);
            format.put("font", "Courier New"); status(state, bytes(doc), "MISMATCH", "The ignored literal font cannot replace the theme"); format.put("font", "Arial");
            format.put("fontTheme", "minorHAnsi"); status(state, bytes(doc), "MISMATCH", "Font reference changes are detected"); format.put("fontTheme", "majorHAnsi");
            run.getCTR().getRPr().set(CTRPr.Factory.parse(run.getCTR().getRPr().xmlText().replace(" w:asciiTheme=\"majorHAnsi\"", "")));
            status(state, bytes(doc), "MISMATCH", "Lost font reference is detected");
            run.getCTR().getRPr().set(CTRPr.Factory.parse("<xml-fragment xmlns:w='http://schemas.openxmlformats.org/wordprocessingml/2006/main'><w:rFonts w:asciiTheme='majorHAnsi'/><w:color w:val='FF0000'/></xml-fragment>"));
            status(state, bytes(doc), "MISMATCH", "Lost color reference is detected");
            run.getCTR().getRPr().set(CTRPr.Factory.parse("<xml-fragment xmlns:w='http://schemas.openxmlformats.org/wordprocessingml/2006/main'><w:rFonts w:asciiTheme='majorHAnsi'/><w:color w:val='FF0000' w:themeColor='accent1' w:themeTint='80'/></xml-fragment>"));
            doc.getPackagePart().clearRelationships();
            status(state, bytes(doc), "INCOMPLETE", "Missing theme cannot silently use literal caches");
            state.put("roundEdits", JSON.parseArray("[{operation:{op:'set_paragraph_text',paragraph:0,text:'预算'},receipt:{}}]"));
            status(state, bytes(doc), "VERIFIED", "Text edits do not need the untouched theme color");
            state.put("roundEdits", JSON.parseArray("[{operation:{op:'set_text_format',paragraph:0,color:'#a6c0dd'},receipt:{}}]"));
            status(state, bytes(doc), "INCOMPLETE", "Changed color still requires a resolved theme");
        }
    }
    private static void testNumberingInheritance() throws Exception {
        try (XWPFDocument doc = new XWPFDocument()) {
            XWPFNumbering numbering = doc.createNumbering();
            CTAbstractNum definition = CTAbstractNum.Factory.parse("<xml-fragment xmlns:w='http://schemas.openxmlformats.org/wordprocessingml/2006/main' w:abstractNumId='0'>"
                    + "<w:lvl w:ilvl='0'><w:start w:val='3'/><w:numFmt w:val='decimal'/><w:lvlText w:val='%1.'/><w:suff w:val='tab'/>"
                    + "<w:pPr><w:ind w:left='720' w:hanging='360'/></w:pPr></w:lvl></xml-fragment>");
            java.math.BigInteger abstractId = numbering.addAbstractNum(new XWPFAbstractNum(definition));
            XWPFParagraph p = doc.createParagraph(); p.setNumID(numbering.addNum(abstractId));
            p.getCTP().getPPr().getNumPr().addNewIlvl().setVal(java.math.BigInteger.ZERO);
            XWPFRun run = p.createRun(); run.setText("确认验收"); run.setFontFamily("Arial"); run.setFontSize(12);
            JSONObject state = JSON.parseObject("{elements:[{type:'paragraph',text:'确认验收',left:720,firstLine:-360,"
                    + "list:{level:0,format:'decimal',text:'%1.',start:3,suffix:'tab'},runs:[{text:'确认验收',format:{font:'Arial',size:12}}]}],"
                    + "images:[],header:'',footer:'',pageLayout:{supported:false}}");
            JSONObject result = OfficeVerificationProcess.verify("docx", state, bytes(doc));
            require(result.getJSONArray("failures").isEmpty(), "Numbering indentation is inherited before paragraph overrides");
            JSONObject list = state.getJSONArray("elements").getJSONObject(0).getJSONObject("list");
            for (String key : new String[]{"level", "format", "text", "start", "suffix"}) {
                Object original = list.get(key); list.put(key, original instanceof Number ? 9 : "changed");
                status(state, bytes(doc), "MISMATCH", "Changed numbering " + key); list.put(key, original);
            }
            p.setIndentationLeft(900);
            status(state, bytes(doc), "MISMATCH", "Direct indentation still overrides numbering");
            p.getCTP().getPPr().unsetInd();
            numbering.getNum(p.getNumID()).getCTNum().addNewLvlOverride().setIlvl(java.math.BigInteger.ZERO);
            numbering.getNum(p.getNumID()).getCTNum().getLvlOverrideArray(0).addNewStartOverride().setVal(java.math.BigInteger.valueOf(5));
            list.put("start", 5);
            require(OfficeVerificationProcess.verify("docx", state, bytes(doc)).getJSONArray("failures").isEmpty(),
                    "A start override takes precedence over the abstract level");
            list.put("start", 3); status(state, bytes(doc), "MISMATCH", "Stale start ignores a real override"); list.put("start", 5);
            list.put("id", "live-list");
            XWPFParagraph next = doc.createParagraph(); next.setNumID(p.getNumID());
            next.createRun().setText("确认验收");
            JSONObject nextObserved = JSON.parseObject(state.getJSONArray("elements").getJSONObject(0).toJSONString());
            nextObserved.remove("runs"); state.getJSONArray("elements").add(nextObserved);
            require(OfficeVerificationProcess.verify("docx", state, bytes(doc)).getJSONArray("failures").isEmpty(),
                    "Runtime list IDs may differ from saved IDs while preserving membership");
            nextObserved.getJSONObject("list").put("id", "different-list");
            status(state, bytes(doc), "MISMATCH", "Merged distinct live lists are detected");
            nextObserved.getJSONObject("list").put("id", "live-list");
            next.setNumID(numbering.addNum(abstractId));
            org.openxmlformats.schemas.wordprocessingml.x2006.main.CTNumLvl splitLevel = numbering.getNum(next.getNumID()).getCTNum().addNewLvlOverride();
            splitLevel.setIlvl(java.math.BigInteger.ZERO); splitLevel.addNewStartOverride().setVal(java.math.BigInteger.valueOf(5));
            status(state, bytes(doc), "MISMATCH", "A split list is detected");
            state.getJSONArray("elements").remove(1); doc.removeBodyElement(1);
            XWPFStyles styles = doc.createStyles();
            CTStyle parent = CTStyle.Factory.newInstance(); parent.setStyleId("Actions"); parent.setType(STStyleType.PARAGRAPH);
            parent.addNewName().setVal("Actions"); parent.addNewPPr().setNumPr(p.getCTP().getPPr().getNumPr());
            styles.addStyle(new XWPFStyle(parent));
            CTStyle derived = CTStyle.Factory.newInstance(); derived.setStyleId("ReviewedActions"); derived.setType(STStyleType.PARAGRAPH);
            derived.addNewName().setVal("Reviewed Actions"); derived.addNewBasedOn().setVal("Actions"); styles.addStyle(new XWPFStyle(derived));
            p.getCTP().getPPr().unsetNumPr(); p.setStyle("ReviewedActions");
            require(OfficeVerificationProcess.verify("docx", state, bytes(doc)).getJSONArray("failures").isEmpty(),
                    "Numbering and its start override inherit through paragraph styles");
            list.put("level", 1); status(state, bytes(doc), "MISMATCH", "Inherited numbering level is checked"); list.put("level", 0);
            p.setNumID(java.math.BigInteger.ZERO);
            status(state, bytes(doc), "MISMATCH", "Disabling a live numbered paragraph must fail");
            state.getJSONArray("elements").getJSONObject(0).remove("list");
            state.getJSONArray("elements").getJSONObject(0).put("left", 0);
            state.getJSONArray("elements").getJSONObject(0).put("firstLine", 0);
            JSONObject disabled = OfficeVerificationProcess.verify("docx", state, bytes(doc));
            require(disabled.getJSONArray("failures").isEmpty()
                    && !disabled.getJSONArray("unverified").toJSONString().contains("编号"), "numId zero explicitly disables inherited numbering");
        }
    }
    private static void realNegativeTests(JSONObject document, byte[] bytes) throws Exception {
        for (String key : new String[]{"font", "size", "bold"}) {
            JSONObject changed = JSON.parseObject(document.toJSONString());
            JSONObject format = changed.getJSONArray("elements").getJSONObject(0).getJSONArray("runs").getJSONObject(0).getJSONObject("format");
            format.put(key, "font".equals(key) ? "Different Font" : "size".equals(key) ? format.getDoubleValue(key) + 1 : !format.getBooleanValue(key));
            status(changed, bytes, "MISMATCH", "Real observed " + key + " mutation");
        }
        JSONObject changed = JSON.parseObject(document.toJSONString());
        JSONObject p = changed.getJSONArray("elements").getJSONObject(0); p.put("line", p.getDoubleValue("line") + 20);
        status(changed, bytes, "MISMATCH", "Real paragraph line mutation");
        for (String key : new String[]{"contentHash", "width", "height"}) {
            changed = JSON.parseObject(document.toJSONString());
            JSONObject image = changed.getJSONArray("images").getJSONObject(0);
            image.put(key, "contentHash".equals(key) ? "different" : image.getDoubleValue(key) + 1);
            status(changed, bytes, "MISMATCH", "Real image " + key + " mutation");
        }
        changed = JSON.parseObject(document.toJSONString());
        for (Object entry : changed.getJSONArray("elements")) if ("table".equals(((JSONObject) entry).getString("type"))) {
            JSONArray widths = ((JSONObject) entry).getJSONObject("grid").getJSONArray("columnWidths");
            widths.set(0, widths.getDoubleValue(0) + 10); break;
        }
        status(changed, bytes, "MISMATCH", "Real table grid width mutation");
        changed = JSON.parseObject(document.toJSONString());
        JSONObject page = changed.getJSONObject("pageLayout"); page.put("left", page.getDoubleValue("left") + 10);
        status(changed, bytes, "MISMATCH", "Real page margin mutation");
        ByteArrayOutputStream output = new ByteArrayOutputStream(); boolean mutated = false;
        try (java.util.zip.ZipInputStream in = new java.util.zip.ZipInputStream(new ByteArrayInputStream(bytes));
                java.util.zip.ZipOutputStream out = new java.util.zip.ZipOutputStream(output)) {
            java.util.zip.ZipEntry entry; byte[] buffer = new byte[8192];
            while ((entry = in.getNextEntry()) != null) {
                ByteArrayOutputStream part = new ByteArrayOutputStream(); int count;
                while ((count = in.read(buffer)) != -1) part.write(buffer, 0, count);
                byte[] content = part.toByteArray();
                if (!mutated && entry.getName().startsWith("word/media/") && content.length > 0) {
                    content[content.length - 1] ^= 1; mutated = true;
                }
                out.putNextEntry(new java.util.zip.ZipEntry(entry.getName())); out.write(content); out.closeEntry();
            }
        }
        require(mutated, "Real sample must contain saved image bytes");
        status(document, output.toByteArray(), "MISMATCH", "Mutated saved image bytes");
        System.out.println("Real DOCX negative tests: 10 mutations rejected");
    }
    private static byte[] bytes(XWPFDocument doc) throws Exception { ByteArrayOutputStream out = new ByteArrayOutputStream(); doc.write(out); return out.toByteArray(); }
    private static void status(JSONObject state, byte[] bytes, String expected, String message) throws Exception {
        JSONObject result = OfficeVerificationProcess.verify("docx", state, bytes);
        require(expected.equals(result.getString("status")), message + ": " + result);
        require("NOT_PERFORMED".equals(result.getString("visualReview")), "No visual review");
    }
    private static void require(boolean value, String message) { checks++; if (!value) throw new AssertionError(message); }
}
