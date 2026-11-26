import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import path from 'node:path';
import { live, python } from './word-handoff-live.mjs';

const output = process.argv[2];
assert.ok(output, 'Usage: node scripts/office/test-spreadsheet-conditional-reopen-live.mjs EVIDENCE_DIR');
await fs.mkdir(output, { recursive:true });
const run = await live(output, 'xlsx');
const sheet = 'Purchase Orders';
const source = path.join(run.evidence, 'source.xlsx');
const cellIs = (formula1, operator = 'greaterThan') => ({ type:'cellIs', operator, formula1 });
const original = [
    ['D2:D8', cellIs('8000'), '#FFC7CE'],
    ['D2:D8', { type:'containsText', text:'On hold' }, '#FFEB9C'],
    ['D2:D8', { type:'top10', rank:2, bottom:false, percent:false }, '#C6EFCE'],
    ['C2:C8', cellIs('50'), '#DDEBF7'],
    ['E2:E8', cellIs('10'), '#FCE4D6'],
    ['F2:F8', cellIs('20', 'lessThan'), '#E4DFEC'],
].map(([range, rule, fill], index) => ({ ranges:[range], priority:index + 1, stopIfTrue:false, rule, fill }));
const updates = new Map([[1, cellIs('10000')], [5, cellIs('7')]]);
const edited = original.map(entry => ({ ...entry, rule:updates.get(entry.priority) ?? entry.rule }));
let editor;

async function readRules(label, expected) {
    const state = await editor.read(sheet, 'A1:F8');
    const rules = state.structure.conditionalFormats.map(({ ranges, priority, stopIfTrue, rule, format }) => ({
        ranges, priority, stopIfTrue, fill:format?.fill,
        rule:rule.type === 'cellIs' ? { ...rule, formula1:rule.formula1.replace(/^=/, '') } : rule,
    })).sort((a, b) => a.priority - b.priority);
    await run.save(label + '-rules.json', rules);
    assert.equal(rules.length, expected.length,
        label + ': office_read expected ' + expected.length + ' rules, got ' + rules.length + ' ' + JSON.stringify(rules));
    assert.deepEqual(rules, expected, label + ': office_read rule criteria and formats');
    console.log('PASS', label, rules.length, 'rules in office_read');
    return state;
}

async function edit(ops) {
    const result = await editor.command({ action:'exec', ops });
    assert.equal(result.complete, true, JSON.stringify(result.results));
    assert.equal(result.applied, ops.length, JSON.stringify(result.results));
}

async function saveAndClose(label, expected) {
    await run.snapshot(label + '-editor', editor);
    await editor.page.close();
    await run.waitClosed();
    const receipt = await run.api('/agent/office/snapshot', { vid:run.target.reposId, path:run.target.path, name:run.target.name });
    assert.equal(receipt.source, 'REPOSITORY_FILE');
    const file = path.join(run.evidence, label + '.xlsx');
    await fs.writeFile(file, Buffer.from(receipt.snapshotBase64, 'base64'));
    const facts = JSON.parse(python(`
import json, sys, warnings
from zipfile import ZipFile
from lxml import etree
from openpyxl import load_workbook

warnings.filterwarnings('ignore', message='Conditional Formatting extension is not supported.*')
ns = {'s': 'http://schemas.openxmlformats.org/spreadsheetml/2006/main',
      'x14': 'http://schemas.microsoft.com/office/spreadsheetml/2009/9/main',
      'xm': 'http://schemas.microsoft.com/office/excel/2006/main'}
with ZipFile(sys.argv[2]) as package:
    sheet_xml = etree.fromstring(package.read('xl/worksheets/sheet1.xml'))
    styles = etree.fromstring(package.read('xl/styles.xml'))
blocks = sheet_xml.xpath('.//x14:conditionalFormattings/x14:conditionalFormatting', namespaces=ns)
regions = sheet_xml.findall('s:conditionalFormatting', ns) + blocks
rules = []
def flag(node, name):
    return node.get(name) in ('1', 'true')

for region in regions:
    ranges = (region.get('sqref') or region.findtext('xm:sqref', namespaces=ns)).split()
    for node in region.xpath('s:cfRule | x14:cfRule', namespaces=ns):
        criteria = {'type': node.get('type')}
        if criteria['type'] == 'cellIs':
            first, *rest = node.xpath('s:formula/text() | xm:f/text()', namespaces=ns)
            criteria.update(operator=node.get('operator'), formula1=first.removeprefix('='))
            if rest:
                criteria['extraFormulas'] = rest
        elif criteria['type'] == 'containsText':
            assert node.get('operator') == 'containsText', etree.tostring(node)
            criteria['text'] = node.get('text')
        elif criteria['type'] == 'top10':
            criteria.update(rank=int(node.get('rank')), bottom=flag(node, 'bottom'), percent=flag(node, 'percent'))
        dxf = (node.find('x14:dxf', ns) if node.get('dxfId') is None else
               styles.findall('s:dxfs/s:dxf', ns)[int(node.get('dxfId'))])
        [fill] = dxf.xpath('.//s:patternFill[@patternType="solid"]/s:fgColor/@rgb', namespaces=ns)
        rules.append(dict(ranges=ranges, priority=int(node.get('priority')), stopIfTrue=flag(node, 'stopIfTrue'),
                          rule=criteria, fill='#' + fill[-6:].upper()))

before, after = (load_workbook(p) for p in sys.argv[1:3])
assert before.sheetnames == after.sheetnames
rows = [[(c.value, c.data_type, c.number_format) for c in row] for row in before.active.iter_rows()]
rows[1][2] = (36, 'n', 'General')
assert rows == [[(c.value, c.data_type, c.number_format) for c in row] for row in after.active.iter_rows()]
print(json.dumps(dict(x14Ranges=sorted({b.findtext('xm:sqref', namespaces=ns) for b in blocks}),
                      rules=sorted(rules, key=lambda rule: rule['priority']))))
`, source, file));
    await run.save(label + '-file.json', facts);
    assert.deepEqual(facts.x14Ranges, [...new Set(expected.flatMap(rule => rule.ranges))].sort(),
        label + ': all four ranges must be present in x14');
    assert.deepEqual(facts.rules, expected, label + ': saved XLSX rule criteria and formats');
    console.log('PASS', label, facts.rules.length, 'rules in saved XLSX');
}

