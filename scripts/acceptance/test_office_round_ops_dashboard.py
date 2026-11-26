"""Exercise the operations-dashboard oracle against defects in saved files."""
from io import BytesIO
import unittest
from zipfile import ZipFile

from lxml import etree

from office_round_checks import verify
from office_round_fixtures import ops_dashboard


class OfficeRoundOpsDashboard(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        fixture = BytesIO()
        ops_dashboard(fixture)
        cls.source = fixture.getvalue()

    def check(self, final, original=True):
        return verify('xlsx-ops-dashboard-tidy', BytesIO(self.source), BytesIO(final), original=original)

    def changed(self, part, path, edit):
        result = BytesIO()
        with ZipFile(BytesIO(self.source)) as before, ZipFile(result, 'w') as after:
            for name in before.namelist():
                xml = before.read(name)
                if name == part:
                    root = etree.fromstring(xml)
                    edit(root.find(path))
                    xml = etree.tostring(root)
                after.writestr(name, xml)
        return result.getvalue()

    def test_fixture_matches_only_undo_expectation(self):
        self.assertTrue(self.check(self.source)['passed'])
        self.assertFalse(self.check(self.source, original=False)['passed'])

    def test_wrong_cache_with_same_formula(self):
        final = self.changed('xl/worksheets/sheet2.xml', './/{*}c[@r="C4"]/{*}v',
                             lambda cell: setattr(cell, 'text', '0.84'))
        checks = self.check(final)['checks']
        self.assertTrue(checks['cellValuesAndFormulas'])
        self.assertFalse(checks['parameterFormulaCaches'])

    def test_axis_minimum_and_rule_threshold_must_be_restored(self):
        cases = [
            ('xl/charts/chart1.xml', './/{*}valAx/{*}scaling/{*}min',
             lambda node: node.set('val', '0'), 'valueAxis'),
            ('xl/worksheets/sheet2.xml', './/{*}cfRule[@type="cellIs"]/{*}formula',
             lambda node: setattr(node, 'text', '0.85'), 'conditionalFormats'),
            ('xl/workbook.xml', './/{*}sheet[@name="参数"]',
             lambda node: node.set('state', 'hidden'), 'sheetVisibility'),
        ]
        for part, path, edit, check in cases:
            with self.subTest(check=check):
                self.assertFalse(self.check(self.changed(part, path, edit))['checks'][check])


if __name__ == '__main__':
    unittest.main()
