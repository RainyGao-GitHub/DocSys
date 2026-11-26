"""Check the sales tracker oracle against independently introduced defects."""
from io import BytesIO
import unittest

from openpyxl.styles import Side

from office_round_checks import verify
from office_round_fixtures import sales_tracker
from test_office_round_expense_review import S, rewrite


class OfficeRoundSalesTracker(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.source = BytesIO()
        sales_tracker(cls.source)

    def report(self, result):
        return verify('xlsx-sales-tracker-fill-move', BytesIO(self.source.getvalue()), BytesIO(result), original=True)

    def test_original_roundtrip_checks_formula_caches(self):
        self.assertTrue(self.report(self.source.getvalue())['passed'])

        def corrupt(sheet):
            sheet.find(f'.//{S}c[@r="D2"]/{S}v').text = '17999'

        report = self.report(rewrite(self.source.getvalue(), 'xl/worksheets/sheet1.xml', corrupt))
        self.assertFalse(report['checks']['lookupReferencesAndCaches'])
        self.assertTrue(report['checks']['exactCellsAndStyles'])

    def test_visible_border_damage_is_not_normalized(self):
        def corrupt(styles):
            edge = next(edge for edge in styles.findall(f'.//{S}bottom') if edge.get('style') == Side(style='medium').style)
            edge.set('style', 'thin')

        report = self.report(rewrite(self.source.getvalue(), 'xl/styles.xml', corrupt))
        self.assertFalse(report['checks']['exactCellsAndStyles'])
        self.assertIn('销售跟踪!A1', report['facts']['cellDifferences'])


if __name__ == '__main__':
    unittest.main()