try {
    python(`
import json, sys
from openpyxl import Workbook
from openpyxl.formatting.rule import Rule
from openpyxl.styles import Font, PatternFill
from openpyxl.styles.differential import DifferentialStyle
from openpyxl.utils import get_column_letter

book = Workbook()
ws = book.active
ws.title = sys.argv[2]
for row in [
    ['Order', 'Supplier', 'Units', 'Order value', 'Lead days', 'Stock left'],
    ['PO-4101', 'Alder Supply', 30, 8400, 6, 15],
    ['PO-4102', 'Northline', 64, 11520, 13, 24],
    ['PO-4103', 'Cedar Works', 24, 'On hold', 11, 8],
    ['PO-4104', 'Meridian', 48, 5280, 9, 37],
    ['PO-4105', 'Alder Supply', 80, 14000, 8, 18],
    ['PO-4106', 'Cedar Works', 32, 4256, 5, 42],
    ['PO-4107', 'Northline', 52, 9600, 7, 30],
]:
    ws.append(row)
for index, width in enumerate([14, 20, 10, 16, 14, 14], 1):
    ws.column_dimensions[get_column_letter(index)].width = width
    ws.cell(1, index).font = Font(bold=True, color='FFFFFFFF')
    ws.cell(1, index).fill = PatternFill('solid', fgColor='FF244464')
for cell in ws['D'][1:]:
    cell.number_format = '#,##0'
for entry in json.loads(sys.argv[3]):
    spec = entry['rule']
    if spec['type'] == 'cellIs':
        spec['formula'] = [spec.pop('formula1')]
    if spec['type'] == 'containsText':
        spec['operator'] = 'containsText'
    fill = PatternFill('solid', fgColor='FF' + entry['fill'][1:])
    ws.conditional_formatting.add(entry['ranges'][0], Rule(**spec, dxf=DifferentialStyle(fill=fill)))
book.save(sys.argv[1])
`, source, sheet, JSON.stringify(original));
    await run.upload(source);
    editor = await run.open();
    const initial = await readRules('initial', original);
    // Ensure the first save writes a new workbook instead of reusing the uploaded file.
    await edit([{ op:'set_cell_value', sheetId:initial.sheet.id, cell:'C2', value:36,
        expected:initial.cells.find(cell => cell.address === 'C2').expected }]);
    await saveAndClose('before-rule-edit', original);
    editor = await run.open();
    await editor.page.screenshot({ path:path.join(run.evidence, 'first-reopen.png') });
    const reopened = await readRules('first reopen', original);
    await edit(reopened.structure.conditionalFormats.filter(rule => updates.has(rule.priority)).map(rule => ({
        op:'set_conditional_format', sheetId:reopened.sheet.id, ruleId:rule.id, expected:rule.expected,
        rule:{ ...updates.get(rule.priority), formula1:'=' + updates.get(rule.priority).formula1 },
    })));
    await saveAndClose('after-rule-edit', edited);
    editor = await run.open();
    await editor.page.screenshot({ path:path.join(run.evidence, 'final-reopen.png') });
    await readRules('final reopen', edited);
    await editor.page.close();
    await run.waitClosed();
} finally {
    await run.close();
}
