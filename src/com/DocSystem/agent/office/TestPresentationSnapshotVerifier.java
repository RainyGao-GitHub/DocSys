package com.DocSystem.agent.office;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import java.awt.Color;
import java.awt.geom.Rectangle2D;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import org.apache.poi.sl.usermodel.TextParagraph.TextAlign;
import org.apache.poi.xslf.usermodel.XMLSlideShow;
import org.apache.poi.xslf.usermodel.XSLFTextBox;
import org.apache.poi.xslf.usermodel.XSLFTextParagraph;
import org.apache.poi.xslf.usermodel.XSLFTextRun;
import org.openxmlformats.schemas.drawingml.x2006.main.CTTextCharacterProperties;

public class TestPresentationSnapshotVerifier {
    public static void main(String[] args) throws Exception {
        testShapeStyles();
        testPaintOpacity();
        testNativeAppearance();
        testPaintColorTransforms();
        testImagesAndTables();
        testExactSpaces();
        testScriptFonts();
        testThemeColorTransforms();
        testNotes();
        testSlideVisibility();
        testDeckProperties();
        testProcessDiagram();
        testTextFormatting();
        testLiveTitleFormatting();
        testHyperlinkDestination();
        byte[] bytes;
        try (XMLSlideShow ppt = new XMLSlideShow()) {
            XSLFTextBox shape = ppt.createSlide().createTextBox();
            shape.clearText();
            XSLFTextParagraph paragraph = shape.addNewTextParagraph(); paragraph.setTextAlign(TextAlign.CENTER);
            for (String text : new String[]{"New ", "title"}) {
                XSLFTextRun run = paragraph.addNewTextRun(); run.setText(text);
                run.setFontFamily("Arial"); run.setFontSize(28.0); run.setBold(true); run.setFontColor(new Color(0x12, 0x34, 0x56));
            }
            ByteArrayOutputStream output = new ByteArrayOutputStream(); ppt.write(output); bytes = output.toByteArray();
        }
        JSONObject state = JSON.parseObject("{full:true,slides:[{shapes:[{text:'New title',paragraphs:[{text:'New title',alignment:'center',runs:[{text:'New title',format:{font:'Arial',size:28,bold:true,italic:false,color:'#123456'}}]}]}]}]}");
        require("VERIFIED".equals(OfficeVerificationProcess.verify("pptx", state, bytes).getString("status")), "Equivalent split runs must match");
        JSONObject paragraph = state.getJSONArray("slides").getJSONObject(0).getJSONArray("shapes").getJSONObject(0).getJSONArray("paragraphs").getJSONObject(0);
        paragraph.getJSONArray("runs").getJSONObject(0).getJSONObject("format").put("size", 32);
        require("MISMATCH".equals(OfficeVerificationProcess.verify("pptx", state, bytes).getString("status")), "Stale snapshot font size must fail");
        paragraph.put("text", "Original title");
        require("MISMATCH".equals(OfficeVerificationProcess.verify("pptx", state, bytes).getString("status")), "Stale snapshot text must fail");
        state.getJSONArray("slides").add(JSON.parseObject("{shapes:[]}"));
        require("MISMATCH".equals(OfficeVerificationProcess.verify("pptx", state, bytes).getString("status")), "Missing contents slide must fail");
        JSONObject clean = JSON.parseObject("{full:true,slides:[{shapes:[{text:'New title',paragraphs:[{text:'New title',alignment:'center',runs:[{text:'New title',format:{font:'Arial',size:28,bold:true,italic:false,color:'#123456'}}]}]}]}]}");
        JSONObject observed = clean.getJSONArray("slides").getJSONObject(0).getJSONArray("shapes").getJSONObject(0);
        JSONObject p = observed.getJSONArray("paragraphs").getJSONObject(0);
        JSONObject run = p.getJSONArray("runs").getJSONObject(0);
        run.put("text", "New ");
        status(clean, bytes, "MISMATCH", "Partial run coverage");
        run.put("text", "New XXXXX");
        status(clean, bytes, "MISMATCH", "Inconsistent run text");
        run.put("text", "New title");
        JSONObject format = run.getJSONObject("format");
        run.put("format", new JSONObject());
        status(clean, bytes, "INCOMPLETE", "Empty format");
        run.put("format", JSON.parseObject("{size:null,bold:null}"));
        status(clean, bytes, "INCOMPLETE", "All-null format");
        run.put("format", format);
        p.getJSONArray("runs").clear();
        status(clean, bytes, "MISMATCH", "Empty run coverage");
        p.getJSONArray("runs").add(run);
        observed.put("unsupported", true);
        status(clean, bytes, "INCOMPLETE", "Skipped object coverage");
        observed.remove("unsupported");
        observed.put("text", "Other title");
        status(clean, bytes, "MISMATCH", "Shape and paragraph text consistency");
        observed.put("text", "New title");
        clean.put("slideCount", 2);
        status(clean, bytes, "MISMATCH", "Declared full read omits slides");
        clean.remove("slideCount");
        clean.remove("full");
        try {
            OfficeVerificationProcess.verify("pptx", clean, bytes);
            throw new AssertionError("Missing full-read marker accepted");
        } catch (OfficeVerificationProcess.Failure expected) {
            require("SNAPSHOT_PARSE_FAILED".equals(expected.code), "Missing full-read marker must return a parser failure");
        }
        try (XMLSlideShow empty = new XMLSlideShow()) {
            status(JSON.parseObject("{full:true,slides:[]}"), bytes(empty), "INCOMPLETE", "Empty presentation");
            empty.createSlide();
            status(JSON.parseObject("{full:true,slides:[{shapes:[]}]}"), bytes(empty), "INCOMPLETE", "No text objects");
        }
        clean.put("full", true);
        try (XMLSlideShow multiline = new XMLSlideShow()) {
            XSLFTextBox shape = multiline.createSlide().createTextBox();
            shape.clearText();
            XSLFTextParagraph lines = shape.addNewTextParagraph(); lines.setTextAlign(TextAlign.CENTER);
            for (String value : new String[]{"New", "\n", "title"}) {
                XSLFTextRun part = "\n".equals(value) ? lines.addLineBreak() : lines.addNewTextRun();
                if (!"\n".equals(value)) part.setText(value);
                part.setFontFamily("Arial"); part.setFontSize(28.0); part.setBold(true);
                part.setFontColor(new Color(0x12, 0x34, 0x56));
            }
            observed.put("text", "New\r\ntitle"); p.put("text", "New\r\ntitle"); run.put("text", "New\r\ntitle");
            status(clean, bytes(multiline), "VERIFIED", "Soft break and CRLF offsets");
            lines.getTextRuns().get(2).setBold(false);
            status(clean, bytes(multiline), "MISMATCH", "Formatting after newline remains covered");
        }
        try (XMLSlideShow emptyText = new XMLSlideShow()) {
            XSLFTextBox shape = emptyText.createSlide().createTextBox();
            shape.clearText();
            XSLFTextParagraph line = shape.addNewTextParagraph(); line.setTextAlign(TextAlign.CENTER);
            line.addNewTextRun().setText("");
            observed.put("text", ""); p.put("text", ""); run.put("text", "");
            status(clean, bytes(emptyText), "MISMATCH", "Resolved empty paragraph defaults differ from observed formatting");
            CTTextCharacterProperties end = line.getXmlObject().addNewEndParaRPr();
            end.setSz(2800); end.setB(true); end.setI(false);
            end.addNewLatin().setTypeface("Arial");
            end.addNewSolidFill().addNewSrgbClr().setVal(new byte[]{0x12, 0x34, 0x56});
            status(clean, bytes(emptyText), "VERIFIED", "Empty paragraph end properties are compared");
            end.setSz(3000);
            status(clean, bytes(emptyText), "MISMATCH", "Stale empty paragraph size must fail");
            end.setSz(2800); end.setB(false);
            status(clean, bytes(emptyText), "MISMATCH", "Stale empty paragraph bold must fail");
            end.setB(true); end.getLatin().setTypeface("Calibri");
            status(clean, bytes(emptyText), "MISMATCH", "Stale empty paragraph font must fail");
            end.getLatin().setTypeface("Arial");
            end.unsetSolidFill();
            org.openxmlformats.schemas.drawingml.x2006.main.CTGradientStop stop = end.addNewGradFill().addNewGsLst().addNewGs();
            stop.setPos(0); stop.addNewSrgbClr().setVal(new byte[]{0x12, 0x34, 0x56});
            status(clean, bytes(emptyText), "INCOMPLETE", "Unresolvable empty paragraph color stays incomplete");
            JSONObject missing = OfficeVerificationProcess.verify("pptx", clean, bytes(emptyText));
            require(missing.getJSONArray("unverified").toJSONString().contains("空段落 color"), "Empty paragraph limitation names its scope");
            JSONObject target = clean.getJSONArray("slides").getJSONObject(0).getJSONArray("shapes").getJSONObject(0);
            target.put("id", "owner");
            clean.put("roundEdits", JSON.parseArray("[{operation:{op:'set_shape_text_format',shapeId:'owner',size:28},receipt:{}}]"));
            status(clean, bytes(emptyText), "VERIFIED", "Unresolvable untouched color does not block a size check");
            clean.put("roundEdits", JSON.parseArray("[{operation:{op:'set_shape_text_format',shapeId:'owner',color:'#123456'},receipt:{}}]"));
            status(clean, bytes(emptyText), "INCOMPLETE", "Changed empty paragraph color must resolve");
            clean.remove("roundEdits");
            end.unsetGradFill(); end.addNewSolidFill().addNewSrgbClr().setVal(new byte[]{0x12, 0x34, 0x56});
            line.getXmlObject().removeR(0);
            status(clean, bytes(emptyText), "VERIFIED", "Paragraph end properties need no serialized empty run");
            line.getXmlObject().unsetEndParaRPr();
            CTTextCharacterProperties defaults = line.getXmlObject().getPPr().addNewDefRPr();
            defaults.setSz(2800); defaults.setB(true); defaults.setI(false);
            defaults.addNewLatin().setTypeface("Arial");
            defaults.addNewSolidFill().addNewSrgbClr().setVal(new byte[]{0x12, 0x34, 0x56});
            status(clean, bytes(emptyText), "VERIFIED", "Empty paragraph inherits local default run properties");
            defaults.setSz(3000);
            status(clean, bytes(emptyText), "MISMATCH", "Stale default run properties must fail");
            line.getXmlObject().addNewEndParaRPr().setSz(2800);
            status(clean, bytes(emptyText), "VERIFIED", "Paragraph end size overrides local defaults while other properties inherit");
            line.getXmlObject().getEndParaRPr().setI(true);
            status(clean, bytes(emptyText), "MISMATCH", "Paragraph end italic overrides inherited false");
        }
        try (XMLSlideShow emptyRun = new XMLSlideShow()) {
            XSLFTextBox shape = emptyRun.createSlide().createTextBox(); shape.clearText();
            XSLFTextParagraph line = shape.addNewTextParagraph(); line.setTextAlign(TextAlign.CENTER);
            XSLFTextRun part = line.addNewTextRun(); part.setText("");
            part.setFontFamily("Arial"); part.setFontSize(28.0); part.setBold(true); part.setFontColor(new Color(0x12, 0x34, 0x56));
            status(clean, bytes(emptyRun), "VERIFIED", "Serialized empty run formatting is compared");
            part.setFontSize(30.0);
            status(clean, bytes(emptyRun), "MISMATCH", "Serialized empty run stale size must fail");
        }
        try (XMLSlideShow geometry = new XMLSlideShow()) {
            XSLFTextBox shape = geometry.createSlide().createTextBox();
            shape.setAnchor(new Rectangle2D.Double(0, 20, 100, 50));
            shape.clearText();
            XSLFTextParagraph line = shape.addNewTextParagraph(); line.setTextAlign(TextAlign.CENTER);
            XSLFTextRun part = line.addNewTextRun(); part.setText("New title");
            part.setFontFamily("Arial"); part.setFontSize(28.0); part.setBold(true); part.setFontColor(new Color(0x12, 0x34, 0x56));
            observed.put("text", "New title"); p.put("text", "New title"); run.put("text", "New title");
            observed.put("x", 0); observed.put("y", 20); observed.put("width", 100); observed.put("height", 50);
            p.put("list", "none"); line.setBullet(false);
            status(clean, bytes(geometry), "VERIFIED", "Matching geometry and no-list style");
            observed.put("x", 0.001);
            status(clean, bytes(geometry), "VERIFIED", "Geometry tolerance includes 0.001 pt");
            observed.put("x", 0);
            for (String key : new String[]{"x", "y", "width", "height"}) {
                double value = observed.getDoubleValue(key);
                observed.put(key, value + 0.002);
                status(clean, bytes(geometry), "MISMATCH", "Stale shape " + key);
                observed.put(key, value);
            }
            p.put("list", "bullet");
            status(clean, bytes(geometry), "MISMATCH", "Missing bullet must fail");
            line.setBullet(true); line.setBulletCharacter("•");
            status(clean, bytes(geometry), "VERIFIED", "Matching bullet style");
            p.put("list", "none");
            status(clean, bytes(geometry), "MISMATCH", "Unexpected bullet must fail");
            p.put("list", "bullet");
            line.setBulletAutoNumber(org.apache.poi.sl.usermodel.AutoNumberingScheme.arabicPeriod, 1);
            status(clean, bytes(geometry), "MISMATCH", "Numbered list cannot verify as bullet");
            p.put("list", "numbered");
            status(clean, bytes(geometry), "INCOMPLETE", "Missing numbering details cannot verify");
            p.put("numbering", JSON.parseObject("{scheme:'arabicPeriod',start:1}")); p.put("level", 0);
            status(clean, bytes(geometry), "VERIFIED", "Numbered list scheme and start match");
            line.setBulletAutoNumber(org.apache.poi.sl.usermodel.AutoNumberingScheme.arabicPeriod, 5);
            status(clean, bytes(geometry), "MISMATCH", "A changed numbering start is detected");
            p.getJSONObject("numbering").put("start", 5);
            status(clean, bytes(geometry), "VERIFIED", "Start override is checked");
            line.setBulletAutoNumber(org.apache.poi.sl.usermodel.AutoNumberingScheme.romanUcParenRight, 5);
            status(clean, bytes(geometry), "MISMATCH", "A changed numbering scheme is detected");
            p.getJSONObject("numbering").put("scheme", "romanUcParenR");
            status(clean, bytes(geometry), "VERIFIED", "OOXML ParenR name matches POI ParenRight");
            line.setIndentLevel(2); status(clean, bytes(geometry), "MISMATCH", "List nesting level is checked");
            p.put("level", 2); status(clean, bytes(geometry), "VERIFIED", "Nested numbering matches");
            line.setBullet(false); status(clean, bytes(geometry), "MISMATCH", "Lost numbering is detected");
            p.put("list", "bullet"); p.remove("numbering"); p.put("bulletCharacter", "◆");
            if (line.getXmlObject().getPPr().isSetBuAutoNum()) line.getXmlObject().getPPr().unsetBuAutoNum();
            line.setBullet(true); line.setBulletCharacter("◆");
            if (line.getXmlObject().getPPr().isSetBuNone()) line.getXmlObject().getPPr().unsetBuNone();
            status(clean, bytes(geometry), "VERIFIED", "Bullet glyph matches");
            line.setBulletCharacter("•"); status(clean, bytes(geometry), "MISMATCH", "A changed bullet glyph is detected");
            org.openxmlformats.schemas.presentationml.x2006.main.CTShape rawShape = (org.openxmlformats.schemas.presentationml.x2006.main.CTShape) shape.getXmlObject();
            org.openxmlformats.schemas.drawingml.x2006.main.CTTextListStyle inherited = rawShape.getTxBody().isSetLstStyle()
                    ? rawShape.getTxBody().getLstStyle() : rawShape.getTxBody().addNewLstStyle();
            org.openxmlformats.schemas.drawingml.x2006.main.CTTextAutonumberBullet inheritedNumber = inherited.addNewLvl3PPr().addNewBuAutoNum();
            inheritedNumber.setType(org.openxmlformats.schemas.drawingml.x2006.main.STTextAutonumberScheme.ARABIC_PERIOD); inheritedNumber.setStartAt(4);
            line.setBullet(false); p.put("list", "none"); p.remove("bulletCharacter");
            status(clean, bytes(geometry), "VERIFIED", "Explicit buNone terminates inherited numbering");
            line.getXmlObject().getPPr().unsetBuNone();
            p.put("list", "numbered"); p.put("numbering", JSON.parseObject("{scheme:'arabicPeriod',start:4}"));
            status(clean, bytes(geometry), "VERIFIED", "Shape list style supplies numbering as a group");
            line.getXmlObject().getPPr().addNewBuAutoNum().setType(org.openxmlformats.schemas.drawingml.x2006.main.STTextAutonumberScheme.ROMAN_UC_PERIOD);
            p.getJSONObject("numbering").put("scheme", "romanUcPeriod"); p.getJSONObject("numbering").put("start", 1);
            status(clean, bytes(geometry), "VERIFIED", "A direct number definition defaults start to one, not the inherited four");
        }
        System.out.println("TestPresentationSnapshotVerifier: all cases passed");
    }
    private static void testProcessDiagram() throws Exception {
        try (XMLSlideShow ppt = new XMLSlideShow()) {
            org.apache.poi.xslf.usermodel.XSLFGroupShape group = ppt.createSlide().createGroup();
            group.setAnchor(new Rectangle2D.Double(20, 30, 100, 50));
            group.setInteriorAnchor(new Rectangle2D.Double(0, 0, 100, 50));
            org.apache.poi.xslf.usermodel.XSLFConnectorShape line = group.createConnector();
            line.setShapeType(org.apache.poi.sl.usermodel.ShapeType.LINE);
            line.setAnchor(new Rectangle2D.Double(0, 0, 100, 0));
            line.setLineTailDecoration(org.apache.poi.sl.usermodel.LineDecoration.DecorationShape.TRIANGLE);
            org.apache.poi.xslf.usermodel.XSLFAutoShape star = group.createAutoShape();
            star.setShapeType(org.apache.poi.sl.usermodel.ShapeType.STAR_5);
            star.setAnchor(new Rectangle2D.Double(0, 10, 40, 40));
            star.setFlipHorizontal(true);
            JSONObject observed = JSON.parseObject("{full:true,slides:[{shapes:[{id:'g',type:'group',memberIds:['l','s']},"
                    + "{id:'l',groupId:'g',type:'shape',shapeType:'line',start:{x:20,y:30},end:{x:120,y:30},startArrow:'none',endArrow:'triangle'},"
                    + "{id:'s',groupId:'g',type:'shape',shapeType:'star5',flipH:true}]}]}");
            require("VERIFIED".equals(PresentationSnapshotVerifier.verify(observed, bytes(ppt)).getString("status")), "Saved native group, line and star match");
            line.setLineTailDecoration(org.apache.poi.sl.usermodel.LineDecoration.DecorationShape.STEALTH);
            require("MISMATCH".equals(PresentationSnapshotVerifier.verify(observed, bytes(ppt)).getString("status")), "Changed arrowhead fails verification");
            line.setLineTailDecoration(org.apache.poi.sl.usermodel.LineDecoration.DecorationShape.TRIANGLE);
            star.setFlipHorizontal(false);
            require("MISMATCH".equals(PresentationSnapshotVerifier.verify(observed, bytes(ppt)).getString("status")), "Lost flip fails verification");
            star.setFlipHorizontal(true);
            observed.getJSONArray("slides").getJSONObject(0).getJSONArray("shapes").getJSONObject(2).remove("groupId");
            require("MISMATCH".equals(PresentationSnapshotVerifier.verify(observed, bytes(ppt)).getString("status")), "Changed group membership fails verification");
        }
    }

