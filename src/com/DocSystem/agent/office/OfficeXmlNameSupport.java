package com.DocSystem.agent.office;

import com.DocSystem.websocket.office.xml.XmlUtils.CXmlLiteReader;
import com.DocSystem.websocket.office.xml.XmlUtils.CXmlLiteReader_Private;
import org.w3c.dom.Attr;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

/** Resolve audited Office namespaces at the XML reader boundary, without rewriting XML. */
public final class OfficeXmlNameSupport {
    private OfficeXmlNameSupport() { }

    public static String qualifiedName(CXmlLiteReader reader, String original) {
        return qualifiedName(reader.m_pInternal, original);
    }

    public static String qualifiedName(CXmlLiteReader_Private reader, String original) {
        if (reader == null || reader.reader == null) return original;
        Node node = reader.reader.curnode != null ? reader.reader.curnode : reader.reader.node;
        if (node == null || node.getNodeType() != Node.ELEMENT_NODE && node.getNodeType() != Node.ATTRIBUTE_NODE) return original;
        String name = node.getNodeName();
        if ("xmlns".equals(name) || name.startsWith("xmlns:")) return original;
        int colon = name.indexOf(':');
        String prefix = colon < 0 ? "" : name.substring(0,colon), local = colon < 0 ? name : name.substring(colon+1);
        String namespace = node.getNamespaceURI();
        // The reader DOM is not namespace-aware; declarations apply at the attribute's owner.
        if (namespace == null && (colon >= 0 || node.getNodeType() == Node.ELEMENT_NODE)) {
            String declaration = prefix.isEmpty() ? "xmlns" : "xmlns:" + prefix;
            for (Node owner = node instanceof Attr ? ((Attr)node).getOwnerElement() : node; owner instanceof Element; owner = owner.getParentNode()) {
                if (((Element)owner).hasAttribute(declaration)) { namespace = ((Element)owner).getAttribute(declaration); break; }
            }
        }
        if ("http://schemas.openxmlformats.org/wordprocessingml/2006/main".equals(namespace)) return "w:" + local;
        if ("http://schemas.openxmlformats.org/presentationml/2006/main".equals(namespace)) return "p:" + local;
        if ("http://schemas.openxmlformats.org/drawingml/2006/main".equals(namespace)) return "a:" + local;
        if ("http://schemas.openxmlformats.org/officeDocument/2006/relationships".equals(namespace)) return "r:" + local;
        if ("w".equals(prefix) || "p".equals(prefix) || "a".equals(prefix) || "r".equals(prefix) || "relationships".equals(prefix)) return "unrecognized_" + name.replace(':','_');
        return original;
    }
}
