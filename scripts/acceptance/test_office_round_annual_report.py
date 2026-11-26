"""Reject real formatting and section regressions in the annual report."""
from copy import deepcopy
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

from docx import Document
from docx.oxml import OxmlElement
from docx.oxml.ns import qn

from office_round_checks import verify_annual_report
from office_round_fixtures import annual_report


class AnnualReportChecks(unittest.TestCase):
    def test_only_chapter_body_may_share_the_two_column_section(self):
        with TemporaryDirectory() as output:
            source, changed = (Path(output) / name for name in ('source.docx', 'changed.docx'))
            annual_report(source)
            doc = Document(source)
            heading = next(p for p in doc.paragraphs if p.text.startswith('一、'))
            chapter_two = next(p for p in doc.paragraphs if p.text.startswith('二、'))
            for paragraph, count in [(heading._p.getprevious(), '1'), (chapter_two._p.getprevious(), '2')]:
                section = paragraph.get_or_add_pPr().get_or_add_sectPr()
                section.append(deepcopy(doc.sections[-1]._sectPr.find(qn('w:pgSz'))))
                columns = OxmlElement('w:cols')
                columns.set(qn('w:num'), count)
                section.append(columns)
            doc.save(changed)
            self.assertFalse(verify_annual_report(source, changed, original=False)[0]['chapterOneColumns'])
            heading._p.get_or_add_pPr().append(deepcopy(heading._p.getprevious().pPr.sectPr))
            doc.save(changed)
            self.assertTrue(verify_annual_report(source, changed, original=False)[0]['chapterOneColumns'])

    def test_undo_rejects_changed_style_and_landscape_section(self):
        with TemporaryDirectory() as output:
            source, changed = (Path(output) / name for name in ('source.docx', 'changed.docx'))
            annual_report(source)
            self.assertTrue(all(verify_annual_report(source, source, original=True)[0].values()))
            doc = Document(source)
            doc.styles['Report Cover'].font.bold = False
            section = doc.sections[0]
            section.page_width, section.page_height = section.page_height, section.page_width
            doc.save(changed)
            checks, _ = verify_annual_report(source, changed, original=True)
            self.assertFalse(checks['styles'])
            self.assertFalse(checks['sectionRestoration'])
            self.assertTrue(checks['samePicture'])
