#!/usr/bin/env python3
"""Probe the oracle with one correct edit and realistic bad OOXML edits per format."""
from pathlib import Path
import io
import os
import subprocess
import tempfile
import unittest
import xml.etree.ElementTree as ET
import zipfile

from office_selection_checks import EMPTY_NOTES_TEMPLATE, check, rewrite_member, slide_parts
from office_journey_checks import NS, xml

W = '{' + NS['w'] + '}'
S = '{' + NS['s'] + '}'
A = '{' + NS['a'] + '}'
PACKAGE_REL_NS = 'http://schemas.openxmlformats.org/package/2006/relationships'
REL_TYPE = NS['r'] + '/'


def attach_generated_notes(source, note=None, active_slide_theme=False, theme_accent=None):
    template = {part.get('path'): part[0] for part in ET.parse(EMPTY_NOTES_TEMPLATE).getroot()}
    slide_note, master, theme = template
    if theme_accent is not None:
        template[theme].find('.//a:accent1/a:srgbClr', NS).set('val', theme_accent)
    if note is not None:
        placeholder = template[slide_note].findall('.//p:txBody/a:p', NS)[0]
        ET.SubElement(ET.SubElement(placeholder, A + 'r'), A + 't').text = note
    with zipfile.ZipFile(source) as package:
        parts = {name: package.read(name) for name in package.namelist()}

    def add_rel(rels_part, kind, target):
        tag = '{' + PACKAGE_REL_NS + '}'
        root = ET.fromstring(parts[rels_part]) if rels_part in parts else ET.Element(tag + 'Relationships')
        ET.SubElement(root, tag + 'Relationship', Id='rIdNotesTest' + kind, Type=REL_TYPE + kind, Target=target)
        parts[rels_part] = ET.tostring(root)

    add_rel('ppt/slides/_rels/slide1.xml.rels', 'notesSlide', '../notesSlides/notesSlide1.xml')
    add_rel('ppt/_rels/presentation.xml.rels', 'notesMaster', 'notesMasters/notesMaster1.xml')
    add_rel('ppt/_rels/presentation.xml.rels', 'theme', 'theme/theme2.xml')
    add_rel('ppt/notesSlides/_rels/notesSlide1.xml.rels', 'notesMaster', '../notesMasters/notesMaster1.xml')
    add_rel('ppt/notesSlides/_rels/notesSlide1.xml.rels', 'slide', '../slides/slide1.xml')
    add_rel('ppt/notesMasters/_rels/notesMaster1.xml.rels', 'theme', '../theme/theme2.xml')
    if active_slide_theme:
        key = 'ppt/slideMasters/_rels/slideMaster1.xml.rels'
        rels = ET.fromstring(parts[key])
        next(rel for rel in rels if rel.get('Type') == REL_TYPE + 'theme').set('Target', '../theme/theme2.xml')
        parts[key] = ET.tostring(rels)
    for name in (slide_note, master, theme):
        parts[name] = ET.tostring(template[name])
    output = io.BytesIO()
    with zipfile.ZipFile(output, 'w') as package:
        for name, data in parts.items():
            package.writestr(name, data)
    output.seek(0)
    return output


