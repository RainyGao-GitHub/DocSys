import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import com.DocSystem.websocket.office.FileConverter.FileConverter;
import com.DocSystem.websocket.office.FileConverter.NExtractTools.InputParams;

/** Exercise the real DOCX converter and native SDK without a running server. */
public class WordSettingsFixture {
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
        if (args[0].equals("roundtrip")) {
            Path output = Paths.get(args[2]);
            Files.createDirectories(output.resolve("data/changes"));
            Path bin = output.resolve("data/Editor.bin");
            convert(Paths.get(args[1]), bin, 65, 8193, false, args[3]);
            convert(bin, output.resolve("direct.docx"), 8193, 65, false, args[3]);
            Files.write(output.resolve("data/changes/changes0.json"), "[]".getBytes(StandardCharsets.UTF_8));
            convert(bin, output.resolve("empty-changes.docx"), 8193, 65, true, args[3]);
        } else if (args[0].equals("export")) {
            convert(Paths.get(args[1]), Paths.get(args[2]), 8193, 65, true, args[3]);
        } else {
            throw new IllegalArgumentException("Expected roundtrip or export");
        }
    }
}