    private static void testSlideVisibility() throws Exception {
        try (XMLSlideShow ppt = new XMLSlideShow()) {
            org.apache.poi.xslf.usermodel.XSLFSlide slide = ppt.createSlide();
            slide.createTextBox().setText("Backup statistics");
            JSONObject state = JSON.parseObject("{full:true,slides:[{hidden:true,shapes:[{text:'Backup statistics',paragraphs:[{text:'Backup statistics',runs:[{text:'Backup statistics',format:{bold:false}}]}]}]}]}");
            slide.getXmlObject().setShow(true);
            status(state, bytes(ppt), "MISMATCH", "A hidden slide written as visible must fail");
        }
    }

    private static void testNotes() throws Exception {
        try (XMLSlideShow ppt = new XMLSlideShow()) {
            org.apache.poi.xslf.usermodel.XSLFSlide slide = ppt.createSlide();
            XSLFTextBox body = slide.createTextBox(); body.setText("Progress");
            XSLFTextRun run = body.getTextParagraphs().get(0).getTextRuns().get(0); run.setFontFamily("Arial"); run.setFontSize(20.0);
            org.apache.poi.xslf.usermodel.XSLFNotes notes = ppt.getNotesSlide(slide);
            for (org.apache.poi.xslf.usermodel.XSLFShape shape : notes.getShapes())
                if (shape instanceof org.apache.poi.xslf.usermodel.XSLFTextShape) {
                    org.apache.poi.xslf.usermodel.XSLFTextShape text = (org.apache.poi.xslf.usermodel.XSLFTextShape) shape;
                    text.clearText(); text.addNewTextParagraph().addNewTextRun().setText("");
                }
            XSLFTextBox extra = notes.createTextBox(); extra.setText("Review before Friday");
            JSONObject state = JSON.parseObject("{full:true,slides:[{notes:{supported:true,text:'',otherText:['Review before Friday']},shapes:[{text:'Progress',paragraphs:[{text:'Progress',runs:[{text:'Progress',format:{font:'Arial',size:20}}]}]}]}]}");
            status(state, bytes(ppt), "VERIFIED", "Notes include body placeholder and ordinary text boxes");
            extra.setText("Changed note"); status(state, bytes(ppt), "MISMATCH", "Changed speaker text must fail");
            extra.setText("Review before Friday");
            state.getJSONArray("slides").getJSONObject(0).getJSONObject("notes").put("supported", false);
            status(state, bytes(ppt), "INCOMPLETE", "Unsupported notes cannot count as fully verified");
        }
    }

