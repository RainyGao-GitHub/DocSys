package com.DocSystem.agent.office;

import com.DocSystem.websocket.office.OOXML.NSBinPptxRW.CXmlWriter;
import com.DocSystem.websocket.office.OOXML.PPTX.Logic.EffectStyle;
import com.DocSystem.websocket.office.OOXML.PPTX.nsTheme.FmtScheme;

/** Preserve authored theme effects instead of replacing them with the release default. */
public final class ThemeExportSupport {
    private ThemeExportSupport() { }

    public static void writeEffects(CXmlWriter writer, String generatedDefaults, FmtScheme scheme) throws Exception {
        for (EffectStyle style : scheme.effectStyleLst) {
            if (style.EffectList.is_init() || style.scene3d.IsInit() || style.sp3d.IsInit()) {
                writer.WriteArray("a:effectStyleLst", scheme.effectStyleLst);
                return;
            }
        }
        // Fresh SDK documents have no authored effect definitions; retain their existing defaults.
        writer.WriteString(generatedDefaults);
    }
}
