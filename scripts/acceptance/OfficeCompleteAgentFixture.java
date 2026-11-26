import java.awt.Color;
import java.awt.Dimension;
import java.awt.image.BufferedImage;
import java.awt.geom.Rectangle2D;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import javax.imageio.ImageIO;
import org.apache.poi.sl.usermodel.ShapeType;
import org.apache.poi.util.Units;
import org.apache.poi.xslf.usermodel.*;
import org.apache.poi.xssf.usermodel.*;
import org.apache.poi.xwpf.usermodel.*;

/** Generates disposable inputs only; never reads or edits repository documents. */
public class OfficeCompleteAgentFixture {
    public static void main(String[] args) throws Exception {
        if (args.length != 2) throw new IllegalArgumentException("FORMAT OUTPUT");
        Path output = Paths.get(args[1]);
        if (Files.exists(output)) throw new IllegalArgumentException("Output already exists");
        if ("docx".equals(args[0])) {
            try (XWPFDocument doc = new XWPFDocument()) {
                doc.createParagraph().createRun().setText("Preserved introduction");
                BufferedImage image = new BufferedImage(12, 6, BufferedImage.TYPE_INT_RGB);
                for (int x = 0; x < 12; x++) for (int y = 0; y < 6; y++) image.setRGB(x, y, Color.BLUE.getRGB());
                ByteArrayOutputStream png = new ByteArrayOutputStream();
                ImageIO.write(image, "png", png);
                doc.createParagraph().createRun().addPicture(new ByteArrayInputStream(png.toByteArray()),
                        XWPFDocument.PICTURE_TYPE_PNG, "Acceptance picture", Units.toEMU(80), Units.toEMU(40));
                XWPFTable table = doc.createTable(2, 2);
                table.getCTTbl().addNewTblGrid().addNewGridCol().setW(java.math.BigInteger.valueOf(4000));
                table.getCTTbl().getTblGrid().addNewGridCol().setW(java.math.BigInteger.valueOf(4000));
                String[][] values = {{"One", "Two"}, {"Three", "Four"}};
                for (int r = 0; r < 2; r++) for (int c = 0; c < 2; c++) table.getRow(r).getCell(c).setText(values[r][c]);
                doc.createParagraph().createRun().setText("Preserved conclusion");
                try (OutputStream out = Files.newOutputStream(output)) { doc.write(out); }
            }
        } else if ("xlsx".equals(args[0])) {
            try (XSSFWorkbook book = new XSSFWorkbook()) {
                XSSFSheet sheet = book.createSheet("Data");
                for (int r = 0; r < 2; r++) for (int c = 0; c < 2; c++) {
                    if (sheet.getRow(r) == null) sheet.createRow(r);
                    sheet.getRow(r).createCell(c).setCellValue("Before " + r + c);
                }
                sheet.createRow(4).createCell(3).setCellValue("Outside range preserved");
                book.createSheet("Other").createRow(0).createCell(0).setCellValue("Other sheet preserved");
                try (OutputStream out = Files.newOutputStream(output)) { book.write(out); }
            }
        } else if ("pptx".equals(args[0])) {
            try (XMLSlideShow deck = new XMLSlideShow()) {
                deck.setPageSize(new Dimension(960, 540));
                XSLFSlide first = deck.createSlide();
                XSLFAutoShape shape = first.createAutoShape();
                shape.setShapeType(ShapeType.RECT);
                shape.setAnchor(new Rectangle2D.Double(40, 60, 260, 70));
                shape.setFillColor(new Color(0xDCEAF7));
                shape.setText("SOURCE-SHAPE");
                shape.getTextParagraphs().get(0).getTextRuns().get(0).setFontSize(20.0);
                XSLFTextBox title = deck.createSlide().createTextBox();
                title.setAnchor(new Rectangle2D.Double(40, 60, 800, 80));
                title.setText("Second slide preserved");
                try (OutputStream out = Files.newOutputStream(output)) { deck.write(out); }
            }
        } else throw new IllegalArgumentException("Unknown format");
        System.out.println("{\"created\":true}");
    }
}