    private static void testDeckProperties() throws Exception {
        try (XMLSlideShow ppt = new XMLSlideShow()) {
            org.apache.poi.xslf.usermodel.XSLFSlide slide = ppt.createSlide();
            XSLFTextBox shape = slide.createTextBox(); shape.setText("Quarterly review");
            XSLFTextRun run = shape.getTextParagraphs().get(0).getTextRuns().get(0);
            run.setFontFamily("Arial"); run.setFontSize(20.0);
            JSONObject state = JSON.parseObject("{full:true,slides:[{shapes:[{text:'Quarterly review',paragraphs:[{text:'Quarterly review',"
                    + "runs:[{text:'Quarterly review',format:{font:'Arial',size:20}}]}]}]}]}");
            JSONObject size = new JSONObject();
            size.put("width", ppt.getCTPresentation().getSldSz().getCx() / 12700.0);
            size.put("height", ppt.getCTPresentation().getSldSz().getCy() / 12700.0);
            state.put("size", size);
            JSONObject layout = new JSONObject(); layout.put("name", slide.getSlideLayout().getName());
            state.getJSONArray("slides").getJSONObject(0).put("layout", layout);
            com.alibaba.fastjson.JSONArray names = new com.alibaba.fastjson.JSONArray();
            names.add(slide.getTheme().getXmlObject().getThemeElements().getClrScheme().getName());
            JSONObject colors = new JSONObject(); colors.put("names", names); state.put("themeColors", colors);
            byte[] saved = bytes(ppt);
            status(state, saved, "VERIFIED", "Deck dimensions, layout and theme colors match");
            org.openxmlformats.schemas.drawingml.x2006.main.CTFontScheme scheme = slide.getTheme().getXmlObject().getThemeElements().getFontScheme();
            JSONObject observed = JSON.parseObject("{themeFonts:{themes:[{majorEastAsia:'Changed font'}]}}");
            JSONObject fonts = observed.getJSONObject("themeFonts").getJSONArray("themes").getJSONObject(0);
            fonts.put("name", slide.getTheme().getXmlObject().getName());
            fonts.put("majorLatin", scheme.getMajorFont().getLatin().getTypeface());
            fonts.put("minorLatin", scheme.getMinorFont().getLatin().getTypeface());
            fonts.put("minorEastAsia", scheme.getMinorFont().getEa().getTypeface());
            state.put("themeFonts", observed.getJSONObject("themeFonts"));
            status(state, saved, "MISMATCH", "A dropped East Asian theme font must fail verification");
            state.remove("themeFonts");
            Object width = size.put("width", size.getDoubleValue("width") + 1);
            status(state, saved, "MISMATCH", "Stale slide width must fail");
            size.put("width", width);
            Object name = layout.put("name", "Two Content");
            status(state, saved, "MISMATCH", "Stale slide layout must fail");
            layout.put("name", name);
            names.set(0, "Apex");
            status(state, saved, "MISMATCH", "Stale theme color scheme must fail");
        }
    }

