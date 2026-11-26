from datetime import datetime, timedelta
from io import BytesIO
from pathlib import Path
import tempfile
import unittest

from openpyxl import load_workbook
from openpyxl.utils.datetime import to_excel

from office_round_checks import verify
from office_round_fixtures import monthly_schedule
from test_office_round_expense_review import S, rewrite


class MonthlyScheduleChecks(unittest.TestCase):
    def setUp(self):
        directory = self.enterContext(tempfile.TemporaryDirectory())
        source = Path(directory) / 'source.xlsx'
        monthly_schedule(source)
        self.v2 = source.with_name('v2.xlsx')
        self.book = load_workbook(self.v2)
        self.sheet = self.book.create_sheet('明年')
        for row in range(2, 14):
            cell = self.sheet.cell(row, 1, datetime(2027, row - 1, 15))
            cell.number_format = 'yyyy-mm-dd'

    def check(self, saved):
        return verify('xlsx-schedule-restore-month-fill', self.v2, saved)

    def saved(self):
        stream = BytesIO()
        self.book.save(stream)
        return stream

    def test_real_monthly_dates_pass_but_fixed_day_steps_fail(self):
        self.assertTrue(self.check(self.saved())['passed'])
        for row in range(4, 14):
            self.sheet.cell(row, 1).value = datetime(2027, 1, 15) + timedelta(days=31 * (row - 2))
        report = self.check(self.saved())
        self.assertFalse(report['passed'])
        self.assertIn('A13', report['facts']['invalidDates'])

    def test_edate_requires_the_saved_result(self):
        for row in range(4, 14):
            self.sheet.cell(row, 1).value = f'=EDATE(A{row - 1},1)'
        saved = self.saved()
        self.assertFalse(self.check(saved)['checks']['monthlyDates'])

        def set_caches(root):
            for row in range(4, 14):
                value = root.find(f'.//{S}c[@r="A{row}"]/{S}v')
                value.text = str(to_excel(datetime(2027, row - 1, 15)))

        cached = rewrite(saved.getvalue(), 'xl/worksheets/sheet3.xml', set_caches)
        self.assertTrue(self.check(BytesIO(cached))['passed'])

    def test_extra_content_fails(self):
        self.sheet['B1'] = '额外内容'
        report = self.check(self.saved())
        self.assertFalse(report['passed'])
        self.assertEqual(report['facts']['extraCells'], ['B1'])

    def test_replacing_formula_or_losing_header_style_fails_restore(self):
        for cell, property_name, value in [('D2', 'value', 2), ('E1', 'style', 'Normal')]:
            with self.subTest(cell=cell):
                book = load_workbook(self.v2)
                setattr(book['月度排班'][cell], property_name, value)
                saved = BytesIO()
                book.save(saved)
                result = verify('xlsx-schedule-restore-month-fill', self.v2, saved, original=True)
                self.assertEqual(result['facts']['changedCells'], ['月度排班!' + cell])
                self.assertFalse(result['passed'])
