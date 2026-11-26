import java.awt.geom.Rectangle2D;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import org.apache.poi.sl.usermodel.Placeholder;
import org.apache.poi.xslf.usermodel.*;
import com.DocSystem.websocket.office.FileConverter.FileConverter;
import com.DocSystem.websocket.office.FileConverter.NExtractTools.InputParams;

/** Generated notes variants and real converter round trips, without a server. */
public class PptFidelityFixture {
    private static void convert(Path from, Path to, int source, int target, boolean changes, String fonts) throws Exception {
        InputParams params = new InputParams();
        params.m_sFileFrom = from.toString();
        params.m_sFileTo = to.toString();
        params.m_nFormatFrom = source;
        params.m_nFormatTo = target;
        params.m_sFontDir = fonts + "/";
        params.m_sAllFontsPath = fonts + "/AllFonts.js";
        params.m_bFromChanges = changes;
        params.checkFileFormat = false;
        int status = FileConverter.convert(params);
        if (status != 0 || !Files.isRegularFile(to))
            throw new AssertionError("Conversion failed: " + from + " -> " + to + ": " + status);
    }

    public static void main(String[] args) throws Exception {
        if (args[0].equals("create")) {
            boolean body = args[2].equals("body");
            try (XMLSlideShow deck = new XMLSlideShow();
                 OutputStream output = Files.newOutputStream(Paths.get(args[1]), StandardOpenOption.CREATE_NEW)) {
                for (int i = 1; i <= 3; i++) {
                    XSLFSlide slide = deck.createSlide();
                    slide.createTextBox().setText("项目周报第" + i + "页");
                    XSLFNotes notes = deck.getNotesSlide(slide);
                    XSLFTextShape target = null;
                    for (XSLFShape shape : new ArrayList<XSLFShape>(notes.getShapes())) {
                        if (body && shape instanceof XSLFTextShape
                                && ((XSLFTextShape) shape).getTextType() == Placeholder.BODY)
                            target = (XSLFTextShape) shape;
                        else notes.removeShape(shape);
                    }
                    if (!body) {
                        target = notes.createTextBox();
                        target.setAnchor(new Rectangle2D.Double(40, 100, 500, 100));
                    }
                    if (target == null) throw new AssertionError("Missing body placeholder");
                    target.setText("讲者备注第" + i + "页：预算和后续安排。");
                }
                deck.write(output);
            }
        } else if (args[0].equals("roundtrip")) {
            Path output = Paths.get(args[2]);
            Files.createDirectories(output.resolve("data"));
            Path bin = output.resolve("data/Editor.bin");
            convert(Paths.get(args[1]), bin, 129, 8195, false, args[3]);
            convert(bin, output.resolve("direct.pptx"), 8195, 129, false, args[3]);
            Files.createDirectories(output.resolve("data/changes"));
            Files.write(output.resolve("data/changes/changes0.json"), "[]".getBytes(StandardCharsets.UTF_8));
            convert(bin, output.resolve("empty-changes.pptx"), 8195, 129, true, args[3]);
        } else if (args[0].equals("export")) {
            convert(Paths.get(args[1]), Paths.get(args[2]), 8195, 129, true, args[3]);
        } else {
            throw new IllegalArgumentException("Expected create, roundtrip or export");
        }
    }
}
