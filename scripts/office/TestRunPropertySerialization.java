package com.DocSystem.websocket.office.OOXML.BinDocxRW;

import java.util.Arrays;
import com.DocSystem.websocket.office.OOXML.ComplexTypes.Word.CUnderline;
import com.DocSystem.websocket.office.OOXML.NSBinPptxRW.CBinaryFileReader;
import com.DocSystem.websocket.office.OOXML.NSBinPptxRW.CBinaryFileWriter;
import com.DocSystem.websocket.office.OOXML.OOX.Logic.CRunProperty;
import com.DocSystem.websocket.office.OOXML.SimpleTypes.EUnderline;
import com.DocSystem.websocket.office.OOXML.BinDocxRW.c_oSer_Types.c_oSerConstants;

public class TestRunPropertySerialization {
    private static int checks;
    private static int failures;

    private static void equal(String label, Object expected, Object actual) {
        checks++;
        if (!expected.equals(actual)) {
            failures++;
            System.out.println("FAIL " + label + ": expected=" + expected + ", actual=" + actual);
        } else {
            System.out.println("PASS " + label);
        }
    }

    private static CRunProperty read(byte[] data) throws Exception {
        CBinaryFileReader stream = CBinaryFileReader.Init();
        stream.Init(data, 0, data.length);
        Binary_rPrReader reader = Binary_rPrReader.Init();
        reader.m_oBufferedStream = stream;
        reader.oBinary_CommonReader2 = Binary_CommonReader2.Init(stream);
        CRunProperty properties = CRunProperty.Init();
        int status = reader.Read(data.length, properties);
        if (status != c_oSerConstants.ReadOk || stream.GetPos() != data.length)
            throw new AssertionError("Reader status/position: " + status + "/" + stream.GetPos());
        return properties;
    }

    private static byte[] write(CRunProperty properties) throws Exception {
        CBinaryFileWriter stream = CBinaryFileWriter.Init();
        ParamsWriter parameters = ParamsWriter.Init();
        parameters.m_pCBufferedStream = stream;
        Binary_rPrWriter writer = Binary_rPrWriter.Init(parameters);
        writer.Write_rPr(properties);
        int length = stream.GetPosition();
        return length == 0 ? new byte[0] : Arrays.copyOf(stream.GetBuffer(), length);
    }

    private static void xml(String label, CRunProperty properties, String expected) throws Exception {
        equal(label, true, properties.toXML().contains(expected));
        System.out.println(label + " XML=" + properties.toXML());
    }

    public static void main(String[] args) throws Exception {
        System.out.println("Reader location=" + Binary_rPrReader.class.getProtectionDomain().getCodeSource().getLocation());
        System.out.println("Writer location=" + Binary_rPrWriter.class.getProtectionDomain().getCodeSource().getLocation());
        // SDK 7.0.1 rPr records: property type, length type, payload.
        byte[] enabled = {2, 1, 1};
        byte[] disabled = {2, 1, 0};
        CRunProperty on = read(enabled);
        CRunProperty off = read(disabled);
        xml("SDK underline true", on, "<w:u w:val=\"single\"");
        xml("SDK underline false", off, "<w:u w:val=\"none\"");
        equal("underline true round trip", Arrays.toString(enabled), Arrays.toString(write(on)));
        equal("underline false round trip", Arrays.toString(disabled), Arrays.toString(write(off)));

        String[] underlineNames = {"dash", "dashDotDotHeavy", "dashDotHeavy", "dashedHeavy", "dashLong",
                "dashLongHeavy", "dotDash", "dotDotDash", "dotted", "dottedHeavy", "double", "none",
                "single", "thick", "wave", "wavyDouble", "wavyHeavy", "words"};
        for (int value = EUnderline.underlineDash; value <= EUnderline.underlineWords; value++) {
            CRunProperty properties = CRunProperty.Init();
            properties.m_oU.m_pPointer = CUnderline.Init();
            properties.m_oU.get().m_oVal.m_pPointer =
                    com.DocSystem.websocket.office.OOXML.SimpleTypes.CUnderline.Init();
            properties.m_oU.get().m_oVal.get().SetValue(value);
            xml("OOXML enum unchanged " + value, properties, "<w:u w:val=\"" + underlineNames[value] + "\"");
            byte[] expected = {2, 1, (byte) (value == EUnderline.underlineNone ? 0 : 1)};
            equal("OOXML underline to SDK boolean " + underlineNames[value],
                    Arrays.toString(expected), Arrays.toString(write(properties)));
        }

        String[] colors = {"black", "blue", "cyan", "darkBlue", "darkCyan", "darkGray", "darkGreen",
                "darkMagenta", "darkRed", "darkYellow", "green", "lightGray", "magenta", "red", "white", "yellow"};
        int[] rgb = {0x000000, 0x0000ff, 0x00ffff, 0x00008b, 0x008b8b, 0xa9a9a9, 0x006400,
                0x800080, 0x8b0000, 0x808000, 0x00ff00, 0xd3d3d3, 0xff00ff, 0xff0000, 0xffffff, 0xffff00};
        for (int i = 0; i < colors.length; i++) {
            byte[] record = {11, 3, (byte) (rgb[i] >> 16), (byte) (rgb[i] >> 8), (byte) rgb[i]};
            CRunProperty properties = read(record);
            xml("SDK highlight " + colors[i], properties, "<w:highlight w:val=\"" + colors[i] + "\"");
            equal("highlight RGB round trip " + colors[i], Arrays.toString(record), Arrays.toString(write(properties)));
            xml("highlight XML round trip " + colors[i], read(write(properties)),
                    "<w:highlight w:val=\"" + colors[i] + "\"");
        }

        byte[] none = {12, 1, 0};
        CRunProperty clear = read(none);
        xml("SDK highlight clear", clear, "<w:highlight w:val=\"none\"");
        equal("highlight clear round trip", Arrays.toString(none), Arrays.toString(write(clear)));
        byte[] combined = {0, 1, 1, 1, 1, 1, 2, 1, 1, 11, 3, (byte) 255, (byte) 255, 0};
        CRunProperty both = read(combined);
        xml("combined underline", both, "<w:u w:val=\"single\"");
        xml("combined yellow", both, "<w:highlight w:val=\"yellow\"");
        equal("combined bold retained", true, both.m_oBold.get().m_oVal.ToBool());
        equal("combined italic retained", true, both.m_oItalic.get().m_oVal.ToBool());
        equal("combined properties round trip", Arrays.toString(combined), Arrays.toString(write(both)));
        equal("absent properties stay absent", "[]", Arrays.toString(write(read(new byte[0]))));
        System.out.println("Run-property serialization: " + checks + " checks, " + failures + " failures");
        if (failures != 0) throw new AssertionError("Run-property serialization failures: " + failures);
    }
}
