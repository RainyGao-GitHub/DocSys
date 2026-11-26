from io import BytesIO
import unittest

from openpyxl import load_workbook

from office_round_checks import verify
from office_round_fixtures import weekly_orders


class WeeklyOrdersChecks(unittest.TestCase):
    def test_filter_metadata_and_visibility_checked_separately(self):
        before = BytesIO()
        weekly_orders(before)
        book = load_workbook(before)
        sheet = book['订单']
        for row in range(2, 32):
            sheet.row_dimensions[row].hidden = (sheet[f'D{row}'].value, sheet[f'H{row}'].value) != ('华东', '未发货')
        after = BytesIO()
        book.save(after)
        checks = verify('xlsx-weekly-orders-print', before, after)['checks']
        self.assertTrue(checks['filteredRows'])
        self.assertFalse(checks['nativeFilterColumns'])

    def test_undo_requires_original_margins_and_styles(self):
        before = BytesIO()
        weekly_orders(before)
        book = load_workbook(before)
        sheet = book['订单']
        sheet.page_margins.footer = 0.3
        sheet['G33'].number_format = '0'
        after = BytesIO()
        book.save(after)
        checks = verify('xlsx-weekly-orders-print', before, after, original=True)['checks']
        self.assertFalse(checks['printSettingsRestored'])
        self.assertFalse(checks['ordersValuesTypesFormulasAndStyles'])
