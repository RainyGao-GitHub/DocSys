"""Check that contract restoration rejects changes hidden in Word review metadata."""
from io import BytesIO
import unittest
from zipfile import ZipFile

from docx.oxml.ns import qn
from lxml import etree

from office_round_checks import verify
from office_round_fixtures import contract_review


class OfficeRoundContractReview(unittest.TestCase):
    def setUp(self):
        self.fixture = BytesIO()
        contract_review(self.fixture, '法务助理')

    def check_restoration(self, saved):
        return verify('docx-contract-review-revisions', self.fixture, saved, original=True)

    def edit_part(self, part, edit):
        saved = BytesIO()
        with ZipFile(self.fixture) as source, ZipFile(saved, 'w') as target:
            for name in source.namelist():
                data = source.read(name)
                if name == part:
                    root = etree.fromstring(data)
                    edit(root)
                    data = etree.tostring(root)
                target.writestr(name, data)
        return saved

    def test_unchanged_contract_passes(self):
        self.assertTrue(self.check_restoration(self.fixture)['passed'])

    def test_changed_revision_author_fails_restoration(self):
        saved = self.edit_part('word/document.xml', lambda root:
                               next(root.iter(qn('w:ins'))).set(qn('w:author'), '法务助理'))
        result = self.check_restoration(saved)
        self.assertFalse(result['passed'])
        self.assertFalse(result['checks']['revisionsRestored'])

    def test_resolved_flag_fails_restoration_even_with_same_thread(self):
        saved = self.edit_part('word/commentsExtended.xml', lambda root:
                               root[0].set(f'{{{root.nsmap["w15"]}}}done', '1'))
        result = self.check_restoration(saved)
        self.assertFalse(result['passed'])
        self.assertFalse(result['checks']['commentsRestored'])


if __name__ == '__main__':
    unittest.main()
