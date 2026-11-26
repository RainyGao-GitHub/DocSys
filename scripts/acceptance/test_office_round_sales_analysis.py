"""Check both accepted implementations of the sales-analysis highlighting."""
from copy import copy
from io import BytesIO
import unittest

from openpyxl import load_workbook
from openpyxl.formatting.rule import Rule
from openpyxl.styles import Font, PatternFill
from openpyxl.styles.differential import DifferentialStyle

from office_round_checks import verify
from office_round_fixtures import sales


PINK = PatternFill('solid', fgColor='FFC7CE')


class OfficeRoundSalesAnalysis(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        source = BytesIO()
        sales(source)
        cls.source = source.getvalue()

    def workbook(self):
        return load_workbook(BytesIO(self.source))

    def report(self, book):
        summary = book.create_sheet('地区汇总')
        summary.append(['地区', '销售额', '去年同期', '同比增长率'])
        for row, region in enumerate(('华东', '华南', '华北', '西南'), 2):
            summary.cell(row, 1, region)
            summary.cell(row, 2, f'=SUMIF(销售明细!B2:B49,A{row},销售明细!D2:D49)')
            summary.cell(row, 3, f'=SUMIF(销售明细!B2:B49,A{row},销售明细!E2:E49)')
            summary.cell(row, 4, f'=IFERROR((B{row}-C{row})/C{row},"")').number_format = '0.0%'
        result = BytesIO()
        book.save(result)
        return verify('xlsx-analysis', BytesIO(self.source), BytesIO(result.getvalue()))

    def decline_rows(self, sheet):
        return [row for row in range(2, 50) if sheet.cell(row, 4).value < sheet.cell(row, 5).value]

    def fill_rows(self, sheet, rows):
        for row in rows:
            for column in range(1, 7):
                sheet.cell(row, column).fill = copy(PINK)

    def test_static_fill_on_exact_decline_rows_is_accepted(self):
        book = self.workbook()
        self.fill_rows(book.active, self.decline_rows(book.active))
        report = self.report(book)
        self.assertTrue(report['checks']['declinesInPink'], report)
        self.assertTrue(report['checks']['originalCellStyle'], report)

    def test_static_fill_must_cover_exactly_full_decline_rows(self):
        cases = {
            'missing': lambda rows: rows[:-1],
            'extra': lambda rows: rows + [next(row for row in range(2, 50) if row not in rows)],
            'partial': lambda rows: rows,
        }
        for name, select_rows in cases.items():
            with self.subTest(name=name):
                book = self.workbook()
                sheet = book.active
                rows = self.decline_rows(sheet)
                if name == 'partial':
                    for row in select_rows(rows):
                        for column in range(1, 6):
                            sheet.cell(row, column).fill = copy(PINK)
                else:
                    self.fill_rows(sheet, select_rows(rows))
                self.assertFalse(self.report(book)['checks']['declinesInPink'])

    def test_static_fill_does_not_hide_font_or_number_format_changes(self):
        book = self.workbook()
        sheet = book.active
        row = self.decline_rows(sheet)[0]
        self.fill_rows(sheet, self.decline_rows(sheet))
        sheet.cell(row, 1).font = Font(name='Arial', bold=True)
        sheet.cell(row, 2).number_format = '0.00'
        report = self.report(book)
        self.assertTrue(report['checks']['declinesInPink'], report)
        self.assertFalse(report['checks']['originalCellStyle'], report)

    def test_existing_conditional_format_rule_is_accepted(self):
        book = self.workbook()
        rule = Rule(type='expression', formula=['D2<E2'],
                    dxf=DifferentialStyle(fill=PatternFill('solid', fgColor='FFC7CE')))
        book.active.conditional_formatting.add('A2:F49', rule)
        report = self.report(book)
        self.assertTrue(report['checks']['declinesInPink'], report)
        self.assertTrue(report['checks']['originalCellStyle'], report)

    def test_original_path_rejects_leftover_static_fill(self):
        book = self.workbook()
        self.fill_rows(book.active, self.decline_rows(book.active))
        result = BytesIO()
        book.save(result)
        report = verify('xlsx-analysis', BytesIO(self.source), BytesIO(result.getvalue()), original=True)
        self.assertFalse(report['checks']['originalCellStyle'], report)
        self.assertFalse(report['passed'], report)


if __name__ == '__main__':
    unittest.main()
