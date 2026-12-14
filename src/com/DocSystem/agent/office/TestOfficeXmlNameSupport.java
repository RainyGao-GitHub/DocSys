package com.DocSystem.agent.office;

import com.DocSystem.websocket.office.xml.XmlUtils.CXmlLiteReader;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

public class TestOfficeXmlNameSupport {
    private static int checks;
    public static void main(String[] args) throws Exception {
        for (boolean aware : new boolean[]{false,true}) {
            DocumentBuilderFactory factory=DocumentBuilderFactory.newInstance();factory.setNamespaceAware(aware);
            String xml="<x:document xmlns:x='http://schemas.openxmlformats.org/wordprocessingml/2006/main' xmlns:rel='http://schemas.openxmlformats.org/officeDocument/2006/relationships'><x:p x:val='a' val='plain' rel:id='id'/><tbl xmlns='http://schemas.openxmlformats.org/wordprocessingml/2006/main'><tc xmlns=''/></tbl><w:p xmlns:w='urn:other' w:val='b'/></x:document>";
            Document doc=factory.newDocumentBuilder().parse(new java.io.ByteArrayInputStream(xml.getBytes("UTF-8")));
            CXmlLiteReader reader=CXmlLiteReader.Init(); reader.FromString("<root/>");
            Element root=doc.getDocumentElement(),paragraph=(Element)root.getFirstChild();
            check(reader,root,"w:document");check(reader,paragraph,"w:p");
            check(reader,paragraph.getAttributeNode("x:val"),"w:val");
            check(reader,paragraph.getAttributeNode("val"),"val");
            check(reader,paragraph.getAttributeNode("rel:id"),"r:id");
            Element table=(Element)paragraph.getNextSibling();check(reader,table,"w:tbl");check(reader,table.getFirstChild(),"tc");
            Element other=(Element)table.getNextSibling();check(reader,other,"unrecognized_w_p");check(reader,other.getAttributeNode("w:val"),"unrecognized_w_val");
            check(reader,root.getAttributeNode("xmlns:x"),"xmlns:x");
            String presentation="<deck:sld xmlns:deck='http://schemas.openxmlformats.org/presentationml/2006/main'><draw:p xmlns:draw='http://schemas.openxmlformats.org/drawingml/2006/main' val='plain'/><cSld xmlns='http://schemas.openxmlformats.org/presentationml/2006/main'/><a:p xmlns:a='urn:other'/><p:sp xmlns:p='urn:other'/></deck:sld>";
            root=factory.newDocumentBuilder().parse(new java.io.ByteArrayInputStream(presentation.getBytes("UTF-8"))).getDocumentElement();
            check(reader,root,"p:sld"); Element drawing=(Element)root.getFirstChild();check(reader,drawing,"a:p");
            check(reader,drawing.getAttributeNode("val"),"val");check(reader,drawing.getNextSibling(),"p:cSld");
            check(reader,drawing.getNextSibling().getNextSibling(),"unrecognized_a_p");check(reader,root.getLastChild(),"unrecognized_p_sp");
        }
        CXmlLiteReader reader=CXmlLiteReader.Init();reader.FromString("<s:sheet xmlns:s='http://schemas.openxmlformats.org/spreadsheetml/2006/main'/>");reader.ReadNextNode();
        if (!"s:sheet".equals(OfficeXmlNameSupport.qualifiedName(reader,reader.GetName())))throw new AssertionError("Spreadsheet name changed");
        System.out.println("Office namespace names: "+(checks+1)+" checks passed");
    }
    private static void check(CXmlLiteReader reader,Node node,String expected) {
        reader.m_pInternal.reader.node=node instanceof org.w3c.dom.Attr?((org.w3c.dom.Attr)node).getOwnerElement():node;
        reader.m_pInternal.reader.curnode=node.getNodeType()==Node.ATTRIBUTE_NODE?node:null;
        String actual=OfficeXmlNameSupport.qualifiedName(reader,node.getNodeName());
        if(!expected.equals(actual))throw new AssertionError(node.getNodeName()+" => "+actual+", expected "+expected);
        checks++;
    }
}
