import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.poi.xwpf.usermodel.ParagraphAlignment;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFRun;
import com.alibaba.fastjson.JSON;

public class OfficeCoEditP0Probe {
    public static void main(String[] args) throws Exception {
        if (args[0].equals("create")) {
            try (XWPFDocument document = new XWPFDocument()) {
                for (String text : new String[] { "Preserved introduction", "Human concurrent paragraph", "Preserved ending" }) {
                    XWPFRun run = document.createParagraph().createRun();
                    run.setFontFamily("Times New Roman");
                    run.setFontSize(10);
                    run.setText(text);
                }
                try (java.io.OutputStream output = Files.newOutputStream(Paths.get(args[1]))) {
                    document.write(output);
                }
            }
            return;
        }
        if (!args[0].equals("verify")) throw new IllegalArgumentException("Expected create or verify");
        try (java.io.InputStream input = Files.newInputStream(Paths.get(args[1]));
             XWPFDocument document = new XWPFDocument(input)) {
            List<String> texts = new ArrayList<String>();
            for (XWPFParagraph paragraph : document.getParagraphs()) texts.add(paragraph.getText());
            XWPFParagraph title = document.getParagraphs().get(0);
            if (!title.getText().equals(args[2]) || title.getAlignment() != ParagraphAlignment.CENTER)
                throw new AssertionError("Persisted title text or alignment differs");
            for (XWPFRun run : title.getRuns()) {
                if (!run.text().isEmpty() && (!run.isBold() || run.getFontSize() != 16))
                    throw new AssertionError("Persisted title must be bold and 16pt");
            }
            String allText = String.join("\n", texts);
            for (String expected : new String[] { args[3], args[4], "Preserved introduction", "Human concurrent paragraph", "Preserved ending" }) {
                if (!allText.contains(expected)) throw new AssertionError("Persisted content missing: " + expected);
            }
            Map<String, Object> report = new LinkedHashMap<String, Object>();
            report.put("texts", texts);
            report.put("titleAlignment", title.getAlignment().name());
            report.put("titleBold", true);
            report.put("titleFontSize", 16);
            System.out.println(JSON.toJSONString(report));
        }
    }
}