    private static void testThemeColorTransforms() throws Exception {
        try (XMLSlideShow ppt = new XMLSlideShow()) {
            XSLFTextBox shape = ppt.createSlide().createTextBox(); shape.clearText();
            XSLFTextRun run = shape.addNewTextParagraph().addNewTextRun(); run.setText("项目进展");
            run.setFontColor(new Color(0x4f, 0x81, 0xbd));
            org.openxmlformats.schemas.drawingml.x2006.main.CTSRgbColor color =
                    shape.getTextParagraphs().get(0).getXmlObject().getRArray(0).getRPr().getSolidFill().getSrgbClr();
            color.addNewLumMod().setVal(75000); color.addNewLumOff().setVal(25000);
            JSONObject state = JSON.parseObject("{full:true,slides:[{shapes:[{text:'项目进展',paragraphs:[{text:'项目进展',runs:[{text:'项目进展',"
                    + "format:{color:'#7aa3cd',colorSource:{base:'#4f81bd',modifiers:[{name:'lumMod',value:75000},{name:'lumOff',value:25000}]}}}]}]}]}]}");
            status(state, bytes(ppt), "VERIFIED", "Same source color and transforms despite renderer quantization");
            org.w3c.dom.Node rawColor = color.getDomNode();
            rawColor.insertBefore(rawColor.getLastChild(), rawColor.getFirstChild());
            status(state, bytes(ppt), "MISMATCH", "Reordered brightness transforms must fail");
            rawColor.insertBefore(rawColor.getLastChild(), rawColor.getFirstChild());
            color.getLumModArray(0).setVal(74000);
            status(state, bytes(ppt), "MISMATCH", "Changed brightness transform must fail");
            color.getLumModArray(0).setVal(75000); color.setVal(new byte[]{0x50,(byte)0x81,(byte)0xbd});
            status(state, bytes(ppt), "MISMATCH", "One-channel source color change must fail");
            color.setVal(new byte[]{0x4f,(byte)0x81,(byte)0xbd});
            JSONObject format = state.getJSONArray("slides").getJSONObject(0).getJSONArray("shapes").getJSONObject(0)
                    .getJSONArray("paragraphs").getJSONObject(0).getJSONArray("runs").getJSONObject(0).getJSONObject("format");
            format.remove("colorSource"); format.put("color", "#4f81bd");
            status(state, bytes(ppt), "MISMATCH", "Unobserved saved transforms cannot match the untransformed color");
        }
    }
    private static void testScriptFonts() throws Exception {
        try (XMLSlideShow ppt = new XMLSlideShow()) {
            XSLFTextBox shape = ppt.createSlide().createTextBox(); shape.clearText();
            XSLFTextParagraph paragraph = shape.addNewTextParagraph();
            XSLFTextRun run = paragraph.addNewTextRun(); run.setText("中文 English العربية");
            run.setFontFamily("Arial", org.apache.poi.common.usermodel.fonts.FontGroup.LATIN);
            JSONObject state = JSON.parseObject("{full:true,slides:[{shapes:[{text:'中文 English العربية',paragraphs:[{text:'中文 English العربية',runs:[{text:'中文 English العربية',format:{font:'Arial',fontSource:{fontEastAsia:'+mn-ea',fontComplexScript:'+mn-cs'}}}]}]}]}]}");
            status(state, bytes(ppt), "VERIFIED", "An empty inherited script slot stays empty beside explicit Latin");
            JSONObject format = state.getJSONArray("slides").getJSONObject(0).getJSONArray("shapes").getJSONObject(0)
                    .getJSONArray("paragraphs").getJSONObject(0).getJSONArray("runs").getJSONObject(0).getJSONObject("format");
            run.setFontFamily("Droid Sans Fallback", org.apache.poi.common.usermodel.fonts.FontGroup.EAST_ASIAN);
            status(state, bytes(ppt), "MISMATCH", "Changed East Asian font must fail even in a mixed run");
            format.getJSONObject("fontSource").remove("fontEastAsia");
            format.put("fontEastAsia", "Droid Sans Fallback");
            status(state, bytes(ppt), "VERIFIED", "Distinct East Asian and Latin slots match");
            run.setFontFamily("DejaVu Sans", org.apache.poi.common.usermodel.fonts.FontGroup.COMPLEX_SCRIPT);
            status(state, bytes(ppt), "MISMATCH", "Changed complex script font must fail");
            format.remove("fontSource");
            format.put("fontComplexScript", "DejaVu Sans");
            status(state, bytes(ppt), "VERIFIED", "All three font slots match");
            run.setFontFamily("Calibri", org.apache.poi.common.usermodel.fonts.FontGroup.LATIN);
            status(state, bytes(ppt), "MISMATCH", "Changed Latin font must fail for Chinese-leading text");
        }
    }

