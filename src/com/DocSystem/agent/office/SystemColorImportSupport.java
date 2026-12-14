package com.DocSystem.agent.office;

import com.DocSystem.websocket.office.OOXML.PPTX.Logic.SysClr;
import com.DocSystem.websocket.office.xml.XmlUtils.CXmlLiteReader;
import com.DocSystem.websocket.office.xml.XmlUtils.CXmlNode;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

/** Preserve file-declared system-color RGB through the XML/binary protocol. */
public final class SystemColorImportSupport {
    private static final Map<SysClr, Integer> declared = Collections.synchronizedMap(new WeakHashMap<SysClr, Integer>());
    private SystemColorImportSupport() { }

    public static void read(SysClr color, CXmlNode node) { remember(color, node.GetAttribute("lastClr")); }

    public static void read(SysClr color, CXmlLiteReader reader) {
        String value = "";
        if (reader.MoveToFirstAttribute()) {
            do { if ("lastClr".equals(reader.GetName())) value = reader.GetText(); } while (reader.MoveToNextAttribute());
            reader.MoveToElement();
        }
        remember(color, value);
    }

    private static void remember(SysClr color, String value) {
        declared.remove(color);
        if (value == null || value.isEmpty()) return;
        if (!value.matches("[0-9a-fA-F]{6}")) throw new IllegalArgumentException("Invalid system color lastClr");
        declared.put(color, Integer.parseInt(value, 16));
        restore(color);
    }

    public static void copy(SysClr target, SysClr source) {
        Integer rgb = declared.get(source);
        if (rgb == null) declared.remove(target); else declared.put(target, rgb);
    }

    public static void readBinary(Object value) {
        if (value instanceof SysClr) {
            SysClr color = (SysClr)value;
            declared.put(color, (color.red & 255) << 16 | (color.green & 255) << 8 | color.blue & 255);
        }
    }

    public static boolean restore(SysClr color) {
        Integer rgb = declared.get(color);
        if (rgb == null) return false;
        color.red = (byte)(rgb >> 16); color.green = (byte)(rgb >> 8); color.blue = (byte)(int)rgb;
        return true;
    }
}
