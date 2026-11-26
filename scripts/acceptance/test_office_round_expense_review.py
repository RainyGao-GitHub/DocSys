"""Exercise the expense journey oracle with correct files and deliberate defects."""
from copy import copy
from io import BytesIO
import unittest
from zipfile import ZipFile

from lxml import etree
from openpyxl import load_workbook
from openpyxl.chart.data_source import NumData, NumVal, StrData, StrVal
from openpyxl.comments import Comment
from openpyxl.styles import Color, PatternFill
from openpyxl.worksheet.datavalidation import DataValidation

from office_round_checks import verify
from office_round_fixtures import expense_review


DETAIL = '十一月费用明细'
SUMMARY = '十一月费用汇总'
HELPER = '费用核算参数'
DRAFT = '十月废弃草稿'
S = '{http://schemas.openxmlformats.org/spreadsheetml/2006/main}'


def edited_book(source, notes=True):
    book = load_workbook(BytesIO(source))
    del book[DRAFT]
    book[HELPER].sheet_state = 'hidden'
    detail = book[DETAIL]
    detail.add_data_validation(DataValidation(type='list', sqref='F3:F8', formula1='"待复核,已复核,待补件"',
                                              allowBlank=True, showErrorMessage=True))
    if notes:
        detail['E4'].comment = Comment('请补交十一月班车月结单', '财务复核员')
        detail['E5'].comment = Comment('请复核签收数量', '财务复核员')
    detail['G4'].hyperlink = 'https://example.com/finance/shuttle/november'
    font = copy(detail['G4'].font)
    font.color, font.u = Color(theme=10), 'single'
    detail['G4'].font = font
    book[SUMMARY]._charts[0].series.pop()
    return book


def xlsx(book):
    stream = BytesIO()
    book.save(stream)
    return stream.getvalue()


def rewrite(source, part, edit):
    result = BytesIO()
    with ZipFile(BytesIO(source)) as before, ZipFile(result, 'w') as after:
        for name in before.namelist():
            content = before.read(name)
            if name == part:
                root = etree.fromstring(content)
                edit(root)
                content = etree.tostring(root)
            after.writestr(name, content)
    return result.getvalue()


