import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import path from 'node:path';
import { live, python } from './word-handoff-live.mjs';

const output = process.argv[2];
assert.ok(output, 'Usage: node scripts/office/test-spreadsheet-validation-live.mjs OUTPUT [ADAPTER_FILE]');
await fs.mkdir(output, { recursive:true });
const adapter = process.argv[3] && await fs.readFile(process.argv[3], 'utf8');
const run = await live(output, 'xlsx', adapter);
const source = path.join(run.evidence, 'source.xlsx');
const expenses = 'November Expenses', categories = 'Cost Categories';
const checks = [];
function check(description) { checks.push(description); console.log('PASS', description); }

// The clerk replaces legacy status choices for current receipts, permits a manual-review
// exception, and sets entry checks on the other columns. Existing data and old rules remain.
const fixture = [
    'from openpyxl import Workbook',
    'from openpyxl.styles import Font, PatternFill',
    'from openpyxl.worksheet.datavalidation import DataValidation',
    'import sys',
    'book = Workbook(); sheet = book.active; sheet.title = "November Expenses"',
    'sheet.append(["Receipt", "Status", "Units", "Amount", "Expense date", "Cost code", "Vendor", "Category"])',
    'for row in [',
    '    ("EXP-1021", "Pending", 2, 35.50, 46328, "T102", "Central Rail", "Travel"),',
    '    ("EXP-1022", "Approved", 1, 120.25, 46329, "S152", "Metro Supply", "Supplies"),',
    '    ("EXP-1023", "Pending", 3, 72, 46330, "S315", "Paper Studio", "Supplies"),',
    '    ("EXP-1024", "Returned", 1, 48.75, 46331, "C210", "City Hall", "Meals"),',
    '    ("EXP-1025", "Approved", 1, 89, 46332, "T462", "Airport Shuttle", "Travel"),',
    '    ("EXP-1026", "Approved", 4, 51, 46333, "C318", "Green Cafe", "Meals"),',
    '    ("EXP-1027", "Pending", 2, 77, 46334, "S309", "Harbor Supply", "Supplies"),',
    ']: sheet.append(row)',
    'for cell in sheet[1]:',
    '    cell.font = Font(name="Arial", bold=True, color="FFFFFFFF")',
    '    cell.fill = PatternFill("solid", fgColor="FF1F4E78")',
    'for column, width in zip("ABCDEFGH", (14, 14, 9, 12, 17, 14, 24, 16)):',
    '    sheet.column_dimensions[column].width = width',
    'for i in range(2, 9): sheet[f"E{i}"].number_format = "yyyy-mm-dd"',
    'for i in range(2, 10): sheet[f"D{i}"].number_format = "0.00"',
    'sheet["G9"] = "Total"; sheet["D9"] = "=SUM(D2:D8)"',
    'def list_rule(ws, ranges, items):',
    '    rule = DataValidation(type="list", sqref=ranges, formula1=items, allowBlank=True, showErrorMessage=True)',
    '    ws.add_data_validation(rule)',
    'list_rule(sheet, "B2:B4 B11:B12", \'"Pending,Approved"\')',
    'list_rule(sheet, "B6:B8", \'"Approved,Posted"\')',
    'lists = book.create_sheet("Cost Categories")',
    'for row in [("Category", "Taxable"), ("Travel", "Yes"), ("Supplies", "Yes"), ("Meals", "No")]: lists.append(row)',
    'list_rule(lists, "B2:B4", \'"Yes,No"\')',
    'book.save(sys.argv[1])',
].join('\n');
const parse = [
    'import json, sys, warnings, zipfile',
    'from openpyxl import load_workbook',
    'from lxml import etree',
    'warnings.filterwarnings("ignore", message="Data Validation extension is not supported and will be removed")',
    'book = load_workbook(sys.argv[1])',
    'ns = {"s": "http://schemas.openxmlformats.org/spreadsheetml/2006/main", "x14": "http://schemas.microsoft.com/office/spreadsheetml/2009/9/main", "xm": "http://schemas.microsoft.com/office/excel/2006/main"}',
    'def rules(tree):',
    '    query = "./s:dataValidations/s:dataValidation | ./s:extLst/s:ext/x14:dataValidations/x14:dataValidation"',
    '    for rule in tree.xpath(query, namespaces=ns):',
    '        typ = rule.get("type", "none")',
    '        refs = rule.get("sqref") or rule.xpath("string(xm:sqref)", namespaces=ns)',
    '        def formula(index):',
    '            result = rule.xpath(f"string(s:formula{index} | x14:formula{index}/xm:f)", namespaces=ns)',
    '            return result.removeprefix("=") or None',
    '        def flag(name): return rule.get(name) in ("1", "true")',
    '        yield dict(ranges=sorted(refs.split()), type=typ, operator=None if typ in ("list", "custom", "none") else rule.get("operator", "between"),',
    '            formula1=formula(1), formula2=formula(2), allowBlank=flag("allowBlank"), dropdown=not flag("showDropDown"),',
    '            inputShow=flag("showInputMessage"), inputTitle=rule.get("promptTitle") or None, inputText=rule.get("prompt") or None,',
    '            errorShow=flag("showErrorMessage"), errorStyle=rule.get("errorStyle", "stop"), errorTitle=rule.get("errorTitle") or None, errorText=rule.get("error") or None)',
    'def color(value):',
    '    # Cell formatting ignores RGB alpha, but RGB and other color sources still matter.',
    '    return [value.type, value.value[-6:].upper() if value.type == "rgb" else value.value, value.tint]',
    'with zipfile.ZipFile(sys.argv[1]) as archive:',
    '    result = [{"name": ws.title, "cells": {c.coordinate: [c.value, c.data_type, c.number_format, bool(c.font.bold), c.fill.patternType, color(c.fill.fgColor)]',
    '             for row in ws.iter_rows() for c in row if c.value is not None},',
    '             "rules": list(rules(etree.fromstring(archive.read(f"xl/worksheets/sheet{i}.xml"))))} for i, ws in enumerate(book, start=1)]',
    'print(json.dumps(result, default=str))',
].join('\n');
function order(rules) {
    return rules.slice().sort((left, right) => left.ranges.join(' ').localeCompare(right.ranges.join(' ')));
}
function inspect(file) {
    return JSON.parse(python(parse, file)).map(sheet => ({...sheet, rules:order(sheet.rules)}));
}
async function snapshot(label, session, expected) {
    const observed = inspect(await run.snapshot(label, session));
    await run.save(label + '-facts.json', observed);
    assert.deepEqual(observed, expected);
}
function entry(ranges, type, formula1, extra = {}) {
    return { ranges, type, formula1, operator:null, formula2:null, allowBlank:true, dropdown:true,
        inputShow:false, inputTitle:null, inputText:null, errorShow:true, errorStyle:'stop', errorTitle:null, errorText:null, ...extra };
}
const newStatus = {type:'list', items:['Pending','Approved','Returned'], inputMessage:{title:'Review status', text:'Choose the current receipt status.'},
    errorAlert:{style:'stop', title:'Status required', text:'Choose a status from the list.'}};
