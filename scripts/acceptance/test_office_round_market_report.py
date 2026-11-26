"""The market report checker must reject silent reference and formatting loss."""
from io import BytesIO
import unittest
from zipfile import ZipFile

from docx.oxml.ns import qn
from lxml import etree

from office_round_checks import verify
from office_round_fixtures import market_report


class MarketReportChecks(unittest.TestCase):
    def setUp(self):
        self.source = BytesIO()
        market_report(self.source)

    def mutate(self, part, change):
        result = BytesIO()
        with ZipFile(self.source) as package, ZipFile(result, 'w') as edited:
            for name in package.namelist():
                data = package.read(name)
                if name == part:
                    root = etree.fromstring(data)
                    change(root)
                    data = etree.tostring(root)
                edited.writestr(name, data)
        return result

    def check(self, file):
        return verify('docx-market-report-references', self.source, file, original=True)['checks']

    def test_reject_shifted_anchor_with_same_note_and_body_text(self):
        def move(root):
            reference = next(root.iter(qn('w:footnoteReference'))).getparent()
            reference.getparent().insert(0, reference)
        self.assertTrue(all(self.check(self.source).values()))
        self.assertFalse(self.check(self.mutate('word/document.xml', move))['footnotesRestored'])

    def test_reject_changed_link_mode(self):
        def change(root):
            next(r for r in root if r.get('Type').endswith('/hyperlink')).attrib.pop('TargetMode')
        self.assertFalse(self.check(self.mutate('word/_rels/document.xml.rels', change))['linksRestored'])

    def test_reject_changed_styles_and_direct_run_format(self):
        def size(root):
            next(root.find(qn('w:style')).iter(qn('w:sz'))).set(qn('w:val'), '70')
        def bold(root):
            next(root.iter(qn('w:b'))).set(qn('w:val'), 'false')
        self.assertFalse(self.check(self.mutate('word/styles.xml', size))['stylesUnchanged'])
        self.assertFalse(self.check(self.mutate('word/document.xml', bold))['otherRunsUnchanged'])
