"""Test the budget oracle with independent changes to cache, style and dimensions."""
from io import BytesIO
import unittest

from office_round_checks import verify
from office_round_fixtures import budget_supplier
from test_office_round_expense_review import S, rewrite


class BudgetSupplierChecks(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        fixture = BytesIO()
        budget_supplier(fixture)
        cls.source = fixture.getvalue()

        def cache(values):
            def fill(root):
                for address, value in values.items():
                    root.find(f'.//{S}c[@r="{address}"]/{S}v').text = str(value)
            return fill

        cls.persisted = rewrite(cls.source, 'xl/worksheets/sheet1.xml', cache({'D22': 187225}))
        cls.persisted = rewrite(cls.persisted, 'xl/worksheets/sheet2.xml',
                                cache(dict(B2=42100, B3=45425, B4=48375, B5=51325, B6=187225)))

    def report(self, workbook):
        return verify('xlsx-budget-supplier-rename', BytesIO(self.source), BytesIO(workbook), original=True)

    def test_default_table_flags_are_equivalent_but_a_different_style_fails(self):
        part = 'xl/tables/table1.xml'
        normalized = rewrite(self.persisted, part, lambda root: root.find(f'{S}tableStyleInfo').set('showLastColumn', '0'))
        self.assertTrue(self.report(normalized)['passed'])
        changed = rewrite(normalized, part, lambda root: root.find(f'{S}tableStyleInfo').set('name', 'TableStyleMedium3'))
        self.assertFalse(self.report(changed)['checks']['tableStyle'])

    def test_formula_cache_must_match_even_when_formula_text_is_intact(self):
        def corrupt(root):
            root.find(f'.//{S}c[@r="B6"]/{S}v').text = '187226'

        result = self.report(rewrite(self.persisted, 'xl/worksheets/sheet2.xml', corrupt))
        self.assertTrue(result['checks']['valuesTypesAndFormulas'])
        self.assertFalse(result['checks']['cachedSums'])

    def test_column_width_change_fails_the_layout_check(self):
        changed = rewrite(self.persisted, 'xl/worksheets/sheet1.xml', lambda root: root.find(f'{S}cols/{S}col').set('width', '9'))
        self.assertFalse(self.report(changed)['checks']['sheetLayout'])
