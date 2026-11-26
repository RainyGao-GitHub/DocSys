package com.DocSystem.common;

import java.io.ByteArrayInputStream;
import java.util.Locale;

import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.xslf.usermodel.XMLSlideShow;
import org.apache.poi.xslf.usermodel.XSLFShape;
import org.apache.poi.xslf.usermodel.XSLFSlide;
import org.apache.poi.xslf.usermodel.XSLFTextShape;
import org.apache.poi.xssf.usermodel.XSSFCell;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.poi.xwpf.usermodel.IBodyElement;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

/**
 * Read-only persisted Office structure; no formula evaluation or file writes.
 * The envelope contains extension/indexBase/offset/limit/total/items and optional nextOffset.
 * Items are paragraph, table, table_cell, sheet, cell, slide, text_shape or shape records.
 * editPrecheckPassed describes the package precheck only; individual editing targets may be rejected.
 */
public class OfficeStructure {
    public static final int DEFAULT_LIMIT = 200;
    public static final int MAX_LIMIT = 500;

    private OfficeStructure() {
    }

    public static JSONObject inspect(String extension, byte[] data) throws Exception {
        return inspect(extension, data, 0, DEFAULT_LIMIT);
    }

    /**
     * Offset counts items, never editing coordinates. Each item retains its zero-based coordinates.
     * DOCX col is the physical cell index, not a visual grid column; nested tables are read-only.
     * PPTX shape is the index in the complete top-level shape list, including non-text shapes.
     * Invalid input throws IllegalArgumentException; malformed OOXML may throw a POI parse exception.
     */
    public static JSONObject inspect(String extension, byte[] data, int offset, int limit) throws Exception {
        if (!OfficeDocWriter.isSupportedExt(extension)) {
            throw new IllegalArgumentException("Structure supports docx/xlsx/pptx only");
        }
        if (data == null || data.length == 0 || !OfficeDocWriter.looksValid(data, extension)) {
            throw new IllegalArgumentException("Empty, encrypted or mismatched Office package");
        }
        if (offset < 0 || limit < 1 || limit > MAX_LIMIT) {
            throw new IllegalArgumentException("offset must be >= 0; limit must be 1.." + MAX_LIMIT);
        }
        String ext = extension.toLowerCase(Locale.ROOT);
        Page page = new Page(offset, limit);
        if ("docx".equals(ext)) {
            try (XWPFDocument doc = new XWPFDocument(new ByteArrayInputStream(data))) {
                int paragraph = 0;
                int table = 0;
                for (IBodyElement element : doc.getBodyElements()) {
                    if (element instanceof XWPFParagraph) {
                        JSONObject item = new JSONObject(true);
                        item.put("kind", "paragraph");
                        item.put("paragraph", paragraph++);
                        item.put("text", ((XWPFParagraph) element).getText());
                        page.add(item);
                    } else if (element instanceof XWPFTable) {
                        XWPFTable t = (XWPFTable) element;
                        JSONObject item = new JSONObject(true);
                        item.put("kind", "table");
                        item.put("table", table);
                        item.put("rows", t.getRows().size());
                        page.add(item);
                        for (int r = 0; r < t.getRows().size(); r++) {
                            XWPFTableRow row = t.getRow(r);
                            for (int c = 0; c < row.getTableCells().size(); c++) {
                                XWPFTableCell cell = row.getCell(c);
                                item = new JSONObject(true);
                                item.put("kind", "table_cell");
                                item.put("table", table);
                                item.put("row", r);
                                item.put("col", c);
                                item.put("text", cell.getText());
                                JSONArray paragraphs = new JSONArray();
                                for (XWPFParagraph p : cell.getParagraphs()) paragraphs.add(p.getText());
                                item.put("paragraphs", paragraphs);
                                item.put("nestedTables", cell.getTables().size());
                                if (!cell.getTables().isEmpty()) item.put("nestedText", cell.getTextRecursively());
                                page.add(item);
                            }
                        }
                        table++;
                    }
                }
            }
        } else if ("xlsx".equals(ext)) {
            try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(data))) {
                for (int s = 0; s < workbook.getNumberOfSheets(); s++) {
                    XSSFSheet sheet = workbook.getSheetAt(s);
                    JSONObject item = new JSONObject(true);
                    item.put("kind", "sheet");
                    item.put("sheet", s);
                    item.put("name", sheet.getSheetName());
                    page.add(item);
                    for (Row row : sheet) {
                        for (Cell raw : row) {
                            XSSFCell cell = (XSSFCell) raw;
                            item = new JSONObject(true);
                            item.put("kind", "cell");
                            item.put("sheet", s);
                            item.put("sheetName", sheet.getSheetName());
                            item.put("row", cell.getRowIndex());
                            item.put("col", cell.getColumnIndex());
                            item.put("address", cell.getAddress().formatAsString());
                            CellType type = cell.getCellType();
                            item.put("type", type.name());
                            if (type == CellType.FORMULA) {
                                item.put("formula", cell.getCellFormula());
                                boolean cached = cell.getCTCell().isSetV()
                                        && (cell.getCachedFormulaResultType() == CellType.STRING || !cell.getCTCell().getV().isEmpty());
                                item.put("valueSource", cached ? "cached" : "unavailable");
                                if (cached) {
                                    item.put("cachedType", cell.getCachedFormulaResultType().name());
                                    item.put("value", cellValue(cell, cell.getCachedFormulaResultType()));
                                }
                            } else {
                                item.put("value", cellValue(cell, type));
                            }
                            page.add(item);
                        }
                    }
                }
            }
        } else {
            try (XMLSlideShow ppt = new XMLSlideShow(new ByteArrayInputStream(data))) {
                for (int s = 0; s < ppt.getSlides().size(); s++) {
                    XSLFSlide slide = ppt.getSlides().get(s);
                    JSONObject item = new JSONObject(true);
                    item.put("kind", "slide");
                    item.put("slide", s);
                    item.put("shapeCount", slide.getShapes().size());
                    page.add(item);
                    for (int i = 0; i < slide.getShapes().size(); i++) {
                        XSLFShape shape = slide.getShapes().get(i);
                        item = new JSONObject(true);
                        item.put("kind", shape instanceof XSLFTextShape ? "text_shape" : "shape");
                        item.put("slide", s);
                        item.put("shape", i);
                        item.put("name", shape.getShapeName());
                        item.put("shapeType", shape.getClass().getSimpleName());
                        if (shape instanceof XSLFTextShape) item.put("text", ((XSLFTextShape) shape).getText());
                        page.add(item);
                    }
                }
            }
        }
        JSONObject result = new JSONObject(true);
        result.put("extension", ext);
        result.put("indexBase", 0);
        result.put("offset", offset);
        result.put("limit", limit);
        result.put("total", page.total);
        result.put("items", page.items);
        if (offset < page.total && page.items.size() < page.total - offset) {
            result.put("nextOffset", offset + page.items.size());
        }
        return result;
    }

    private static Object cellValue(XSSFCell cell, CellType type) {
        switch (type) {
            case STRING: return cell.getStringCellValue();
            case NUMERIC: return cell.getNumericCellValue();
            case BOOLEAN: return cell.getBooleanCellValue();
            case ERROR: return cell.getErrorCellString();
            default: return "";
        }
    }

    private static class Page {
        final int offset;
        final int limit;
        final JSONArray items = new JSONArray();
        int total;

        Page(int offset, int limit) {
            this.offset = offset;
            this.limit = limit;
        }

        void add(JSONObject item) {
            if (total >= offset && items.size() < limit) items.add(item);
            total++;
        }
    }
}
