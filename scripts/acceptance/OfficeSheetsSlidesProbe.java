import java.awt.Color;
import java.awt.Dimension;
import java.awt.geom.Rectangle2D;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.poi.sl.usermodel.PaintStyle;
import org.apache.poi.sl.usermodel.TextParagraph.TextAlign;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.HorizontalAlignment;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.xslf.usermodel.*;
import org.apache.poi.xssf.usermodel.*;
import com.alibaba.fastjson.JSON;

/** Synthetic fixtures and independent, read-only persisted OOXML inspection. */
public class OfficeSheetsSlidesProbe {
    public static void main(String[] args) throws Exception {
        if (args.length != 2) throw new IllegalArgumentException("create DIRECTORY | read FILE");
        Path target = Paths.get(args[1]);
        if ("create".equals(args[0])) {
            Files.createDirectories(target);
            workbook(target.resolve("fixture.xlsx"));
            presentation(target.resolve("fixture.pptx"));
            System.out.println("{\"created\":true}");
        } else if ("read".equals(args[0])) {
            System.out.println(JSON.toJSONString(args[1].endsWith(".xlsx") ? readWorkbook(target) : readPresentation(target)));
        } else throw new IllegalArgumentException("Unknown action");
    }

    private static void workbook(Path file) throws Exception {
        try (XSSFWorkbook book = new XSSFWorkbook()) {
            XSSFSheet data = book.createSheet("Data");
            for (int r = 0; r < 6; r++) data.createRow(r);
            data.getRow(0).createCell(0).setCellValue("Office collaboration 中文 😀");
            data.getRow(1).createCell(0).setCellValue("Amount");
            data.getRow(1).createCell(1).setCellValue(42);
            data.getRow(1).createCell(2).setCellValue(true);
            data.getRow(2).createCell(1).setCellFormula("B2*2");
            data.getRow(3).createCell(0).setCellValue("Human elsewhere");
            data.getRow(4).createCell(0).setCellValue("Conflict target");
            data.getRow(5).createCell(0).setCellValue("Reopen undo target");
            XSSFCellStyle title = book.createCellStyle();
            XSSFFont font = book.createFont();
            font.setFontName("Arial"); font.setFontHeightInPoints((short) 18); font.setBold(true);
            title.setFont(font); data.getRow(0).getCell(0).setCellStyle(title);
            XSSFCellStyle number = book.createCellStyle();
            number.setDataFormat(book.createDataFormat().getFormat("0.00"));
            number.setAlignment(HorizontalAlignment.RIGHT);
            data.getRow(1).getCell(1).setCellStyle(number);
            for (int c = 0; c < 4; c++) data.setColumnWidth(c, c == 0 ? 42 * 256 : 20 * 256);
            XSSFSheet other = book.createSheet("Other");
            other.createRow(0).createCell(0).setCellValue("Other sheet preserved");
            other.getRow(0).createCell(1).setCellValue(7);
            book.getCreationHelper().createFormulaEvaluator().evaluateAll();
            try (OutputStream output = Files.newOutputStream(file)) { book.write(output); }
        }
    }

    private static void presentation(Path file) throws Exception {
        try (XMLSlideShow deck = new XMLSlideShow()) {
            deck.setPageSize(new Dimension(960, 540));
            XSLFSlide first = deck.createSlide();
            textBox(first, "Original title 中文 😀", 35, 40, true, false, Color.BLUE, TextAlign.LEFT);
            textBox(first, "Human elsewhere", 165, 24, false, true, new Color(0x445566), TextAlign.LEFT);
            textBox(first, "Conflict target", 300, 20, false, false, Color.BLACK, TextAlign.RIGHT);
            XSLFSlide second = deck.createSlide();
            textBox(second, "Second slide preserved", 45, 32, true, false, new Color(0x225522), TextAlign.CENTER);
            textBox(second, "Reopen undo target", 200, 22, false, true, new Color(0x663344), TextAlign.LEFT);
            try (OutputStream output = Files.newOutputStream(file)) { deck.write(output); }
        }
    }

    private static void textBox(XSLFSlide slide, String text, int y, int size,
            boolean bold, boolean italic, Color color, TextAlign alignment) {
        XSLFTextBox box = slide.createTextBox();
        box.setAnchor(new Rectangle2D.Double(40, y, 850, 100));
        box.clearText();
        XSLFTextParagraph paragraph = box.addNewTextParagraph();
        paragraph.setTextAlign(alignment);
        XSLFTextRun run = paragraph.addNewTextRun();
        run.setText(text); run.setFontFamily("Arial"); run.setFontSize((double) size);
        run.setBold(bold); run.setItalic(italic); run.setFontColor(color);
    }

