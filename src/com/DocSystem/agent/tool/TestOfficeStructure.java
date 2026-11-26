package com.DocSystem.agent.tool;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.apache.poi.xslf.usermodel.XMLSlideShow;
import org.apache.poi.xslf.usermodel.XSLFSlide;
import org.apache.poi.xslf.usermodel.XSLFTextBox;
import org.apache.poi.xssf.usermodel.XSSFCell;
import org.apache.poi.xssf.usermodel.XSSFClientAnchor;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFRun;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;

import com.DocSystem.common.OfficeStructure;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

/** Persisted structure and pagination remain read-only, including complex Office documents. */
public class TestOfficeStructure {
    private static int pass;
    private static int fail;

    public static void main(String[] args) throws Exception {
        docx();
        xlsx();
        pptx();
        readOnlyComplexDocuments();
        invalidInputs();
        System.out.println("TestOfficeStructure: " + pass + " passed, " + fail + " failed");
        if (fail > 0) System.exit(1);
    }

    private static void docx() throws Exception {
        byte[] data = word();
        byte[] original = data.clone();
        JSONObject view = OfficeStructure.inspect("DOCX", data);
        JSONArray items = view.getJSONArray("items");
        check("Word inspection does not mutate input", Arrays.equals(original, data));
        check("Word uses body order without numbering table paragraphs as body paragraphs",
                items.getJSONObject(0).getString("kind").equals("paragraph")
                && items.getJSONObject(1).getString("kind").equals("table")
                && find(items, "paragraph", "paragraph", 1).getString("text").equals("Tail stays"));
        JSONObject target = find(items, "table_cell", "table", 0, "row", 1, "col", 1);
        check("Word table coordinates and paragraph list", target.getString("text").contains("Target")
                && target.getJSONArray("paragraphs").size() == 2);
        pagination("docx", data);

    }

    private static void xlsx() throws Exception {
        byte[] data = workbook(false, false);
        JSONObject view = OfficeStructure.inspect("xlsx", data);
        JSONArray items = view.getJSONArray("items");
        JSONObject target = find(items, "cell", "sheet", 1, "row", 4, "col", 3);
        check("Excel includes sheet names and sparse coordinates", "Second".equals(target.getString("sheetName"))
                && "D5".equals(target.getString("address")) && "target".equals(target.getString("value")));
        check("Empty sheets remain visible", "Empty".equals(find(items, "sheet", "sheet", 2).getString("name")));
        pagination("xlsx", data);

    }

    private static void pptx() throws Exception {
        byte[] data = slides(false);
        JSONArray items = OfficeStructure.inspect("pptx", data).getJSONArray("items");
        JSONObject target = find(items, "text_shape", "slide", 0, "shape", 2);
        check("PPT text shape index includes non-text shapes", "Target".equals(target.getString("text"))
                && "XSLFGroupShape".equals(find(items, "shape", "slide", 0, "shape", 1).getString("shapeType")));
        pagination("pptx", data);

    }

    private static void readOnlyComplexDocuments() throws Exception {
        byte[] formula = workbook(true, false);
        byte[] original = formula.clone();
        JSONObject view = OfficeStructure.inspect("xlsx", formula);
        JSONObject cell = find(view.getJSONArray("items"), "cell", "sheet", 0, "row", 0, "col", 1);
        check("Excel formula is exposed without evaluation", "A1*2".equals(cell.getString("formula"))
                && "cached".equals(cell.getString("valueSource")) && cell.getDoubleValue("value") == 14);
        check("Formula inspection does not mutate input", Arrays.equals(original, formula));
        JSONObject uncached = find(view.getJSONArray("items"), "cell", "sheet", 0, "row", 0, "col", 3);
        check("Missing formula cache is not invented as zero", "A1*3".equals(uncached.getString("formula"))
                && "unavailable".equals(uncached.getString("valueSource")) && !uncached.containsKey("value"));
        byte[] chart = workbook(false, true);
        view = OfficeStructure.inspect("xlsx", chart);
        check("Excel charts permit structural reads", !view.getJSONArray("items").isEmpty());
        byte[] ppt = slides(true);
        view = OfficeStructure.inspect("pptx", ppt);
        check("PPT chart allows reading text coordinates", "Target".equals(find(view.getJSONArray("items"), "text_shape", "slide", 0, "shape", 2).getString("text")));
        byte[] doc;
        try (XWPFDocument word = new XWPFDocument()) {
            word.createParagraph().createRun().setText("Chart document");
            word.createChart();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            word.write(out);
            doc = out.toByteArray();
        }
        view = OfficeStructure.inspect("docx", doc);
        check("Word chart allows structural reads", !view.getJSONArray("items").isEmpty());
    }

    private static void invalidInputs() throws Exception {
        byte[] word = word();
        expectInvalid("old Office format", () -> OfficeStructure.inspect("doc", word));
        expectInvalid("missing extension", () -> OfficeStructure.inspect(null, word));
        expectInvalid("empty bytes", () -> OfficeStructure.inspect("docx", new byte[0]));
        expectInvalid("malformed bytes", () -> OfficeStructure.inspect("docx", new byte[]{1, 2, 3}));
        expectInvalid("wrong package type", () -> OfficeStructure.inspect("xlsx", word));
        expectInvalid("negative page offset", () -> OfficeStructure.inspect("docx", word, -1, 1));
        expectInvalid("zero page limit", () -> OfficeStructure.inspect("docx", word, 0, 0));
        expectInvalid("oversized page limit", () -> OfficeStructure.inspect("docx", word, 0, OfficeStructure.MAX_LIMIT + 1));
    }