    private static void testExactSpaces() throws Exception {
        try (XMLSlideShow ppt = new XMLSlideShow()) {
            XSLFTextBox shape = ppt.createSlide().createTextBox();
            shape.clearText();
            XSLFTextParagraph paragraph = shape.addNewTextParagraph();
            paragraph.setTextAlign(TextAlign.LEFT); paragraph.setBullet(true);
            XSLFTextRun run = paragraph.addNewTextRun();
            run.setFontFamily("Arial"); run.setFontSize(24.0);
            run.setFontFamily("Arial", org.apache.poi.common.usermodel.fonts.FontGroup.EAST_ASIAN);
            JSONObject state = JSON.parseObject("{full:true,slides:[{shapes:[{text:'',paragraphs:[{text:'',alignment:'left',list:'bullet',runs:[{text:'',format:{font:'Arial',size:24}}]}]}]}]}");
            JSONObject observed = state.getJSONArray("slides").getJSONObject(0).getJSONArray("shapes").getJSONObject(0);
            JSONObject line = observed.getJSONArray("paragraphs").getJSONObject(0);
            for (String spaces : new String[]{"　", " ", " ", " ", " ", "  "}) {
                String text = "目录" + spaces + "P3";
                run.setText(text);
                observed.put("text", text); line.put("text", text);
                line.getJSONArray("runs").getJSONObject(0).put("text", text);
                byte[] snapshot = bytes(ppt);
                status(state, snapshot, "VERIFIED", "Exact Unicode space " + Integer.toHexString(spaces.charAt(0)));
                observed.put("text", "目录 P3"); line.put("text", "目录 P3");
                line.getJSONArray("runs").getJSONObject(0).put("text", "目录 P3");
                status(state, snapshot, "MISMATCH", "Changed space code point or count must fail");
                observed.put("text", text); line.put("text", text);
                line.getJSONArray("runs").getJSONObject(0).put("text", text);
                line.getJSONArray("runs").getJSONObject(0).getJSONObject("format").put("size", 20);
                status(state, snapshot, "MISMATCH", "Font changes around Unicode spaces must fail");
                line.getJSONArray("runs").getJSONObject(0).getJSONObject("format").put("size", 24);
                line.put("list", "none");
                status(state, snapshot, "MISMATCH", "Bullet changes must fail");
                line.put("list", "bullet");
            }
        }
    }

    private static void testNativeAppearance() throws Exception {
        try (XMLSlideShow ppt = new XMLSlideShow()) {
            XSLFTextBox shape = ppt.createSlide().createTextBox();
            XSLFTextRun text = shape.setText("Event agenda");
            text.setFontFamily("Arial"); text.setFontSize(12.0);
            org.openxmlformats.schemas.presentationml.x2006.main.CTShape saved = (org.openxmlformats.schemas.presentationml.x2006.main.CTShape) shape.getXmlObject();
            String xml = "<xml-fragment xmlns:a='http://schemas.openxmlformats.org/drawingml/2006/main'>"
                    + "<a:gradFill><a:gsLst><a:gs pos='0'><a:srgbClr val='4F81BD'/></a:gs><a:gs pos='100000'><a:srgbClr val='1F3864'/></a:gs></a:gsLst><a:lin ang='5400000'/></a:gradFill>"
                    + "<a:ln><a:prstDash val='dash'/><a:tailEnd type='triangle' w='sm' len='lg'/></a:ln>"
                    + "<a:effectLst><a:outerShdw blurRad='63500' dist='50800' dir='2700000'><a:srgbClr val='000000'><a:alpha val='50000'/></a:srgbClr></a:outerShdw></a:effectLst></xml-fragment>";
            saved.getSpPr().set(org.openxmlformats.schemas.drawingml.x2006.main.CTShapeProperties.Factory.parse(xml));
            JSONObject state = JSON.parseObject("{full:true,slides:[{shapes:[{text:'Event agenda',paragraphs:[{text:'Event agenda',runs:[{text:'Event agenda',format:{font:'Arial',size:12}}]}],style:{fillPaint:{kind:'linear',angle:90,stops:["
                    + "{position:0,paint:{kind:'solid',base:'#4F81BD',modifiers:[]}},{position:100,paint:{kind:'solid',base:'#1F3864',modifiers:[]}}]},"
                    + "lineDash:'dash',endArrow:'triangle',endArrowSize:{width:'sm',length:'lg'},shadow:{blur:5,distance:4,angle:45,"
                    + "paint:{kind:'solid',base:'#000000',modifiers:[{name:'alpha',value:50000}]}}}}]}]}");
            status(state, bytes(ppt), "VERIFIED", "Native gradient, stroke decoration and shadow match");
            for (String[] change : new String[][]{{"5400000", "0"}, {"val='dash'", "val='solid'"}, {"w='sm'", "w='lg'"}, {"val='50000'", "val='30000'"}}) {
                saved.getSpPr().set(org.openxmlformats.schemas.drawingml.x2006.main.CTShapeProperties.Factory.parse(xml.replace(change[0], change[1])));
                status(state, bytes(ppt), "MISMATCH", "Detect different native appearance: " + change[0]);
            }
        }
    }

