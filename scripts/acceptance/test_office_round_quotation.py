"""Ensure the quotation checker catches changes hidden by equivalent Word XML."""
from io import BytesIO
import unittest

from docx import Document
from docx.shared import RGBColor

from office_round_checks import verify
from office_round_fixtures import quotation


class OfficeRoundQuotation(unittest.TestCase):
    def test_round_undo_rejects_lost_run_format(self):
        fixture = BytesIO()
        quotation(fixture)
        self.assertTrue(verify('docx-quotation-table-tidy', fixture, fixture, original=True)['passed'])
        doc = Document(fixture)
        note = doc.tables[0].cell(1, 4).paragraphs[0].runs[0]
        note.font.color.rgb = RGBColor.from_string('000000')
        saved = BytesIO()
        doc.save(saved)
        result = verify('docx-quotation-table-tidy', fixture, saved, original=True)
        self.assertFalse(result['checks']['tableRestored'])
        self.assertTrue(result['checks']['outsideText'])

    def test_round_undo_rejects_lost_merge(self):
        fixture = BytesIO()
        quotation(fixture)
        doc = Document(fixture)
        lower = doc.tables[0].rows[4]._tr.tc_lst[0].tcPr
        lower.remove(lower.vMerge)
        saved = BytesIO()
        doc.save(saved)
        self.assertFalse(verify('docx-quotation-table-tidy', fixture, saved, original=True)['checks']['tableRestored'])
