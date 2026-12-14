package com.DocSystem.agent.office;

import com.DocSystem.websocket.office.xml.XmlUtils.CXmlLiteReader;

public class TestWordHyperlinkImportSupport {
    public static void main(String[] args) throws Exception {
        for (String prefix : new String[]{"r","rel","ns1"}) {
            CXmlLiteReader reader = CXmlLiteReader.Init();
            if (!reader.FromString("<w:hyperlink xmlns:w='http://schemas.openxmlformats.org/wordprocessingml/2006/main' xmlns:"+prefix
                    + "='http://schemas.openxmlformats.org/officeDocument/2006/relationships' "+prefix+":id='link1' w:anchor='Target'/>")) throw new AssertionError("Parse");
            reader.ReadNextNode(); reader.MoveToFirstAttribute();
            boolean id=false,anchor=false;
            do {
                String name=OfficeXmlNameSupport.qualifiedName(reader,reader.GetName());
                if ("r:id".equals(name)) id="link1".equals(reader.GetText());
                if ("w:anchor".equals(name)) anchor="Target".equals(reader.GetText());
            } while(reader.MoveToNextAttribute());
            if (!id||!anchor) throw new AssertionError("Namespace alias: "+prefix);
        }
        CXmlLiteReader reader=CXmlLiteReader.Init();reader.FromString("<x xmlns:r='urn:unrelated' r:id='wrong'/>");reader.ReadNextNode();reader.MoveToFirstAttribute();
        do { if ("wrong".equals(reader.GetText()) && "r:id".equals(OfficeXmlNameSupport.qualifiedName(reader,reader.GetName()))) throw new AssertionError("Unrelated namespace accepted"); } while(reader.MoveToNextAttribute());
        System.out.println("TestWordHyperlinkImportSupport: namespace aliases passed");
    }
}