const statusFacts = ranges => entry(ranges, 'list', '"Pending,Approved,Returned"', {inputShow:true, inputTitle:'Review status',
    inputText:'Choose the current receipt status.', errorTitle:'Status required', errorText:'Choose a status from the list.'});
const checksToSet = [
    ['B4:B6', newStatus],
    ['C2:C8', {type:'whole', operator:'between', formula1:1, formula2:30, allowBlank:false, errorAlert:{style:'warning', title:'Unit count', text:'Check the number of units.'}}],
    ['D2:D8', {type:'decimal', operator:'lessThanOrEqual', formula1:5000.50}],
    ['E2:E8', {type:'date', operator:'between', formula1:'=DATE(2026,11,1)', formula2:'=DATE(2026,11,30)', allowBlank:false}],
    ['F2:F8', {type:'textLength', operator:'equal', formula1:4, inputMessage:{show:false, title:'Cost code'}, errorAlert:{show:false, style:'information'}}],
    ['G2:G8', {type:'custom', formula1:'=AND(LEN(G2)>0,$C2>=1,G$1="Vendor")', allowBlank:false}],
    ['H2:H8', {type:'list', sourceRange:"'Cost Categories'!$A$2:$A$4", allowBlank:false, inCellDropdown:false,
        errorAlert:{style:'information', title:'Category', text:'Use a department category.'}}],
    ['E10:E11', {type:'list', sourceRange:'$F$2:$F$8'}],
];
function validationOp(observed, range, rule) {
    assert.match(observed.validationExpected, /^xlsx-validation-v1:[a-f0-9]{64}$/);
    return { op:rule ? 'set_data_validation' : 'remove_data_validation', sheetId:observed.sheet.id, range,
        expected:observed.validationExpected, ...(rule && {rule}) };
}
async function apply(session, ops) {
    const result = await session.command({action:'exec', ops});
    assert.equal(result.complete, true, JSON.stringify(result.results));
    assert.equal(result.applied, ops.length);
    result.results.forEach((receipt, index) => {
        assert.equal(receipt.sheetId, ops[index].sheetId);
        assert.equal(receipt.range, ops[index].range);
        assert.ok(Array.isArray(receipt.dataValidations));
    });
}
let session;
try {
    python(fixture, source);
    const original = inspect(source);
    await run.save('source-facts.json', original);
    const patched = structuredClone(original);
    patched[0].rules = order([
        entry(['B11:B12', 'B2:B3'], 'list', '"Pending,Approved"'),
        entry(['B7:B8'], 'list', '"Approved,Posted"'),
        statusFacts(['B4', 'B6']),
        entry(['C2:C8'], 'whole', '1', {operator:'between', formula2:'30', allowBlank:false,
            errorStyle:'warning', errorTitle:'Unit count', errorText:'Check the number of units.'}),
        entry(['D2:D8'], 'decimal', '5000.5', {operator:'lessThanOrEqual'}),
        entry(['E2:E8'], 'date', 'DATE(2026,11,1)', {operator:'between', formula2:'DATE(2026,11,30)', allowBlank:false}),
        entry(['F2:F8'], 'textLength', '4', {operator:'equal', inputTitle:'Cost code', errorShow:false, errorStyle:'information'}),
        entry(['G4:G8'], 'custom', 'AND(LEN(G4)>0,$C4>=1,G$1="Vendor")', {allowBlank:false}),
        entry(['H2:H8'], 'list', "'Cost Categories'!$A$2:$A$4", {allowBlank:false, dropdown:false, errorStyle:'information', errorTitle:'Category', errorText:'Use a department category.'}),
        entry(['E10:E11'], 'list', '$F$2:$F$8'),
    ]);
    await run.save('expected-facts.json', patched);
    await run.upload(source);
    session = await run.open();
    await snapshot('opened-source', session, original);
    const table = await session.read(expenses, 'A1:H9');
    const nearby = await session.read(expenses, 'B3:B6');
    assert.deepEqual(nearby.dataValidations.map(d => d.ranges).flat().sort(), ['B11:B12','B2:B4','B6:B8']);
    const outside = await session.read(expenses, 'A1:A8');
    assert.deepEqual(outside.dataValidations, []);
    assert.equal(nearby.validationExpected, table.validationExpected);
    assert.equal(outside.validationExpected, table.validationExpected);
    const first = validationOp(table, ...checksToSet[0]);
    const otherSheet = await session.read(categories, 'A1:A4');
    const wrongSheet = await session.command({action:'exec', ops:[{...first, expected:otherSheet.validationExpected}]});
    assert.equal(wrongSheet.applied, 0);
    assert.equal(wrongSheet.results[0].code, 'CONFLICT');
    const invalid = await session.command({action:'exec', ops:[{...first, rule:{...newStatus, sourceRange:'H2:H5'}}]});
    assert.equal(invalid.applied, 0);
    assert.equal(invalid.results[0].code, 'INVALID_DATA_VALIDATION');
    check('intersecting rules are range-filtered with one worksheet signature and foreign or ambiguous requests fail');

    const batch = checksToSet.map(spec => validationOp(table, ...spec));
    await apply(session, batch);
    const blocked = await session.command({action:'exec', ops:[{...first, range:'A2:A3'}]});
    assert.equal(blocked.applied, 0);
    assert.equal(blocked.results[0].code, 'CONFLICT');
    const editedTable = await session.read(expenses, 'A1:H9');
    const remove = ['B5','G2:G3'].map(address => validationOp(editedTable, address));
    await apply(session, remove);
    const checksRead = await session.read(expenses, 'A1:H10');
    const receipt = checksRead.dataValidations.find(d => d.rule.type === 'custom');
    assert.deepEqual(receipt.ranges, ['G4:G8']);
    assert.equal(receipt.rule.formula1, 'AND(LEN(G4)>0,$C4>=1,G$1="Vendor")');
    assert.deepEqual((await session.read(expenses, 'B5')).dataValidations, []);
    await snapshot('edited', session, patched);
    check('set and remove use the broad read signature for sub-ranges and preserve neighboring rules in OOXML');

    const peer = await run.open(true);
    try {
        const received = await peer.read(expenses, 'A1:H10');
        assert.deepEqual(order(received.dataValidations), order(checksRead.dataValidations));
    } finally { await peer.page.close(); }
    await session.page.close(); await run.waitClosed(); session = await run.open();
    await snapshot('reopened', session, patched);
    await session.command({action:'view', sheet:expenses, range:'B4'});
    await session.page.screenshot({path:path.join(run.evidence, 'reopened.png')});
    check('peer and reopened editor observe persisted validation, with receipt data and formats preserved');

    await run.save('result.json', { passed:true, checks, adapter:adapter ? 'local-override' : 'deployed' });
} catch (error) {
    if (session && !session.page.isClosed()) await session.page.screenshot({path:path.join(run.evidence, 'failed.png')}).catch(() => {});
    await run.save('result.json', { passed:false, checks, error:error.stack, adapter:adapter ? 'local-override' : 'deployed' });
    throw error;
} finally { await run.close(); }
