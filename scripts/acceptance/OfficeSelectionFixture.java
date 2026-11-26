import java.awt.Color;
import java.awt.Dimension;
import java.awt.geom.Rectangle2D;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import org.apache.poi.common.usermodel.fonts.FontGroup;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xslf.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.poi.xwpf.usermodel.*;
import org.apache.xmlbeans.XmlObject;

/** Disposable documents for the native selection user journey. */
public final class OfficeSelectionFixture {
    private static final String FONT = "WenQuanYi Zen Hei";

    public static void main(String[] args) throws Exception {
        if (args.length != 2 || !args[0].matches("docx|pptx|xlsx")) {
            throw new IllegalArgumentException("Usage: OfficeSelectionFixture FORMAT OUTPUT");
        }
        try (OutputStream out = Files.newOutputStream(Paths.get(args[1]), StandardOpenOption.CREATE_NEW)) {
            switch (args[0]) {
                case "docx": word(out); break;
                case "pptx": slides(out); break;
                case "xlsx": workbook(out); break;
                default: throw new AssertionError(args[0]);
            }
        }
    }

    private static void paragraph(XWPFDocument doc, String value, int size, boolean heading) {
        XWPFParagraph paragraph = doc.createParagraph();
        paragraph.setSpacingAfter(180);
        XWPFRun run = paragraph.createRun();
        for (XWPFRun.FontCharRange slot : XWPFRun.FontCharRange.values()) run.setFontFamily(FONT, slot);
        run.setFontSize(size);
        run.setBold(heading);
        run.setColor(heading ? "224760" : "273745");
        run.setText(value);
    }

    private static void word(OutputStream out) throws Exception {
        try (XWPFDocument doc = new XWPFDocument()) {
            doc.getDocument().getBody().addNewSectPr().set(XmlObject.Factory.parse(
                "<xml-fragment xmlns:w='http://schemas.openxmlformats.org/wordprocessingml/2006/main'>"
                + "<w:pgSz w:w='11906' w:h='16838'/>"
                + "<w:pgMar w:top='1440' w:right='1440' w:bottom='1440' w:left='1440'"
                + " w:header='720' w:footer='720' w:gutter='0'/></xml-fragment>"));
            paragraph(doc, "青禾项目｜验收交接纪要", 22, true);
            paragraph(doc, "本期提醒", 15, true);
            paragraph(doc, "请在周四下班前提交验收材料。", 12, false);
            paragraph(doc, "口径说明：本期验收窗口延至周五下午三点。", 12, false);
            paragraph(doc, "历史记录（上期）", 15, true);
            paragraph(doc, "请在周四下班前提交验收材料。", 12, false);
            paragraph(doc, "归档说明：上期材料已归档，联系人为周宁。", 12, false);
            doc.write(out);
        }
    }

    private static void box(XSLFSlide slide, String value, double y, int size, boolean bold) {
        XSLFTextBox box = slide.createTextBox();
        box.setAnchor(new Rectangle2D.Double(52, y, 850, 58));
        XSLFTextRun run = box.setText(value);
        for (FontGroup slot : FontGroup.values()) run.setFontFamily(FONT, slot);
        run.setFontSize((double) size);
        run.setBold(bold);
        run.setFontColor(new Color(bold ? 0x224760 : 0x273745));
    }

    private static void slides(OutputStream out) throws Exception {
        try (XMLSlideShow deck = new XMLSlideShow()) {
            deck.setPageSize(new Dimension(960, 540));
            XSLFSlide current = deck.createSlide();
            box(current, "项目周报", 48, 32, true);
            box(current, "第47周｜联调已完成，验收材料待收齐。", 182, 21, false);
            box(current, "青禾项目｜交付组", 452, 14, false);
            XSLFSlide archive = deck.createSlide();
            box(archive, "项目周报", 48, 32, true);
            box(archive, "第46周｜上期记录已归档，供交接参考。", 182, 21, false);
            box(archive, "青禾项目｜交付组", 452, 14, false);
            deck.write(out);
        }
    }

    private static void workbook(OutputStream out) throws Exception {
        try (XSSFWorkbook book = new XSSFWorkbook()) {
            CellStyle header = book.createCellStyle();
            Font heading = book.createFont(); heading.setBold(true); header.setFont(heading);
            header.setFillForegroundColor(IndexedColors.LAVENDER.getIndex());
            header.setFillPattern(FillPatternType.SOLID_FOREGROUND);
            CellStyle status = book.createCellStyle();
            status.setFillForegroundColor(IndexedColors.LIGHT_GREEN.getIndex());
            status.setFillPattern(FillPatternType.SOLID_FOREGROUND);
            status.setAlignment(HorizontalAlignment.CENTER);
            CellStyle money = book.createCellStyle();
            money.setDataFormat(book.createDataFormat().getFormat("#,##0.00"));
            expenses(book.createSheet("当期费用"), header, status, money,
                new String[]{"联调连接线", "回归测试卡", "验收材料印制", "备件标签"},
                new int[]{3, 2, 5, 4}, new double[]{48.50, 88, 12, 6});
            expenses(book.createSheet("历史费用"), header, status, money,
                new String[]{"演示线材", "交接资料"}, new int[]{2, 3}, new double[]{28, 12.50});
            Sheet summary = book.createSheet("费用汇总");
            summary.setColumnWidth(0, 26 * 256);
            summary.setColumnWidth(1, 18 * 256);
            Row legend = summary.createRow(0);
            string(legend, 0, "青禾项目费用汇总", header);
            string(legend, 1, "金额（元）", header);
            Row total = summary.createRow(1);
            total.createCell(0).setCellValue("当期登记合计");
            formula(total, 1, "当期费用!E6", money);
            book.getCreationHelper().createFormulaEvaluator().evaluateAll();
            book.write(out);
        }
    }

    private static void string(Row row, int column, String value, CellStyle style) {
        Cell cell = row.createCell(column); cell.setCellStyle(style); cell.setCellValue(value);
    }

    private static void formula(Row row, int column, String value, CellStyle style) {
        Cell cell = row.createCell(column); cell.setCellStyle(style); cell.setCellFormula(value);
    }

    private static void expenses(Sheet sheet, CellStyle header, CellStyle status, CellStyle money,
                                 String[] items, int[] quantities, double[] prices) {
        int[] widths = {25, 10, 15, 16, 16};
        String[] labels = {"费用项目", "数量", "单价（元）", "状态", "金额（元）"};
        Row first = sheet.createRow(0);
        first.setHeightInPoints(26);
        for (int i = 0; i < labels.length; i++) {
            sheet.setColumnWidth(i, widths[i] * 256);
            string(first, i, labels[i], header);
        }
        for (int i = 0; i < items.length; i++) {
            Row row = sheet.createRow(i + 1);
            row.setHeightInPoints(24);
            row.createCell(0).setCellValue(items[i]);
            row.createCell(1).setCellValue(quantities[i]);
            Cell unit = row.createCell(2); unit.setCellStyle(money); unit.setCellValue(prices[i]);
            string(row, 3, "待复核", status);
            formula(row, 4, "B" + (i + 2) + "*C" + (i + 2), money);
        }
        Row total = sheet.createRow(items.length + 1);
        string(total, 0, "登记合计", header);
        formula(total, 4, "SUM(E2:E" + (items.length + 1) + ")", money);
    }
}