    private static void testPaintOpacity() throws Exception {
        try (XMLSlideShow ppt = new XMLSlideShow()) {
            XSLFTextBox shape = ppt.createSlide().createTextBox();shape.setText("Opacity");
            XSLFTextRun run = shape.getTextParagraphs().get(0).getTextRuns().get(0);run.setFontFamily("Arial");run.setFontSize(12.0);
            String xml = "<xml-fragment xmlns:a='http://schemas.openxmlformats.org/drawingml/2006/main'><a:solidFill><a:srgbClr val='FFFF00'><a:alpha val='50000'/></a:srgbClr></a:solidFill><a:ln w='25400'><a:solidFill><a:srgbClr val='0000FF'><a:alpha val='25000'/></a:srgbClr></a:solidFill></a:ln></xml-fragment>";
            org.openxmlformats.schemas.presentationml.x2006.main.CTShape saved = (org.openxmlformats.schemas.presentationml.x2006.main.CTShape)shape.getXmlObject();
            saved.getSpPr().set(org.openxmlformats.schemas.drawingml.x2006.main.CTShapeProperties.Factory.parse(xml));
            JSONObject state = JSON.parseObject("{full:true,slides:[{shapes:[{text:'Opacity',style:{fillPaint:{kind:'solid',base:'#FFFF00',modifiers:[{name:'alpha',value:50000}]},linePaint:{kind:'solid',base:'#0000FF',modifiers:[{name:'alpha',value:25000}]}},paragraphs:[{text:'Opacity',runs:[{text:'Opacity',format:{font:'Arial',size:12}}]}]}]}]}");
            status(state,bytes(ppt),"VERIFIED","Shape and stroke opacity match");
            saved.getSpPr().set(org.openxmlformats.schemas.drawingml.x2006.main.CTShapeProperties.Factory.parse(xml.replace("50000","100000")));
            status(state,bytes(ppt),"MISMATCH","Opaque fill cannot replace translucent fill");
            saved.getSpPr().set(org.openxmlformats.schemas.drawingml.x2006.main.CTShapeProperties.Factory.parse(xml.replace("25000","100000")));
            status(state,bytes(ppt),"MISMATCH","Opaque stroke cannot replace translucent stroke");
            JSONObject style=state.getJSONArray("slides").getJSONObject(0).getJSONArray("shapes").getJSONObject(0).getJSONObject("style");
            style.getJSONObject("linePaint").put("modifiers",new com.alibaba.fastjson.JSONArray());
            status(state,bytes(ppt),"VERIFIED","Explicit full opacity and omitted alpha are equivalent");
            style.put("fillPaint",JSON.parseObject("{kind:'unsupported'}"));
            status(state,bytes(ppt),"INCOMPLETE","Unsupported paint cannot claim complete verification");
            style.put("fillPaint",JSON.parseObject("{kind:'solid',base:'#FFFF00',modifiers:[{name:'alpha',value:50000}]}"));
            org.openxmlformats.schemas.presentationml.x2006.main.CTBackgroundProperties bg = ppt.getSlides().get(0).getXmlObject().getCSld().addNewBg().addNewBgPr();
            bg.set(org.openxmlformats.schemas.presentationml.x2006.main.CTBackgroundProperties.Factory.parse("<xml-fragment xmlns:a='http://schemas.openxmlformats.org/drawingml/2006/main'><a:solidFill><a:srgbClr val='00FF00'><a:alpha val='50000'/></a:srgbClr></a:solidFill></xml-fragment>"));
            state.getJSONArray("slides").getJSONObject(0).put("background",JSON.parseObject("{fillPaint:{kind:'solid',base:'#00FF00',modifiers:[{name:'alpha',value:50000}]}}"));
            status(state,bytes(ppt),"VERIFIED","Background opacity matches");
            state.getJSONArray("slides").getJSONObject(0).getJSONObject("background").getJSONObject("fillPaint").put("modifiers",new com.alibaba.fastjson.JSONArray());
            status(state,bytes(ppt),"MISMATCH","Background opacity loss is detected");
        }
    }

    private static void testPaintColorTransforms() throws Exception {
        try (XMLSlideShow ppt = new XMLSlideShow()) {
            XSLFTextBox shape = ppt.createSlide().createTextBox(); shape.setText("Theme paint");
            shape.getTextParagraphs().get(0).getTextRuns().get(0).setFontFamily("Arial");
            String xml = "<xml-fragment xmlns:a='http://schemas.openxmlformats.org/drawingml/2006/main'><a:solidFill><a:srgbClr val='4F81BD'><a:lumMod val='75000'/><a:lumOff val='25000'/></a:srgbClr></a:solidFill></xml-fragment>";
            org.openxmlformats.schemas.presentationml.x2006.main.CTShape saved = (org.openxmlformats.schemas.presentationml.x2006.main.CTShape)shape.getXmlObject();
            saved.getSpPr().set(org.openxmlformats.schemas.drawingml.x2006.main.CTShapeProperties.Factory.parse(xml));
            JSONObject state = JSON.parseObject("{full:true,slides:[{shapes:[{text:'Theme paint',style:{fillPaint:{kind:'solid',base:'#4F81BD',modifiers:[{name:'lumMod',value:75000},{name:'lumOff',value:25000}]}},paragraphs:[{text:'Theme paint',runs:[{text:'Theme paint',format:{font:'Arial'}}]}]}]}]}");
            status(state,bytes(ppt),"VERIFIED","Direct paint brightness transforms match in order");
            org.w3c.dom.Node color = saved.getSpPr().getSolidFill().getSrgbClr().getDomNode();
            color.insertBefore(color.getLastChild(),color.getFirstChild());
            status(state,bytes(ppt),"MISMATCH","Reordered paint brightness transforms must fail");
            color.insertBefore(color.getLastChild(),color.getFirstChild());
            saved.getSpPr().getSolidFill().getSrgbClr().getLumModArray(0).setVal(74000);
            status(state,bytes(ppt),"MISMATCH","Changed paint brightness value must fail");
            saved.getSpPr().set(org.openxmlformats.schemas.drawingml.x2006.main.CTShapeProperties.Factory.parse(
                    "<xml-fragment xmlns:a='http://schemas.openxmlformats.org/drawingml/2006/main'><a:solidFill><a:sysClr val='window' lastClr='F2F2F2'/></a:solidFill></xml-fragment>"));
            state.getJSONArray("slides").getJSONObject(0).getJSONArray("shapes").getJSONObject(0).getJSONObject("style")
                    .put("fillPaint",JSON.parseObject("{kind:'solid',base:'#F2F2F2',system:'window',modifiers:[]}"));
            status(state,bytes(ppt),"VERIFIED","Declared system color fallback matches");
            state.getJSONArray("slides").getJSONObject(0).getJSONArray("shapes").getJSONObject(0).getJSONObject("style")
                    .getJSONObject("fillPaint").put("base","#FFFFFF");
            status(state,bytes(ppt),"MISMATCH","Changed system fallback must fail");
            state.getJSONArray("slides").getJSONObject(0).getJSONArray("shapes").getJSONObject(0).getJSONObject("style")
                    .getJSONObject("fillPaint").put("base","#F2F2F2");
            state.getJSONArray("slides").getJSONObject(0).getJSONArray("shapes").getJSONObject(0).getJSONObject("style")
                    .getJSONObject("fillPaint").put("system","windowText");
            status(state,bytes(ppt),"MISMATCH","Changed system color identity must fail");
        }
    }