class OfficeRoundExpenseReview(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        buffer = BytesIO()
        expense_review(buffer)
        cls.source = buffer.getvalue()

    def report(self, final, original=False):
        return verify('xlsx-expense-review', BytesIO(self.source), BytesIO(final), original=original)

    def assertFailedOnly(self, final, *checks, original=False):
        report = self.report(final, original=original)
        self.assertFalse(report['passed'])
        self.assertCountEqual([name for name, passed in report['checks'].items() if not passed], checks, report)

    def test_complete_edit_includes_native_objects(self):
        report = self.report(xlsx(edited_book(self.source)))
        self.assertTrue(report['passed'], report)

    def test_native_write_gap_fails_only_the_notes_check(self):
        self.assertFailedOnly(xlsx(edited_book(self.source, notes=False)), 'cellNotes')
        book = edited_book(self.source)
        note = copy(book[DETAIL]['E5'].comment)
        book[DETAIL]['E5'].comment = None
        book[DETAIL]['E6'].comment = note
        self.assertFailedOnly(xlsx(book), 'cellNotes')

    def test_partial_delete_or_unhidden_helper_fails(self):
        book = edited_book(self.source)
        book.create_sheet(DRAFT)
        self.assertFailedOnly(xlsx(book), 'sheetOrder', 'sheetVisibility')
        book = edited_book(self.source)
        book[HELPER].sheet_state = 'visible'
        self.assertFailedOnly(xlsx(book), 'sheetVisibility')

    def test_dropdown_must_cover_only_the_six_expenses_and_reject_bad_values(self):
        for defect in (dict(sqref='F3:F9'), dict(sqref='F4:F8'), dict(formula1='"待复核,待补件,已复核"'),
                       dict(showDropDown=True), dict(showErrorMessage=False), dict(errorStyle='warning')):
            with self.subTest(defect=defect):
                book = edited_book(self.source)
                rule = book[DETAIL].data_validations.dataValidation[0]
                for key, value in defect.items():
                    setattr(rule, key, value)
                self.assertFailedOnly(xlsx(book), 'statusDropdown')

    def test_display_text_without_external_relationship_fails(self):
        book = edited_book(self.source)
        book[DETAIL]['G4'].hyperlink = None
        self.assertFailedOnly(xlsx(book), 'externalHyperlink')

    def test_link_cannot_change_existing_display_text_or_unrelated_font_properties(self):
        book = edited_book(self.source)
        cell = book[DETAIL]['G4']
        cell.value = '查看凭证'
        font = copy(cell.font)
        font.bold = True
        cell.font = font
        self.assertFailedOnly(xlsx(book), 'originalValuesTypesAndFormulas', 'originalCellStyles')

    def test_chart_with_same_label_still_needs_native_category_and_value_bindings(self):
        book = edited_book(self.source)
        book[SUMMARY]._charts[0].series[0].val.numRef.f = "'十一月费用汇总'!$C$3:$C$5"
        self.assertFailedOnly(xlsx(book), 'retargetedChart')

    def test_chart_must_keep_chart_position_and_series_color(self):
        book = edited_book(self.source)
        chart = book[SUMMARY]._charts[0]
        chart.anchor._from.col += 1
        chart.series[0].graphicalProperties.solidFill = 'C62828'
        self.assertFailedOnly(xlsx(book), 'chartAppearance')

    def test_native_chart_caches_must_match_the_bound_cells(self):
        book = edited_book(self.source)
        series = book[SUMMARY]._charts[0].series[0]
        series.cat.strRef.strCache = StrData(ptCount=3, pt=[StrVal(idx=i, v=category) for i, category in enumerate(
            ('办公耗材', '差旅交通', '劳保防护'))])
        series.val.numRef.numCache = NumData(ptCount=3, pt=[NumVal(idx=i, v=amount) for i, amount in enumerate((206, 343, 344))])
        report = self.report(xlsx(book))
        self.assertTrue(report['passed'], report)
        series.val.numRef.numCache.pt[1].v = 342
        self.assertFailedOnly(xlsx(book), 'chartCache')

    def test_argb_alpha_is_serialization_but_rgb_is_style(self):
        def zero_alpha(styles):
            for color in styles.iter(f'{S}color', f'{S}fgColor', f'{S}bgColor'):
                if color.get('rgb'):
                    color.set('rgb', '00' + color.get('rgb')[-6:])

        final = xlsx(edited_book(self.source))
        self.assertTrue(self.report(rewrite(final, 'xl/styles.xml', zero_alpha))['passed'])
        book = edited_book(self.source)
        book[DETAIL]['A2'].fill = PatternFill('solid', fgColor='FF203865')
        self.assertFailedOnly(xlsx(book), 'originalCellStyles')

    def test_hidden_sheet_style_and_formula_are_still_checked(self):
        book = edited_book(self.source)
        book[HELPER]['B4'].fill = PatternFill('solid', fgColor='FFFF0000')
        book[SUMMARY]['C4'].value = 450
        self.assertFailedOnly(xlsx(book), 'originalValuesTypesAndFormulas', 'originalCellStyles', 'formulaResults')

    def test_wrong_saved_formula_cache_fails_even_with_the_right_formula(self):
        def change_cache(sheet):
            sheet.find(f'.//{S}c[@r="E9"]/{S}v').text = '892'

        final = rewrite(xlsx(edited_book(self.source)), 'xl/worksheets/sheet1.xml', change_cache)
        self.assertFailedOnly(final, 'formulaResults')

    def test_restored_round_accepts_equivalent_serialization(self):
        book = load_workbook(BytesIO(self.source))
        book[SUMMARY]['C4'].value = '=费用核算参数!b4'
        restored = rewrite(xlsx(book), 'xl/drawings/drawing1.xml', lambda drawing: drawing[0].set('editAs', 'twoCell'))
        report = self.report(restored, original=True)
        self.assertTrue(report['passed'], report)

    def test_undo_cannot_leave_a_hidden_draft_or_lost_native_series(self):
        book = load_workbook(BytesIO(self.source))
        book[DRAFT].sheet_state = 'hidden'
        book[SUMMARY]._charts[0].series.pop()
        self.assertFailedOnly(xlsx(book), 'sheetVisibility', 'originalNativeObjects', original=True)


if __name__ == '__main__':
    unittest.main()
