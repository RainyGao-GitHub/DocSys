package com.DocSystem.agent.office;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.apache.poi.openxml4j.opc.PackageRelationship;
import org.apache.poi.openxml4j.opc.TargetMode;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.FormulaError;
import org.apache.poi.ss.usermodel.SheetVisibility;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.ss.util.CellReference;
import org.apache.poi.xssf.usermodel.XSSFCell;
import org.apache.poi.xssf.usermodel.XSSFCellStyle;
import org.apache.poi.xssf.usermodel.XSSFColor;
import org.apache.poi.xssf.usermodel.XSSFFont;
import org.apache.poi.xssf.usermodel.XSSFHyperlink;
import org.apache.poi.xssf.usermodel.XSSFRelation;
import org.apache.poi.xssf.usermodel.XSSFRow;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.openxmlformats.schemas.spreadsheetml.x2006.main.CTCellAlignment;
import org.openxmlformats.schemas.spreadsheetml.x2006.main.CTColor;
import org.openxmlformats.schemas.spreadsheetml.x2006.main.CTDefinedName;
import org.openxmlformats.schemas.spreadsheetml.x2006.main.CTDefinedNames;
import org.openxmlformats.schemas.spreadsheetml.x2006.main.CTHyperlink;
import org.openxmlformats.schemas.spreadsheetml.x2006.main.CTOutlinePr;
import org.openxmlformats.schemas.spreadsheetml.x2006.main.CTSheetPr;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

/** Independently checks the sheet inventory and only the cells actually observed by office_read. */
public final class SpreadsheetSnapshotVerifier {
    private static final String SPREADSHEET_NS = "http://schemas.openxmlformats.org/spreadsheetml/2006/main";
    private static final String VALIDATION_NS = "http://schemas.microsoft.com/office/spreadsheetml/2009/9/main";
    private static final String EXCEL_NS = "http://schemas.microsoft.com/office/excel/2006/main";

    private SpreadsheetSnapshotVerifier() { }

