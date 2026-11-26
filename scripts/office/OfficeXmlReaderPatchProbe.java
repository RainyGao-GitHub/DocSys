import com.DocSystem.websocket.office.t.a.c;

/** Exercise the actual patched getters; direct helper tests cannot prove bytecode wiring. */
public class OfficeXmlReaderPatchProbe {
    private static void name(c reader, String expected) {
        if (!expected.equals(reader.GetName()) || !expected.equals(reader.GetNameA()) || !expected.equals(reader.GetNameChar()))
            throw new AssertionError("Patched reader expected "+expected+", got "+reader.GetName());
    }
    public static void main(String[] args) throws Exception {
        c reader=c.Init();
        reader.FromString("<word:document xmlns:word='http://schemas.openxmlformats.org/wordprocessingml/2006/main' xmlns:rel='http://schemas.openxmlformats.org/officeDocument/2006/relationships'><word:p word:val='value' rel:id='id'/><w:tbl xmlns:w='urn:other'/></word:document>");
        reader.ReadNextNode();name(reader,"w:document");reader.ReadNextNode();name(reader,"w:p");
        reader.MoveToFirstAttribute();boolean val=false,id=false;
        do {
            if ("value".equals(reader.GetText())) {name(reader,"w:val");val=true;}
            if ("id".equals(reader.GetText())) {name(reader,"r:id");id=true;}
        } while(reader.MoveToNextAttribute());
        if(!val||!id)throw new AssertionError("Attributes absent");
        reader.MoveToElement();reader.ReadNextNode();name(reader,"unrecognized_w_tbl");
        reader=c.Init();reader.FromString("<document xmlns='http://schemas.openxmlformats.org/wordprocessingml/2006/main' val='plain'/>");reader.ReadNextNode();name(reader,"w:document");
        reader.MoveToFirstAttribute();do {if("plain".equals(reader.GetText()))name(reader,"val");}while(reader.MoveToNextAttribute());
        reader=c.Init();reader.FromString("<s:worksheet xmlns:s='http://schemas.openxmlformats.org/spreadsheetml/2006/main'/>");reader.ReadNextNode();name(reader,"s:worksheet");
        com.DocSystem.websocket.office.t.a.e node = com.DocSystem.websocket.office.t.a.e.a();
        node.c("<deck:sld xmlns:deck='http://schemas.openxmlformats.org/presentationml/2006/main' xmlns:draw='http://schemas.openxmlformats.org/drawingml/2006/main' xmlns:rel='http://schemas.openxmlformats.org/officeDocument/2006/relationships'><deck:cSld><deck:spTree><deck:sp><deck:txBody><draw:p><draw:r rel:id='rId7'><draw:t>Keep text</draw:t></draw:r></draw:p></deck:txBody></deck:sp></deck:spTree></deck:cSld><p:cSld xmlns:p='urn:other'/></deck:sld>");
        if (!"p:sld".equals(node.e())) throw new AssertionError("DOM root name was not normalized");
        com.DocSystem.websocket.office.t.a.e run = node.q("p:cSld").q("p:spTree").q("p:sp").q("p:txBody").q("a:p").q("a:r");
        if (!"rId7".equals(run.j("r:id")) || !"Keep text".equals(run.q("a:t").h())) throw new AssertionError("DOM relationships or text lost");
        if (node.u("p:cSld").size()!=1 || !node.q("unrecognized_p_cSld").c()) throw new AssertionError("Wrong namespace accepted as presentation content");
        node.c("<sld xmlns='http://schemas.openxmlformats.org/presentationml/2006/main'><cSld name='plain'><p xmlns='http://schemas.openxmlformats.org/drawingml/2006/main'><r/><foreign xmlns='urn:other'/></p></cSld></sld>");
        if (!node.q("p:cSld").q("a:p").q("a:r").c() || !"plain".equals(node.q("p:cSld").j("name"))) throw new AssertionError("Default namespaces or unqualified attributes lost");
        System.out.println("Patched XML reader names passed");
    }
}
