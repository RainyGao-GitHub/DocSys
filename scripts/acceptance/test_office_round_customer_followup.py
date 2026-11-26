from io import BytesIO
import unittest

from openpyxl import load_workbook

from office_round_checks import verify
from office_round_fixtures import customer_followup


class CustomerFollowupChecks(unittest.TestCase):
    def test_original_and_native_fidelity_losses(self):
        source = BytesIO()
        customer_followup(source)
        scenario = 'xlsx-customer-followup-sort'
        self.assertTrue(verify(scenario, source, source, original=True)['passed'])
        book = load_workbook(source)
        sheet = book['2026 华东']
        sheet['A2'].comment = None
        sheet['A3'].hyperlink = None
        sheet.tables['跟进表'].tableColumns[-1].calculatedColumnFormula = None
        sheet._charts[0].series[0].cat.strRef.f = '2026 华东!$A$2:$A$9'
        damaged = BytesIO()
        book.save(damaged)
        result = verify(scenario, source, damaged, original=True)
        self.assertFalse(result['passed'])
        self.assertEqual({key for key, ok in result['checks'].items() if not ok},
                         {'notesAndLinks', 'tableDefinitions', 'chartReferences'})