    private static void testShapeStyles() throws Exception {
        byte[] snapshot;
        try (XMLSlideShow ppt = new XMLSlideShow()) {
            org.apache.poi.xslf.usermodel.XSLFSlide slide = ppt.createSlide();
            slide.getXmlObject().getCSld().addNewBg().addNewBgPr().addNewSolidFill().addNewSrgbClr()
                    .setVal(new byte[]{(byte) 0xff, (byte) 0xee, 0x11});
            XSLFTextBox shape = slide.createTextBox();
            shape.setFillColor(Color.RED); shape.setLineColor(Color.BLUE); shape.setLineWidth(3);
            shape.clearText();
            XSLFTextRun run = shape.addNewTextParagraph().addNewTextRun(); run.setText("Style");
            run.setFontFamily("Arial"); run.setFontSize(12.0);
            snapshot = bytes(ppt);
        }
        JSONObject state = JSON.parseObject("{full:true,slides:[{background:{fill:'#FFEE11'},shapes:[{text:'Style',"
                + "style:{fill:'#FF0000',lineColor:'#0000FF',lineWidth:3},paragraphs:[{text:'Style',runs:[{text:'Style',format:{font:'Arial',size:12}}]}]}]}]}");
        status(state, snapshot, "VERIFIED", "Observed solid shape styles and background");
        JSONObject style = state.getJSONArray("slides").getJSONObject(0).getJSONArray("shapes").getJSONObject(0).getJSONObject("style");
        style.put("fill", "#00FF00"); status(state, snapshot, "MISMATCH", "Wrong fill cannot pass text-only verification");
        style.put("fill", "#FF0000"); style.put("lineColor", "none");
        status(state, snapshot, "MISMATCH", "Missing stroke cannot pass");
        style.put("lineColor", "#0000FF"); style.put("lineWidth", 4);
        status(state, snapshot, "MISMATCH", "Wrong stroke width cannot pass");
        style.put("lineWidth", 3); state.getJSONArray("slides").getJSONObject(0).getJSONObject("background").put("fill", "#FFFFFF");
        status(state, snapshot, "MISMATCH", "Wrong slide background cannot pass");
    }

    private static void testImagesAndTables() throws Exception {
        byte[] image = java.util.Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR4nGP4z8DwHwAFAAH/iZk9HQAAAABJRU5ErkJggg==");
        StringBuilder hash = new StringBuilder();
        for (byte value : java.security.MessageDigest.getInstance("SHA-256").digest(image)) hash.append(String.format("%02x", value & 255));
        try (XMLSlideShow ppt = new XMLSlideShow()) {
            org.apache.poi.xslf.usermodel.XSLFSlide slide = ppt.createSlide();
            org.apache.poi.xslf.usermodel.XSLFPictureShape picture = slide.createPicture(ppt.addPicture(image, org.apache.poi.sl.usermodel.PictureData.PictureType.PNG));
            picture.setAnchor(new Rectangle2D.Double(10, 20, 60, 80)); picture.setRotation(30);
            JSONObject state = JSON.parseObject("{full:true,slides:[{shapes:[{type:'image',x:10,y:20,width:60,height:80,rotation:30}]}]}");
            JSONObject observed = state.getJSONArray("slides").getJSONObject(0).getJSONArray("shapes").getJSONObject(0);
            observed.put("imageHash", hash.toString());
            byte[] snapshot = bytes(ppt);
            status(state, snapshot, "VERIFIED", "Image-only slide is verified by bytes and bounds");
            observed.put("imageHash", "wrong"); status(state, snapshot, "MISMATCH", "Different image bytes must fail");
            observed.remove("imageHash"); status(state, snapshot, "INCOMPLETE", "Missing image observation cannot pass");
            observed.put("imageHash", hash.toString()); observed.put("rotation", 31);
            status(state, snapshot, "MISMATCH", "Image rotation is compared");
        }
        try (XMLSlideShow ppt = new XMLSlideShow()) {
            org.apache.poi.xslf.usermodel.XSLFTable table = ppt.createSlide().createTable(2, 2);
            table.setAnchor(new Rectangle2D.Double(10, 20, 200, 60));
            table.setColumnWidth(0, 80); table.setColumnWidth(1, 120); table.setRowHeight(0, 30); table.setRowHeight(1, 30);
            JSONObject tableState = JSON.parseObject("{rowCount:2,columnCount:2,columnWidths:[80,120],rows:[]}");
            for (int r = 0; r < 2; r++) {
                JSONObject row = JSON.parseObject("{height:30,cells:[]}"); tableState.getJSONArray("rows").add(row);
                for (int c = 0; c < 2; c++) {
                    org.apache.poi.xslf.usermodel.XSLFTableCell cell = table.getCell(r, c); cell.clearText();
                    cell.setFillColor(Color.BLUE); cell.setVerticalAlignment(org.apache.poi.sl.usermodel.VerticalAlignment.MIDDLE);
                    XSLFTextRun run = cell.addNewTextParagraph().addNewTextRun();
                    run.setText("Cell " + r + c); run.setFontFamily("Arial"); run.setFontSize(14.0);
                    JSONObject observed = JSON.parseObject("{fill:'#0000FF',verticalAlignment:'center',paragraphs:[{runs:[{format:{font:'Arial',size:14}}]}]}");
                    observed.put("text", run.getRawText());
                    observed.getJSONArray("paragraphs").getJSONObject(0).put("text", run.getRawText());
                    observed.getJSONArray("paragraphs").getJSONObject(0).getJSONArray("runs").getJSONObject(0).put("text", run.getRawText());
                    row.getJSONArray("cells").add(observed);
                }
            }
            JSONObject state = JSON.parseObject("{full:true,slides:[{shapes:[{type:'table',style:{},rotation:0}]}]}");
            state.getJSONArray("slides").getJSONObject(0).getJSONArray("shapes").getJSONObject(0).put("table", tableState);
            byte[] snapshot = bytes(ppt); status(state, snapshot, "VERIFIED", "Native table cell text and formatting");
            JSONObject cell = tableState.getJSONArray("rows").getJSONObject(0).getJSONArray("cells").getJSONObject(0);
            org.apache.poi.sl.usermodel.TableCell.BorderEdge bottom = org.apache.poi.sl.usermodel.TableCell.BorderEdge.bottom;
            table.getCell(0, 0).setBorderColor(bottom, new Color(0x1F4E79));
            table.getCell(0, 0).setBorderWidth(bottom, 1.5);
            table.getCell(0, 0).setBorderDash(bottom, org.apache.poi.sl.usermodel.StrokeStyle.LineDash.DASH);
            cell.put("borders", JSON.parseObject("{left:{paint:{kind:'none'}},top:{paint:{kind:'none'}},"
                    + "right:{paint:{kind:'none'}},bottom:{width:1.5,color:'#1f4e79',dash:'dash'}}"));
            cell.putAll(JSON.parseObject("{gridSpan:1,rowSpan:1,hMerge:false,vMerge:false}"));
            status(state, bytes(ppt), "VERIFIED", "Native table border matches exactly");
            table.getCell(0, 0).setBorderWidth(bottom, 19049.0 / 12700);
            status(state, bytes(ppt), "MISMATCH", "One EMU table border loss is detected");
            table.getCell(0, 0).setBorderWidth(bottom, 1.5);
            cell.put("gridSpan", 2);
            status(state, bytes(ppt), "MISMATCH", "Missing table grid span is detected");
            cell.remove("borders");
            cell.remove("gridSpan");
            table.getCell(0, 0).removeBorder(bottom);
            cell.put("text", "Wrong cell"); status(state, snapshot, "MISMATCH", "Table content mismatch");
            cell.put("text", "Cell 00"); cell.put("fill", "#FF0000");
            status(state, snapshot, "MISMATCH", "Table fill mismatch");
            cell.put("fill", "none"); table.getCell(0, 0).setFillColor(null);
            cell.put("fillPaint",JSON.parseObject("{kind:'none'}"));
            status(state, bytes(ppt), "VERIFIED", "Explicit table noFill overrides inherited theme fill");
            table.getCell(0,0).setFillColor(new Color(0,0,255,128));cell.put("fill",null);
            cell.put("fillPaint",JSON.parseObject("{kind:'solid',base:'#0000FF',modifiers:[{name:'alpha',value:50196}]}"));
            status(state,bytes(ppt),"VERIFIED","Table cell opacity matches");
            table.getCell(0,0).setFillColor(Color.BLUE);
            status(state,bytes(ppt),"MISMATCH","Table cell opacity loss is detected");

        }
    }

