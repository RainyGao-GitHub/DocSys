package com.DocSystem.agent.office;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.alibaba.fastjson.serializer.SerializerFeature;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import org.apache.poi.common.usermodel.HyperlinkType;
import org.apache.poi.openxml4j.opc.PackagePart;
import org.apache.poi.openxml4j.opc.PackagingURIHelper;
import org.apache.poi.openxml4j.opc.TargetMode;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.*;
import org.apache.xmlbeans.XmlCursor;
import org.apache.xmlbeans.XmlObject;
import org.openxmlformats.schemas.spreadsheetml.x2006.main.CTDataValidation;
import org.openxmlformats.schemas.spreadsheetml.x2006.main.CTDataValidations;
import org.openxmlformats.schemas.spreadsheetml.x2006.main.STDataValidationErrorStyle;
import org.openxmlformats.schemas.spreadsheetml.x2006.main.STDataValidationOperator;
import org.openxmlformats.schemas.spreadsheetml.x2006.main.STDataValidationType;

/** Independent serialized fixtures; does not use the live adapter to produce expectations. */
public class TestSpreadsheetSnapshotVerifier {
    private static int checks;
    public static void main(String[] args) throws Exception {
        if (args.length > 0) {
            if (args.length < 2 || args.length > 3 || args.length == 3 && !"--negative-tests".equals(args[2]))
                throw new IllegalArgumentException("Usage: TestSpreadsheetSnapshotVerifier read.json snapshot.xlsx [--negative-tests]");
            JSONObject document = JSON.parseObject(new String(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(args[0])), java.nio.charset.StandardCharsets.UTF_8));
            byte[] saved = java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(args[1]));
            JSONObject result = OfficeVerificationProcess.verify("xlsx", document, saved);
            System.out.println(result.toJSONString());
            if (!"VERIFIED".equals(result.getString("status"))) throw new AssertionError("Real adapter snapshot did not verify");
            if (args.length == 3) realNegativeTests(document, saved);
            return;
        }
        borderColorSources();
        filterAndPrintSettings();
        try (XSSFWorkbook book = new XSSFWorkbook()) {
            XSSFSheet sheet = book.createSheet("Data"); book.createSheet("Other");
            XSSFRow row = sheet.createRow(0);
            row.createCell(0).setCellValue(12.5); row.createCell(1).setCellValue("12.5");
            row.createCell(2).setCellValue(true); row.createCell(3).setCellFormula("A1*2");
            book.getCreationHelper().createFormulaEvaluator().evaluateFormulaCell(row.getCell(3));
            XSSFCellStyle style = book.createCellStyle(); XSSFFont font = book.createFont();
            font.setBold(true); font.setItalic(true); font.setFontName("Arial"); font.setFontHeightInPoints((short) 14);
            font.setColor(new XSSFColor(new byte[]{0x12, 0x34, 0x56}, null)); style.setFont(font);
            style.setFillForegroundColor(new XSSFColor(new byte[]{0x65, 0x43, 0x21}, null));
            style.setFillPattern(FillPatternType.SOLID_FOREGROUND); style.setAlignment(HorizontalAlignment.CENTER);
            style.setDataFormat(book.createDataFormat().getFormat("0.00")); row.getCell(0).setCellStyle(style);
            style.setWrapText(true); style.setVerticalAlignment(VerticalAlignment.CENTER);
            style.setBorderTop(BorderStyle.MEDIUM_DASH_DOT);
            style.setTopBorderColor(new XSSFColor(new byte[]{0x12, 0x34, 0x56}, null));
            row.setHeightInPoints(30); row.setZeroHeight(true); sheet.setColumnWidth(0, 20 * 256); sheet.setColumnHidden(0, true);
            JSONObject state = fixtureObservation("{sheets:[{name:'Data',id:'runtime-1'},{name:'Other',id:'runtime-2'}],"
                    + "sheet:{name:'Data',id:'runtime-1'},range:'A1:E1',totalCells:5,truncated:false,cells:["
                    + "{address:'A1',value:12.5,formula:null,format:{bold:true,italic:true,font:'Arial',size:14,color:'#123456',fill:'#654321',fillType:'solid',numberFormat:'0.00',alignment:'center'}},"
                    + "{address:'B1',value:'12.5',formula:null,format:{}},"
                    + "{address:'C1',value:true,formula:null,format:{}},"
                    + "{address:'D1',value:25,formula:'=A1*2',format:{}},"
                    + "{address:'E1',value:'',formula:null,format:{}}]}");
            byte[] bytes = bytes(book);
            JSONObject firstFormat = state.getJSONArray("cells").getJSONObject(0).getJSONObject("format");
            firstFormat.put("wrapText", true); firstFormat.put("verticalAlignment", "center");
            style.setRotation((short)45); style.setShrinkToFit(true);
            style.getCoreXf().getAlignment().setReadingOrder(2); bytes = bytes(book);
            firstFormat.put("textRotation",45); firstFormat.put("shrinkToFit",true); firstFormat.put("readingOrder",2);
            style.setIndention((short) 1);
            font.setUnderline(org.apache.poi.ss.usermodel.Font.U_DOUBLE);
            font.setStrikeout(true);
            font.setTypeOffset(org.apache.poi.ss.usermodel.Font.SS_SUPER);
            firstFormat.put("indent", 1); firstFormat.put("underline", "double");
            firstFormat.put("strike", true); firstFormat.put("vertical", "superscript");
            row.getCTRow().setOutlineLevel((short) 1); row.getCTRow().setCollapsed(true);
            org.apache.poi.xssf.usermodel.XSSFName name = book.createName();
            name.setNameName("ReportCost"); name.setRefersToFormula("Data!$A$1");
            state.put("definedNames", JSON.parseArray("[{name:'ReportCost',scope:null,reference:'Data!$A$1'}]"));
            bytes = bytes(book);

            firstFormat.put("borders", JSON.parseObject("{top:{style:'mediumDashDot',color:'#123456'},left:{style:'none',color:null},right:{style:'none',color:null},bottom:{style:'none',color:null}}"));
            state.put("rows", JSON.parseArray("[{row:1,height:30,customHeight:true,hidden:true,outlineLevel:1,collapsed:true}]"));
            status(state, bytes, "VERIFIED", "Matching typed contents, formula cache, explicit format and blank cell");
            JSONObject wrong = copyObservation(state);
            wrong.getJSONArray("rows").getJSONObject(0).put("collapsed", false);
            status(wrong, bytes, "MISMATCH", "Changed collapse marker");
            wrong = copyObservation(state);
            wrong.getJSONArray("definedNames").getJSONObject(0).put("scope", "Data");
            status(wrong, bytes, "MISMATCH", "Changed name scope");
            wrong = copyObservation(state);
            wrong.getJSONArray("cells").getJSONObject(0).getJSONObject("format").put("underline", "single");
            status(wrong, bytes, "MISMATCH", "Lost double underline");
            for (String key : new String[]{"textRotation","shrinkToFit","readingOrder"}) {
                Object prior=firstFormat.get(key);firstFormat.put(key,key.equals("shrinkToFit")?false:0);
                status(state,bytes,"MISMATCH","Changed "+key);firstFormat.put(key,prior);
            }
            firstFormat.put("wrapText", false); status(state, bytes, "MISMATCH", "Wrong wrap text"); firstFormat.put("wrapText", true);
            firstFormat.put("verticalAlignment", "bottom"); status(state, bytes, "MISMATCH", "Wrong vertical alignment"); firstFormat.put("verticalAlignment", "center");
            firstFormat.getJSONObject("borders").getJSONObject("top").put("style", "thin");
            status(state, bytes, "MISMATCH", "Wrong border style"); firstFormat.getJSONObject("borders").getJSONObject("top").put("style", "mediumDashDot");
            firstFormat.getJSONObject("borders").getJSONObject("top").put("color", "#654321");
            status(state, bytes, "MISMATCH", "Wrong border color"); firstFormat.getJSONObject("borders").getJSONObject("top").put("color", "#123456");
            state.getJSONArray("rows").getJSONObject(0).put("height", 31);
            status(state, bytes, "MISMATCH", "Wrong row height"); state.getJSONArray("rows").getJSONObject(0).put("height", 30);
            state.put("columns", JSON.parseArray("[{column:1,customWidth:true,bestFit:false,hidden:true}]"));
            state.put("range", "A1"); state.put("totalCells", 1);
            JSONObject dimensionState = copyObservation(state);
            while (dimensionState.getJSONArray("cells").size() > 1) dimensionState.getJSONArray("cells").remove(1);
            status(dimensionState, bytes, "VERIFIED", "Column hidden and width flags");
            dimensionState.getJSONArray("columns").getJSONObject(0).put("hidden", false);
            status(dimensionState, bytes, "MISMATCH", "Wrong hidden column");
            dimensionState.getJSONArray("columns").getJSONObject(0).put("hidden", true);
            dimensionState.getJSONArray("columns").getJSONObject(0).put("width", 19.29);
            status(dimensionState, bytes, "INCOMPLETE", "UI column width is not raw OOXML width");
            JSONObject column = dimensionState.getJSONArray("columns").getJSONObject(0);
            column.put("nativeWidth", 20);
            status(dimensionState, bytes, "VERIFIED", "Native width compares raw OOXML despite a different UI width");
            column.put("nativeWidth", 20 + 1.0 / 256);
            status(dimensionState, bytes, "MISMATCH", "One native column width quantum must fail");
            column.put("nativeWidth", 20.000000000001);
            status(dimensionState, bytes, "MISMATCH", "Native width is not compared using UI tolerance");
            column.put("nativeWidth", "NaN");
            status(dimensionState, bytes, "MISMATCH", "Nonfinite native width cannot pass");
            column.put("nativeWidth", null);
            status(dimensionState, bytes, "MISMATCH", "Null native width cannot match explicit width");
            column.put("nativeWidth", 20); column.put("hidden", false);
            sheet.setColumnHidden(0, false);
            status(dimensionState, bytes(book), "VERIFIED", "Unhide preserves raw width");
            sheet.setColumnHidden(0, true); column.put("hidden", true);
            JSONObject defaultColumn = copyObservation(dimensionState);
            defaultColumn.put("range", "E1");
            defaultColumn.getJSONArray("cells").clear(); defaultColumn.getJSONArray("cells").add(JSON.parseObject("{address:'E1',value:'',formula:null,format:{},hyperlink:null}"));
            defaultColumn.getJSONArray("columns").clear();
            defaultColumn.getJSONArray("columns").add(JSON.parseObject("{column:5,width:8.43,nativeWidth:null,customWidth:false,bestFit:false,hidden:false}"));
            status(defaultColumn, bytes, "VERIFIED", "Unspecified native width compares absence without a UI guess");
            defaultColumn.getJSONArray("columns").getJSONObject(0).put("nativeWidth", 8.43);
            status(defaultColumn, bytes, "MISMATCH", "Explicit native width cannot match absence");
            JSONObject nativeRows = copyObservation(dimensionState); nativeRows.remove("columns");
            nativeRows.put("sheetFormat", JSON.parseObject("{nativeDefaultRowHeight:null,defaultRowCustomHeight:false}"));
            nativeRows.getJSONArray("rows").getJSONObject(0).put("nativeHeight", 30);
            status(nativeRows, bytes, "VERIFIED", "Native manual row height and export default");
            nativeRows.getJSONArray("rows").getJSONObject(0).put("nativeHeight", 30.001);
            status(nativeRows, bytes, "MISMATCH", "Native height comparison is exact");
            nativeRows.getJSONArray("rows").getJSONObject(0).put("nativeHeight", 30);
            nativeRows.getJSONObject("sheetFormat").put("nativeDefaultRowHeight", 16);
            status(nativeRows, bytes, "MISMATCH", "Changed sheet default must fail");
            nativeRows.getJSONObject("sheetFormat").put("nativeDefaultRowHeight", null);
            nativeRows.getJSONObject("sheetFormat").put("layoutDefaultRowHeight", 14.25);
            JSONObject automatic = OfficeVerificationProcess.verify("xlsx", nativeRows, bytes);
            require("VERIFIED".equals(automatic.getString("status"))
                    && !automatic.getBooleanValue("sourceDefaultRowHeightObserved")
                    && automatic.getDoubleValue("savedDefaultRowHeight") == 15
                    && automatic.getString("defaultRowHeightScope").contains("SOURCE_DEFAULT_NOT_OBSERVED"),
                    "Layout default differs from saved 15pt and does not claim source-default verification");
            sheet.getCTWorksheet().getSheetFormatPr().setDefaultRowHeight(18.125);
            status(nativeRows, bytes(book), "VERIFIED", "Automatic source default is not inferred from layout or hardcoded as 15");
            sheet.getCTWorksheet().getSheetFormatPr().setCustomHeight(true);
            status(nativeRows, bytes(book), "MISMATCH", "Unexpected saved custom default must fail");
            nativeRows.getJSONObject("sheetFormat").put("defaultRowCustomHeight", true);
            status(nativeRows, bytes(book), "INCOMPLETE", "Missing observed custom height cannot pass");
            nativeRows.getJSONObject("sheetFormat").put("nativeDefaultRowHeight", 18.125);
            status(nativeRows, bytes(book), "VERIFIED", "Explicit custom default matches exact saved double");
            nativeRows.getJSONObject("sheetFormat").put("nativeDefaultRowHeight", 18.125000000001);
            status(nativeRows, bytes(book), "MISMATCH", "Custom default comparison never uses POI float rounding or tolerance");
            nativeRows.getJSONObject("sheetFormat").put("nativeDefaultRowHeight", "NaN");
            status(nativeRows, bytes(book), "MISMATCH", "Nonfinite custom default cannot pass");
            nativeRows.getJSONObject("sheetFormat").put("nativeDefaultRowHeight", null);
            nativeRows.getJSONObject("sheetFormat").put("defaultRowCustomHeight", false);
            sheet.getCTWorksheet().getSheetFormatPr().setDefaultRowHeight(15);
            sheet.getCTWorksheet().getSheetFormatPr().unsetCustomHeight();
            row.getCTRow().unsetHt(); row.getCTRow().unsetCustomHeight();
            JSONObject nativeRow = nativeRows.getJSONArray("rows").getJSONObject(0);
            nativeRow.put("nativeHeight", null); nativeRow.put("customHeight", false); nativeRow.put("height", 14.25);
            status(nativeRows, bytes(book), "VERIFIED", "Automatic layout height differs from persisted sheet default");
            nativeRow.put("nativeHeight", 14.25);
            status(nativeRows, bytes(book), "MISMATCH", "Materialized native height must be in saved bytes");
            nativeRow.put("autoHeight", true);
            status(nativeRows, bytes(book), "VERIFIED", "Automatic layout cache can be omitted by the saver");
            row.setHeightInPoints(14.25f); row.getCTRow().unsetCustomHeight();
            status(nativeRows, bytes(book), "VERIFIED", "Explicit matching automatic cached height");
            row.setHeightInPoints(14.5f); row.getCTRow().unsetCustomHeight();
            status(nativeRows, bytes(book), "MISMATCH", "Auto-height does not excuse a different saved height");
            row.getCTRow().setHt(15);
            status(nativeRows, bytes(book), "VERIFIED", "The exported default can replace the browser's automatic layout height");
            row.getCTRow().setCustomHeight(true);
            status(nativeRows, bytes(book), "MISMATCH", "Manually setting the default height still changes the row");
            row.setHeightInPoints(30);
            state.remove("columns"); state.put("range", "A1:E1"); state.put("totalCells", 5);
            JSONObject result = OfficeVerificationProcess.verify("xlsx", state, bytes);
            require(!result.getBooleanValue("workbookContentVerified") && result.getString("scope").contains("OBSERVED_RANGE"), "No full workbook claim");
            JSONObject a = state.getJSONArray("cells").getJSONObject(0);
            a.put("value", "12.5"); status(state, bytes, "MISMATCH", "Numeric string is not a number"); a.put("value", 12.5);
            a.put("value", 12.500000000001); status(state, bytes, "MISMATCH", "Small numeric changes cannot disappear in a tolerance"); a.put("value", 12.5);
            state.getJSONArray("cells").getJSONObject(2).put("value", 1);
            status(state, bytes, "MISMATCH", "Boolean is not numeric one"); state.getJSONArray("cells").getJSONObject(2).put("value", true);
            JSONObject formula = state.getJSONArray("cells").getJSONObject(3);
            formula.put("formula", "=A1+12.5"); status(state, bytes, "MISMATCH", "Formula expression independent of equal result"); formula.put("formula", "=A1*2");
            formula.put("value", 26); status(state, bytes, "MISMATCH", "Stale formula cached result"); formula.put("value", 25);
            for (String key : new String[]{"bold", "italic", "font", "size", "color", "fill", "numberFormat", "alignment"}) {
                JSONObject format = a.getJSONObject("format"); Object old = format.get(key);
                format.put(key, old instanceof Boolean ? false : old instanceof Number ? 18 : "different");
                status(state, bytes, "MISMATCH", "Stale " + key); format.put(key, old);
            }
            a.put("address", "B1"); status(state, bytes, "MISMATCH", "Duplicate address"); a.put("address", "A1");
            state.getJSONArray("sheets").getJSONObject(1).put("name", "Renamed");
            status(state, bytes, "MISMATCH", "Inventory mismatch outside selected sheet"); state.getJSONArray("sheets").getJSONObject(1).put("name", "Other");
            state.put("truncated", true); status(state, bytes, "INCOMPLETE", "Truncated observation"); state.put("truncated", false);
            a.getJSONObject("format").put("unknownProperty", true); status(state, bytes, "INCOMPLETE", "Unknown nonnull format must not pass"); a.getJSONObject("format").remove("unknownProperty");
            state.put("rows", new com.alibaba.fastjson.JSONArray());
            status(state, bytes, "INCOMPLETE", "Unimplemented observed dimensions cannot silently pass"); state.remove("rows");
            row.getCell(4, org.apache.poi.ss.usermodel.Row.MissingCellPolicy.CREATE_NULL_AS_BLANK).setCellErrorValue(FormulaError.DIV0.getCode());
            state.getJSONArray("cells").getJSONObject(4).put("value", "#DIV/0!");
            status(state, bytes(book), "INCOMPLETE", "Error cells are not proven to be typed strings");
            JSONObject errorCell = state.getJSONArray("cells").getJSONObject(4);
            errorCell.put("valueType", "error");
            status(state, bytes(book), "VERIFIED", "Explicit error type and value match");
            errorCell.put("valueType", "string");
            status(state, bytes(book), "MISMATCH", "Error cannot verify as the same displayed string");
            errorCell.remove("valueType");
            state.getJSONArray("cells").remove(4); status(state, bytes, "INCOMPLETE", "Unobserved blank cell");
            state.put("totalCells", 6); status(state, bytes, "MISMATCH", "Inconsistent range metadata");
            require(state.getJSONArray("cells").size() == 4, "Verifier does not mutate observation");
        }
        fontColors();
        textWhitespace();
        richTextFormats();
        absentRowHeight();
        financeFormats();
        formulaCase();
        missingFormulaCache();
        alignmentDefaults();
        storedAndAbsentCellStyles();
        fractionalFontSize();
        fillPresence();
        sheetProperties();
        protection();
        hyperlinks();
        dataValidations();
        nativeTable();
        System.out.println("TestSpreadsheetSnapshotVerifier: " + checks + " checks passed");
    }

    private static void nativeTable() throws Exception {
        try (XSSFWorkbook book = new XSSFWorkbook()) {
            XSSFSheet sheet = book.createSheet("Data");
            sheet.createRow(0).createCell(0).setCellValue("Quantity");
            sheet.createRow(1).createCell(0).setCellValue(2);
            org.apache.poi.xssf.usermodel.XSSFTable table = sheet.createTable(new org.apache.poi.ss.util.AreaReference("A1:A2", org.apache.poi.ss.SpreadsheetVersion.EXCEL2007));
            table.setDisplayName("Orders");
            table.setName("Orders");
            table.setStyleName("TableStyleMedium2");
            table.getCTTable().getTableStyleInfo().setShowRowStripes(true);
            JSONObject read = JSON.parseObject("{sheets:[{name:'Data',index:0,hidden:false,tabColor:null,tabColorSource:null}],sheet:{name:'Data'},range:'A1',dataValidations:[],cells:[{address:'A1',value:'Quantity',type:'string',format:{numberFormat:'General'},hyperlink:null}],structure:{tables:[{name:'Orders',range:'A1:A2',style:'TableStyleMedium2',bandedRows:true}]}}");
            status(read, bytes(book), "VERIFIED", "A native table with the observed style survives saving");
            table.getCTTable().getTableStyleInfo().setShowRowStripes(false);
            status(read, bytes(book), "MISMATCH", "Losing only the table's banding is still a saved snapshot mismatch");
            table.getCTTable().getTableStyleInfo().setShowRowStripes(true);
            org.openxmlformats.schemas.spreadsheetml.x2006.main.CTTableColumn column = table.getCTTable().getTableColumns().getTableColumnArray(0);
            column.setName("Quantity");
            XmlCursor cursor = column.newCursor();
            cursor.toEndToken();
            cursor.beginElement("calculatedColumnFormula", "http://schemas.openxmlformats.org/spreadsheetml/2006/main");
            cursor.insertChars("1+1");
            cursor.dispose();
            read.getJSONObject("structure").getJSONArray("tables").getJSONObject(0).put("columns",
                    JSON.parseArray("[{name:'Quantity',totalLabel:null,totalFunction:'none',totalFormula:null,calculatedFormula:'1+1'}]"));
            status(read, bytes(book), "VERIFIED", "A native calculated column definition survives saving");
            column.unsetCalculatedColumnFormula();
            status(read, bytes(book), "MISMATCH", "Losing a calculated column definition fails even when the cells match");
        }
    }

    private static void protection() throws Exception {
        try (XSSFWorkbook book = new XSSFWorkbook()) {
            XSSFSheet sheet = book.createSheet("Checklist");
            XSSFCell cell = sheet.createRow(0).createCell(0);
            XSSFCellStyle style = book.createCellStyle(); style.setLocked(false); cell.setCellStyle(style);
            org.openxmlformats.schemas.spreadsheetml.x2006.main.CTSheetProtection settings = sheet.getCTWorksheet().addNewSheetProtection();
            settings.setSheet(true); settings.setAutoFilter(false);
            book.lockStructure();
            JSONObject state = fixtureObservation("{sheets:[{name:'Checklist'}],sheet:{name:'Checklist'},range:'A1',"
                    + "cells:[{address:'A1',value:'',format:{locked:false}}],"
                    + "protection:{enabled:true,hasPassword:false,allow:{autoFilter:true,formatRows:false}},workbookProtection:{enabled:true}}");
            status(state, bytes(book), "VERIFIED", "Protected workbook with editable status cell and filter access");
            settings.setAutoFilter(true);
            status(state, bytes(book), "MISMATCH", "Dropping filter permission is caught");
            settings.setAutoFilter(false); style.setLocked(true);
            status(state, bytes(book), "MISMATCH", "Relocking an editable status cell is caught");
            style.setLocked(false); book.unLockStructure();
            status(state, bytes(book), "MISMATCH", "Dropping structure protection is caught");
        }
    }

    private static void sheetProperties() throws Exception {
        try (XSSFWorkbook book = new XSSFWorkbook()) {
            book.createSheet("Expenses").createRow(0).createCell(0).setCellValue("November");
            XSSFSheet policy = book.createSheet("Policy"), archive = book.createSheet("Archive");
            book.setSheetVisibility(1, SheetVisibility.HIDDEN);
            book.setSheetVisibility(2, SheetVisibility.VERY_HIDDEN);
            policy.setTabColor(new XSSFColor(new byte[]{0, 0x22, 0x55, (byte) 0x88}, null));
            XSSFColor theme = new XSSFColor((IndexedColorMap) null);
            theme.setTheme(4);
            theme.setTint(-0.5);
            archive.setTabColor(theme);
            addTestTheme(book);
            JSONObject state = fixtureObservation("{sheets:[{name:'Expenses',id:'editor-23'},"
                    + "{name:'Policy',id:'editor-6',hidden:true,tabColor:'#225588'},"
                    + "{name:'Archive',id:'editor-14',hidden:'veryHidden',tabColor:'#19334C',tabColorSource:{theme:4,tint:-0.5,base:'#336699'}}],"
                    + "sheet:{name:'Expenses'},range:'A1',cells:[{address:'A1',value:'November',format:{}}]}");
            byte[] original = bytes(book);
            status(state, original, "VERIFIED", "Visible/hidden inventory includes non-selected sheets and their color sources");
            book.setSheetVisibility(2, SheetVisibility.HIDDEN);
            status(state, bytes(book), "MISMATCH", "Flattening veryHidden to ordinary hidden is caught");
            book.setSheetVisibility(2, SheetVisibility.VERY_HIDDEN);
            book.setSheetVisibility(1, SheetVisibility.VISIBLE);
            status(state, bytes(book), "MISMATCH", "Unintended unhide of the helper sheet is caught");
            book.setSheetVisibility(1, SheetVisibility.HIDDEN);
            policy.setTabColor(new XSSFColor(new byte[]{0x22, 0x55, (byte) 0x89}, null));
            status(state, bytes(book), "MISMATCH", "A one-channel tab color change is caught");
            policy.getCTWorksheet().getSheetPr().unsetTabColor();
            status(state, bytes(book), "MISMATCH", "Dropping a tab color is caught");
            policy.setTabColor(new XSSFColor(new byte[]{0, 0x22, 0x55, (byte) 0x88}, null));
            archive.getCTWorksheet().getSheetPr().getTabColor().setTint(-0.4);
            status(state, bytes(book), "MISMATCH", "Theme tint drift is caught");
            archive.setTabColor(new XSSFColor(new byte[]{0x19, 0x33, 0x4C}, null));
            status(state, bytes(book), "MISMATCH", "Flattening a theme tab color to similar RGB is caught");
            archive.setTabColor(theme);
            book.setSheetOrder("Archive", 0);
            status(state, bytes(book), "MISMATCH", "A workbook with reordered sheets must fail");

            JSONObject entry = state.getJSONArray("sheets").getJSONObject(1);
            entry.put("index", 2);
            status(state, original, "MISMATCH", "Incorrect explicit index fails even when the inventory array has the right order");
            entry.put("index", 1);
            entry.remove("hidden");
            status(state, original, "INCOMPLETE", "A missing visibility observation is not proof of visibility");
            entry.put("hidden", true);
            entry.remove("tabColorSource");
            status(state, original, "INCOMPLETE", "A missing tab color source is not proof of an explicit color");
        }
    }

    private static void hyperlinks() throws Exception {
        try (XSSFWorkbook book = new XSSFWorkbook()) {
            XSSFSheet page = book.createSheet("Expenses");
            book.createSheet("Team's Policy");
            XSSFRow row = page.createRow(0);
            XSSFCell receipt = row.createCell(0), policy = row.createCell(1), removed = row.createCell(2);
            receipt.setCellValue("Open receipt"); policy.setCellValue("Expense limit"); removed.setCellValue("Previous receipt");
            XSSFCreationHelper helper = book.getCreationHelper();
            XSSFHyperlink url = helper.createHyperlink(HyperlinkType.URL), location = helper.createHyperlink(HyperlinkType.DOCUMENT);
            url.setAddress("https://example.com/receipts/26?view=full#items");
            url.setTooltip("Signed receipt"); url.setLabel("Old OOXML label"); receipt.setHyperlink(url);
            location.setAddress("'Team''s Policy'!$B$2:$C$2"); location.setTooltip(""); policy.setHyperlink(location);
            JSONObject state = fixtureObservation("{sheets:[{name:'Expenses'},{name:\"Team's Policy\"}],sheet:{name:'Expenses'},range:'A1:C1',cells:["
                    + "{address:'A1',value:'Open receipt',format:{},hyperlink:{url:'https://example.com/receipts/26?view=full#items',location:null,tooltip:'Signed receipt',displayText:'Open receipt'}},"
                    + "{address:'B1',value:'Expense limit',format:{},hyperlink:{url:null,location:\"'Team''s Policy'!B2:C2\",tooltip:null,displayText:'Expense limit'}},"
                    + "{address:'C1',value:'Previous receipt',format:{},hyperlink:null}]}");
            byte[] original = bytes(book);
            status(state, original, "VERIFIED", "Link relationships and internal locations verify against the saved cell label");
            url.setAddress("https://example.com/receipts/27?view=full#items");
            status(state, bytes(book), "MISMATCH", "A changed external link is caught");
            url.setAddress("https://example.com/receipts/26?view=full#items");
            location.setAddress("'Team''s Policy'!$B$3:$C$3");
            status(state, bytes(book), "MISMATCH", "A moved internal link target is caught");
            location.setAddress("'Team''s Policy'!$B$2:$C$2");
            url.getCTHyperlink().unsetTooltip();
            status(state, bytes(book), "MISMATCH", "A dropped tooltip is caught");
            url.setTooltip("Signed receipt");
            receipt.removeHyperlink();
            status(state, bytes(book), "MISMATCH", "Retaining the label cannot hide link loss");
            receipt.setHyperlink(url);
            XSSFHyperlink unexpected = helper.createHyperlink(HyperlinkType.URL);
            unexpected.setAddress("https://example.com/previous"); removed.setHyperlink(unexpected);
            status(state, bytes(book), "MISMATCH", "An allegedly removed link is caught even with its original label");
            removed.removeHyperlink();
            url.setCellReference("A1:A2");
            status(state, bytes(book), "MISMATCH", "An incorrectly widened link is caught");
            JSONObject first = state.getJSONArray("cells").getJSONObject(0), link = first.getJSONObject("hyperlink");
            link.put("range", "A1:A2");
            status(state, bytes(book), "VERIFIED", "A link range uses its full source bounds even in a single-row read");
            url.setCellReference("A1"); link.remove("range");
            receipt.setCellValue("Open invoice"); first.put("value", "Open invoice");
            status(state, bytes(book), "MISMATCH", "A stale link label fails independently of the cell value observation");
            receipt.setCellValue(12.5); first.put("value", 12.5); link.put("displayText", "12.50");
            XSSFCellStyle money = book.createCellStyle(); money.setDataFormat(helper.createDataFormat().getFormat("0.00"));
            receipt.setCellStyle(money);
            status(state, bytes(book), "INCOMPLETE", "Editor-rendered numeric labels remain unverified");
            first.put("value", "Open receipt"); first.remove("hyperlink");
            status(state, original, "INCOMPLETE", "A missing link observation is different from observing no link");
        }
    }

    private static void dataValidations() throws Exception {
        try (XSSFWorkbook book = new XSSFWorkbook()) {
            XSSFSheet page = book.createSheet("Expenses");
            book.createSheet("Cost Categories");
            CTDataValidations table = page.getCTWorksheet().addNewDataValidations();
            CTDataValidation inline = table.addNewDataValidation(), whole = table.addNewDataValidation(), outside = table.addNewDataValidation();
            inline.setSqref(Arrays.asList("B2:B7", "B10:B11"));
            inline.setType(STDataValidationType.LIST); inline.setFormula1("\"Pending,Approved,Returned\"");
            inline.setAllowBlank(true); inline.setShowInputMessage(true); inline.setPromptTitle("Expense status");
            inline.setPrompt("Use the current policy."); inline.setShowErrorMessage(true);
            inline.setErrorStyle(STDataValidationErrorStyle.WARNING); inline.setErrorTitle("Check status"); inline.setError("Unknown status.");
            whole.setSqref(Collections.singletonList("C2:C7")); whole.setType(STDataValidationType.WHOLE);
            whole.setFormula1("1"); whole.setFormula2("30.0");
            outside.setSqref(Collections.singletonList("C10:C11")); outside.setType(STDataValidationType.CUSTOM);
            outside.setFormula1("LEN(C10)>0");
            table.setCount(3);
            XmlObject extension = XmlObject.Factory.parse("<extLst xmlns='http://schemas.openxmlformats.org/spreadsheetml/2006/main'>"
                    + "<ext uri='{CCE6A557-97BC-4b89-ADB6-D9C93CAAB3DF}'>"
                    + "<x14:dataValidations xmlns:x14='http://schemas.microsoft.com/office/spreadsheetml/2009/9/main'"
                    + " xmlns:xm='http://schemas.microsoft.com/office/excel/2006/main' count='1'>"
                    + "<x14:dataValidation type='list' showDropDown='1'><x14:formula1><xm:f>'Cost Categories'!$A$2:$A$4</xm:f></x14:formula1>"
                    + "<xm:sqref>D2:D7</xm:sqref></x14:dataValidation></x14:dataValidations></ext></extLst>");
            XmlCursor source = extension.newCursor(), target = page.getCTWorksheet().newCursor();
            try { source.toFirstChild(); target.toEndToken(); source.copyXml(target); }
            finally { source.dispose(); target.dispose(); }

            JSONObject state = fixtureObservation("{sheets:[{name:'Expenses'},{name:'Cost Categories'}],sheet:{name:'Expenses'},"
                    + "range:'B4:D4',cells:[{address:'B4',value:'',format:{}},{address:'C4',value:'',format:{}},{address:'D4',value:'',format:{}}],"
                    + "dataValidations:[{ranges:['B10:B11','B2:B7'],rule:{type:'list',operator:null,formula1:'\"Pending,Approved,Returned\"',formula2:null,"
                    + "allowBlank:true,inCellDropdown:true,inputMessage:{show:true,title:'Expense status',text:'Use the current policy.'},"
                    + "errorAlert:{show:true,style:'warning',title:'Check status',text:'Unknown status.'}}},"
                    + "{ranges:['C2:C7'],rule:{type:'whole',operator:'between',formula1:'1',formula2:'30',allowBlank:false,inCellDropdown:true,"
                    + "inputMessage:{show:false,title:null,text:null},errorAlert:{show:false,style:'stop',title:null,text:null}}},"
                    + "{ranges:['D2:D7'],rule:{type:'list',operator:null,formula1:\"'Cost Categories'!$A$2:$A$4\",formula2:null,"
                    + "allowBlank:false,inCellDropdown:false,inputMessage:{show:false,title:null,text:null},"
                    + "errorAlert:{show:false,style:'stop',title:null,text:null}}}]}");
            byte[] original = bytes(book);
            status(state, original, "VERIFIED", "Inline and x14 cross-sheet rules verify with numeric and OOXML defaults");
            inline.setShowDropDown(true);
            status(state, bytes(book), "MISMATCH", "The OOXML dropdown-suppression flag is compared in the proper direction");
            inline.unsetShowDropDown();
            inline.setPrompt("Use the previous policy.");
            status(state, bytes(book), "MISMATCH", "A changed input message is caught");
            inline.setPrompt("Use the current policy.");
            inline.setErrorStyle(STDataValidationErrorStyle.INFORMATION);
            status(state, bytes(book), "MISMATCH", "A changed error alert style is caught");
            inline.setErrorStyle(STDataValidationErrorStyle.WARNING);
            inline.setFormula1("\"pending,Approved,Returned\"");
            status(state, bytes(book), "MISMATCH", "Changes to the literal dropdown choices are caught");
            inline.setFormula1("\"Pending,Approved,Returned\"");
            inline.setSqref(Collections.singletonList("B2:B7"));
            status(state, bytes(book), "MISMATCH", "Losing an area of the intersecting rule outside the read range is caught");
            inline.setSqref(Arrays.asList("B2:B7", "B10:B11"));
            whole.setOperator(STDataValidationOperator.NOT_BETWEEN);
            status(state, bytes(book), "MISMATCH", "A change to the validation operator is caught");
            whole.unsetOperator(); whole.setFormula2("31");
            status(state, bytes(book), "MISMATCH", "A change to the upper bound is caught");

            JSONArray rules = state.getJSONArray("dataValidations");
            rules.remove(2);
            status(state, original, "MISMATCH", "An unexpected x14 rule is caught even if all standard rules match");
            state.remove("dataValidations");
            status(state, original, "INCOMPLETE", "Missing validation observations cannot prove that rules match");
        }
    }

    private static JSONObject fixtureObservation(String json) {
        JSONObject state = JSON.parseObject(json);
        JSONArray sheets = state.getJSONArray("sheets");
        for (int i = 0; i < sheets.size(); i++) {
            JSONObject entry = sheets.getJSONObject(i);
            entry.putIfAbsent("index", i);
            entry.putIfAbsent("hidden", false);
            entry.putIfAbsent("tabColor", null);
            entry.putIfAbsent("tabColorSource", null);
        }
        for (Object cell : state.getJSONArray("cells")) ((JSONObject) cell).putIfAbsent("hyperlink", null);
        state.putIfAbsent("dataValidations", new JSONArray());
        return state;
    }

    private static JSONObject copyObservation(JSONObject state) {
        return JSON.parseObject(JSON.toJSONString(state, SerializerFeature.WriteMapNullValue));
    }

    private static void borderColorSources() throws Exception {
        try (XSSFWorkbook book = new XSSFWorkbook()) {
            XSSFCell cell = book.createSheet("Data").createRow(0).createCell(0);
            cell.setCellValue("Order");
            XSSFCellStyle style = book.createCellStyle();
            cell.setCellStyle(style);
            style.setBorderTop(BorderStyle.THIN);
            JSONObject state = fixtureObservation("{sheets:[{name:'Data'}],sheet:{name:'Data'},range:'A1',cells:[{address:'A1',value:'Order',format:{borders:{top:{style:'thin',colorKind:'omitted'}}}}]}");
            JSONObject edge = state.getJSONArray("cells").getJSONObject(0).getJSONObject("format").getJSONObject("borders").getJSONObject("top");
            status(state, bytes(book), "VERIFIED", "Absent border color remains absent");
            XSSFColor color = new XSSFColor((IndexedColorMap) null);
            color.setTheme(1);
            style.setTopBorderColor(color);
            status(state, bytes(book), "MISMATCH", "Theme color must not replace absent border color");
            color = new XSSFColor((IndexedColorMap) null);
            color.getCTColor().setAuto(true);
            style.setTopBorderColor(color);
            edge.put("colorKind", "automatic");
            status(state, bytes(book), "VERIFIED", "Explicit automatic border color");
            style.setTopBorderColor(new XSSFColor((IndexedColorMap) null));
            status(state, bytes(book), "MISMATCH", "An empty color record loses the automatic declaration");
            color = new XSSFColor((IndexedColorMap) null);
            color.setIndexed(64);
            style.setTopBorderColor(color);
            status(state, bytes(book), "MISMATCH", "System foreground and automatic declarations are different");
            edge.put("colorKind", "systemForeground");
            status(state, bytes(book), "VERIFIED", "Explicit system foreground border color");
        }
    }
    private static void fillPresence() throws Exception {
        try (XSSFWorkbook book = new XSSFWorkbook()) {
            XSSFCell cell = book.createSheet("Data").createRow(0).createCell(0); cell.setCellValue(12);
            XSSFCellStyle style = book.createCellStyle(); cell.setCellStyle(style);
            JSONObject state = fixtureObservation("{sheets:[{name:'Data'}],sheet:{name:'Data'},range:'A1',totalCells:1,cells:[{address:'A1',value:12,formula:null,format:{fillType:'none',fill:null}}]}");
            JSONObject format = state.getJSONArray("cells").getJSONObject(0).getJSONObject("format");
            status(state,bytes(book),"VERIFIED","Explicit no-fill observation matches no fill");
            style.setFillForegroundColor(new XSSFColor(new byte[]{(byte)255,0,0},null)); style.setFillPattern(FillPatternType.SOLID_FOREGROUND);
            status(state,bytes(book),"MISMATCH","Unexpected saved fill cannot hide behind observed null");
            format.put("fillType","solid"); format.put("fill","#FF0000");
            status(state,bytes(book),"VERIFIED","Solid fill kind and color match");
            style.setFillPattern(FillPatternType.NO_FILL);
            status(state,bytes(book),"MISMATCH","Lost solid fill is a mismatch");
            format.put("fill",null); format.remove("fillType");
            status(state,bytes(book),"INCOMPLETE","Legacy null does not prove absence");
            format.put("fillType","none"); style.setFillPattern(FillPatternType.FINE_DOTS);
            status(state,bytes(book),"MISMATCH","Unexpected pattern fill is a mismatch even without checking its details");
            format.put("fillType","pattern");
            status(state,bytes(book),"INCOMPLETE","Matching pattern category does not verify its details");
            style.setFillPattern(FillPatternType.NO_FILL);
            status(state,bytes(book),"MISMATCH","Removed live pattern fill is detected");
            format.put("fillType","none");
            org.openxmlformats.schemas.spreadsheetml.x2006.main.CTFill gradient = org.openxmlformats.schemas.spreadsheetml.x2006.main.CTFill.Factory.parse("<xml-fragment xmlns:s='http://schemas.openxmlformats.org/spreadsheetml/2006/main'><s:gradientFill/></xml-fragment>");
            int index = book.getStylesSource().putFill(new org.apache.poi.xssf.usermodel.extensions.XSSFCellFill(gradient,book.getStylesSource().getIndexedColors()));
            style.getCoreXf().setFillId(index);
            status(state,bytes(book),"MISMATCH","Unexpected gradient fill is detected");
            format.put("fillType","gradient");
            status(state,bytes(book),"INCOMPLETE","Matching gradient category does not verify its stops");
        }
    }

    private static void fractionalFontSize() throws Exception {
        try (XSSFWorkbook book = new XSSFWorkbook()) {
            XSSFFont font = book.createFont(); font.setFontHeight(11.125);
            XSSFCellStyle style = book.createCellStyle(); style.setFont(font);
            XSSFCell cell = book.createSheet("Data").createRow(0).createCell(0); cell.setCellValue(12); cell.setCellStyle(style);
            JSONObject state = fixtureObservation("{sheets:[{name:'Data'}],sheet:{name:'Data'},range:'A1',totalCells:1,cells:[{address:'A1',value:12,formula:null,format:{size:11.125}}]}");
            status(state,bytes(book),"VERIFIED","Fractional font size retains OOXML precision");
            font.setFontHeight(11.1);
            status(state,bytes(book),"MISMATCH","Size loss below one twentieth of a point remains a mismatch");
            font.getCTFont().setSzArray(new org.openxmlformats.schemas.spreadsheetml.x2006.main.CTFontSize[0]);
            state.getJSONArray("cells").getJSONObject(0).getJSONObject("format").put("size",11);
            status(state,bytes(book),"VERIFIED","Omitted font size uses the existing eleven point default");
        }
    }

    private static void storedAndAbsentCellStyles() throws Exception {
        try (XSSFWorkbook book = new XSSFWorkbook()) {
            XSSFSheet sheet = book.createSheet("Data");
            XSSFCellStyle rowStyle = book.createCellStyle(), columnStyle = book.createCellStyle();
            XSSFFont rowFont = book.createFont(), columnFont = book.createFont();
            rowFont.setBold(true); columnFont.setItalic(true); rowStyle.setFont(rowFont); columnStyle.setFont(columnFont);
            for (int c=0;c<3;c++) sheet.setDefaultColumnStyle(c,columnStyle);
            for (int r=0;r<2;r++) {
                XSSFRow row = sheet.createRow(r); if (r==0) row.setRowStyle(rowStyle);
                XSSFCell implicit = row.createCell(0); implicit.setCellValue(12);
                if (implicit.getCTCell().isSetS()) implicit.getCTCell().unsetS();
                XSSFCell explicit = row.createCell(1); explicit.setCellValue(12); explicit.setCellStyle(book.getCellStyleAt(0));
            }
            JSONObject state = fixtureObservation("{sheets:[{name:'Data'}],sheet:{name:'Data'},range:'A1:C2',totalCells:6,cells:["
                    + "{address:'A1',value:12,formula:null,format:{bold:false,italic:false}},"
                    + "{address:'B1',value:12,formula:null,format:{bold:false,italic:false}},"
                    + "{address:'C1',value:'',formula:null,format:{bold:true,italic:false}},"
                    + "{address:'A2',value:12,formula:null,format:{bold:false,italic:false}},"
                    + "{address:'B2',value:12,formula:null,format:{bold:false,italic:false}},"
                    + "{address:'C2',value:'',formula:null,format:{bold:false,italic:true}}]}");
            status(state,bytes(book),"VERIFIED","Stored cells use explicit/default style while absent cells inherit row then column");
            sheet.getRow(0).getCell(0).setCellStyle(columnStyle);
            status(state,bytes(book),"MISMATCH","Stored cell style change remains visible");
            sheet.getRow(0).getCell(0).getCTCell().unsetS();
            sheet.getRow(0).setRowStyle(columnStyle);
            status(state,bytes(book),"MISMATCH","Absent cell row style change remains visible");
        }
    }

    private static void richTextFormats() throws Exception {
        try(XSSFWorkbook book=new XSSFWorkbook()) {
            XSSFSheet sheet=book.createSheet("Data");XSSFCell cell=sheet.createRow(0).createCell(0);
            XSSFFont base=book.createFont();base.setFontName("Arial");base.setFontHeightInPoints((short)11);
            XSSFCellStyle style=book.createCellStyle();style.setFont(base);cell.setCellStyle(style);
            cell.getCTCell().setT(org.openxmlformats.schemas.spreadsheetml.x2006.main.STCellType.INLINE_STR);
            String xml="<xml-fragment xmlns:s='http://schemas.openxmlformats.org/spreadsheetml/2006/main'>"
                    +"<s:r><s:t>Order</s:t></s:r><s:r><s:rPr><s:b/><s:color rgb='FFFF0000'/></s:rPr><s:t>001</s:t></s:r></xml-fragment>";
            cell.getCTCell().setIs(org.openxmlformats.schemas.spreadsheetml.x2006.main.CTRst.Factory.parse(xml));
            JSONObject state=fixtureObservation("{sheets:[{name:'Data'}],sheet:{name:'Data'},range:'A1',cells:[{address:'A1',value:'Order001',format:{},textRuns:[]}]}");
            JSONObject observed=state.getJSONArray("cells").getJSONObject(0);
            JSONObject format=JSON.parseObject("{bold:false,italic:false,font:'Arial',size:11,color:'#000000',underline:'none',strike:false,vertical:'baseline'}");
            JSONObject first=new JSONObject();first.put("start",0);first.put("end",5);first.put("text","Order");first.put("format",format);
            JSONObject second=JSON.parseObject(first.toJSONString());second.put("start",5);second.put("end",8);second.put("text","001");
            second.getJSONObject("format").put("bold",true);second.getJSONObject("format").put("color","#FF0000");
            observed.getJSONArray("textRuns").add(first);observed.getJSONArray("textRuns").add(second);
            status(state,bytes(book),"VERIFIED","Rich character positions match effective formatting");
            for(String key:new String[]{"bold","italic","font","size","color","underline","strike","vertical"}) {
                JSONObject changed=second.getJSONObject("format");Object old=changed.get(key);
                changed.put(key,old instanceof Boolean?!((Boolean)old):old instanceof Number?12:"different");
                status(state,bytes(book),"MISMATCH","Changed character "+key);changed.put(key,old);
            }
            JSONObject split=JSON.parseObject(second.toJSONString());second.put("text","0");second.put("end",6);split.put("start",6);split.put("text","01");observed.getJSONArray("textRuns").add(split);
            status(state,bytes(book),"VERIFIED","Equivalent run splitting is compared by positions");
            split.put("start",5);status(state,bytes(book),"MISMATCH","Overlapping character observation fails");split.put("start",6);
            JSONObject absent=copyObservation(state);absent.getJSONArray("cells").getJSONObject(0).remove("textRuns");
            status(absent,bytes(book),"INCOMPLETE","Rich formatting cannot pass without observation");
            cell.getCTCell().setIs(org.openxmlformats.schemas.spreadsheetml.x2006.main.CTRst.Factory.parse("<xml-fragment xmlns:s='http://schemas.openxmlformats.org/spreadsheetml/2006/main'><s:t>Order001</s:t></xml-fragment>"));
            status(state,bytes(book),"MISMATCH","Flattened rich text loses real formatting");
        }
    }

    private static void textWhitespace() throws Exception {
        for(boolean preserve:new boolean[]{false,true}) try(XSSFWorkbook book=new XSSFWorkbook()) {
            XSSFSheet sheet=book.createSheet("Data");XSSFCell cell=sheet.createRow(0).createCell(0);
            cell.getCTCell().setT(org.openxmlformats.schemas.spreadsheetml.x2006.main.STCellType.INLINE_STR);
            cell.getCTCell().setIs(org.openxmlformats.schemas.spreadsheetml.x2006.main.CTRst.Factory.parse(
                "<xml-fragment xmlns:s='http://schemas.openxmlformats.org/spreadsheetml/2006/main'><s:t"+(preserve?" xml:space='preserve'":"")+"> 订单-001 </s:t></xml-fragment>"));
            JSONObject state=fixtureObservation("{sheets:[{name:'Data'}],sheet:{name:'Data'},range:'A1',cells:[{address:'A1',format:{}}]}");
            JSONObject observed=state.getJSONArray("cells").getJSONObject(0);
            observed.put("value",preserve?" 订单-001 ":"订单-001");
            status(state,bytes(book),"VERIFIED","Spreadsheet whitespace declaration "+preserve);
            observed.put("value",preserve?"订单-001":"订单-00");
            status(state,bytes(book),"MISMATCH","Lost preserved whitespace or actual digit must fail "+preserve);
        }
        try(XSSFWorkbook book=new XSSFWorkbook()) {
            XSSFCell cell=book.createSheet("Data").createRow(0).createCell(0);cell.setCellValue("订单\t001");
            JSONObject state=fixtureObservation("{sheets:[{name:'Data'}],sheet:{name:'Data'},range:'A1',cells:[{address:'A1',format:{}}]}");
            state.getJSONArray("cells").getJSONObject(0).put("value","订单\t001");status(state,bytes(book),"VERIFIED","Internal tab is significant");
            state.getJSONArray("cells").getJSONObject(0).put("value","订单001");status(state,bytes(book),"MISMATCH","Removed tab fails");
        }
    }

    private static void alignmentDefaults() throws Exception {
        try (XSSFWorkbook book = new XSSFWorkbook()) {
            XSSFSheet sheet=book.createSheet("Data");XSSFCell cell=sheet.createRow(0).createCell(0);cell.setCellValue("Text");
            XSSFCellStyle style=book.createCellStyle();style.setAlignment(HorizontalAlignment.CENTER_SELECTION);cell.setCellStyle(style);
            JSONObject state=fixtureObservation("{sheets:[{name:'Data'}],sheet:{name:'Data'},range:'A1',totalCells:1,cells:[{address:'A1',value:'Text',format:{alignment:'centerContinuous',textRotation:0,shrinkToFit:false,readingOrder:0}}]}");
            status(state,bytes(book),"VERIFIED","Absent rotation is zero; centerContinuous is POI CENTER_SELECTION");
            JSONObject format=state.getJSONArray("cells").getJSONObject(0).getJSONObject("format");
            style.setVerticalAlignment(VerticalAlignment.CENTER);
            style.setWrapText(true);
            format.put("verticalAlignment","center"); format.put("wrapText",true);
            style.getCoreXf().setApplyAlignment(false);
            format.put("alignmentInherited",true);
            status(state,bytes(book),"VERIFIED","The editor observes the stored local alignment even with applyAlignment=false");
            style.getCoreXf().setApplyAlignment(true);
            status(state,bytes(book),"MISMATCH","An override cannot replace an explicit inheritance flag even with identical local alignment");
            style.getCoreXf().setApplyAlignment(false);
            style.getCoreXf().getAlignment().unsetVertical();
            status(state,bytes(book),"MISMATCH","Loss of the stored vertical alignment still fails");
            style.setVerticalAlignment(VerticalAlignment.CENTER);
            state.getJSONArray("cells").getJSONObject(0).getJSONObject("format").put("alignment","center");
            status(state,bytes(book),"MISMATCH","Center and center across selection are distinct");
        }
    }

    private static void missingFormulaCache() throws Exception {
        try (XSSFWorkbook book = new XSSFWorkbook()) {
            XSSFCell cell=book.createSheet("Data").createRow(0).createCell(0);
            cell.setCellFormula("2+3");
            if (cell.getCTCell().isSetV()) cell.getCTCell().unsetV();
            JSONObject state=fixtureObservation("{sheets:[{name:'Data'}],sheet:{name:'Data'},range:'A1',cells:[{address:'A1',value:5,valueType:'number',formula:'=2+3',format:{}}]}");
            status(state,bytes(book),"INCOMPLETE","A missing cache cannot be compared to a live recalculated result");
            cell.getCTCell().getF().setStringValue("1+4");
            status(state,bytes(book),"MISMATCH","Missing cache does not mask a changed expression");
            cell.getCTCell().getF().setStringValue("2+3");
            cell.getCTCell().setV("0");
            status(state,bytes(book),"MISMATCH","An explicitly saved zero is not a missing cache");
            cell.getCTCell().setV("5");
            status(state,bytes(book),"VERIFIED","A present and matching cache verifies");
        }
    }

    private static void formulaCase() throws Exception {
        try (XSSFWorkbook book = new XSSFWorkbook()) {
            XSSFSheet sheet = book.createSheet("Data");
            XSSFCell cell = sheet.createRow(0).createCell(0);
            cell.setCellFormula("SUM(B1:C1)"); cell.setCellValue(0);
            JSONObject state = fixtureObservation("{sheets:[{name:'Data'}],sheet:{name:'Data'},range:'A1',totalCells:1,cells:[{address:'A1',value:0,formula:'=sum(b1:c1)',format:{}}]}");
            status(state, bytes(book), "VERIFIED", "Formula function/reference case is equivalent");
            JSONObject observed = state.getJSONArray("cells").getJSONObject(0);
            for (String wrong : new String[]{"=SUM(B1:C2)","=SUM($B$1:C1)","=SUM(B1:C1)+0"}) {
                observed.put("formula", wrong); status(state, bytes(book), "MISMATCH", "Formula structure remains exact");
            }
            cell.setCellFormula("IF(B1=1,\"Code a\",\"Code A\")"); cell.setCellValue("Code A");
            observed.put("value", "Code A"); observed.put("formula", "=if(b1=1,\"Code a\",\"Code A\")");
            status(state, bytes(book), "VERIFIED", "String literals retain case");
            observed.put("formula", "=if(b1=1,\"Code A\",\"Code A\")");
            status(state, bytes(book), "MISMATCH", "Changed literal fails even with equal cached result");
            cell.setCellFormula("\"a\"\"B\""); cell.setCellValue("a\"B"); observed.put("value", "a\"B");
            observed.put("formula", "=\"a\"\"b\"");
            status(state, bytes(book), "MISMATCH", "Escaped double quote does not terminate literal");
        }
    }

    private static void financeFormats() throws Exception {
        try (XSSFWorkbook book = new XSSFWorkbook()) {
            XSSFSheet sheet = book.createSheet("Finance");
            XSSFCell cell = sheet.createRow(0).createCell(0); cell.setCellValue(46338);
            XSSFCellStyle date = book.createCellStyle(); date.setDataFormat((short)14); cell.setCellStyle(date);
            JSONObject state = fixtureObservation("{date1904:false,sheets:[{name:'Finance'}],sheet:{name:'Finance'},range:'A1',totalCells:1,"
                    + "cells:[{address:'A1',value:46338,valueType:'number',formula:null,mergedRange:null,format:{numberFormat:'yyyy/m/d',numberFormatId:14}}]}");
            status(state, bytes(book), "VERIFIED", "Localized built-in date format is compared by identity");
            JSONObject observed = state.getJSONArray("cells").getJSONObject(0), format = observed.getJSONObject("format");
            format.put("numberFormatId",15);status(state,bytes(book),"MISMATCH","Different built-in format is detected");format.put("numberFormatId",14);
            date.setDataFormat(book.createDataFormat().getFormat("yyyy/m/d"));
            status(state,bytes(book),"MISMATCH","Custom date format cannot impersonate a localized built-in");
            format.remove("numberFormatId");status(state,bytes(book),"VERIFIED","Custom format uses exact format code");
            format.put("numberFormat","yyyy/mm/dd");status(state,bytes(book),"MISMATCH","Changed custom format remains a failure");format.put("numberFormat","yyyy/m/d");
            book.getCTWorkbook().getWorkbookPr().setDate1904(true);
            status(state,bytes(book),"MISMATCH","Same serial with different date system is detected");
            state.put("date1904",true);status(state,bytes(book),"VERIFIED","1904 date system matches");
            sheet.addMergedRegion(org.apache.poi.ss.util.CellRangeAddress.valueOf("A1:B1"));
            status(state,bytes(book),"MISMATCH","New merge is detected");
            observed.put("mergedRange","A1:B1");status(state,bytes(book),"VERIFIED","Merge extends outside observed range and still matches");
            observed.put("mergedRange","A1:C1");status(state,bytes(book),"MISMATCH","Changed merge bounds are detected");
            sheet.removeMergedRegion(0);status(state,bytes(book),"MISMATCH","Removed merge is detected");
            observed.put("mergedRange",null);
            state.put("pageSetup",JSON.parseObject("{paperSizeSpecified:false,paperWidthMm:210,paperHeightMm:297,orientation:'portrait',scale:100}"));
            status(state,bytes(book),"VERIFIED","Unspecified paper is distinct from the editor layout default");
            sheet.getPrintSetup().setPaperSize(PrintSetup.LETTER_PAPERSIZE);
            status(state,bytes(book),"MISMATCH","Unexpected explicit paper setting is detected");
            JSONObject page=state.getJSONObject("pageSetup");page.put("paperSizeSpecified",true);page.put("paperWidthMm",215.9);page.put("paperHeightMm",279.4);
            status(state,bytes(book),"VERIFIED","Letter paper dimensions match");
            page.put("paperWidthMm",210);status(state,bytes(book),"MISMATCH","Changed paper width is detected");page.put("paperWidthMm",215.9);
            sheet.getPrintSetup().setLandscape(true);status(state,bytes(book),"MISMATCH","Changed print orientation is detected");
            page.put("orientation","landscape");page.put("scale",90);status(state,bytes(book),"MISMATCH","Changed print scale is detected");
        }
    }

    private static void filterAndPrintSettings() throws Exception {
        try (XSSFWorkbook book = new XSSFWorkbook()) {
            XSSFSheet sheet = book.createSheet("Data");
            sheet.createRow(0).createCell(0).setCellValue("Region");
            sheet.createRow(1).setZeroHeight(true);
            sheet.setAutoFilter(org.apache.poi.ss.util.CellRangeAddress.valueOf("A1:A2"));
            org.w3c.dom.Node autoFilter = sheet.getCTWorksheet().getAutoFilter().getDomNode();
            org.w3c.dom.Document xml = autoFilter.getOwnerDocument();
            org.w3c.dom.Element column = xml.createElementNS(autoFilter.getNamespaceURI(), "filterColumn");
            column.setAttribute("colId", "0"); autoFilter.appendChild(column);
            org.w3c.dom.Element filters = xml.createElementNS(autoFilter.getNamespaceURI(), "filters");
            column.appendChild(filters);
            org.w3c.dom.Element filter = xml.createElementNS(autoFilter.getNamespaceURI(), "filter");
            filter.setAttribute("val", "East"); filters.appendChild(filter);
            sheet.getOddFooter().setCenter("Page &P of &N");
            JSONObject state = fixtureObservation("{sheets:[{name:'Data'}],sheet:{name:'Data'},range:'A1',"
                    + "cells:[{address:'A1',value:'Region',format:{}}],structure:{filter:{range:'A1:A2',criteria:{A:{values:['East']}},filteredRows:[2]}},"
                    + "pageSetup:{paperSizeSpecified:false,orientation:'portrait',scale:100,fit:null,margins:{},printArea:'',"
                    + "repeatRows:'',repeatColumns:'',header:'',footer:'&CPage &P of &N'}}");
            status(state, bytes(book), "VERIFIED", "Native filter and page fields match the observation");
            filter.setAttribute("val", "West");
            status(state, bytes(book), "MISMATCH", "Changing a filter value is detected even with unchanged hidden rows");
            filter.setAttribute("val", "East");
            sheet.getOddFooter().setCenter("Page &P");
            status(state, bytes(book), "MISMATCH", "Losing the page count field is detected");
        }
    }

    private static void absentRowHeight() throws Exception {
        try (XSSFWorkbook book = new XSSFWorkbook()) {
            XSSFSheet sheet = book.createSheet("Data");
            sheet.getCTWorksheet().getSheetFormatPr().setDefaultRowHeight(15);
            JSONObject state = fixtureObservation("{sheets:[{name:'Data'}],sheet:{name:'Data'},range:'A12',totalCells:1,"
                    + "cells:[{address:'A12',value:'',formula:null,format:{}}],"
                    + "sheetFormat:{layoutDefaultRowHeight:14.25,nativeDefaultRowHeight:null,defaultRowCustomHeight:false},"
                    + "rows:[{row:12,height:14.25,nativeHeight:null,autoHeight:false,customHeight:false,hidden:false}]}");
            byte[] saved = bytes(book);
            status(state, saved, "VERIFIED", "Absent row has no native height, despite the font-derived layout default");
            JSONObject row = state.getJSONArray("rows").getJSONObject(0);
            row.put("nativeHeight", 14.25);
            status(state, saved, "MISMATCH", "Inherited default-row height cannot be reported as a real row's native height");
            row.put("nativeHeight", null);
            sheet.createRow(11).setHeightInPoints(18);
            status(state, bytes(book), "MISMATCH", "Unexpected saved row height must not pass as an absent row");
            row.put("nativeHeight", 18); row.put("height", 18); row.put("customHeight", true);
            status(state, bytes(book), "VERIFIED", "Explicit row height still compares exactly");
            sheet.getRow(11).setHeightInPoints(18.05f);
            status(state, bytes(book), "MISMATCH", "A one-twip manual row-height change remains a mismatch");
        }
    }
    private static void fontColors() throws Exception {
        try (XSSFWorkbook book = new XSSFWorkbook()) {
            XSSFCell cell = book.createSheet("Data").createRow(0).createCell(0);
            cell.setCellValue("Budget");
            XSSFFont font = book.createFont();
            font.setFontName("WenQuanYi Zen Hei");
            XSSFCellStyle style = book.createCellStyle(); style.setFont(font); cell.setCellStyle(style);
            JSONObject state = fixtureObservation("{sheets:[{name:'Data'}],sheet:{name:'Data'},range:'A1',totalCells:1,"
                    + "cells:[{address:'A1',value:'Budget',formula:null,format:{color:'#000000'}}]}");
            JSONObject format = state.getJSONArray("cells").getJSONObject(0).getJSONObject("format");
            require(font.getCTFont().sizeOfColorArray() == 0, "Fixture has an omitted font color, as in the real journey");
            byte[] saved = bytes(book);
            status(state, saved, "VERIFIED", "Omitted font color is default black");
            format.put("color", "#000001");
            status(state, saved, "MISMATCH", "Default black is still compared, including a one-channel change");
            font.setColor(IndexedColors.RED.getIndex()); format.put("color", "#FF0000");
            saved = bytes(book);
            status(state, saved, "VERIFIED", "Indexed font color resolves through the palette");
            format.put("color", "#000000");
            status(state, saved, "MISMATCH", "Indexed red cannot be mistaken for default black");
            font.setColor(IndexedColors.BLACK.getIndex());
            status(state, bytes(book), "VERIFIED", "POI default indexed black");
            font.getCTFont().getColorArray(0).unsetIndexed();
            font.getCTFont().getColorArray(0).setRgb(new byte[]{0, 0x12, 0x34, 0x56});
            format.put("color", "#123456");
            status(state, bytes(book), "VERIFIED", "ARGB font stores RGB independently of the unused alpha byte");

            addTestTheme(book);
            font.getCTFont().removeColor(0);
            format.put("color", "#000000");
            status(state, bytes(book), "VERIFIED", "Omitted color does not inherit a different theme dk1");
            font.setThemeColor((short) 1);
            format.put("color", "#224466"); saved = bytes(book);
            status(state, saved, "VERIFIED", "Theme dk1 resolves system lastClr");
            format.put("color", "#000000");
            status(state, saved, "MISMATCH", "Explicit theme color is not treated as default black");
            font.setThemeColor((short) 4); format.put("color", "#336699");
            saved = bytes(book);
            status(state, saved, "VERIFIED", "Theme accent resolves from saved theme part");
            format.put("color", "#336698");
            status(state, saved, "MISMATCH", "One theme color channel change must fail");
            font.setThemeColor((short) 1); font.getCTFont().getColorArray(0).setTint(-0.5);
            format.put("color", "#112233");
            status(state, bytes(book), "VERIFIED", "Theme tint is applied after resolving the base RGB");
            format.put("colorSource", JSON.parseObject("{theme:1,tint:-0.5,base:'#224466'}"));
            status(state, bytes(book), "VERIFIED", "Theme base and tint agree independently of renderer rounding");
            format.getJSONObject("colorSource").put("tint", -0.4);
            status(state, bytes(book), "MISMATCH", "Changed theme tint is detected");
            format.getJSONObject("colorSource").put("tint", -0.5);
            format.getJSONObject("colorSource").put("base", "#224467");
            status(state, bytes(book), "MISMATCH", "Changed source RGB channel is detected");
            format.remove("colorSource");
            font.getCTFont().getColorArray(0).set(org.openxmlformats.schemas.spreadsheetml.x2006.main.CTColor.Factory.newInstance());
            status(state, bytes(book), "INCOMPLETE", "Explicit unresolved color cannot be silently replaced by black");
            font.getCTFont().getColorArray(0).setAuto(true);
            status(state, bytes(book), "INCOMPLETE", "System automatic color remains explicitly unverified");
        }
        try (XSSFWorkbook book = new XSSFWorkbook()) {
            XSSFFont font = book.createFont(); font.setThemeColor((short) 4);
            XSSFCellStyle style = book.createCellStyle(); style.setFont(font);
            XSSFCell cell = book.createSheet("Data").createRow(0).createCell(0); cell.setCellStyle(style);
            JSONObject state = fixtureObservation("{sheets:[{name:'Data'}],sheet:{name:'Data'},range:'A1',totalCells:1,"
                    + "cells:[{address:'A1',value:'',formula:null,format:{color:'#336699'}}]}");
            status(state, bytes(book), "INCOMPLETE", "Theme reference without a theme part remains unverified");
            state.put("roundEdits", JSON.parseArray("[{operation:{op:'set_cell_value',cell:'A1',value:''},receipt:{}}]"));
            status(state, bytes(book), "VERIFIED", "Untouched cell color does not block a value check");
            state.put("roundEdits", JSON.parseArray("[{operation:{op:'set_cell_format',cell:'A1',color:'#336699'},receipt:{sheetId:'data'}}]"));
            state.getJSONObject("sheet").put("id", "data");
            status(state, bytes(book), "INCOMPLETE", "Changed cell color must resolve");
        }
    }
    private static void addTestTheme(XSSFWorkbook book) throws Exception {
        String theme = "<a:theme xmlns:a='http://schemas.openxmlformats.org/drawingml/2006/main' name='Color test'>"
                + "<a:themeElements><a:clrScheme name='Color test'>"
                + "<a:dk1><a:sysClr val='windowText' lastClr='224466'/></a:dk1>"
                + "<a:lt1><a:srgbClr val='FFFFFF'/></a:lt1>"
                + "<a:dk2><a:srgbClr val='111111'/></a:dk2><a:lt2><a:srgbClr val='EEEEEE'/></a:lt2>"
                + "<a:accent1><a:srgbClr val='336699'/></a:accent1>"
                + "<a:accent2><a:srgbClr val='222222'/></a:accent2><a:accent3><a:srgbClr val='333333'/></a:accent3>"
                + "<a:accent4><a:srgbClr val='444444'/></a:accent4><a:accent5><a:srgbClr val='555555'/></a:accent5>"
                + "<a:accent6><a:srgbClr val='666666'/></a:accent6>"
                + "<a:hlink><a:srgbClr val='0000FF'/></a:hlink><a:folHlink><a:srgbClr val='800080'/></a:folHlink>"
                + "</a:clrScheme><a:fontScheme name='Color test'/><a:fmtScheme name='Color test'/></a:themeElements></a:theme>";
        PackagePart themePart = book.getPackage().createPart(
                PackagingURIHelper.createPartName("/xl/theme/theme1.xml"), XSSFRelation.THEME.getContentType());
        try (java.io.OutputStream out = themePart.getOutputStream()) {
            out.write(theme.getBytes(StandardCharsets.UTF_8));
        }
        book.getPackagePart().addRelationship(themePart.getPartName(), TargetMode.INTERNAL, XSSFRelation.THEME.getRelation());
    }

    private static void realNegativeTests(JSONObject document, byte[] bytes) throws Exception {
        int mutations = 0;
        for (String key : new String[]{"nativeHeight", "hidden", "customHeight"}) {
            JSONObject changed = copyObservation(document);
            JSONObject row = null;
            for (Object entry : changed.getJSONArray("rows")) if (((JSONObject) entry).getBooleanValue("customHeight")) { row = (JSONObject) entry; break; }
            require(row != null, "Real fixture must contain a manual row height");
            row.put(key, "nativeHeight".equals(key) ? row.getDoubleValue(key) + 1 : !row.getBooleanValue(key));
            status(changed, bytes, "MISMATCH", "Real row " + key + " mutation"); mutations++;
        }
        for (String key : new String[]{"nativeWidth", "hidden", "customWidth", "bestFit"}) {
            JSONObject changed = copyObservation(document); JSONObject col = null;
            for (Object entry : changed.getJSONArray("columns")) if (((JSONObject) entry).getBooleanValue("customWidth")) { col = (JSONObject) entry; break; }
            require(col != null, "Real fixture must contain a manual column width");
            col.put(key, "nativeWidth".equals(key) ? col.getDoubleValue(key) + 1.0 / 256 : !col.getBooleanValue(key));
            status(changed, bytes, "MISMATCH", "Real column " + key + " mutation"); mutations++;
        }
        JSONObject changed = copyObservation(document); changed.getJSONObject("sheetFormat").put("nativeDefaultRowHeight", 16);
        status(changed, bytes, "MISMATCH", "Real sheet default height mutation"); mutations++;
        changed = copyObservation(document); JSONObject formula = null;
        for (Object entry : changed.getJSONArray("cells")) if (((JSONObject) entry).get("formula") != null) { formula = (JSONObject) entry; break; }
        require(formula != null, "Real fixture must contain a formula"); formula.put("formula", "=1+1");
        status(changed, bytes, "MISMATCH", "Real formula mutation"); mutations++;
        System.out.println("Real XLSX negative tests: " + mutations + " mutations rejected");
    }
    private static byte[] bytes(XSSFWorkbook book) throws Exception { ByteArrayOutputStream out = new ByteArrayOutputStream(); book.write(out); return out.toByteArray(); }
    private static void status(JSONObject state, byte[] bytes, String expected, String message) throws Exception {
        JSONObject result = OfficeVerificationProcess.verify("xlsx", state, bytes);
        require(expected.equals(result.getString("status")), message + ": " + result);
        require("NOT_PERFORMED".equals(result.getString("visualReview")), "No visual review");
    }
    private static void require(boolean value, String message) { checks++; if (!value) throw new AssertionError(message); }
}
