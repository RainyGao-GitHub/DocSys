"""Detect changes to untouched header formatting and native page fields."""
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

from docx import Document
from docx.oxml.ns import qn

from office_round_checks import verify_framework_agreement
from office_round_fixtures import framework_agreement


class FrameworkAgreementChecks(unittest.TestCase):
    def test_restoration_keeps_header_format_and_page_field(self):
        with TemporaryDirectory() as directory:
            source, edited = [Path(directory) / name for name in ('source.docx', 'edited.docx')]
            framework_agreement(source)
            self.assertTrue(all(verify_framework_agreement(source, source, True)[0].values()))
            doc = Document(source)
            doc.sections[1].header.paragraphs[0].runs[1].bold = True
            field = next(doc.sections[1].footer._element.iter(qn('w:instrText')))
            field.text = ' NUMPAGES '
            doc.save(edited)
            checks, _ = verify_framework_agreement(source, edited, True)
            self.assertTrue(checks['textAndSurroundings'])
            self.assertFalse(checks['runFormatting'])
            self.assertFalse(checks['pageFieldAndReferences'])
