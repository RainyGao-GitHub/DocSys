package com.DocSystem.agent.office;

import com.DocSystem.websocket.office.OOXML.OOX.Spreadsheet.*;
import com.DocSystem.websocket.office.OOXML.BinXlsxRW.BinaryStyleTableReader;
import com.DocSystem.websocket.office.OOXML.BinXlsxRW.BinaryStyleTableWriter;

/** Narrow hooks for omissions in the pinned spreadsheet binary protocol. */
public final class SpreadsheetImportSupport {
    private SpreadsheetImportSupport() { }

    public static int readChartGrouping(CGrouping grouping, String value) {
        // The stock importer compares string identity and discards the parsed result.
        if ("stacked".equals(value)) grouping.SetValue(ST_Grouping.st_groupingSTACKED);
        else if ("percentStacked".equals(value)) grouping.SetValue(ST_Grouping.st_groupingPERCENTSTACKED);
        else if ("standard".equals(value)) grouping.SetValue(ST_Grouping.st_groupingSTANDARD);
        return grouping.GetValue();
    }

    public static void readText(com.DocSystem.websocket.office.common.NSCommon.nullable<String> value, int space) {
        if (value == null) return;
        if (value.m_pPointer == null) { value.m_pPointer = ""; return; }
        if (space == 1) return;
        String text = value.m_pPointer;
        int start = 0, end = text.length();
        while (start < end && (text.charAt(start) == ' ' || text.charAt(start) == '\r' || text.charAt(start) == '\n')) start++;
        while (end > start && (text.charAt(end - 1) == ' ' || text.charAt(end - 1) == '\r' || text.charAt(end - 1) == '\n')) end--;
        value.m_pPointer = text.substring(start, end);
    }

    public static void prepareInlineStrings(CXlsx book) throws Exception {
        for (CWorksheet sheet : book.m_arWorksheets) {
            if (!sheet.m_oSheetData.IsInit()) continue;
            for (Object entry : sheet.m_oSheetData.m_pPointer.m_arrItems) {
                for (Object item : ((CRow) entry).m_arrItems) {
                    CCell cell = (CCell) item;
                    if (cell == null || !cell.m_oType.IsInit() || cell.m_oType.m_pPointer.GetValue() != 3
                            || !cell.m_oRichText.IsInit()) continue;
                    if (book.m_pSharedStrings == null) book.CreateSharedStrings();
                    int index = book.m_pSharedStrings.AddSi(cell.m_oRichText.GetPointerEmptyNullable());
                    cell.m_oValue.m_pPointer = CText.Init();
                    cell.m_oValue.m_pPointer.m_sText.m_pPointer = Integer.toString(index);
                    cell.m_oType.m_pPointer.SetValue(5);
                }
            }
        }
    }

    public static void writeFontFamily(BinaryStyleTableWriter writer, CFont font) throws Exception {
        if (!font.m_oFamily.IsInit() || !font.m_oFamily.m_pPointer.m_oFontFamily.IsInit()) return;
        writer.m_oBcw.m_oStream.WriteBYTE(2);
        writer.m_oBcw.m_oStream.WriteBYTE(1);
        writer.m_oBcw.m_oStream.WriteBYTE(font.m_oFamily.m_pPointer.m_oFontFamily.m_pPointer.GetValue());
    }

    public static boolean readFontFamily(BinaryStyleTableReader reader, byte type, Object target) throws Exception {
        if (type != 2) return false;
        CFont font = (CFont) target;
        font.m_oFamily.m_pPointer = CFontFamily.Init();
        font.m_oFamily.m_pPointer.m_oFontFamily.m_pPointer =
                com.DocSystem.websocket.office.OOXML.SimpleTypes.Spreadsheet.CFontFamily.Init(reader.m_oBufferedStream.GetUChar());
        return true;
    }

    public static void writeAlignment(BinaryStyleTableWriter writer, CAligment alignment) throws Exception {
        if (!alignment.m_oReadingOrder.IsInit()) return;
        writer.m_oBcw.m_oStream.WriteBYTE(3);
        writer.m_oBcw.m_oStream.WriteBYTE(4);
        writer.m_oBcw.m_oStream.WriteLONG(alignment.m_oReadingOrder.m_pPointer);
    }

    public static boolean readAlignment(BinaryStyleTableReader reader, byte type, Object target) throws Exception {
        if (type != 3) return false;
        ((CAligment) target).m_oReadingOrder.m_pPointer = reader.m_oBufferedStream.GetLong();
        return true;
    }

    // Border-side field 2 follows the stock color field. Its RGB is a rendering aid, not the authored source.
    public static void writeBorderColorSource(BinaryStyleTableWriter writer, CBorderProp border) throws Exception {
        if (!border.m_oColor.IsInit()) return;
        CColor color = border.m_oColor.m_pPointer;
        boolean automatic = color.m_oAuto.IsInit() && color.m_oAuto.m_pPointer.ToBool();
        if (!automatic && (!color.m_oIndexed.IsInit() || color.m_oIndexed.m_pPointer.GetValue() != 64)) return;
        writer.m_oBcw.m_oStream.WriteBYTE(2);
        writer.m_oBcw.m_oStream.WriteBYTE(4);
        writer.m_oBcw.m_oStream.WriteLONG(automatic ? -1 : 64);
    }

    public static boolean readBorderColorSource(BinaryStyleTableReader reader, byte type, Object target) throws Exception {
        if (type != 2) return false;
        int value = reader.m_oBufferedStream.GetLong();
        if (value != -1 && value != 64) throw new IllegalArgumentException("Invalid border color source");
        CBorderProp border = (CBorderProp) target;
        if (!border.m_oColor.IsInit()) border.m_oColor.m_pPointer = CColor.Init();
        CColor color = border.m_oColor.m_pPointer;
        if (value == -1) {
            color.m_oAuto.m_pPointer = com.DocSystem.websocket.office.OOXML.SimpleTypes.COnOff.Init();
            color.m_oAuto.m_pPointer.SetValue(1);
        } else {
            color.m_oIndexed.m_pPointer = com.DocSystem.websocket.office.OOXML.SimpleTypes.CUnsignedDecimalNumber.Init(value);
        }
        color.m_oRgb.m_pPointer = null;
        return true;
    }
}
