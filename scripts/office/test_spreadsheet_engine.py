"""Verify the exact engine overlay and preserve package directory discovery."""
import hashlib
from pathlib import Path
import struct
import subprocess
import tempfile
import unittest
import zipfile
from patch_spreadsheet_engine import patch

class SpreadsheetEngineTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.root = Path(__file__).resolve().parents[2]
        cls.java = Path(subprocess.check_output(['/usr/libexec/java_home', '-v', '1.8'], text=True).strip())
        cls.source = cls.root / 'WebRoot/WEB-INF/lib/mxsdoc.jar'
        folder = tempfile.TemporaryDirectory()
        cls.addClassCleanup(folder.cleanup)
        cls.target = Path(folder.name) / 'engine.jar'
        patch(cls.root, cls.source, cls.target, cls.java)

    def test_only_audited_classes_change(self):
        root, java, source, target = self.root, self.java, self.source, self.target
        with tempfile.TemporaryDirectory() as folder:
            with zipfile.ZipFile(source) as before, zipfile.ZipFile(target) as after:
                self.assertEqual(before.namelist(),after.namelist())
                changed = {name for name in before.namelist() if before.read(name)!=after.read(name)}
                self.assertEqual(changed, {'com/DocSystem/websocket/office/OOXML/OOX/Spreadsheet/CXlsx.class',
                    'com/DocSystem/websocket/office/OOXML/OOX/Spreadsheet/CText.class',
                    'com/DocSystem/websocket/office/OOXML/OOX/Spreadsheet/CGrouping.class',
                    'com/DocSystem/websocket/office/OOXML/OOX/Drawing/COfficeArtExtension.class',
                    'com/DocSystem/websocket/office/OOXML/BinXlsxRW/BinaryCommentReader.class',
                    'com/DocSystem/websocket/office/OOXML/OOX/Spreadsheet/CThreadedComment.class',
                    'com/DocSystem/websocket/office/OOXML/OOX/Spreadsheet/CThreadedComments.class',
                    'com/DocSystem/websocket/office/OOXML/BinXlsxRW/BinaryStyleTableReader.class',
                    'com/DocSystem/websocket/office/OOXML/BinXlsxRW/BinaryStyleTableWriter.class',
                    'com/DocSystem/websocket/office/OOXML/BinDocxRW/Binary_NumberingTableReader.class',
                    'com/DocSystem/websocket/office/OOXML/PPTX/nsTheme/FmtScheme.class',
                    'com/DocSystem/websocket/office/OOXML/PPTX/Logic/SysClr.class',
                    'com/DocSystem/websocket/office/OOXML/PPTX/Logic/UniColor.class',
                    'com/DocSystem/websocket/office/OOXML/BinDocxRW/Binary_DocumentTableReader.class',
                    'com/DocSystem/websocket/office/OOXML/BinDocxRW/Binary_tblPrReader.class',
                    'com/DocSystem/websocket/office/t/a/c.class',
                    'com/DocSystem/websocket/office/t/a/b.class'})
            # Entry-name and byte comparisons cannot detect an invalid frame in
            # a method that the JVM first verifies when XLSX conversion starts.
            verifier = Path(folder) / 'VerifySpreadsheetWriter.java'
            verifier.write_text('''public class VerifySpreadsheetWriter {
                public static void main(String[] args) throws Exception {
                    Class.forName("com.DocSystem.websocket.office.OOXML.BinXlsxRW.BinaryStyleTableWriter");
                }
            }''', encoding='utf-8')
            subprocess.run([str(java/'bin/javac'), '-d', folder, str(verifier)], check=True, capture_output=True)
            verify = subprocess.run([str(java/'bin/java'), '-Xverify:all', '-cp', folder+':'+str(target)+':'+str(root/'WebRoot/WEB-INF/lib/*'),
                'VerifySpreadsheetWriter'], capture_output=True, text=True)
            self.assertEqual(verify.returncode, 0, verify.stdout+verify.stderr)
            first=hashlib.sha256(target.read_bytes()).hexdigest();patch(root,source,target,java)
            self.assertEqual(first,hashlib.sha256(target.read_bytes()).hexdigest())
            unknown=Path(folder)/'unknown.jar';unknown.write_bytes(source.read_bytes()+b' ')
            with self.assertRaises(ValueError):patch(root,unknown,target,java)
            classes=Path(folder)/'classes';classes.mkdir()
            subprocess.run([str(java/'bin/javac'),'-encoding','UTF-8','-cp',str(source),'-d',str(classes),
                str(root/'src/com/DocSystem/agent/office/OfficeXmlNameSupport.java'),
                str(root/'src/com/DocSystem/agent/office/WordTableExportSupport.java'),
                str(root/'src/com/DocSystem/agent/office/SystemColorImportSupport.java'),
                str(root/'scripts/office/SystemColorPatchProbe.java'),
                str(root/'scripts/office/WordRowHeightPatchProbe.java'),
                str(root/'scripts/office/OfficeXmlReaderPatchProbe.java')],check=True,capture_output=True)
            probe=subprocess.run([str(java/'bin/java'),'-cp',str(target)+':'+str(classes)+':'+str(root/'WebRoot/WEB-INF/classes')+':'+str(root/'WebRoot/WEB-INF/lib/*'),
                'OfficeXmlReaderPatchProbe'],capture_output=True,text=True)
            self.assertEqual(probe.returncode,0,probe.stdout+probe.stderr)
            self.assertIn('Patched XML reader names passed',probe.stdout)
            row_probe=subprocess.run([str(java/'bin/java'),'-cp',str(target)+':'+str(classes)+':'+str(root/'WebRoot/WEB-INF/lib/*'),
                'WordRowHeightPatchProbe'],capture_output=True,text=True)
            self.assertEqual(row_probe.returncode,0,row_probe.stdout+row_probe.stderr)
            self.assertIn('All three row height rules exported explicitly',row_probe.stdout)
            color_probe=subprocess.run([str(java/'bin/java'),'-cp',str(target)+':'+str(classes)+':'+str(root/'WebRoot/WEB-INF/classes')+':'+str(root/'WebRoot/WEB-INF/lib/*'),
                'SystemColorPatchProbe'],capture_output=True,text=True)
            self.assertEqual(color_probe.returncode,0,color_probe.stdout+color_probe.stderr)
            self.assertIn('Declared system colors survived',color_probe.stdout)

    def test_x14_conditional_format_blocks_reach_editor_bin(self):
        with tempfile.TemporaryDirectory() as folder:
            work = Path(folder)
            book = work / 'xlsx'
            (book / 'xl/_rels').mkdir(parents=True)
            (book / 'xl/worksheets').mkdir()
            (book / '_rels').mkdir()
            s = 'http://schemas.openxmlformats.org/spreadsheetml/2006/main'
            r = 'http://schemas.openxmlformats.org/officeDocument/2006/relationships'
            p = 'http://schemas.openxmlformats.org/package/2006/relationships'
            t = 'application/vnd.openxmlformats-officedocument.spreadsheetml'
            ns = 'http://schemas.microsoft.com/office/spreadsheetml/2009/9/main'
            expected = [('B2:B5', '100'), ('D2:D5', '200'), ('F2:F5', '300')]
            blocks = ''.join(
                '<x14:conditionalFormatting>'
                f'<x14:cfRule type="cellIs" priority="{i}" operator="greaterThan" '
                f'id="{{00000000-0000-0000-0000-{i:012d}}}"><xm:f>{value}</xm:f></x14:cfRule>'
                f'<xm:sqref>{ref}</xm:sqref></x14:conditionalFormatting>'
                for i, (ref, value) in enumerate(expected, 1))
            parts = {
                '[Content_Types].xml': '<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">'
                    '<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>'
                    f'<Override PartName="/xl/workbook.xml" ContentType="{t}.sheet.main+xml"/>'
                    f'<Override PartName="/xl/worksheets/sheet1.xml" ContentType="{t}.worksheet+xml"/></Types>',
                '_rels/.rels': f'<Relationships xmlns="{p}"><Relationship Id="rId1" '
                    f'Type="{r}/officeDocument" Target="xl/workbook.xml"/></Relationships>',
                'xl/workbook.xml': f'<workbook xmlns="{s}" xmlns:r="{r}"><sheets>'
                    '<sheet name="Orders" sheetId="1" r:id="rId1"/></sheets></workbook>',
                'xl/_rels/workbook.xml.rels': f'<Relationships xmlns="{p}"><Relationship Id="rId1" '
                    f'Type="{r}/worksheet" Target="worksheets/sheet1.xml"/></Relationships>',
                'xl/worksheets/sheet1.xml': f'<worksheet xmlns="{s}"><sheetData/><extLst>'
                    '<ext uri="{78C0D931-6437-407d-A8EE-F0AAD7539E65}" '
                    f'xmlns:x14="{ns}" xmlns:xm="http://schemas.microsoft.com/office/excel/2006/main">'
                    f'<x14:conditionalFormattings>{blocks}</x14:conditionalFormattings></ext></extLst></worksheet>',
            }
            for name, xml in parts.items():
                (book / name).write_text(xml, encoding='utf-8')
            probe = work / 'ConvertX14.java'
            probe.write_text('''import com.DocSystem.websocket.office.OOXML.BinXlsxRW.CXlsxSerializer;
                public class ConvertX14 {
                    public static void main(String[] args) throws Exception {
                        CXlsxSerializer converter = CXlsxSerializer.Init();
                        converter.setFontDir(args[2]);
                        converter.setIsNoBase64(true);
                        int result = converter.saveToFile(args[1], args[0], "");
                        if (result != 0) throw new AssertionError("XLSX conversion failed: " + result);
                    }
                }''', encoding='utf-8')
            subprocess.run([str(self.java / 'bin/javac'), '-cp', str(self.source), '-d', folder, str(probe)], check=True)
            web_inf = self.root / 'WebRoot/WEB-INF'
            fonts = work / 'fonts'
            fonts.mkdir()
            # The same assertion must reject the pinned release and pass with the overlay.
            def convert(jar):
                output = work / 'Editor.bin'
                cp = ':'.join(map(str, (work, jar, web_inf / 'classes', web_inf / 'lib/*')))
                result = subprocess.run([str(self.java / 'bin/java'), '-Xverify:all', '-cp', cp, 'ConvertX14',
                                         str(book), str(output), str(fonts)], capture_output=True, text=True)
                self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
                return self.conditional_blocks(output.read_bytes())

            old, new = convert(self.source), convert(self.target)
            print(f'x14 Editor.bin ranges: release={old}, patched={new}', flush=True)
            self.assertEqual(old, [expected[0][0]])
            self.assertEqual(new, [ref for ref, _ in expected])

    def conditional_blocks(self, data):
        # XLSY main-table directory, then length-prefixed worksheet and CF records.
        header = b'XLSY;v10;0;'
        self.assertTrue(data.startswith(header))
        start = len(header)

        def size_at(offset):
            return struct.unpack_from('<I', data, offset)[0]

        def records(lo, hi):
            while lo < hi:
                end = lo + 5 + size_at(lo + 1)
                self.assertLessEqual(end, hi)
                yield data[lo], lo + 5, end
                lo = end

        [table] = [size_at(i + 1) for i in range(start + 1, start + 1 + 5 * data[start], 5) if data[i] == 4]
        return [data[a:b].decode('utf-16-le')
                for _, lo, hi in records(table + 4, table + 4 + size_at(table))
                for kind, left, right in records(lo, hi) if kind == 21
                for field, a, b in records(left, right) if field == 1]

if __name__ == '__main__': unittest.main()