    static byte[] word() throws Exception {
        try (XWPFDocument doc = new XWPFDocument()) {
            XWPFParagraph p = doc.createParagraph();
            XWPFRun run = p.createRun(); run.setBold(true); run.setText("Lead AB");
            run = p.createRun(); run.setItalic(true); run.setText("CD");
            run = p.createRun(); run.setColor("CC0000"); run.setText("EF tail");
            XWPFTable table = doc.createTable(2, 2);
            table.getRow(0).getCell(0).setText("Header A");
            table.getRow(0).getCell(1).setText("Header B");
            table.getRow(1).getCell(0).setText("Keep cell");
            XWPFTableCell cell = table.getRow(1).getCell(1);
            run = cell.getParagraphs().get(0).createRun(); run.setBold(true); run.setText("Target");
            cell.addParagraph().createRun().setText("Second cell paragraph");
            doc.createParagraph().createRun().setText("Tail stays");
            doc.createTable(1, 1).getRow(0).getCell(0).setText("Second table stays");
            doc.createParagraph().createRun().setText("aa aa");
            doc.createParagraph().createRun().setText("aaa");
            run = doc.createParagraph().createRun();
            run.setText("first"); run.addBreak(); run.setText("second"); run.addTab(); run.setText("last");
            ByteArrayOutputStream out = new ByteArrayOutputStream(); doc.write(out); return out.toByteArray();
        }
    }

    static byte[] workbook(boolean formula, boolean chart) throws Exception {
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            XSSFSheet first = wb.createSheet("First");
            first.createRow(0).createCell(0).setCellValue(7);
            first.getRow(0).createCell(2).setCellValue(true);
            if (formula) {
                XSSFCell cell = first.getRow(0).createCell(1); cell.setCellFormula("A1*2"); cell.setCellValue(14);
                first.getRow(0).createCell(3).setCellFormula("A1*3");
            }
            if (chart) first.createDrawingPatriarch().createChart(new XSSFClientAnchor(0, 0, 0, 0, 0, 2, 5, 10));
            XSSFSheet second = wb.createSheet("Second");
            second.createRow(4).createCell(0).setCellValue("keep");
            second.getRow(4).createCell(3).setCellValue("target");
            wb.createSheet("Empty");
            ByteArrayOutputStream out = new ByteArrayOutputStream(); wb.write(out); return out.toByteArray();
        }
    }

    static byte[] slides(boolean chart) throws Exception {
        try (XMLSlideShow ppt = new XMLSlideShow()) {
            XSLFSlide first = ppt.createSlide();
            first.createTextBox().setText("Keep shape");
            first.createGroup();
            XSLFTextBox target = first.createTextBox();
            target.setAnchor(new java.awt.Rectangle(40, 80, 200, 60));
            target.setText("Target").setBold(true);
            if (chart) ppt.createChart(first);
            ppt.createSlide().createTextBox().setText("Other page stays");
            ByteArrayOutputStream out = new ByteArrayOutputStream(); ppt.write(out); return out.toByteArray();
        }
    }

    private static void pagination(String ext, byte[] data) throws Exception {
        JSONArray all = OfficeStructure.inspect(ext, data, 0, OfficeStructure.MAX_LIMIT).getJSONArray("items");
        JSONArray joined = new JSONArray();
        int offset = 0;
        while (true) {
            JSONObject page = OfficeStructure.inspect(ext, data, offset, 2);
            check(ext + " page limit and total at " + offset, page.getJSONArray("items").size() <= 2
                    && page.getIntValue("total") == all.size());
            joined.addAll(page.getJSONArray("items"));
            if (!page.containsKey("nextOffset")) break;
            offset = page.getIntValue("nextOffset");
        }
        check(ext + " pages retain exact coordinates and order", all.equals(joined));
        JSONObject empty = OfficeStructure.inspect(ext, data, all.size() + 2, 2);
        check(ext + " page past end is empty without continuation", empty.getJSONArray("items").isEmpty() && !empty.containsKey("nextOffset"));
    }

    private static JSONObject find(JSONArray items, String kind, Object... coordinates) {
        for (Object raw : items) {
            JSONObject item = (JSONObject) raw;
            if (!kind.equals(item.getString("kind"))) continue;
            boolean match = true;
            for (int i = 0; i < coordinates.length; i += 2) {
                if (!coordinates[i + 1].equals(item.get((String) coordinates[i]))) match = false;
            }
            if (match) return item;
        }
        throw new AssertionError("Missing structure item: " + kind + Arrays.toString(coordinates));
    }

    interface Inspection { void run() throws Exception; }

    private static void expectInvalid(String name, Inspection inspection) throws Exception {
        try { inspection.run(); check(name + " rejected", false); }
        catch (IllegalArgumentException expected) { check(name + " rejected", true); }
    }

    private static void check(String name, boolean condition) { check(name, condition, null); }

    private static void check(String name, boolean condition, String detail) {
        if (condition) { pass++; System.out.println("[PASS] " + name); }
        else { fail++; System.out.println("[FAIL] " + name + (detail == null ? "" : ": " + detail)); }
    }
}
