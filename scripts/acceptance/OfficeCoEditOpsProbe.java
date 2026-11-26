import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFRun;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import com.alibaba.fastjson.JSON;

public class OfficeCoEditOpsProbe {
    public static void main(String[] args) throws Exception {
        try (java.io.InputStream input = Files.newInputStream(Paths.get(args[0]));
             XWPFDocument document = new XWPFDocument(input)) {
            Map<String, Object> report = new LinkedHashMap<String, Object>();
            List<Object> paragraphs = new ArrayList<Object>();
            for (XWPFParagraph paragraph : document.getParagraphs()) {
                Map<String, Object> p = new LinkedHashMap<String, Object>();
                p.put("text", paragraph.getText());
                p.put("alignment", paragraph.getAlignment().name());
                p.put("style", paragraph.getStyle());
                p.put("left", paragraph.getIndentationLeft());
                p.put("right", paragraph.getIndentationRight());
                p.put("firstLine", paragraph.getIndentationFirstLine());
                p.put("before", paragraph.getSpacingBefore());
                p.put("after", paragraph.getSpacingAfter());
                p.put("line", paragraph.getSpacingBetween());
                p.put("numbering", paragraph.getNumID());
                List<Object> runs = new ArrayList<Object>();
                for (XWPFRun run : paragraph.getRuns()) {
                    Map<String, Object> r = new LinkedHashMap<String, Object>();
                    r.put("text", run.text());
                    r.put("bold", run.isBold());
                    r.put("italic", run.isItalic());
                    r.put("underline", run.getUnderline().name());
                    r.put("highlight", run.getCTR().getRPr() != null && run.getCTR().getRPr().isSetHighlight()
                            ? run.getCTR().getRPr().getHighlight().getVal().toString() : null);
                    r.put("size", run.getFontSize());
                    r.put("font", run.getFontFamily());
                    r.put("color", run.getColor());
                    r.put("xml", run.getCTR().xmlText());
                    runs.add(r);
                }
                p.put("runs", runs);
                paragraphs.add(p);
            }
            List<Object> tables = new ArrayList<Object>();
            for (XWPFTable table : document.getTables()) {
                List<Object> rows = new ArrayList<Object>();
                for (int r = 0; r < table.getNumberOfRows(); r++) {
                    List<String> cells = new ArrayList<String>();
                    for (int c = 0; c < table.getRow(r).getTableCells().size(); c++)
                        cells.add(table.getRow(r).getCell(c).getText());
                    rows.add(cells);
                }
                tables.add(rows);
            }
            report.put("paragraphs", paragraphs);
            report.put("tables", tables);
            report.put("images", document.getAllPictures().size());
            report.put("headers", document.getHeaderList().stream().map(h -> h.getText()).toArray());
            report.put("footers", document.getFooterList().stream().map(f -> f.getText()).toArray());
            System.out.println(JSON.toJSONString(report));
        }
    }
}
