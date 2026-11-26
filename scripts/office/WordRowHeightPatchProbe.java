import com.DocSystem.websocket.office.OOXML.BinDocxRW.Binary_tblPrReader;
import com.DocSystem.websocket.office.OOXML.NSBinPptxRW.CBinaryFileReader;
import com.DocSystem.websocket.office.common.g.a;

/** Invoke the actual binary row-property exporter, including its patched branch. */
public class WordRowHeightPatchProbe {
    public static void main(String[] args) throws Exception {
        java.lang.reflect.Method read = Binary_tblPrReader.class.getDeclaredMethod("Read_RowPr", byte.class, int.class, Object.class);
        read.setAccessible(true);
        for (int rule = 0; rule <= 2; rule++) {
            byte[] bytes = {6, 1, (byte)rule, 19, 4, (byte)0xD0, 2, 0, 0};
            CBinaryFileReader input = CBinaryFileReader.Init(); input.Init(bytes, 0, bytes.length);
            Binary_tblPrReader reader = Binary_tblPrReader.Init(); reader.m_oBufferedStream = input;
            a writer = a.f();
            read.invoke(reader, (byte)5, bytes.length, writer);
            String xml = writer.m();
            String expected = "<w:trHeight w:val=\"720\" w:hRule=\"" + new String[]{"atLeast", "auto", "exact"}[rule] + "\"/>";
            if (!expected.equals(xml)) throw new AssertionError("Row rule " + rule + ": " + xml);
        }
        System.out.println("All three row height rules exported explicitly");
    }
}