    private static Map<String, Object> readWorkbook(Path file) throws Exception {
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        List<Object> sheets = new ArrayList<Object>();
        try (InputStream input = Files.newInputStream(file); XSSFWorkbook book = new XSSFWorkbook(input)) {
            for (int s = 0; s < book.getNumberOfSheets(); s++) {
                XSSFSheet sheet = book.getSheetAt(s);
                Map<String, Object> item = new LinkedHashMap<String, Object>();
                item.put("name", sheet.getSheetName());
                Map<String, Object> cells = new LinkedHashMap<String, Object>();
                for (Row row : sheet) for (org.apache.poi.ss.usermodel.Cell raw : row) {
                    XSSFCell cell = (XSSFCell) raw;
                    Map<String, Object> c = new LinkedHashMap<String, Object>();
                    CellType type = cell.getCellType();
                    c.put("type", type.name());
                    if (type == CellType.FORMULA) {
                        c.put("formula", cell.getCellFormula());
                        c.put("cachedType", cell.getCachedFormulaResultType().name());
                        type = cell.getCachedFormulaResultType();
                    }
                    Object value = "";
                    if (type == CellType.STRING) value = cell.getStringCellValue();
                    else if (type == CellType.NUMERIC) value = cell.getNumericCellValue();
                    else if (type == CellType.BOOLEAN) value = cell.getBooleanCellValue();
                    else if (type == CellType.ERROR) value = cell.getErrorCellString();
                    c.put("value", value);
                    XSSFCellStyle style = cell.getCellStyle();
                    XSSFFont font = style.getFont();
                    Map<String, Object> format = new LinkedHashMap<String, Object>();
                    format.put("bold", font.getBold()); format.put("italic", font.getItalic());
                    format.put("font", font.getFontName()); format.put("size", font.getFontHeightInPoints());
                    format.put("color", rgb(font.getXSSFColor()));
                    format.put("fill", rgb(style.getFillForegroundXSSFColor()));
                    format.put("fillPattern", style.getFillPattern().name());
                    format.put("numberFormat", style.getDataFormatString());
                    format.put("alignment", style.getAlignment().name().toLowerCase(java.util.Locale.ROOT));
                    c.put("format", format); cells.put(cell.getAddress().formatAsString(), c);
                }
                item.put("cells", cells); sheets.add(item);
            }
        }
        result.put("sheets", sheets); return result;
    }

    private static String rgb(XSSFColor color) {
        if (color == null || color.getRGB() == null) return null;
        byte[] rgb = color.getRGB();
        return String.format("#%02x%02x%02x", rgb[0] & 255, rgb[1] & 255, rgb[2] & 255);
    }

    private static Map<String, Object> readPresentation(Path file) throws Exception {
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        List<Object> slides = new ArrayList<Object>();
        try (InputStream input = Files.newInputStream(file); XMLSlideShow deck = new XMLSlideShow(input)) {
            for (XSLFSlide slide : deck.getSlides()) {
                List<Object> shapes = new ArrayList<Object>();
                for (XSLFShape raw : slide.getShapes()) {
                    Map<String, Object> shape = new LinkedHashMap<String, Object>();
                    shape.put("shapeId", raw.getShapeId());
                    if (raw instanceof XSLFTextShape) {
                        XSLFTextShape box = (XSLFTextShape) raw;
                        shape.put("text", box.getText());
                        List<Object> paragraphs = new ArrayList<Object>();
                        for (XSLFTextParagraph paragraph : box.getTextParagraphs()) {
                            Map<String, Object> p = new LinkedHashMap<String, Object>();
                            p.put("alignment", paragraph.getTextAlign().name().toLowerCase(java.util.Locale.ROOT));
                            List<Object> runs = new ArrayList<Object>();
                            for (XSLFTextRun run : paragraph.getTextRuns()) {
                                Map<String, Object> r = new LinkedHashMap<String, Object>();
                                r.put("text", run.getRawText()); r.put("bold", run.isBold()); r.put("italic", run.isItalic());
                                r.put("font", run.getFontFamily()); r.put("size", run.getFontSize());
                                PaintStyle paint = run.getFontColor();
                                r.put("color", paint instanceof PaintStyle.SolidPaint
                                        ? String.format("#%06x", ((PaintStyle.SolidPaint) paint).getSolidColor().getColor().getRGB() & 0xffffff) : null);
                                runs.add(r);
                            }
                            p.put("runs", runs); paragraphs.add(p);
                        }
                        shape.put("paragraphs", paragraphs);
                    }
                    shapes.add(shape);
                }
                slides.add(shapes);
            }
        }
        result.put("slides", slides); return result;
    }
}
