import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import path from 'node:path';
import { spawnSync } from 'node:child_process';
import { live, python } from './word-handoff-live.mjs';

const [output, adapterFile] = process.argv.slice(2);
assert.ok(output, 'Usage: node scripts/office/test-spreadsheet-range-edit-live.mjs OUTPUT [ADAPTER]');
await fs.mkdir(output, {recursive:true});
const adapter = adapterFile && await fs.readFile(adapterFile, 'utf8');
const businessRun = await live(output, 'xlsx', adapter);
let run = businessRun;
const sales = '销售跟踪', template = '模板', staging = '促销预排';
const source = path.join(run.evidence, 'source.xlsx'), adjacent = path.join(run.evidence, 'adjacent.xlsx');
const checks = [];
function pass(message) { checks.push(message); console.log('PASS', message); }
function checker(label, file, original = false) {
    const r = spawnSync(process.env.DOCSYS_ACCEPTANCE_PYTHON || 'python3', ['scripts/acceptance/office_round_checks.py',
        'xlsx-sales-tracker-fill-move', source, file, path.join(run.evidence, label + '-checks.json'), ...(original ? ['--expect-original'] : [])], {encoding:'utf8'});
    assert.equal(r.status, 0, r.stderr || 'See ' + label + '-checks.json');
}
async function execute(session, ops) {
    const r = await session.command({action:'exec', ops});
    assert.equal(r.complete, true, JSON.stringify(r.results));
    return r;
}
async function rejection(session, op, code) {
    const r = await session.command({action:'exec', ops:[op]});
    assert.equal(r.applied, 0);
    assert.equal(r.results[0].code, code, JSON.stringify(r.results));
}
async function reopen(session) {
    await session.page.close();
    await run.waitClosed();
    return run.open();
}
function generate(file) {
    const r = spawnSync(process.env.DOCSYS_ACCEPTANCE_PYTHON || 'python3', ['scripts/acceptance/office_round_fixtures.py', 'sales-tracker', file], {encoding:'utf8'});
    assert.equal(r.status, 0, r.stderr);
}
const sectionFacts = `from openpyxl import load_workbook
from lxml import etree
from openpyxl.worksheet.formula import ArrayFormula
from zipfile import ZipFile
import sys
before, after, original = sys.argv[1], sys.argv[2], sys.argv[3] == 'true'
b, w = load_workbook(before), load_workbook(after)
s, t, g = w['销售跟踪'], w['模板'], w['促销预排']
if original:
    for left, right in zip(b, w):
        def facts(sheet):
            return {c.coordinate:((c.value.text,c.value.ref) if isinstance(c.value,ArrayFormula) else c.value,
                                  c.data_type,c.number_format,bool(c.font.bold)) for row in sheet for c in row if c.value is not None or c.has_style}
        assert facts(left) == facts(right), (left.title, facts(left), facts(right))
else:
    assert [s[f'{c}20'].value for c in 'MNOP'] == [None, 105, 120, 135]
    assert s['P21'].value == '=P20+1'
    assert [s[f'M{i}'].value for i in range(21, 26)] == [None, 160, 175, 190, 205]
    assert [s[f'N{i}'].value for i in range(21, 25)] == ['早班', '晚班', '早班', '晚班']
    assert [s[f'{c}21'].value for c in 'RST'] == [89, None, None]
    assert [t[f'{c}5'].value for c in 'AB'] == [22, '=A5*2']
    assert t['B5'].number_format == '0.00'
    assert [t[f'{c}6'].value for c in 'AB'] == [22, 44] and t['B6'].number_format == 'General'
    assert t['A7'].value == 22 and t['A8'].value == '=A7*2'
    assert t['F5'].value == '总部' and t['G5'].value == 5400 and s['F20'].value == '=模板!G5'
    assert s['H20'].value is None and s['I20'].value is None
    assert g['A2'].value == 12 and {str(r) for r in g.merged_cells.ranges} == {'A2:B2'}
    assert list(g.tables) == ['Promotion'] and g['G2'].value.ref == 'G2'
    with ZipFile(after) as z:
        ns = {'s':'http://schemas.openxmlformats.org/spreadsheetml/2006/main'}
        x = etree.fromstring(z.read('xl/worksheets/sheet2.xml'))
        assert x.xpath('string(.//s:c[@r="A8"]/s:f)', namespaces=ns) == 'A7*2'
`;
let session;
try {
    generate(source);
    await run.upload(source); session = await run.open();
    const wide = await session.read(sales, 'A1:K16'), other = await session.read(template, 'A1:E3');
    const op = (op, range, more) => ({op, range, sheetId:wide.sheet.id, expected:wide.rangeEditExpected, ...more});
    assert.equal(wide.rangeEditExpected, other.rangeEditExpected);
    const series = (range, seedRange) => op('fill_series', range, {seedRange, fillMode:'series'});
    const ops = [series('A10:A16','A10:A11'), series('E8:E16','E8'), op('delete_cells','G3:H3',{shift:'up'}),
        op('copy_range','A1:E1',{destinationSheetId:other.sheet.id,destination:'A3',pasteMode:'formats'}),
        op('cut_range','G1:H3',{destinationSheetId:wide.sheet.id,destination:'J1'})];
    const batch = await execute(session, ops);
    assert.deepEqual(batch.results.map(r => r.affectedRanges.map(a => a.range)), [['A12:A16'],['E9:E16'],['G3:H4'],['A3:E3'],['G1:H3','J1:K3']]);
    await rejection(session, ops[0], 'CONFLICT');
    checker('edited', await run.snapshot('edited', session));
    pass('wide read, five native edits in one batch, affected ranges and stale proof');
    const peer = await run.open(true);
    try {
        assert.equal((await peer.read(sales,'D2')).cells[0].formula, '=VLOOKUP(B2,$J$2:$K$3,2,FALSE)');
        assert.equal((await peer.read(template,'A3')).cells[0].format.bold, true);
    } finally { await peer.page.close(); }
    session = await reopen(session);
    checker('reopened', await run.snapshot('reopened', session));
    pass('two editors see the edits and the reopened workbook preserves them');
    for (const [sheet, range, label] of [[sales,'A1','sales'], [template,'A1','template']]) {
        await session.command({action:'view',sheet,range});
        await session.page.screenshot({path:path.join(run.evidence, label + '.png')});
    }
    await session.page.close(); await run.waitClosed();

    python(`from openpyxl import load_workbook
from openpyxl.worksheet.table import Table
from openpyxl.worksheet.formula import ArrayFormula
import sys
w=load_workbook(sys.argv[1]); s=w['销售跟踪']; t=w['模板']; g=w.create_sheet('促销预排')
for cell, value in {'M20':105,'N20':120,'O20':135,'P21':'=O20+1','M21':160,'M22':175,'M23':190,
                    'N21':'早班','N22':'晚班','R21':75,'S21':89,'H20':'总部','I20':5400,'F20':'=I20'}.items(): s[cell]=value
t['D1']=22;t['E1']='=D1*2';t['E1'].number_format='0.00'
g['A1']='预排场次';g['A2']=12; g.merge_cells('A2:B2')
g['D1']='门店';g['E1']='场次';g['D2']='滨江店';g['E2']=4;g.add_table(Table(displayName='Promotion',ref='D1:E2'))
g['G2']=ArrayFormula(ref='G2',text='=SUM(D2:E2*{0,1})')
w.save(sys.argv[2])`, source, adjacent);
    run = await live(output, 'xlsx', adapter);
    await run.upload(adjacent); session = await run.open();
    const main = await session.read(sales,'M20:T25'), tpl = await session.read(template,'A1:G8'), extras = await session.read(staging,'A1:G3');
    const edit = (op,range,rest) => ({op,range,sheetId:main.sheet.id,expected:main.rangeEditExpected,...rest});
    for (const [range, code] of [['A1:B1','RANGE_EDIT_MERGED'],['D1','RANGE_EDIT_TABLE'],['G1','RANGE_EDIT_ARRAY']]) {
        await rejection(session, edit('insert_cells',range,{shift:'down',sheetId:extras.sheet.id}), code);
    }
    const copy = (destination,pasteMode,transpose) => edit('copy_range','D1:E1',{sheetId:tpl.sheet.id,destinationSheetId:tpl.sheet.id,destination,pasteMode,transpose});
    const adjacentBatch = await execute(session,[edit('insert_cells','M20',{shift:'right'}),edit('insert_cells','M21',{shift:'down'}),
        edit('delete_cells','R21',{shift:'left'}),edit('fill_series','M22:M25',{seedRange:'M22:M23',fillMode:'series'}),
        edit('fill_series','N21:N24',{seedRange:'N21:N22',fillMode:'repeat'}),copy('A5','all',false),copy('A6','values',false),copy('A7','formulas',true),
        edit('cut_range','H20:I20',{destinationSheetId:tpl.sheet.id,destination:'F5'})]);
    const section = async (label, original) => python(sectionFacts, adjacent, await run.snapshot(label,session), String(original));
    await section('adjacent-edited',false);
    session = await reopen(session); await section('adjacent-reopened',false);
    pass('right/down insertion, left deletion, linear and repeat fill, paste variants, cross-sheet cut and structural refusals survive reopen');
    await run.save('result.json',{passed:true,checks});
} catch (error) {
    if (session && !session.page.isClosed()) await session.page.screenshot({path:path.join(run.evidence,'failed.png')});
    await run.save('result.json',{passed:false,checks,error:error.stack});
    throw error;
} finally {
    await run.close();
    if (run !== businessRun) await businessRun.close();
}
