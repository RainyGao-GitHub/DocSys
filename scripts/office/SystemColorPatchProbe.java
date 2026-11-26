import com.DocSystem.websocket.office.OOXML.PPTX.Logic.SysClr;
import com.DocSystem.websocket.office.OOXML.PPTX.Logic.UniColor;
import com.DocSystem.websocket.office.OOXML.NSBinPptxRW.CBinaryFileReader;
import com.DocSystem.websocket.office.OOXML.NSBinPptxRW.CBinaryFileWriter;
import com.DocSystem.websocket.office.t.a.c;
import com.DocSystem.websocket.office.t.a.e;

/** Verify file-declared system colors through the actual patched engine. */
public class SystemColorPatchProbe {
    private static void check(SysClr color, String rgb) throws Exception {
        color.FillRGBFromVal();
        String actual = String.format("%02X%02X%02X",color.red & 255,color.green & 255,color.blue & 255);
        if (!rgb.equals(actual) || !color.toXML().toUpperCase().contains("LASTCLR=\""+rgb+"\""))
            throw new AssertionError("System fallback expected " + rgb + ", got " + color.toXML());
    }
    public static void main(String[] args) throws Exception {
        for (String rgb : new String[]{"F2F2F2", "000000", "224466"}) {
            String xml = "<a:sysClr xmlns:a='http://schemas.openxmlformats.org/drawingml/2006/main' val='window' lastClr='"+rgb+"'/>";
            e node=e.a();node.c(xml);SysClr dom=SysClr.Init(node);check(dom,rgb);check(SysClr.Copy(dom),rgb);
            c stream=c.Init();stream.FromString(xml);stream.ReadNextNode();check(SysClr.Init(stream),rgb);
            CBinaryFileWriter writer=CBinaryFileWriter.Init();writer.StartRecord(0);dom.toPPTY(writer);writer.EndRecord();
            CBinaryFileReader reader=CBinaryFileReader.Init();reader.Init(writer.GetBuffer(),0,writer.GetPosition());reader.Seek(1);
            UniColor binary=UniColor.Init();binary.fromPPTY(reader);check((SysClr)binary.Color.m_pPointer,rgb);
        }
        e node=e.a();node.c("<a:sysClr xmlns:a='http://schemas.openxmlformats.org/drawingml/2006/main' val='window'/>");
        check(SysClr.Init(node),"FFFFFF");
        System.out.println("Declared system colors survived DOM, stream, copy and binary round trip");
    }
}