class OfficeSelectionChecks(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        temp = tempfile.TemporaryDirectory(prefix='office-selection-oracle-')
        cls.addClassCleanup(temp.cleanup)
        cls.fixtures = Path(temp.name)
        root = Path(__file__).resolve().parents[2]
        java = Path(subprocess.check_output(['/usr/libexec/java_home', '-v', '1.8'], text=True).strip()) / 'bin'
        poi = root / 'WebRoot/WEB-INF/lib/*'
        subprocess.run([java / 'javac', '-encoding', 'UTF-8', '-cp', poi, '-d', cls.fixtures,
                        Path(__file__).with_name('OfficeSelectionFixture.java')], check=True, timeout=60)
        for case, kind in [('word', 'docx'), ('ppt', 'pptx'), ('excel', 'xlsx')]:
            folder = cls.fixtures / ('selection-' + case)
            folder.mkdir()
            subprocess.run([java / 'java', '-Djava.awt.headless=true', '-cp', f'{cls.fixtures}{os.pathsep}{poi}',
                            'OfficeSelectionFixture', kind, folder / ('source.' + kind)], check=True, timeout=60)

    def word(self, change=None):
        source = self.fixtures / 'selection-word/source.docx'
        part = 'word/document.xml'
        with zipfile.ZipFile(source) as package:
            root = xml(package, part)
        paragraphs = root.findall('w:body/w:p', NS)
        paragraphs[2].find('w:r/w:t', NS).text = '请在周五下午三点前提交验收材料。'
        if change:
            change(paragraphs)
        return source, rewrite_member(source, part, root)

    def ppt(self, wrong_slide=False, change=None):
        source = self.fixtures / 'selection-ppt/source.pptx'
        with zipfile.ZipFile(source) as package:
            part = slide_parts(package)[int(wrong_slide)]
            root = xml(package, part)
        shapes = root.findall('p:cSld/p:spTree/p:sp', NS)
        shapes[0].find('p:txBody/a:p/a:r/a:t', NS).text = '青禾项目｜第47周进展'
        if change:
            change(shapes)
        return source, rewrite_member(source, part, root)

    def xlsx(self, change=None, historical=False):
        source = self.fixtures / 'selection-excel/source.xlsx'
        part = 'xl/worksheets/sheet1.xml'
        archive = 'xl/worksheets/sheet2.xml'
        with zipfile.ZipFile(source) as package:
            root = xml(package, part)
            past = xml(package, archive)
        cells = {cell.get('r'): cell for cell in root.findall('.//s:c', NS)}
        for address in ('D2', 'D3', 'D4'):
            self.status(cells[address])
        if change:
            change(cells)
        edited = rewrite_member(source, part, root)
        if historical:
            self.status(past.find('.//s:c[@r="D2"]', NS))
            edited = rewrite_member(edited, archive, past)
        return source, edited

    @staticmethod
    def status(cell):
        cell.remove(cell.find('s:v', NS))
        cell.set('t', 'inlineStr')
        ET.SubElement(ET.SubElement(cell, S + 'is'), S + 't').text = '已复核'

    def accept(self, format, files):
        self.assertTrue(check(format, *files, changed=True)['passed'])
        self.assertFalse(check(format, *files, changed=False)['passed'])

    def reject(self, format, files, reason):
        report = check(format, *files, changed=True)
        self.assertFalse(report['passed'])
        self.assertFalse(report['checks'][reason])
        self.assertTrue(report['differences'])

    def test_word_exact_edit_and_same_style_run_split_pass(self):
        self.accept('docx', self.word())

        def split(paragraphs):
            edited = paragraphs[2].find('w:r', NS)
            new = ET.fromstring(ET.tostring(edited))
            first, second = edited.find('w:t', NS), new.find('w:t', NS)
            first.text, second.text = first.text[:7], first.text[7:]
            paragraphs[2].append(new)

        self.accept('docx', self.word(split))

    def test_word_accidental_duplicate_and_style_loss_fail(self):
        self.reject('docx', self.word(lambda p: setattr(p[5].find('w:r/w:t', NS), 'text', '请在周五下午三点前提交验收材料。')),
                    'referenceAndArchiveUnchanged')
        self.reject('docx', self.word(lambda p: setattr(p[3].find('w:r/w:t', NS), 'text', '口径说明：本期验收窗口延至下周一。')),
                    'referenceAndArchiveUnchanged')
        self.reject('docx', self.word(lambda p: p[2].find('w:r/w:rPr/w:color', NS).set(W + 'val', 'FF0000')),
                    'allOtherContentAndFormattingPreserved')

    def test_powerpoint_exact_edit_passes(self):
        self.accept('pptx', self.ppt())

    def test_powerpoint_duplicate_title_wrong_slide_and_style_loss_fail(self):
        self.reject('pptx', self.ppt(wrong_slide=True), 'archiveSlideUnchanged')
        self.reject('pptx', self.ppt(change=lambda shapes: shapes[0].find('.//a:rPr', NS).set('sz', '1200')),
                    'allOtherContentAndFormattingPreserved')

    def test_powerpoint_only_new_standard_empty_notes_are_ignored(self):
        source, edited = self.ppt()
        with_generated_notes = attach_generated_notes(edited)
        report = check('pptx', source, with_generated_notes, changed=True)
        self.assertTrue(report['passed'], report)
        self.assertEqual(report['generatedEmptyNotesParts'], [
            'ppt/notesMasters/notesMaster1.xml', 'ppt/notesSlides/notesSlide1.xml', 'ppt/theme/theme2.xml'])
        for added_note in ('请提醒客户提交报告', '   '):
            with self.subTest(added_note=added_note):
                bad = check('pptx', source, attach_generated_notes(edited, note=added_note), changed=True)
                self.assertFalse(bad['passed'])
                self.assertEqual(bad['generatedEmptyNotesParts'], [])
        changed_theme = check('pptx', source, attach_generated_notes(edited, theme_accent='FF0000'), changed=True)
        self.assertFalse(changed_theme['passed'])
        self.assertEqual(changed_theme['generatedEmptyNotesParts'], [])
        authored_source = attach_generated_notes(source, note='保留的讲者提醒')
        self.assertFalse(check('pptx', authored_source, with_generated_notes, changed=True)['passed'])

    def test_powerpoint_notes_normalization_preserves_used_theme_and_every_font_slot(self):
        source, edited = self.ppt()
        changed_theme = check('pptx', source, attach_generated_notes(edited, active_slide_theme=True), changed=True)
        self.assertFalse(changed_theme['passed'])
        self.assertEqual(changed_theme['generatedEmptyNotesParts'], [])
        for slot in ('latin', 'ea', 'cs', 'sym'):
            with self.subTest(slot=slot):
                source, edited = self.ppt(change=lambda shapes: shapes[0].find('.//a:rPr', NS).remove(
                    shapes[0].find('.//a:rPr/a:' + slot, NS)))
                report = check('pptx', source, attach_generated_notes(edited), changed=True)
                self.assertFalse(report['passed'])
                self.assertTrue(report['generatedEmptyNotesParts'])

    def test_excel_exact_edit_with_inline_strings_passes(self):
        self.accept('xlsx', self.xlsx())

    def test_excel_unselected_and_history_statuses_fail(self):
        self.reject('xlsx', self.xlsx(change=lambda c: self.status(c['D5'])), 'selectedAndUnselectedCurrentStatusesCorrect')
        self.reject('xlsx', self.xlsx(historical=True), 'historicalStatusesUnchanged')

    def test_excel_constant_in_place_of_formula_and_stale_cache_fail(self):
        self.reject('xlsx', self.xlsx(change=lambda c: c['E2'].remove(c['E2'].find('s:f', NS))),
                    'formulaResultsAndCachesCorrect')
        report = check('xlsx', *self.xlsx(change=lambda c: setattr(c['E2'].find('s:v', NS), 'text', '0')), changed=True)
        self.assertFalse(report['passed'])
        self.assertFalse(report['checks']['formulaResultsAndCachesCorrect'])
        self.assertEqual(report['staleFormulaCaches'], [{'cell': '当期费用!E2', 'cached': 0.0, 'computed': 145.5}])

    def test_excel_style_loss_fails(self):
        self.reject('xlsx', self.xlsx(change=lambda c: c['D2'].attrib.pop('s')), 'allOtherContentAndFormattingPreserved')

    def test_excel_equivalent_fill_and_alignment_keep_real_changes_visible(self):
        source, edited = self.xlsx()
        member = 'xl/styles.xml'
        with zipfile.ZipFile(edited) as package:
            styles = xml(package, member)
        color = styles.find('s:fills/s:fill/s:patternFill[@patternType="solid"]/s:fgColor[@indexed="46"]', NS)
        del color.attrib['indexed']
        color.set('rgb', '00CC99FF')
        aligned = styles.find('s:cellXfs/s:xf/s:alignment/..', NS)
        aligned.set('applyAlignment', '1')
        self.accept('xlsx', (source, rewrite_member(edited, member, styles)))

        def reject_style():
            self.reject('xlsx', (source, rewrite_member(edited, member, styles)), 'allOtherContentAndFormattingPreserved')

        color.set('rgb', '00AA99FF')
        reject_style()
        color.set('rgb', '00CC99FF')
        alignment = aligned.find('s:alignment', NS)
        alignment.set('horizontal', 'right')
        reject_style()
        alignment.set('horizontal', 'center')
        aligned.set('applyAlignment', '0')
        reject_style()
        aligned.set('applyAlignment', '1')
        ET.SubElement(styles.find('s:cellStyleXfs/s:xf', NS), S + 'alignment', horizontal='right')
        # Check the pair in reverse: a nondefault base makes omitted/1 ineligible.
        aligned.attrib.pop('applyAlignment')
        self.reject('xlsx', (source, rewrite_member(edited, member, styles)), 'allOtherContentAndFormattingPreserved')

    def test_excel_custom_palette_is_not_the_default(self):
        source, edited = self.xlsx()
        member = 'xl/styles.xml'
        with zipfile.ZipFile(source) as package:
            styles = xml(package, member)
        palette = ET.SubElement(ET.SubElement(styles, S + 'colors'), S + 'indexedColors')
        for index in range(47):
            ET.SubElement(palette, S + 'rgbColor', rgb='00CCFFCC' if index == 42 else '00FF0000')
        custom_source = rewrite_member(source, member, styles)
        self.reject('xlsx', (custom_source, edited), 'allOtherContentAndFormattingPreserved')


if __name__ == '__main__':
    unittest.main()
