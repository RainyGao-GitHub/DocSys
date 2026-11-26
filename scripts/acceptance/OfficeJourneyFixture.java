import java.awt.Color;
import java.awt.Dimension;
import java.awt.Graphics2D;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import javax.imageio.ImageIO;
import org.apache.poi.common.usermodel.fonts.FontGroup;
import org.apache.poi.sl.usermodel.PictureData.PictureType;
import org.apache.poi.sl.usermodel.Placeholder;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xslf.usermodel.*;
import org.apache.poi.xssf.usermodel.*;
import org.apache.poi.xwpf.usermodel.*;

/** Disposable Chinese business documents for independent journey acceptance. */
public class OfficeJourneyFixture {
    private static final String FONT = "WenQuanYi Zen Hei";

    public static void main(String[] args) throws Exception {
        if (args.length != 2 || !(args[0].equals("pptx") || args[0].equals("xlsx") || args[0].equals("docx"))) {
            throw new IllegalArgumentException("Usage: OfficeJourneyFixture FORMAT OUTPUT (pptx|xlsx|docx)");
        }
        Path output = Paths.get(args[1]);
        try (OutputStream stream = Files.newOutputStream(output, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            if (args[0].equals("pptx")) pptx(stream);
            else if (args[0].equals("xlsx")) xlsx(stream);
            else docx(stream);
        }
        System.out.println("{\"created\":true,\"format\":\"" + args[0] + "\"}");
    }

    private static void text(XSLFTextShape box, String value, double size, boolean bold) {
        box.setText(value);
        for (XSLFTextParagraph paragraph : box.getTextParagraphs()) {
            for (XSLFTextRun run : paragraph.getTextRuns()) {
                run.setFontFamily(FONT, FontGroup.LATIN);
                run.setFontFamily(FONT, FontGroup.EAST_ASIAN);
                run.setFontFamily(FONT, FontGroup.COMPLEX_SCRIPT);
                run.setFontSize(size);
                run.setBold(bold);
                run.setFontColor(new Color(0x243746));
            }
        }
    }

    private static void pptx(OutputStream output) throws Exception {
        try (XMLSlideShow deck = new XMLSlideShow()) {
            deck.setPageSize(new Dimension(960, 540));
            String[] titles = {"青禾项目周报", "本周进展", "已取消的旧方案", "费用概览",
                    "风险与应对", "本周进展", "下周安排", "附录：指标口径"};
            String[] bodies = {
                "2026年11月12日\n项目负责人：林晨\n汇报范围：研发、验收与费用管理",
                "接口联调已完成首轮验证。\n新增问题已登记，责任人将在周五前反馈。\n验收环境已就绪，测试数据正在复核。",
                "原计划采购独立演示终端。\n经评审决定复用现有设备，该方案已取消。\n相关采购申请不再执行。",
                "本周费用以测试材料和会议支持为主。\n支出均已关联凭证，采购需按预算审批。",
                "外部接口响应时间仍有波动。\n林晨负责补充超时记录，周宁负责回归验证。\n关键问题在发布评审前完成复核。",
                "旧版进展记录：演示终端询价已完成。\n此页为重复的历史记录，尚未清理。\n不作为本周验收结论。",
                "11月15日完成接口联调。\n11月16日开展验收回归。\n11月18日组织发布评审。",
                "完成率按已验收事项数除以计划事项数计算。\n费用按含税金额统计，取消项不计入执行支出。\n问题关闭以回归记录和负责人确认为准。"};
            for (int i = 0; i < titles.length; i++) {
                XSLFSlide slide = deck.createSlide();
                XSLFTextBox title = slide.createTextBox();
                title.setAnchor(new Rectangle2D.Double(48, 34, 864, 64));
                text(title, titles[i], 30, true);
                XSLFTextBox body = slide.createTextBox();
                body.setAnchor(new Rectangle2D.Double(48, 120, 864, i == 3 ? 110 : 240));
                text(body, bodies[i], 21, false);
                XSLFTextBox footer = slide.createTextBox();
                footer.setAnchor(new Rectangle2D.Double(48, 482, 864, 28));
                text(footer, "青禾项目　内部周会资料", 12, false);
                XSLFNotes notes = deck.getNotesSlide(slide);
                XSLFTextShape note = null;
                for (XSLFShape shape : new java.util.ArrayList<XSLFShape>(notes.getShapes())) {
                    if (shape instanceof XSLFTextShape && ((XSLFTextShape) shape).getTextType() == Placeholder.BODY) {
                        note = (XSLFTextShape) shape;
                    } else if (shape instanceof XSLFTextShape) {
                        ((XSLFTextShape) shape).clearText();
                    }
                }
                if (note == null) throw new IllegalStateException("Notes template must contain a body placeholder");
                text(note, "讲解提示：" + titles[i] + "。请结合本页记录说明进展和后续安排。", 16, false);
                if (i == 1) {
                    BufferedImage image = new BufferedImage(320, 96, BufferedImage.TYPE_INT_RGB);
                    Graphics2D graphics = image.createGraphics();
                    graphics.setColor(new Color(0xF1F6F3));
                    graphics.fillRect(0, 0, 320, 96);
                    graphics.setColor(new Color(0x33866A));
                    graphics.fillRoundRect(20, 30, 180, 36, 12, 12);
                    graphics.setColor(new Color(0xB6D7C8));
                    graphics.fillRoundRect(210, 30, 90, 36, 12, 12);
                    graphics.dispose();
                    ByteArrayOutputStream png = new ByteArrayOutputStream();
                    ImageIO.write(image, "png", png);
                    slide.createPicture(deck.addPicture(png.toByteArray(), PictureType.PNG))
                            .setAnchor(new Rectangle2D.Double(48, 370, 320, 96));
                }
                if (i == 3) {
                    XSLFTable table = slide.createTable();
                    table.setAnchor(new Rectangle2D.Double(48, 254, 720, 156));
                    String[][] values = {{"费用项目", "金额（元）", "说明"},
                            {"测试材料", "360.00", "联调耗材"}, {"会议支持", "240.00", "评审资料与场地"}};
                    for (String[] valuesRow : values) {
                        XSLFTableRow row = table.addRow();
                        row.setHeight(52);
                        for (String value : valuesRow) text(row.addCell(), value, 18, table.getNumberOfRows() == 1);
                    }
                    for (int c = 0; c < 3; c++) table.setColumnWidth(c, 240);
                }
            }
            deck.write(output);
        }
    }

    private static void xlsx(OutputStream output) throws Exception {
        try (XSSFWorkbook book = new XSSFWorkbook()) {
            XSSFFont font = book.createFont();
            font.setFontName(FONT);
            font.setFontHeightInPoints((short) 11);
            XSSFFont bold = book.createFont();
            bold.setFontName(FONT);
            bold.setFontHeightInPoints((short) 11);
            bold.setBold(true);
            XSSFCellStyle normal = book.createCellStyle();
            normal.setFont(font);
            XSSFCellStyle header = book.createCellStyle();
            header.setFont(bold);
            header.setFillForegroundColor(IndexedColors.LIGHT_GREEN.getIndex());
            header.setFillPattern(FillPatternType.SOLID_FOREGROUND);
            XSSFCellStyle money = book.createCellStyle();
            money.cloneStyleFrom(normal);
            money.setDataFormat(book.createDataFormat().getFormat("#,##0.00"));
            XSSFSheet detail = book.createSheet("明细");
            String[] headers = {"编号", "项目", "类别", "状态", "数量", "单价", "小计"};
            XSSFRow first = detail.createRow(0);
            first.setHeightInPoints(28);
            for (int c = 0; c < headers.length; c++) {
                first.createCell(c).setCellValue(headers[c]);
                first.getCell(c).setCellStyle(header);
                detail.setColumnWidth(c, (c == 1 ? 26 : c == 2 ? 18 : 14) * 256);
            }
            String[] projects = {"联调连接线", "旧终端租赁", "验收资料印制", "测试存储卡",
                    "外部展板制作", "评审场地支持", "备用设备运输", "会议饮用水", "归档文件夹"};
            String[] categories = {"研发材料", "设备服务", "资料印制", "研发材料", "宣传制作",
                    "会议服务", "物流服务", "会议服务", "办公用品"};
            int[] quantities = {4, 2, 30, 3, 2, 1, 1, 24, 10};
            double[] prices = {35, 260, 4.5, 68, 180, 300, 120, 2.5, 8};
            for (int i = 0; i < projects.length; i++) {
                XSSFRow row = detail.createRow(i + 1);
                row.setHeightInPoints(24);
                for (int c = 0; c < 7; c++) row.createCell(c).setCellStyle(c >= 5 ? money : normal);
                row.getCell(0).setCellValue(String.format(java.util.Locale.ROOT, "QH-%03d", i + 1));
                row.getCell(1).setCellValue(projects[i]);
                row.getCell(2).setCellValue(categories[i]);
                row.getCell(3).setCellValue(i == 1 || i == 4 || i == 6 ? "已取消" : "已确认");
                row.getCell(4).setCellValue(quantities[i]);
                row.getCell(5).setCellValue(prices[i]);
                row.getCell(6).setCellFormula("E" + (i + 2) + "*F" + (i + 2));
            }
            XSSFRow total = detail.createRow(10);
            total.setHeightInPoints(26);
            total.createCell(0).setCellValue("合计");
            total.getCell(0).setCellStyle(header);
            total.createCell(6).setCellFormula("SUM(G2:G10)");
            total.getCell(6).setCellStyle(money);
            detail.createFreezePane(0, 1);
            XSSFSheet notes = book.createSheet("备注");
            notes.setColumnWidth(0, 70 * 256);
            notes.createRow(0).createCell(0).setCellValue("青禾项目费用登记：请保留凭证，取消项不计入执行预算。");
            notes.createRow(1).createCell(0).setCellValue(42);
            notes.createRow(2).createCell(0).setCellValue(true);
            for (org.apache.poi.ss.usermodel.Row row : notes) row.getCell(0).setCellStyle(normal);
            XSSFSheet summary = book.createSheet("汇总");
            summary.setColumnWidth(0, 26 * 256);
            summary.setColumnWidth(1, 20 * 256);
            summary.createRow(0).createCell(0).setCellValue("青禾项目费用汇总");
            summary.getRow(0).getCell(0).setCellStyle(header);
            summary.createRow(1).createCell(0).setCellValue("执行费用（元）");
            summary.getRow(1).getCell(0).setCellStyle(normal);
            summary.getRow(1).createCell(1).setCellFormula("明细!G11");
            summary.getRow(1).getCell(1).setCellStyle(money);
            for (int index = 0; index < book.getNumberOfSheets(); index++) {
                book.getSheetAt(index).getPrintSetup().setPaperSize(PrintSetup.A4_PAPERSIZE);
            }
            book.getCreationHelper().createFormulaEvaluator().evaluateAll();
            book.write(output);
        }
    }

    private static void paragraph(XWPFDocument document, String value, int size, boolean bold) {
        XWPFRun run = document.createParagraph().createRun();
        run.setFontFamily(FONT);
        run.setFontSize(size);
        run.setBold(bold);
        run.setText(value);
    }

    private static void docx(OutputStream output) throws Exception {
        try (XWPFDocument document = new XWPFDocument()) {
            org.openxmlformats.schemas.wordprocessingml.x2006.main.CTSectPr section = document.getDocument().getBody().addNewSectPr();
            // The bundled POI schema jar omits CTPageSz/CTPageMar interfaces.
            section.set(org.apache.xmlbeans.XmlObject.Factory.parse(
                    "<xml-fragment xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\">"
                    + "<w:pgSz w:w=\"11906\" w:h=\"16838\"/>"
                    + "<w:pgMar w:top=\"1440\" w:right=\"1440\" w:bottom=\"1440\" w:left=\"1440\""
                    + " w:header=\"720\" w:footer=\"720\" w:gutter=\"0\"/></xml-fragment>"));
            paragraph(document, "青禾项目周会纪要", 22, true);
            paragraph(document, "日期：2026年11月12日", 11, false);
            paragraph(document, "本周按原计划推进。", 12, false);
            XWPFTable table = document.createTable(4, 3);
            table.setWidth(9000);
            table.setTopBorder(XWPFTable.XWPFBorderType.SINGLE, 4, 0, "000000");
            table.setBottomBorder(XWPFTable.XWPFBorderType.SINGLE, 4, 0, "000000");
            table.setLeftBorder(XWPFTable.XWPFBorderType.SINGLE, 4, 0, "000000");
            table.setRightBorder(XWPFTable.XWPFBorderType.SINGLE, 4, 0, "000000");
            table.setInsideHBorder(XWPFTable.XWPFBorderType.SINGLE, 4, 0, "000000");
            table.setInsideVBorder(XWPFTable.XWPFBorderType.SINGLE, 4, 0, "000000");
            org.openxmlformats.schemas.wordprocessingml.x2006.main.CTTblGrid grid = table.getCTTbl().addNewTblGrid();
            for (int c = 0; c < 3; c++) grid.addNewGridCol().setW(java.math.BigInteger.valueOf(3000));
            String[][] values = {{"事项", "负责人", "截止日期"},
                    {"接口联调", "林晨", "11月15日"}, {"验收回归", "周宁", "11月16日"},
                    {"发布评审", "陈予", "11月18日"}};
            for (int r = 0; r < 4; r++) for (int c = 0; c < 3; c++) {
                XWPFTableCell cell = table.getRow(r).getCell(c);
                cell.setWidth("3000");
                XWPFRun run = cell.getParagraphs().get(0).createRun();
                run.setFontFamily(FONT);
                run.setFontSize(11);
                run.setBold(r == 0);
                run.setText(values[r][c]);
            }
            paragraph(document, "预算上限为8000元，未经评审不得增加采购。", 12, false);
            document.write(output);
        }
    }
}
