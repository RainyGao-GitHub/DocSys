"""Allow equivalent baseline serialization while detecting a stray raised character."""
from io import BytesIO
import unittest

from docx import Document
from docx.oxml import OxmlElement
from docx.oxml.ns import qn

from office_round_checks import verify_service_contract
from office_round_fixtures import service_contract


class OfficeRoundServiceContract(unittest.TestCase):
    def test_baseline_serialization_does_not_hide_a_stray_superscript(self):
        source, docx = BytesIO(), BytesIO()
        service_contract(source)
        document = Document(source)
        paragraph = next(p for p in document.paragraphs if '面积 120' in p.text)
        run = paragraph.runs[1]
        before, after = run.text.split('提', 1)
        run.text = before
        corrected = paragraph.add_run('提')
        paragraph.add_run(after)
        alignment = OxmlElement('w:vertAlign')
        alignment.set(qn('w:val'), 'baseline')
        corrected._r.get_or_add_rPr().append(alignment)
        document.save(docx)
        self.assertTrue(all(verify_service_contract(source, docx, original=True)[0].values()))
        alignment.set(qn('w:val'), 'superscript')
        docx = BytesIO()
        document.save(docx)
        self.assertFalse(verify_service_contract(source, docx, original=True)[0]['unchangedTextAndFormatting'])

    def test_explicit_strike_reset_does_not_hide_a_struck_untouched_phrase(self):
        source, docx = BytesIO(), BytesIO()
        service_contract(source)
        document = Document(source)
        run = next(p.runs[-1] for p in document.paragraphs if '50,000' in p.text)
        run.font.strike = False
        document.save(docx)
        self.assertTrue(all(verify_service_contract(source, docx, original=True)[0].values()))
        run.font.strike = True
        docx = BytesIO()
        document.save(docx)
        self.assertFalse(verify_service_contract(source, docx, original=True)[0]['unchangedTextAndFormatting'])