    private static byte[] bytes(XMLSlideShow ppt) throws Exception {
        ByteArrayOutputStream output = new ByteArrayOutputStream(); ppt.write(output); return output.toByteArray();
    }
    private static void testTextFormatting() throws Exception {
        JSONObject observation = JSON.parseObject("{full:true,slides:[{shapes:[{text:'CO2',"
                + "textBox:{anchor:'middle',autofit:'shrink',wrap:true,left:14.4},paragraphs:[{text:'CO2',"
                + "lineSpacing:{multiple:1.2},spaceAfter:6,runs:[{text:'CO',format:{size:28}},"
                + "{text:'2',format:{size:28,baseline:'subscript',underlineStyle:'double'}}]}]}]}]}");
        try (XMLSlideShow deck = new XMLSlideShow()) {
            XSLFTextBox shape = deck.createSlide().createTextBox();
            shape.setVerticalAlignment(org.apache.poi.sl.usermodel.VerticalAlignment.MIDDLE);
            shape.setTextAutofit(org.apache.poi.sl.usermodel.TextShape.TextAutofit.NORMAL);
            shape.setLeftInset(14.4);
            shape.setWordWrap(true);
            ((org.openxmlformats.schemas.presentationml.x2006.main.CTShape) shape.getXmlObject())
                    .getTxBody().getBodyPr().getNormAutofit().setFontScale(45000);
            shape.clearText();
            XSLFTextParagraph paragraph = shape.getTextParagraphs().isEmpty() ? shape.addNewTextParagraph() : shape.getTextParagraphs().get(0);
            paragraph.setLineSpacing(120.0); paragraph.setSpaceAfter(-6.0);
            for (String text : new String[]{"CO", "2"}) {
                XSLFTextRun run = paragraph.addNewTextRun(); run.setText(text); run.setFontSize(28.0);
                if ("2".equals(text)) {
                    run.setSubscript(true);
                    ((org.openxmlformats.schemas.drawingml.x2006.main.CTRegularTextRun) run.getXmlObject()).getRPr()
                            .setU(org.openxmlformats.schemas.drawingml.x2006.main.STTextUnderlineType.DBL);
                }
            }
            ByteArrayOutputStream bytes = new ByteArrayOutputStream(); deck.write(bytes);
            status(observation, bytes.toByteArray(), "VERIFIED", "Authored size and local format survive text fit");
            JSONObject expected = observation.getJSONArray("slides").getJSONObject(0).getJSONArray("shapes").getJSONObject(0);
            JSONObject line = expected.getJSONArray("paragraphs").getJSONObject(0);
            line.getJSONObject("lineSpacing").put("multiple", 1.1);
            status(observation, bytes.toByteArray(), "MISMATCH", "Wrong line spacing");
            line.getJSONObject("lineSpacing").put("multiple", 1.2);
            line.getJSONArray("runs").getJSONObject(1).getJSONObject("format").put("underlineStyle", "single");
            status(observation, bytes.toByteArray(), "MISMATCH", "Wrong underline style");
            line.getJSONArray("runs").getJSONObject(1).getJSONObject("format").put("underlineStyle", "double");
            expected.getJSONObject("textBox").put("left", 15);
            status(observation, bytes.toByteArray(), "MISMATCH", "Wrong text-box margin");
        }
    }

    private static void testLiveTitleFormatting() throws Exception {
        // The complete first shape from office_verify.data.document in the ppt-text journey.
        JSONObject live = JSON.parseObject(new String(Files.readAllBytes(
                Paths.get("devDocs/验收证据/VF1/ppt-text-title.json")), StandardCharsets.UTF_8));
        try (XMLSlideShow deck = new XMLSlideShow()) {
            XSLFTextBox shape = deck.createSlide().createTextBox();
            shape.setAnchor(new Rectangle2D.Double(48, 34, 864, 64));
            shape.setShapeType(org.apache.poi.sl.usermodel.ShapeType.RECT);
            shape.clearText();
            XSLFTextParagraph paragraph = shape.addNewTextParagraph();
            paragraph.setTextAlign(TextAlign.LEFT);
            XSLFTextRun run = paragraph.addNewTextRun();
            run.setText("青禾项目　验收汇报");
            for (org.apache.poi.common.usermodel.fonts.FontGroup slot : new org.apache.poi.common.usermodel.fonts.FontGroup[]{
                    org.apache.poi.common.usermodel.fonts.FontGroup.LATIN, org.apache.poi.common.usermodel.fonts.FontGroup.EAST_ASIAN,
                    org.apache.poi.common.usermodel.fonts.FontGroup.COMPLEX_SCRIPT})
                run.setFontFamily("WenQuanYi Zen Hei", slot);
            run.setFontColor(new Color(0x243746));
            run.setBold(true);
            run.setFontSize(30.0);

            status(live, bytes(deck), "VERIFIED", "Live title matches default spacing and missing autofit");
            paragraph.setLineSpacing(125.0);
            status(live, bytes(deck), "MISMATCH", "A real saved line spacing change must fail");
            paragraph.setLineSpacing(null);
            shape.setTextAutofit(org.apache.poi.sl.usermodel.TextShape.TextAutofit.NORMAL);
            status(live, bytes(deck), "MISMATCH", "A real saved autofit change must fail");
        }
    }

    private static void testHyperlinkDestination() throws Exception {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (XMLSlideShow ppt = new XMLSlideShow()) {
            XSLFTextBox shape = ppt.createSlide().createTextBox();
            shape.clearText();
            XSLFTextRun run = shape.addNewTextParagraph().addNewTextRun();
            run.setText("Site"); run.setFontSize(20.0);
            run.createHyperlink().setAddress("https://www.example.com");
            ppt.write(output);
        }
        JSONObject state = JSON.parseObject("{full:true,slides:[{shapes:[{text:'Site',paragraphs:[{text:'Site',runs:[{text:'Site',format:{size:20}}],hyperlinks:[{start:0,end:4,url:'https://www.example.com'}]}]}]}]}");
        status(state, output.toByteArray(), "VERIFIED", "Saved link matches");
        state.getJSONArray("slides").getJSONObject(0).getJSONArray("shapes").getJSONObject(0)
                .getJSONArray("paragraphs").getJSONObject(0).getJSONArray("hyperlinks").getJSONObject(0).put("url", "https://example.com/wrong");
        status(state, output.toByteArray(), "MISMATCH", "Wrong saved link target fails");
    }

    private static void status(JSONObject state, byte[] bytes, String status, String message) throws Exception {
        JSONObject result = OfficeVerificationProcess.verify("pptx", state, bytes);
        require(status.equals(result.getString("status")), message + ": " + result);
        require("NOT_PERFORMED".equals(result.getString("visualReview")), "No visual verification performed");
    }
    private static void require(boolean condition, String message) { if (!condition) throw new AssertionError(message); }
}
