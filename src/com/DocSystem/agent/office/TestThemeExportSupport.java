package com.DocSystem.agent.office;

import com.DocSystem.websocket.office.OOXML.NSBinPptxRW.CXmlWriter;
import com.DocSystem.websocket.office.OOXML.PPTX.Logic.EffectLst;
import com.DocSystem.websocket.office.OOXML.PPTX.Logic.EffectStyle;
import com.DocSystem.websocket.office.OOXML.PPTX.nsTheme.FmtScheme;

public class TestThemeExportSupport {
    public static void main(String[] args) throws Exception {
        FmtScheme scheme = FmtScheme.Init();
        CXmlWriter writer = CXmlWriter.Init();
        ThemeExportSupport.writeEffects(writer, "generated-default", scheme);
        require("generated-default".equals(writer.GetXmlString()), "Fresh documents retain generated defaults");
        writer = CXmlWriter.Init();
        EffectStyle style = EffectStyle.Init(); style.EffectList.List.m_pPointer = EffectLst.Init();
        scheme.effectStyleLst.add(style);
        ThemeExportSupport.writeEffects(writer, "must-not-be-used", scheme);
        String xml = writer.GetXmlString();
        require(xml.contains("a:effectStyleLst") && xml.contains("a:effectLst") && !xml.contains("outerShdw")
                && !xml.contains("must-not-be-used"), "An authored empty effect list must not become a shadow");
        System.out.println("TestThemeExportSupport: 2 checks passed");
    }
    private static void require(boolean value, String message) { if (!value) throw new AssertionError(message); }
}