    public static JSONObject verify(JSONObject document, byte[] bytes) throws Exception {
        if (document == null || !(document.get("cells") instanceof JSONArray)
                || document.getJSONObject("sheet") == null || document.getString("range") == null)
            throw new IllegalArgumentException("A live spreadsheet range observation is required");
        JSONArray failures = new JSONArray(), unverified = new JSONArray();
        OfficeVerificationScope scope = new OfficeVerificationScope(document, "xlsx");
        int checked = 0;
        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
            if (document.containsKey("date1904") && document.getBooleanValue("date1904") != workbook.isDate1904())
                failures.add("工作簿日期系统与实时状态不一致");
            compareSheets(document.getJSONArray("sheets"), workbook, failures, unverified);
            compareDefinedNames(document.getJSONArray("definedNames"), workbook, failures);
            String name = document.getJSONObject("sheet").getString("name");
            XSSFSheet sheet = name == null ? null : workbook.getSheet(name);
            if (sheet == null) failures.add("快照中不存在读取的工作表");
            CellRangeAddress range = CellRangeAddress.valueOf(document.getString("range"));
            range.validate(org.apache.poi.ss.SpreadsheetVersion.EXCEL2007);
            long count = (long) (range.getLastRow() - range.getFirstRow() + 1)
                    * (range.getLastColumn() - range.getFirstColumn() + 1);
            JSONArray cells = document.getJSONArray("cells");
            if (cells.size() > 1000) throw new IllegalArgumentException("At most 1000 observed cells are supported");
            if (document.containsKey("totalCells") && document.getLongValue("totalCells") != count)
                failures.add("读取区域与 totalCells 不一致");
            if (document.getBooleanValue("truncated") || cells.size() != count)
                unverified.add("读取区域被截断或缺少单元格；仅比较已返回的单元格");
            if (cells.isEmpty()) unverified.add("没有可核验的单元格");
            Set<String> addresses = new HashSet<>();
            for (Object item : cells) {
                JSONObject observed = (JSONObject) item;
                String address = observed.getString("address");
                if (address == null || !address.matches("(?i)[$]?[A-Z]{1,3}[$]?[1-9][0-9]*"))
                    throw new IllegalArgumentException("Invalid observed cell address");
                CellReference ref = new CellReference(address);
                String label = name + "!" + ref.formatAsString();
                String canonical = ref.getRow() + ":" + ref.getCol();
                if (!range.isInRange(ref.getRow(), ref.getCol()) || !addresses.add(canonical)) {
                    failures.add(label + " 不在读取区域内或重复出现"); continue;
                }
                if (sheet == null) continue;
                XSSFRow row = sheet.getRow(ref.getRow());
                XSSFCell cell = row == null ? null : row.getCell(ref.getCol());
                if (observed.containsKey("mergedRange")) {
                    String merged = null;
                    for (CellRangeAddress region : sheet.getMergedRegions()) if (region.isInRange(ref.getRow(), ref.getCol())) {
                        merged = region.formatAsString(); break;
                    }
                    String expectedMerge = observed.getString("mergedRange");
                    if (expectedMerge != null) expectedMerge = CellRangeAddress.valueOf(expectedMerge).formatAsString();
                    if (!java.util.Objects.equals(expectedMerge, merged)) failures.add(label + " 合并单元格范围不一致");
                }
                String formula = cell != null && cell.getCellType() == CellType.FORMULA ? "=" + cell.getCellFormula() : null;
                if (!java.util.Objects.equals(formulaIdentity(observed.getString("formula")), formulaIdentity(formula))) failures.add(label + " 公式不一致");
                // POI returns zero for a numeric formula without a saved result. Missing evidence is not a zero cache.
                if (formula != null && !cell.getCTCell().isSetV()) {
                    if (scope.changed(address, null, "formula")) unverified.add(label + " 的公式未保存缓存结果；已核对公式表达式，无法核对计算结果");
                } else {
                    compareCellValue(observed, cell, label, failures, unverified);
                }
                // A stored cell without s uses style 0 in the editor; POI getCellStyle adds a column fallback.
                XSSFCellStyle style = cell == null ? null : workbook.getCellStyleAt(
                        cell.getCTCell().isSetS() ? Math.toIntExact(cell.getCTCell().getS()) : 0);
                if (style == null && row != null) style = row.getRowStyle();
                if (style == null) style = (XSSFCellStyle) sheet.getColumnStyle(ref.getCol());
                if (style == null) style = workbook.getCellStyleAt(0);
                compareFormat(observed.getJSONObject("format"), style, workbook, label, failures, unverified, scope, address);
                compareTextRuns(observed, cell, style.getFont(), workbook, label, failures, unverified, scope, address);
                compareHyperlink(observed, sheet, ref, cell, style, label, failures, unverified);
                checked++;
            }
            JSONObject workbookProtection = document.getJSONObject("workbookProtection");
            if (workbookProtection != null) flag(workbookProtection, "enabled", workbook.isStructureLocked(), "工作簿结构保护", failures);
            if (sheet != null) {
                compareProtection(document.getJSONObject("protection"), sheet, failures);
                dimensions(document, sheet, range, failures, unverified);
                JSONObject outline = document.getJSONObject("outline");
                if (outline != null) {
                    CTSheetPr properties = sheet.getCTWorksheet().getSheetPr();
                    CTOutlinePr settings = properties == null ? null : properties.getOutlinePr();
                    flag(outline, "summaryBelow", settings == null || settings.getSummaryBelow(), name, failures);
                    flag(outline, "summaryRight", settings == null || settings.getSummaryRight(), name, failures);
                }
                compareValidations(document.getJSONArray("dataValidations"), sheet, range, failures, unverified);
                JSONObject structure = document.getJSONObject("structure");
                if (structure != null && structure.getJSONObject("filter") != null)
                    compareFilter(structure.getJSONObject("filter"), sheet, failures, unverified);
                if (structure != null) compareNativeObjects(structure, sheet, failures, unverified);
            }
            JSONObject page = document.getJSONObject("pageSetup");
            if (sheet != null && page != null) {
                org.openxmlformats.schemas.spreadsheetml.x2006.main.CTPageSetup setup = sheet.getCTWorksheet().getPageSetup();
                boolean specified = setup != null && setup.isSetPaperSize();
                flag(page, "paperSizeSpecified", specified, "打印纸张", failures);
                if (specified) {
                    int paper = (int) setup.getPaperSize();
                    double[] size = paper == 1 ? new double[]{215.9,279.4} : paper == 5 ? new double[]{215.9,355.6}
                            : paper == 8 ? new double[]{297,420} : paper == 9 ? new double[]{210,297} : paper == 11 ? new double[]{148,210} : null;
                    if (size == null) unverified.add("打印纸张尺寸未覆盖：" + paper);
                    else if (Math.abs(page.getDoubleValue("paperWidthMm") - size[0]) > 0.01
                            || Math.abs(page.getDoubleValue("paperHeightMm") - size[1]) > 0.01) failures.add("打印纸张尺寸不一致");
                }
                String orientation = setup != null && setup.isSetOrientation() ? setup.getOrientation().toString() : "portrait";
                if ("default".equals(orientation)) orientation = "portrait";
                if (!orientation.equals(page.getString("orientation"))) failures.add("打印方向不一致");
                if (page.getIntValue("scale") != (setup != null && setup.isSetScale() ? setup.getScale() : 100)) failures.add("打印缩放不一致");
                if (page.containsKey("fit")) comparePrintOptions(page, sheet, workbook, failures);
            }
            JSONObject result = new JSONObject(true);
            result.put("status", !failures.isEmpty() ? "MISMATCH" : unverified.isEmpty() ? "VERIFIED" : "INCOMPLETE");
            result.put("scope", "XLSX_SNAPSHOT_OBSERVED_RANGE_AND_SHEET_INVENTORY");
            scope.describe(result);
            result.put("sheet", name); result.put("range", document.getString("range"));
            result.put("checkedCells", checked); result.put("workbookContentVerified", false);
            result.put("formulaScope", "EXPRESSION_AND_SAVED_CACHED_VALUE_NO_RECALCULATION");
            result.put("formatScope", "OBSERVED_CELL_PROPERTIES_NO_CONDITIONAL_FORMATTING_OR_RENDERED_TEXT");
            result.put("richTextScope", "OBSERVED_UTF16_TEXT_SPANS_FONT_SIZE_BOLD_ITALIC_COLOR_UNDERLINE_STRIKE_VERTICAL");
            result.put("sheetIdentityScope", "NAMES_AND_ORDER_NOT_RUNTIME_IDS");
            result.put("sheetPropertyScope", "INDEX_AND_VISIBLE_OR_HIDDEN_WITH_TAB_RGB_OR_THEME_BASE_AND_TINT");
            result.put("hyperlinkScope", "OBSERVED_CELLS_LINK_RANGE_URL_LOCATION_TOOLTIP_AND_STORED_TEXT_LABELS");
            result.put("dataValidationScope", "OBSERVED_SHEET_RULES_INTERSECTING_RANGE_WITH_FULL_REFERENCES_AND_SAVED_SETTINGS");
            result.put("dimensionScope", "OBSERVED_ROW_HEIGHT_PT_NATIVE_COLUMN_WIDTH_AND_ROW_COLUMN_FLAGS");
            result.put("columnWidthScope", "OOXML_COL_WIDTH_NOT_UI_CHARACTER_WIDTH");
            result.put("numberFormatScope", "OBSERVED_BUILTIN_ID_OR_EXACT_CUSTOM_FORMAT_NOT_LOCALIZED_DISPLAY");
            result.put("mergeScope", "OBSERVED_CELLS_MERGE_MEMBERSHIP_AND_FULL_BOUNDS");
            result.put("dateSystemScope", "OBSERVED_WORKBOOK_1900_OR_1904");
            result.put("printScope", "OBSERVED_PAPER_ORIENTATION_SCALE_FIT_MARGINS_AREA_TITLES_AND_ODD_HEADER_FOOTER");
            result.put("filterScope", "OBSERVED_WORKSHEET_FILTER_RANGE_SUPPORTED_CRITERIA_AND_FILTERED_ROWS");
            result.put("rowHeightScope", "NATIVE_ROW_HT_AND_SHEET_DEFAULT_NOT_AUTOMATIC_LAYOUT_HEIGHT");
            result.put("automaticRowHeightScope", "LAYOUT_CACHE_MAY_BE_OMITTED_ON_EXPORT_EXPLICIT_SAVED_HT_MUST_MATCH");
            JSONObject observedDefaults = document.getJSONObject("sheetFormat");
            if (observedDefaults != null) {
                result.put("defaultRowHeightScope", "EXPLICIT_CUSTOM_DEFAULT_EXACT_AUTOMATIC_LAYOUT_AND_SOURCE_DEFAULT_NOT_OBSERVED");
                result.put("sourceDefaultRowHeightObserved", observedDefaults.getBooleanValue("defaultRowCustomHeight")
                        && observedDefaults.get("nativeDefaultRowHeight") instanceof Number);
                if (sheet != null && sheet.getCTWorksheet().isSetSheetFormatPr())
                    result.put("savedDefaultRowHeight", sheet.getCTWorksheet().getSheetFormatPr().getDefaultRowHeight());
            }
            result.put("failures", failures); result.put("unverified", unverified);
            result.put("visualReview", "NOT_PERFORMED");
            result.put("excludedProperties", new JSONArray(Arrays.asList(
                    "本次区域之外的单元格内容和格式；工作表目录不等于全工作簿内容核验",
                    "工作表运行时 ID、标签颜色的透明度和实际渲染色",
                    "单元格批注、条件格式、网纹及渐变填充细节、图表及实际渲染文本",
                    "数据验证的输入法设置、全局提示开关与实际执行效果",
                    "公式独立重算；当前只比较表达式和已保存缓存值",
                    "偶数页及首页页眉页脚、自动布局行高及外部 Excel/WPS 的显示一致性")));
            return result;
        }
    }

    private static void compareDefinedNames(JSONArray observed, XSSFWorkbook book, JSONArray failures) {
        if (observed == null) return;
        Map<List<String>, String> expected = new HashMap<>(), actual = new HashMap<>();
        for (Object item : observed) {
            JSONObject name = (JSONObject) item;
            expected.put(Arrays.asList(name.getString("name"), name.getString("scope")), formulaIdentity(name.getString("reference")));
        }
        CTDefinedNames names = book.getCTWorkbook().getDefinedNames();
        if (names != null) for (CTDefinedName name : names.getDefinedNameList()) {
            if (name.getHidden() || name.getName().startsWith("_xlnm.")) continue;
            String scope = name.isSetLocalSheetId() ? book.getSheetName(Math.toIntExact(name.getLocalSheetId())) : null;
            actual.put(Arrays.asList(name.getName(), scope), formulaIdentity(name.getStringValue()));
        }
        if (!actual.equals(expected)) failures.add("定义名称、作用域或引用与实时状态不一致");
    }

    private static void compareSheets(JSONArray observed, XSSFWorkbook book, JSONArray failures, JSONArray unverified) {
        if (observed == null) { unverified.add("缺少工作表目录观察"); return; }
        if (observed.size() != book.getNumberOfSheets()) failures.add("工作表数量与实时状态不一致");
        for (int i = 0; i < Math.min(observed.size(), book.getNumberOfSheets()); i++) {
            JSONObject entry = observed.getJSONObject(i);
            XSSFSheet sheet = book.getSheetAt(i);
            if (!sheet.getSheetName().equals(entry.getString("name"))) {
                failures.add("工作表目录第 " + i + " 项名称或顺序不一致");
                continue;
            }
            String label = "工作表「" + sheet.getSheetName() + "」";
            compareObservedField(entry, "index", i, label, failures, unverified);
            SheetVisibility visibility = book.getSheetVisibility(i);
            compareObservedField(entry, "hidden", visibility == SheetVisibility.VERY_HIDDEN ? "veryHidden"
                    : visibility == SheetVisibility.HIDDEN, label, failures, unverified);
            compareTabColor(entry, sheet, book, label, failures, unverified);
        }
    }

    private static void compareProtection(JSONObject observed, XSSFSheet sheet, JSONArray failures) {
        if (observed == null) return;
        org.openxmlformats.schemas.spreadsheetml.x2006.main.CTSheetProtection protection = sheet.getCTWorksheet().getSheetProtection();
        flag(observed, "enabled", protection != null && protection.getSheet(), "工作表保护", failures);
        if (protection == null) return;
        Node node = protection.getDomNode();
        flag(observed, "hasPassword", node.getAttributes().getNamedItem("password") != null
                || node.getAttributes().getNamedItem("hashValue") != null, "工作表保护", failures);
        JSONObject allow = observed.getJSONObject("allow");
        if (allow == null) return;
        for (String key : allow.keySet()) {
            Node attribute = node.getAttributes().getNamedItem("editObjects".equals(key) ? "objects" : key);
            boolean blocked = attribute == null ? !key.startsWith("select")
                    : "1".equals(attribute.getNodeValue()) || "true".equals(attribute.getNodeValue());
            flag(allow, key, !blocked, "工作表保护", failures);
        }
    }

    private static void compareNativeObjects(JSONObject structure, XSSFSheet sheet, JSONArray failures, JSONArray unverified) {
        JSONArray tables = structure.getJSONArray("tables");
        if (tables != null) {
            Map<String, JSONObject> saved = new HashMap<>();
            sheet.getTables().forEach(object -> {
                org.openxmlformats.schemas.spreadsheetml.x2006.main.CTTable table = object.getCTTable();
                JSONObject facts = new JSONObject();
                facts.put("name", table.getDisplayName()); facts.put("range", table.getRef());
                facts.put("headerRow", table.getHeaderRowCount() > 0);
                facts.put("totalRow", table.getTotalsRowCount() > 0 || table.isSetTotalsRowShown() && table.getTotalsRowShown());
                org.openxmlformats.schemas.spreadsheetml.x2006.main.CTTableStyleInfo style = table.getTableStyleInfo();
                facts.put("style", style == null ? null : style.getName());
                facts.put("bandedRows", style != null && style.getShowRowStripes());
                facts.put("bandedColumns", style != null && style.getShowColumnStripes());
                facts.put("firstColumn", style != null && style.getShowFirstColumn());
                facts.put("lastColumn", style != null && style.getShowLastColumn());
                Element filter = firstChild(table.getDomNode(), SPREADSHEET_NS, "autoFilter");
                for (Object item : tables) {
                    JSONObject live = (JSONObject) item;
                    if (table.getDisplayName().equals(live.getString("name")) && live.getJSONObject("filter") != null)
                        compareFilter(live.getJSONObject("filter"), filter, sheet, failures, unverified);
                }
                facts.put("filterButtons", filter != null && children(filter, SPREADSHEET_NS, "filterColumn").stream()
                        .noneMatch(column -> Arrays.asList("0", "false").contains(column.getAttribute("showButton"))));
                JSONArray columns = new JSONArray();
                Element tableColumns = firstChild(table.getDomNode(), SPREADSHEET_NS, "tableColumns");
                children(tableColumns, SPREADSHEET_NS, "tableColumn").forEach(column -> {
                    JSONObject item = new JSONObject();
                    item.put("name", column.getAttribute("name")); item.put("totalLabel", attribute(column, "totalsRowLabel", null));
                    item.put("totalFunction", attribute(column, "totalsRowFunction", "none"));
                    Element formula = firstChild(column, SPREADSHEET_NS, "totalsRowFormula");
                    item.put("totalFormula", formula == null ? null : formula.getFirstChild().getNodeValue());
                    Element calculated = firstChild(column, SPREADSHEET_NS, "calculatedColumnFormula");
                    item.put("calculatedFormula", calculated == null ? null : calculated.getFirstChild().getNodeValue());
                    columns.add(item);
                });
                facts.put("columns", columns);
                saved.put(table.getDisplayName(), facts);
            });
            compareObjectFacts(tables, saved, "原生 Excel 表格", failures);
        }
        JSONArray pivots = structure.getJSONArray("pivots");
        if (pivots != null) {
            Map<String, JSONObject> saved = new HashMap<>();
            sheet.getPivotTables().forEach(object -> {
                org.openxmlformats.schemas.spreadsheetml.x2006.main.CTPivotTableDefinition pivot = object.getCTPivotTableDefinition();
                org.openxmlformats.schemas.spreadsheetml.x2006.main.CTPivotCacheDefinition cache = object.getPivotCacheDefinition().getCTPivotCacheDefinition();
                List<String> fields = new ArrayList<>();
                cache.getCacheFields().getCacheFieldList().forEach(field -> fields.add(field.getName()));
                JSONObject facts = new JSONObject();
                String ref = pivot.getLocation().getRef();
                facts.put("name", pivot.getName()); facts.put("range", ref.endsWith(":" + ref.split(":")[0]) ? ref.split(":")[0] : ref); facts.put("fields", fields);
                List<String> rows = new ArrayList<>(), columns = new ArrayList<>(), filters = new ArrayList<>();
                JSONArray values = new JSONArray();
                if (pivot.getRowFields() != null) pivot.getRowFields().getFieldList().forEach(field -> { if (field.getX() >= 0) rows.add(fields.get(field.getX())); });
                if (pivot.getColFields() != null) pivot.getColFields().getFieldList().forEach(field -> { if (field.getX() >= 0) columns.add(fields.get(field.getX())); });
                if (pivot.getPageFields() != null) pivot.getPageFields().getPageFieldList().forEach(field -> filters.add(fields.get(Math.toIntExact(field.getFld()))));
                if (pivot.getDataFields() != null) pivot.getDataFields().getDataFieldList().forEach(field -> {
                    JSONObject value = new JSONObject();
                    value.put("field", fields.get(Math.toIntExact(field.getFld())));
                    String function = field.getSubtotal().toString();
                    value.put("function", Arrays.asList("sum", "count", "average").contains(function) ? function : "other");
                    values.add(value);
                });
                facts.put("rowFields", rows); facts.put("columnFields", columns); facts.put("filterFields", filters); facts.put("valueFields", values);
                Element style = firstChild(pivot.getDomNode(), SPREADSHEET_NS, "pivotTableStyleInfo");
                JSONObject styleFacts = null;
                if (style != null) {
                    styleFacts = new JSONObject();
                    styleFacts.put("name", attribute(style, "name", null));
                    styleFacts.put("rowHeaders", xmlFlag(style, "showRowHeaders"));
                    styleFacts.put("columnHeaders", xmlFlag(style, "showColHeaders"));
                    styleFacts.put("bandedRows", xmlFlag(style, "showRowStripes"));
                    styleFacts.put("bandedColumns", xmlFlag(style, "showColStripes"));
                    styleFacts.put("lastColumn", xmlFlag(style, "showLastColumn"));
                }
                facts.put("style", styleFacts);
                saved.put(pivot.getName(), facts);
            });
            compareObjectFacts(pivots, saved, "原生数据透视表", failures);
        }
    }

    private static void compareObjectFacts(JSONArray observed, Map<String, JSONObject> saved, String label, JSONArray failures) {
        if (observed.size() != saved.size()) failures.add(label + "数量不一致");
        for (Object item : observed) {
            JSONObject live = (JSONObject) item, actual = saved.remove(live.getString("name"));
            if (actual == null) { failures.add(label + "缺失：" + live.getString("name")); continue; }
            actual.forEach((key, value) -> {
                if (live.containsKey(key) && !Objects.equals(live.get(key), value)) failures.add(label + "「" + live.getString("name") + "」的 " + key + " 不一致");
            });
        }
    }

    private static void compareFilter(JSONObject live, XSSFSheet sheet, JSONArray failures, JSONArray unverified) {
        compareFilter(live, firstChild(sheet.getCTWorksheet().getDomNode(), SPREADSHEET_NS, "autoFilter"), sheet, failures, unverified);
    }

    private static void compareFilter(JSONObject live, Element saved, XSSFSheet sheet, JSONArray failures, JSONArray unverified) {
        String ref = saved == null ? null : saved.getAttribute("ref");
        if (!java.util.Objects.equals(ref, live.getString("range"))) { failures.add("筛选范围不一致"); return; }
        if (saved == null) return;
        CellRangeAddress bounds = CellRangeAddress.valueOf(ref);
        JSONObject criteria = live.getJSONObject("criteria");
        Set<String> savedColumns = new HashSet<>();
        for (Element column : children(saved, SPREADSHEET_NS, "filterColumn")) {
            String letter = CellReference.convertNumToColString(bounds.getFirstColumn() + Integer.parseInt(column.getAttribute("colId")));
            Element values = firstChild(column, SPREADSHEET_NS, "filters"), custom = firstChild(column, SPREADSHEET_NS, "customFilters");
            Element top = firstChild(column, SPREADSHEET_NS, "top10");
            if (!column.hasChildNodes()) continue;
            if (!savedColumns.add(letter)) failures.add("筛选列重复：" + letter);
            JSONObject rule = criteria.getJSONObject(letter);
            boolean matches = rule != null;
            if (matches && rule.containsKey("native")) {
                unverified.add("未核对原生筛选条件：" + letter);
            } else if (matches && rule.containsKey("values")) {
                Set<String> selected = new HashSet<>();
                if (values != null) {
                    for (Element item : children(values, SPREADSHEET_NS, "filter")) selected.add(item.getAttribute("val"));
                    if (xmlFlag(values, "blank")) selected.add("");
                }
                matches = values != null && children(values, SPREADSHEET_NS, "dateGroupItem").isEmpty()
                        && selected.equals(new HashSet<>(rule.getJSONArray("values")));
            } else if (matches && rule.containsKey("topN")) {
                matches = top != null && (!top.hasAttribute("top") || xmlFlag(top, "top")) && !xmlFlag(top, "percent")
                        && Double.parseDouble(top.getAttribute("val")) == rule.getIntValue("topN");
            } else if (matches) {
                List<Element> items = custom == null ? java.util.Collections.emptyList() : children(custom, SPREADSHEET_NS, "customFilter");
                matches = items.size() == 1;
                if (matches) {
                    Element item = items.get(0);
                    String operator = item.hasAttribute("operator") ? item.getAttribute("operator") : "equal";
                    String value = item.getAttribute("val");
                    if (rule.containsKey("contains")) matches = "equal".equals(operator) && value.equals("*" + rule.getString("contains") + "*");
                    else matches = operator.equals(rule.getString("comparison")) && numberMatches(rule.getDoubleValue("number"), value);
                }
            }
            if (!matches) failures.add("筛选条件不一致：" + letter);
        }
        if (!savedColumns.equals(criteria.keySet())) failures.add("筛选列不一致");
        if (!criteria.isEmpty()) for (Object row : live.getJSONArray("filteredRows")) {
            XSSFRow savedRow = sheet.getRow(((Number) row).intValue() - 1);
            if (savedRow == null || !savedRow.getZeroHeight()) failures.add("筛选行未隐藏：" + row);
        }
    }

    private static boolean numberMatches(double expected, String actual) {
        try { return Math.abs(expected - Double.parseDouble(actual)) < 1e-8; }
        catch (NumberFormatException invalid) { return false; }
    }

    private static void comparePrintOptions(JSONObject live, XSSFSheet sheet, XSSFWorkbook book, JSONArray failures) {
        Node root = sheet.getCTWorksheet().getDomNode();
        Element properties = firstChild(root, SPREADSHEET_NS, "sheetPr");
        Element fitFlag = properties == null ? null : firstChild(properties, SPREADSHEET_NS, "pageSetUpPr");
        JSONObject fit = live.getJSONObject("fit");
        Element setup = firstChild(root, SPREADSHEET_NS, "pageSetup");
        if ((fit != null) != (fitFlag != null && xmlFlag(fitFlag, "fitToPage"))
                || fit != null && (setup == null || !numberMatches(fit.getIntValue("wide"), setup.getAttribute("fitToWidth"))
                || !numberMatches(fit.getIntValue("tall"), setup.getAttribute("fitToHeight")))) failures.add("打印适应页数不一致");
        Element margins = firstChild(root, SPREADSHEET_NS, "pageMargins");
        JSONObject liveMargins = live.getJSONObject("margins");
        for (String side : liveMargins.keySet()) if (liveMargins.get(side) != null
                && (margins == null || !numberMatches(liveMargins.getDoubleValue(side), margins.getAttribute(side)))) failures.add("打印边距不一致：" + side);
        String area = book.getPrintArea(book.getSheetIndex(sheet));
        String areaRef = area == null ? "" : Arrays.stream(area.split(",")).map(part -> part.substring(part.lastIndexOf('!') + 1).replace("$", ""))
                .collect(java.util.stream.Collectors.joining(","));
        if (!areaRef.equals(live.getString("printArea"))) failures.add("打印区域不一致");
        CellRangeAddress rows = sheet.getRepeatingRows(), cols = sheet.getRepeatingColumns();
        String rowRef = rows == null ? "" : (rows.getFirstRow() + 1) + ":" + (rows.getLastRow() + 1);
        String colRef = cols == null ? "" : CellReference.convertNumToColString(cols.getFirstColumn()) + ":" + CellReference.convertNumToColString(cols.getLastColumn());
        if (!rowRef.equals(live.getString("repeatRows")) || !colRef.equals(live.getString("repeatColumns"))) failures.add("打印重复标题不一致");
        Element headerFooter = firstChild(root, SPREADSHEET_NS, "headerFooter");
        for (String field : Arrays.asList("header", "footer")) {
            String tag = "header".equals(field) ? "oddHeader" : "oddFooter";
            Element item = headerFooter == null ? null : firstChild(headerFooter, SPREADSHEET_NS, tag);
            if (!(item == null ? "" : xmlText(item)).equals(live.getString(field))) failures.add("打印页眉或页脚不一致：" + field);
        }
    }

    private static void compareTabColor(JSONObject entry, XSSFSheet sheet, XSSFWorkbook book, String label,
            JSONArray failures, JSONArray unverified) {
        label += " 的标签颜色";
        CTSheetPr properties = sheet.getCTWorksheet().getSheetPr();
        CTColor saved = properties == null ? null : properties.getTabColor();
        if (!entry.containsKey("tabColor") || !entry.containsKey("tabColorSource")) {
            unverified.add(label + "缺少颜色或来源观察");
            return;
        }
        String rgb = entry.getString("tabColor");
        JSONObject source = entry.getJSONObject("tabColorSource");
        if ((rgb == null) != (saved == null) || (source != null) != (saved != null && saved.isSetTheme())) {
            failures.add(label + "的有无或主题来源不一致");
        } else if (source != null) {
            compareObservedField(source, "theme", saved.getTheme(), label, failures, unverified);
            compareObservedField(source, "tint", saved.getTint(), label, failures, unverified);
            // The SDK applies tint in HSL. Compare the saved definition without using POI's rendered tint.
            XSSFColor base = book.getTheme() == null ? null : book.getTheme().getThemeColor((int) saved.getTheme());
            String baseRgb = color(base);
            compareRgb(source.getString("base"), baseRgb, label + "的主题基础色", failures, unverified);
            if (saved.getTint() == 0 && baseRgb != null) compareRgb(rgb, baseRgb, label, failures, unverified);
        } else if (saved != null) {
            XSSFColor tab = XSSFColor.from(saved, book.getStylesSource().getIndexedColors());
            compareRgb(rgb, saved.getTint() == 0 ? color(tab) : null, label, failures, unverified);
        }
    }

    private static void compareRgb(String observed, String saved, String label, JSONArray failures, JSONArray unverified) {
        if (observed == null || saved == null) unverified.add(label + "无法可靠核对");
        else if (!observed.equalsIgnoreCase(saved)) failures.add(label + "不一致");
    }

    private static void compareHyperlink(JSONObject observed, XSSFSheet sheet, CellReference ref, XSSFCell cell,
            XSSFCellStyle style, String label, JSONArray failures, JSONArray unverified) {
        label += " 的超链接";
        if (!observed.containsKey("hyperlink")) { unverified.add(label + "缺少观察"); return; }
        JSONObject link = observed.getJSONObject("hyperlink");
        XSSFHyperlink hyperlink = sheet.getHyperlink(ref.getRow(), ref.getCol());
        if ((link == null) != (hyperlink == null)) { failures.add(label + "有无不一致"); return; }
        if (link == null) return;
        CTHyperlink saved = hyperlink.getCTHyperlink();
        String expectedRange = link.getString("range");
        if (expectedRange == null) expectedRange = ref.formatAsString();
        if (!cellRange(expectedRange).equals(cellRange(saved.getRef()))) failures.add(label + "范围不一致");
        PackageRelationship relation = saved.isSetId() ? sheet.getPackagePart().getRelationship(saved.getId()) : null;
        if (saved.isSetId() && (relation == null || relation.getTargetMode() != TargetMode.EXTERNAL
                || !XSSFRelation.SHEET_HYPERLINKS.getRelation().equals(relation.getRelationshipType()))) {
            failures.add(label + "的外部关系无效");
        } else {
            compareObservedField(link, "url", relation == null ? null : relation.getTargetURI().toString(), label, failures, unverified);
        }
        if (!link.containsKey("location")) unverified.add(label + "缺少 location 观察");
        else if (!Objects.equals(hyperlinkLocation(link.getString("location")), hyperlinkLocation(saved.getLocation())))
            failures.add(label + "的 location 不一致");
        compareObservedField(link, "tooltip", emptyToNull(saved.getTooltip()), label, failures, unverified);
        // The adapter takes displayText from the cell, not OOXML hyperlink/@display.
        // Only plain cell labels can be compared without the editor's number formatter.
        String format = style.getDataFormatString();
        boolean customText = format != null && (format.contains("@") && !"@".equals(format)
                || format.chars().filter(c -> c == ';').count() >= 3);
        Object text = cell != null && cell.getCellType() == CellType.FORMULA && !cell.getCTCell().isSetV() ? null : value(cell);
        if (!(text instanceof String) || customText || cell != null && cell.getCellType() == CellType.ERROR
                || cell != null && cell.getCellType() == CellType.FORMULA && cell.getCachedFormulaResultType() == CellType.ERROR) {
            unverified.add(label + "的显示文字依赖编辑器格式或未保存的值");
        } else {
            compareObservedField(link, "displayText", text, label, failures, unverified);
        }
    }

    private static String hyperlinkLocation(String address) {
        if (address == null || address.isEmpty()) return null;
        int separator = address.lastIndexOf('!');
        if (separator < 1) return address;
        String ref = address.substring(separator + 1);
        if (!ref.matches("(?i)[$]?[A-Z]{1,3}[$]?[1-9][0-9]{0,6}(:[$]?[A-Z]{1,3}[$]?[1-9][0-9]{0,6})?")) return address;
        String name = address.substring(0, separator);
        if (name.startsWith("'") && name.endsWith("'")) name = name.substring(1, name.length() - 1).replace("''", "'");
        return name.toUpperCase(Locale.ROOT) + "!" + cellRange(ref);
    }

    private static String cellRange(String address) {
        return CellRangeAddress.valueOf(address).formatAsString();
    }

    private static String emptyToNull(String value) { return value == null || value.isEmpty() ? null : value; }

    private static void compareObservedField(JSONObject observed, String key, Object saved, String label,
            JSONArray failures, JSONArray unverified) {
        if (!observed.containsKey(key)) unverified.add(label + "缺少 " + key + " 观察");
        else if (!sameValue(observed.get(key), saved)) failures.add(label + " 的 " + key + " 不一致");
    }

    private static void compareValidations(JSONArray observed, XSSFSheet sheet, CellRangeAddress readRange,
            JSONArray failures, JSONArray unverified) {
        if (observed == null) { unverified.add("缺少读取区域的数据验证观察"); return; }
        Map<JSONObject, Integer> live = new HashMap<>(), saved = new HashMap<>();
        for (Object item : observed) {
            JSONObject entry = (JSONObject) item, rule = entry.getJSONObject("rule");
            JSONArray ranges = entry.getJSONArray("ranges");
            if (ranges == null || ranges.isEmpty() || rule == null
                    || !rule.keySet().containsAll(Arrays.asList("type", "operator", "formula1", "formula2", "allowBlank",
                    "inCellDropdown", "inputMessage", "errorAlert"))
                    || !validationMessageObserved(rule.getJSONObject("inputMessage"), false)
                    || !validationMessageObserved(rule.getJSONObject("errorAlert"), true)) {
                unverified.add("读取区域的数据验证规则观察不完整");
                return;
            }
            List<CellRangeAddress> areas = new ArrayList<>();
            for (Object address : ranges) areas.add(CellRangeAddress.valueOf((String) address));
            if (areas.stream().noneMatch(readRange::intersects)) failures.add("数据验证适用区域未与读取区域相交：" + ranges);
            JSONObject normalized = new JSONObject(new HashMap<>(rule));
            for (String field : Arrays.asList("formula1", "formula2"))
                normalized.put(field, validationFormula(rule.getString(field)));
            live.merge(validationEntry(areas, normalized), 1, Integer::sum);
        }
        Node worksheet = sheet.getCTWorksheet().getDomNode();
        readSavedValidations(worksheet, SPREADSHEET_NS, readRange, saved);
        // OnlyOffice writes cross-sheet list sources into the x14 extension.
        for (Element extensions : children(worksheet, SPREADSHEET_NS, "extLst"))
            for (Element extension : children(extensions, SPREADSHEET_NS, "ext"))
                readSavedValidations(extension, VALIDATION_NS, readRange, saved);
        if (!live.equals(saved)) {
            Set<List<?>> changed = new HashSet<>();
            live.forEach((key, count) -> { if (!count.equals(saved.get(key))) changed.add((List<?>) key.get("ranges")); });
            saved.forEach((key, count) -> { if (!count.equals(live.get(key))) changed.add((List<?>) key.get("ranges")); });
            failures.add("数据验证规则或适用区域不一致：" + changed);
        }
    }

    private static boolean validationMessageObserved(JSONObject message, boolean error) {
        return message != null && message.keySet().containsAll(Arrays.asList("show", "title", "text"))
                && (!error || message.containsKey("style"));
    }

    private static void readSavedValidations(Node container, String namespace, CellRangeAddress readRange, Map<JSONObject, Integer> saved) {
        boolean extended = VALIDATION_NS.equals(namespace);
        for (Element validations : children(container, namespace, "dataValidations")) {
            for (Element validation : children(validations, namespace, "dataValidation")) {
                String sqref = extended ? xmlText(firstChild(validation, EXCEL_NS, "sqref")) : validation.getAttribute("sqref");
                List<CellRangeAddress> areas = new ArrayList<>();
                for (String address : sqref.trim().split("\\s+")) areas.add(CellRangeAddress.valueOf(address));
                if (areas.stream().noneMatch(readRange::intersects)) continue;
                JSONObject rule = new JSONObject();
                String type = attribute(validation, "type", "none");
                rule.put("type", type);
                rule.put("operator", Arrays.asList("list", "custom", "none").contains(type)
                        ? null : attribute(validation, "operator", "between"));
                for (String field : Arrays.asList("formula1", "formula2")) {
                    Element formula = firstChild(validation, namespace, field);
                    if (extended) formula = firstChild(formula, EXCEL_NS, "f");
                    rule.put(field, validationFormula(xmlText(formula)));
                }
                rule.put("allowBlank", xmlFlag(validation, "allowBlank"));
                rule.put("inCellDropdown", !xmlFlag(validation, "showDropDown"));
                JSONObject input = new JSONObject(), error = new JSONObject();
                input.put("show", xmlFlag(validation, "showInputMessage"));
                input.put("title", emptyToNull(validation.getAttribute("promptTitle")));
                input.put("text", emptyToNull(validation.getAttribute("prompt")));
                error.put("show", xmlFlag(validation, "showErrorMessage"));
                error.put("style", attribute(validation, "errorStyle", "stop"));
                error.put("title", emptyToNull(validation.getAttribute("errorTitle")));
                error.put("text", emptyToNull(validation.getAttribute("error")));
                rule.put("inputMessage", input);
                rule.put("errorAlert", error);
                saved.merge(validationEntry(areas, rule), 1, Integer::sum);
            }
        }
    }

    private static JSONObject validationEntry(List<CellRangeAddress> areas, JSONObject rule) {
        List<String> ranges = new ArrayList<>();
        for (CellRangeAddress area : areas) ranges.add(area.formatAsString());
        Collections.sort(ranges);
        JSONObject result = new JSONObject();
        result.put("ranges", ranges);
        result.put("rule", rule);
        return result;
    }

    private static String validationFormula(String formula) {
        if (formula == null || formula.isEmpty()) return null;
        String expression = formula.startsWith("=") ? formula.substring(1) : formula;
        if (expression.matches("[+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:[eE][+-]?[0-9]{1,3})?"))
            return new BigDecimal(expression).stripTrailingZeros().toString();
        return formulaIdentity(expression);
    }

    private static String attribute(Element element, String name, String defaultValue) {
        return element.hasAttribute(name) ? element.getAttribute(name) : defaultValue;
    }

    private static List<Element> children(Node parent, String namespace, String name) {
        List<Element> result = new ArrayList<>();
        for (Node child = parent == null ? null : parent.getFirstChild(); child != null; child = child.getNextSibling())
            if (name.equals(child.getLocalName()) && namespace.equals(child.getNamespaceURI())) result.add((Element) child);
        return result;
    }

    private static Element firstChild(Node parent, String namespace, String name) {
        List<Element> matches = children(parent, namespace, name);
        return matches.isEmpty() ? null : matches.get(0);
    }

    private static String xmlText(Element element) {
        if (element == null) return "";
        StringBuilder text = new StringBuilder();
        for (Node node = element.getFirstChild(); node != null; node = node.getNextSibling())
            if (node.getNodeType() == Node.TEXT_NODE || node.getNodeType() == Node.CDATA_SECTION_NODE) text.append(node.getNodeValue());
        return text.toString();
    }

    private static void compareCellValue(JSONObject observed, XSSFCell cell, String label, JSONArray failures, JSONArray unverified) {
        CellType type = cell == null ? CellType.BLANK : cell.getCellType() == CellType.FORMULA
                ? cell.getCachedFormulaResultType() : cell.getCellType();
        String expectedType = observed.getString("valueType");
        if (expectedType != null) {
            String savedType = type == CellType.NUMERIC ? "number" : type.name().toLowerCase(Locale.ROOT);
            if (!savedType.equals(expectedType)) failures.add(label + " 值类型不一致");
        } else if (type == CellType.ERROR) {
            unverified.add(label + " 的错误值类型未由 adapter 单独观察，不能证明其与同名字符串等价");
        }
        if (!observed.containsKey("value")) unverified.add(label + " 缺少值观察");
        else if (!sameValue(observed.get("value"), value(cell))) failures.add(label + " 值或值类型不一致");
    }

    private static Object value(XSSFCell cell) {
        if (cell == null) return "";
        CellType type = cell.getCellType() == CellType.FORMULA ? cell.getCachedFormulaResultType() : cell.getCellType();
        switch (type) {
            case STRING:
                if (cell.getCellType() == CellType.FORMULA) return cell.getStringCellValue();
                org.openxmlformats.schemas.spreadsheetml.x2006.main.CTRst original = cell.getRichStringCellValue().getCTRst();
                org.openxmlformats.schemas.spreadsheetml.x2006.main.CTRst text = (org.openxmlformats.schemas.spreadsheetml.x2006.main.CTRst) original.copy();
                if (text.isSetT()) text.setT(spreadsheetText(text.getT(), original.getDomNode()));
                for (int i = 0; i < text.sizeOfRArray(); i++)
                    text.getRArray(i).setT(spreadsheetText(text.getRArray(i).getT(), original.getRArray(i).getDomNode()));
                return new org.apache.poi.xssf.usermodel.XSSFRichTextString(text).getString();
            case NUMERIC: return cell.getNumericCellValue();
            case BOOLEAN: return cell.getBooleanCellValue();
            case ERROR: return FormulaError.forInt(cell.getErrorCellValue()).getString();
            case BLANK: return "";
            default: return null;
        }
    }

    private static String spreadsheetText(String value, Node container) {
        Node text = null;
        for (Node node = container.getFirstChild(); node != null; node = node.getNextSibling())
            if ("t".equals(node.getLocalName()) && SPREADSHEET_NS.equals(node.getNamespaceURI())) text = node;
        for (Node node = text; node instanceof Element; node = node.getParentNode()) {
            Element element = (Element) node;
            if (element.hasAttributeNS("http://www.w3.org/XML/1998/namespace", "space")) {
                if ("preserve".equals(element.getAttributeNS("http://www.w3.org/XML/1998/namespace", "space"))) return value;
                break;
            }
        }
        int start = 0, end = value.length();
        while (start < end && (value.charAt(start) == ' ' || value.charAt(start) == '\r' || value.charAt(start) == '\n')) start++;
        while (end > start && (value.charAt(end - 1) == ' ' || value.charAt(end - 1) == '\r' || value.charAt(end - 1) == '\n')) end--;
        return value.substring(start, end);
    }

    private static void compareTextRuns(JSONObject observed, XSSFCell cell, XSSFFont base, XSSFWorkbook book,
            String label, JSONArray failures, JSONArray unverified, OfficeVerificationScope scope, String address) {
        if (cell == null || cell.getCellType() != CellType.STRING) return;
        org.openxmlformats.schemas.spreadsheetml.x2006.main.CTRst rich = cell.getRichStringCellValue().getCTRst();
        JSONArray runs = observed.getJSONArray("textRuns");
        if (runs == null) {
            if (rich.sizeOfRArray() > 0) unverified.add(label + " 缺少富文本字符格式观察");
            return;
        }
        StringBuilder text = new StringBuilder();
        for (Object entry : runs) {
            if (!(entry instanceof JSONObject)) { failures.add(label + " 字符观察无效"); return; }
            JSONObject run = (JSONObject) entry;
            if (!(run.get("text") instanceof String) || run.getIntValue("start") != text.length()
                    || !run.containsKey("start") || !run.containsKey("end")) { failures.add(label + " 字符观察偏移无效"); return; }
            text.append(run.getString("text"));
            if (run.getIntValue("end") != text.length()) { failures.add(label + " 字符观察偏移无效"); return; }
        }
        String savedText = (String) value(cell);
        if (!text.toString().equals(savedText)) { failures.add(label + " 字符观察未覆盖完整文字"); return; }
        int offset = 0, observedIndex = 0;
        int count = Math.max(1, rich.sizeOfRArray());
        for (int index = 0; index < count; index++) {
            XSSFFont font = base;
            String content = savedText;
            if (rich.sizeOfRArray() > 0) {
                org.openxmlformats.schemas.spreadsheetml.x2006.main.CTRElt run = rich.getRArray(index);
                org.openxmlformats.schemas.spreadsheetml.x2006.main.CTRst part = org.openxmlformats.schemas.spreadsheetml.x2006.main.CTRst.Factory.newInstance();
                part.setT(spreadsheetText(run.getT(), run.getDomNode()));
                content = new org.apache.poi.xssf.usermodel.XSSFRichTextString(part).getString();
                if (run.isSetRPr()) {
                    org.openxmlformats.schemas.spreadsheetml.x2006.main.CTRPrElt properties = run.getRPr();
                    org.openxmlformats.schemas.spreadsheetml.x2006.main.CTFont merged = (org.openxmlformats.schemas.spreadsheetml.x2006.main.CTFont) base.getCTFont().copy();
                    if (properties.sizeOfBArray() > 0) merged.setBArray(properties.getBArray());
                    if (properties.sizeOfIArray() > 0) merged.setIArray(properties.getIArray());
                    if (properties.sizeOfRFontArray() > 0) merged.setNameArray(properties.getRFontArray());
                    if (properties.sizeOfSzArray() > 0) merged.setSzArray(properties.getSzArray());
                    if (properties.sizeOfColorArray() > 0) merged.setColorArray(properties.getColorArray());
                    if (properties.sizeOfUArray() > 0) merged.setUArray(properties.getUArray());
                    if (properties.sizeOfStrikeArray() > 0) merged.setStrikeArray(properties.getStrikeArray());
                    if (properties.sizeOfVertAlignArray() > 0) merged.setVertAlignArray(properties.getVertAlignArray());
                    font = new XSSFFont(merged, 0, book.getStylesSource().getIndexedColors());
                    font.setThemesTable(book.getTheme());
                }
            }
            JSONObject actual = new JSONObject();
            actual.put("bold",font.getBold()); actual.put("italic",font.getItalic());
            actual.put("font",font.getFontName()); actual.put("size",font.getCTFont().sizeOfSzArray() == 0 ? 11 : font.getCTFont().getSzArray(0).getVal());
            actual.put("color",font.getCTFont().sizeOfColorArray() == 0 ? "#000000" : color(font.getXSSFColor()));
            actual.put("strike",font.getStrikeout());
            actual.put("underline",font.getCTFont().sizeOfUArray() == 0 ? "none" : font.getCTFont().getUArray(0).getVal().toString());
            actual.put("vertical",font.getCTFont().sizeOfVertAlignArray() == 0 ? "baseline" : font.getCTFont().getVertAlignArray(0).getVal().toString());
            int end = offset + content.length();
            while (observedIndex < runs.size() && runs.getJSONObject(observedIndex).getIntValue("end") <= offset) observedIndex++;
            for (int i = observedIndex; i < runs.size(); i++) {
                JSONObject run = runs.getJSONObject(i);
                if (run.getIntValue("start") >= end) break;
                JSONObject format = run.getJSONObject("format");
                if (format == null) { unverified.add(label + " 缺少字符属性"); continue; }
                for (String key : actual.keySet()) {
                    if ("color".equals(key) && !scope.changed(address, null, key)) continue;
                    if (format.get(key) == null || actual.get(key) == null) { unverified.add(label + " 字符 " + offset + " 的 " + key + " 未完整观察或解析"); continue; }
                    if ("color".equals(key) && format.getJSONObject("colorSource") != null)
                        compareColorSource(format.getJSONObject("colorSource"),font.getXSSFColor(),label + " 字符 " + offset,failures,unverified);
                    else if (!(actual.get(key) instanceof Number ? sameValue(format.get(key),actual.get(key))
                            : actual.getString(key).equalsIgnoreCase(format.getString(key)))) failures.add(label + " 字符 " + offset + " 的 " + key + " 不一致");
                }
                for (String key : format.keySet()) if (!actual.containsKey(key) && !"colorSource".equals(key) && format.get(key) != null)
                    unverified.add(label + " 字符属性尚未覆盖：" + key);
            }
            offset = end;
        }
    }

    private static boolean sameValue(Object expected, Object actual) {
        if (expected instanceof Number && actual instanceof Number) {
            double a = ((Number) expected).doubleValue(), b = ((Number) actual).doubleValue();
            return Double.isFinite(a) && Double.isFinite(b) && a == b;
        }
        return java.util.Objects.equals(expected, actual);
    }

    private static String formulaIdentity(String formula) {
        if (formula == null) return null;
        StringBuilder result = new StringBuilder();
        char quote = 0;
        for (int i = 0; i < formula.length(); i++) {
            char value = formula.charAt(i);
            if (quote != 0) {
                result.append(value);
                if (value == quote) {
                    if (i + 1 < formula.length() && formula.charAt(i + 1) == quote) result.append(formula.charAt(++i));
                    else quote = 0;
                }
            } else {
                // Functions and cell references are case insensitive; quoted text remains exact.
                if (value == '"' || value == '\'') quote = value;
                result.append(value >= 'a' && value <= 'z' ? (char) (value - 'a' + 'A') : value);
            }
        }
        return result.toString();
    }

    private static void compareFormat(JSONObject observed, XSSFCellStyle style, XSSFWorkbook workbook, String label, JSONArray failures, JSONArray unverified, OfficeVerificationScope scope, String address) {
        if (observed == null) { unverified.add(label + " 缺少格式观察"); return; }
        boolean gradient = workbook.getStylesSource().getFillAt(Math.toIntExact(style.getCoreXf().getFillId())).getCTFill().isSetGradientFill();
        String fillType = gradient ? "gradient" : style.getFillPattern() == FillPatternType.NO_FILL ? "none"
                : style.getFillPattern() == FillPatternType.SOLID_FOREGROUND ? "solid" : "pattern";
        String observedFillType = observed.getString("fillType");
        boolean complexFill = "pattern".equals(fillType) || "gradient".equals(fillType)
                || "pattern".equals(observedFillType) || "gradient".equals(observedFillType);
        if (observed.containsKey("fill") || observed.containsKey("fillType")) {
            if (!java.util.Arrays.asList("none", "solid", "pattern", "gradient").contains(observedFillType))
                unverified.add(label + " 的填充类型观察无效");
            else if (!observedFillType.equals(fillType))
                failures.add(label + " 填充类型或有无填充不一致");
            else if ("solid".equals(observedFillType) && observed.get("fill") == null && scope.changed(address, null, "fill"))
                unverified.add(label + " 缺少纯色填充颜色观察");
            if (complexFill && scope.changed(address, null, "fill")) unverified.add(label + " 的网纹或渐变填充细节尚未覆盖");
        }
        XSSFFont font = style.getFont();
        JSONObject actual = new JSONObject();
        actual.put("bold", font.getBold()); actual.put("italic", font.getItalic());
        actual.put("strike", font.getStrikeout());
        actual.put("underline", font.getCTFont().sizeOfUArray() == 0 ? "none" : font.getCTFont().getUArray(0).getVal().toString());
        actual.put("vertical", font.getCTFont().sizeOfVertAlignArray() == 0 ? "baseline" : font.getCTFont().getVertAlignArray(0).getVal().toString());
        actual.put("font", font.getFontName());
        actual.put("size", font.getCTFont().sizeOfSzArray() == 0 ? 11 : font.getCTFont().getSzArray(0).getVal());
        // An omitted font color is default black; an explicit unresolved color is not.
        actual.put("color", font.getCTFont().sizeOfColorArray() == 0 ? "#000000" : color(font.getXSSFColor()));
        if (style.getFillPattern() == FillPatternType.SOLID_FOREGROUND) actual.put("fill", color(style.getFillForegroundXSSFColor()));
        actual.put("numberFormat", style.getDataFormatString());
        CTCellAlignment nativeAlignment = style.getCoreXf().getAlignment();
        // The pinned editor loads the local alignment record independently of applyAlignment.
        // POI gates its horizontal and vertical getters on that flag.
        actual.put("locked", style.getLocked());
        actual.put("wrapText", nativeAlignment != null && nativeAlignment.getWrapText());
        actual.put("alignmentInherited", style.getCoreXf().isSetApplyAlignment() && !style.getCoreXf().getApplyAlignment());
        actual.put("verticalAlignment", nativeAlignment != null && nativeAlignment.isSetVertical() ? nativeAlignment.getVertical().toString() : "bottom");
        actual.put("alignment", nativeAlignment != null && nativeAlignment.isSetHorizontal() ? nativeAlignment.getHorizontal().toString() : "general");
        actual.put("textRotation", nativeAlignment != null && nativeAlignment.isSetTextRotation() ? nativeAlignment.getTextRotation() : 0);
        actual.put("indent", nativeAlignment != null ? nativeAlignment.getIndent() : 0);
        actual.put("shrinkToFit", nativeAlignment != null && nativeAlignment.getShrinkToFit());
        actual.put("readingOrder", nativeAlignment != null ? nativeAlignment.getReadingOrder() : 0);
        for (String key : observed.keySet()) {
            if ("fillType".equals(key) || "fill".equals(key) && complexFill) continue;
            if (observed.get(key) == null) continue;
            if ("numberFormatId".equals(key)) continue;
            if ("numberFormat".equals(key) && observed.get("numberFormatId") != null) {
                int id = observed.getIntValue("numberFormatId");
                if (id < 0 || id >= 164 || id != (style.getDataFormat() & 65535))
                    failures.add(label + " 内置数字格式身份不一致");
                continue;
            }
            if ("colorSource".equals(key) || "fillSource".equals(key)) continue;
            if (("color".equals(key) || "fill".equals(key)) && !scope.changed(address, null, key)) continue;
            if (("color".equals(key) || "fill".equals(key)) && observed.getJSONObject(key + "Source") != null) {
                compareColorSource(observed.getJSONObject(key + "Source"), "color".equals(key) ? font.getXSSFColor()
                        : style.getFillForegroundXSSFColor(), label + " 的 " + key, failures, unverified);
                continue;
            }
            if ("borders".equals(key)) { borders(observed.getJSONObject(key), style, label, failures, unverified); continue; }
            if (!actual.containsKey(key) || actual.get(key) == null) {
                unverified.add(label + " 的 " + key + " 无法从快照可靠解析"); continue;
            }
            boolean same = "size".equals(key) ? sameValue(observed.get(key), actual.get(key))
                    : "numberFormat".equals(key) ? observed.getString(key).equals(actual.getString(key))
                    : observed.getString(key).equalsIgnoreCase(actual.getString(key));
            if (!same) failures.add(label + " 的 " + key + " 与实时格式不一致");
        }
    }

    private static void borders(JSONObject observed, XSSFCellStyle style, String label, JSONArray failures, JSONArray unverified) {
        String[] sides = {"top", "right", "bottom", "left"};
        org.apache.poi.ss.usermodel.BorderStyle[] styles = {style.getBorderTop(), style.getBorderRight(), style.getBorderBottom(), style.getBorderLeft()};
        XSSFColor[] colors = {style.getTopBorderXSSFColor(), style.getRightBorderXSSFColor(), style.getBottomBorderXSSFColor(), style.getLeftBorderXSSFColor()};
        for (String key : observed.keySet())
            if (!java.util.Arrays.asList(sides).contains(key)) unverified.add(label + " 的边框方向未覆盖：" + key);
        for (int i = 0; i < sides.length; i++) {
            JSONObject edge = observed.getJSONObject(sides[i]);
            if (edge == null) continue;
            String saved = styles[i].name().replace("_", "").toLowerCase(Locale.ROOT);
            if ("slanteddashdot".equals(saved)) saved = "slantdashdot";
            String expected = edge.getString("style");
            if (expected == null || "unknown".equals(expected)) unverified.add(label + " 的 " + sides[i] + " 边框缺少有效样式观察");
            else if (!saved.equals(expected.toLowerCase(Locale.ROOT))) failures.add(label + " 的 " + sides[i] + " 边框样式不一致");
            if ("none".equals(saved)) continue;
            String kind = edge.getString("colorKind");
            if (kind != null) {
                String savedKind = borderColorKind(colors[i]);
                if ("unknown".equals(kind)) {
                    unverified.add(label + " 的 " + sides[i] + " 边框颜色声明无法可靠解析");
                    continue;
                }
                if (!kind.equals(savedKind)) {
                    failures.add(label + " 的 " + sides[i] + " 边框颜色来源不一致");
                    continue;
                }
            }
            if (edge.get("color") != null) {
                if (edge.getJSONObject("colorSource") != null) {
                    compareColorSource(edge.getJSONObject("colorSource"), colors[i], label + " 的 " + sides[i] + " 边框", failures, unverified);
                    continue;
                }
                String rgb = color(colors[i]);
                if (rgb == null) unverified.add(label + " 的 " + sides[i] + " 边框颜色无法可靠解析");
                else if (!rgb.equalsIgnoreCase(edge.getString("color"))) failures.add(label + " 的 " + sides[i] + " 边框颜色不一致");
            }
        }
    }

    private static String borderColorKind(XSSFColor color) {
        if (color == null) return "omitted";
        if (color.isAuto()) return "automatic";
        if (color.isIndexed() && color.getIndexed() == 64) return "systemForeground";
        return color.isThemed() || color.isIndexed() || color.getCTColor().isSetRgb() ? "explicit" : "unknown";
    }

    private static void dimensions(JSONObject document, XSSFSheet sheet, CellRangeAddress range, JSONArray failures, JSONArray unverified) {
        if (document.getBooleanValue("dimensionsTruncated")) unverified.add("行列尺寸观察被截断");
        JSONObject sheetFormat = document.getJSONObject("sheetFormat");
        if (sheetFormat != null) {
            if (!sheetFormat.containsKey("nativeDefaultRowHeight")) unverified.add("缺少工作表原生默认行高观察");
            else {
                Object value = sheetFormat.get("nativeDefaultRowHeight");
                // A non-custom default is a font-derived layout cache, not the source Editor.bin default.
                // Only hkh()'s explicit custom default has a live observation to compare with saved bytes.
                if (value != null) {
                    if (!(value instanceof Number) || !Double.isFinite(((Number) value).doubleValue())
                            || !sheetFormat.getBooleanValue("defaultRowCustomHeight")
                            || !sheet.getCTWorksheet().isSetSheetFormatPr()
                            || ((Number) value).doubleValue() != sheet.getCTWorksheet().getSheetFormatPr().getDefaultRowHeight())
                        failures.add("工作表自定义默认行高不一致");
                } else if (sheetFormat.getBooleanValue("defaultRowCustomHeight"))
                    unverified.add("缺少工作表自定义默认行高观察");
            }
            boolean custom = sheet.getCTWorksheet().isSetSheetFormatPr() && sheet.getCTWorksheet().getSheetFormatPr().getCustomHeight();
            flag(sheetFormat, "defaultRowCustomHeight", custom, "工作表默认行", failures);
        }
        for (String axis : new String[]{"rows", "columns"}) {
            JSONArray observed = document.getJSONArray(axis);
            if (observed == null) continue;
            boolean rowAxis = "rows".equals(axis);
            int first = rowAxis ? range.getFirstRow() : range.getFirstColumn();
            int last = rowAxis ? range.getLastRow() : range.getLastColumn();
            Set<Integer> seen = new HashSet<>();
            if (observed.size() > 1000) throw new IllegalArgumentException("At most 1000 observed dimensions per axis are supported");
            if (observed.size() != last - first + 1) unverified.add(axis + " 观察未覆盖整个读取区域");
            for (Object entry : observed) {
                JSONObject item = (JSONObject) entry;
                int index = item.getIntValue(rowAxis ? "row" : "column") - 1;
                String label = (rowAxis ? "行 " : "列 ") + (index + 1);
                if (index < first || index > last || !seen.add(index)) { failures.add(label + " 越出读取区域或重复"); continue; }
                if (rowAxis) {
                    XSSFRow row = sheet.getRow(index);
                    double height = row == null ? sheet.getDefaultRowHeightInPoints() : row.getHeightInPoints();
                    if (item.containsKey("nativeHeight")) {
                        Object expected = item.get("nativeHeight");
                        boolean savedHeight = row != null && row.getCTRow().isSetHt();
                        boolean automaticCache = item.getBooleanValue("autoHeight") && !item.getBooleanValue("customHeight");
                        // A pivot recalc can export the default height instead of the browser's automatic layout height.
                        boolean savedDefault = automaticCache && savedHeight && !row.getCTRow().getCustomHeight()
                                && sheet.getCTWorksheet().isSetSheetFormatPr()
                                && row.getCTRow().getHt() == sheet.getCTWorksheet().getSheetFormatPr().getDefaultRowHeight();
                        if (expected == null) {
                            if (savedHeight) failures.add(label + " 的原生行高缺省状态不一致");
                        } else if (!(expected instanceof Number) || !Double.isFinite(((Number) expected).doubleValue())
                                || !savedHeight && !automaticCache
                                || savedHeight && !savedDefault && ((Number) expected).doubleValue() != row.getCTRow().getHt()) {
                            failures.add(label + " 原生行高不一致（pt）");
                        }
                        if (sheetFormat == null) unverified.add(label + " 缺少工作表默认行高观察");
                        if (item.getBooleanValue("customHeight") && (expected == null || item.get("height") == null
                                || item.getDoubleValue("height") != item.getDoubleValue("nativeHeight")))
                            failures.add(label + " 的手动行高观察与原生行高不一致");
                    } else if (item.get("height") != null && (!Double.isFinite(item.getDoubleValue("height"))
                            || Math.abs(item.getDoubleValue("height") - height) > 0.05)) failures.add(label + " 高度不一致（pt）");
                    boolean hidden = row == null ? sheet.getCTWorksheet().isSetSheetFormatPr()
                            && sheet.getCTWorksheet().getSheetFormatPr().getZeroHeight() : row.getZeroHeight();
                    boolean custom = row != null && row.getCTRow().getCustomHeight();
                    flag(item, "hidden", hidden, label, failures); flag(item, "customHeight", custom, label, failures);
                    flag(item, "collapsed", row != null && row.getCTRow().getCollapsed(), label, failures);
                    outlineLevel(item, row == null ? 0 : row.getOutlineLevel(), label, failures);
                } else {
                    Element column = null;
                    Node raw = sheet.getCTWorksheet().getDomNode();
                    for (Node group = raw.getFirstChild(); group != null; group = group.getNextSibling())
                        if (group instanceof Element && "cols".equals(group.getLocalName()))
                            for (Node n = group.getFirstChild(); n != null; n = n.getNextSibling())
                                if (n instanceof Element && "col".equals(n.getLocalName())) {
                                    Element candidate = (Element) n;
                                    if (index + 1 >= Long.parseLong(candidate.getAttribute("min")) && index + 1 <= Long.parseLong(candidate.getAttribute("max"))) column = candidate;
                                }
                    flag(item, "hidden", column != null && xmlFlag(column, "hidden"), label, failures);
                    flag(item, "customWidth", column != null && xmlFlag(column, "customWidth"), label, failures);
                    flag(item, "bestFit", column != null && xmlFlag(column, "bestFit"), label, failures);
                    flag(item, "collapsed", column != null && xmlFlag(column, "collapsed"), label, failures);
                    outlineLevel(item, column != null && column.hasAttribute("outlineLevel") ? Integer.parseInt(column.getAttribute("outlineLevel")) : 0, label, failures);
                    if (item.containsKey("nativeWidth")) {
                        // The SDK serializes this double directly; CCol writes it as OOXML col/@width.
                        String saved = column == null || !column.hasAttribute("width") ? null : column.getAttribute("width");
                        Object expected = item.get("nativeWidth");
                        if (expected == null) {
                            if (saved != null) failures.add(label + " 的原生列宽缺省状态不一致");
                        } else if (!(expected instanceof Number) || !Double.isFinite(((Number) expected).doubleValue())) {
                            failures.add(label + " 的原生列宽观察无效");
                        } else if (saved == null || Double.parseDouble(saved) != ((Number) expected).doubleValue()) {
                            failures.add(label + " 的原生列宽与 OOXML 不一致");
                        }
                    } else if (item.get("width") != null) {
                        unverified.add(label + " 缺少 nativeWidth；UI 字符宽度不能直接与 OOXML 列宽比较");
                    }
                }
            }
        }
    }
    private static boolean xmlFlag(Element element, String key) {
        return "1".equals(element.getAttribute(key)) || "true".equals(element.getAttribute(key));
    }
    private static void outlineLevel(JSONObject item, int actual, String label, JSONArray failures) {
        if (item.containsKey("outlineLevel") && item.getIntValue("outlineLevel") != actual) failures.add(label + " 大纲级别不一致");
    }
    private static void flag(JSONObject observed, String key, boolean actual, String label, JSONArray failures) {
        if (observed.get(key) != null && observed.getBooleanValue(key) != actual) failures.add(label + " 的 " + key + " 不一致");
    }

    private static String color(XSSFColor color) {
        if (color == null || color.isAuto()) return null;
        // getRGBWithTint reads only stored RGB, bypassing the indexed palette. Resolve it first.
        byte[] rgb = color.getRGB();
        if (rgb == null || rgb.length != 3) return null;
        XSSFColor resolved = new XSSFColor(rgb, null);
        resolved.setTint(color.getTint());
        rgb = resolved.getRGBWithTint();
        return String.format("#%02X%02X%02X", rgb[0] & 255, rgb[1] & 255, rgb[2] & 255);
    }

    private static void compareColorSource(JSONObject observed, XSSFColor saved, String label, JSONArray failures, JSONArray unverified) {
        if (saved == null || saved.getRGB() == null) { unverified.add(label + " 的主题颜色无法从快照解析"); return; }
        byte[] rgb = saved.getRGB();
        String base = String.format("#%02X%02X%02X", rgb[0] & 255, rgb[1] & 255, rgb[2] & 255);
        if (!saved.isThemed() || observed.getIntValue("theme") != saved.getTheme()
                || observed.getDoubleValue("tint") != saved.getTint() || !base.equalsIgnoreCase(observed.getString("base")))
            failures.add(label + " 的基础颜色或明暗变换不一致");
    }
}
