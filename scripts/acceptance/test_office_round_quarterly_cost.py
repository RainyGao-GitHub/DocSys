from io import BytesIO
import unittest

from openpyxl import load_workbook

from office_round_checks import verify
from office_round_fixtures import quarterly_cost


class QuarterlyCostChecks(unittest.TestCase):
    def test_lost_subtotal_collapse_marker(self):
        source = BytesIO()
        quarterly_cost(source)
        report = load_workbook(source)
        detail = report['费用明细']
        detail.row_dimensions.group(4, 7)
        detail.row_dimensions.group(9, 12, hidden=True)
        detail.row_dimensions[13].collapsed = True
        saved = BytesIO()
        report.save(saved)
        self.assertTrue(verify('xlsx-quarterly-cost-outline', source, saved)['checks']['outline'])
        detail.row_dimensions[13].collapsed = False
        broken = BytesIO()
        report.save(broken)
        self.assertFalse(verify('xlsx-quarterly-cost-outline', source, broken)['checks']['outline'])

    def test_undo_cannot_leave_an_explicit_default_height(self):
        source = BytesIO()
        quarterly_cost(source)
        report = load_workbook(source)
        report['费用明细'].row_dimensions[13].height = report['费用明细'].sheet_format.defaultRowHeight
        saved = BytesIO()
        report.save(saved)
        self.assertTrue(verify('xlsx-quarterly-cost-outline', source, source, original=True)['checks']['otherDimensions'])
        self.assertFalse(verify('xlsx-quarterly-cost-outline', source, saved, original=True)['checks']['otherDimensions'])
