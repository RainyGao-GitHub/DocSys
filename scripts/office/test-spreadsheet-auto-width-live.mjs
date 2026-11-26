import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import path from 'node:path';
import { live, python } from './word-handoff-live.mjs';

const [output, adapterFile] = process.argv.slice(2);
assert.ok(output, 'Usage: node scripts/office/test-spreadsheet-auto-width-live.mjs OUTPUT [ADAPTER]');
await fs.mkdir(output, {recursive:true});
const run = await live(output, 'xlsx', adapterFile && await fs.readFile(adapterFile, 'utf8'));
const source = path.join(run.evidence, 'source.xlsx');
const date = 'yyyy-mm-dd';
const sheet = '明年';
let session;

async function execute(ops) {
    const receipt = await session.command({action:'exec', ops});
    assert.equal(receipt.complete, true, JSON.stringify(receipt.results));
}

async function reopen() {
    await session.page.close(); await run.waitClosed(); session = await run.open();
}

try {
    python(`from datetime import datetime
from openpyxl import Workbook
import sys
w = Workbook(); s = w.active; s.title = '月度排班'
s.append(['岗位', '人数']); s.append(['前台', 2]); s.append(['复核', 4])
s.column_dimensions['B'].width = 7
s['C2'] = 5
s['D2'] = datetime(2027,1,15); s['D2'].number_format = 'yyyy-mm-dd'
w.save(sys.argv[1])`, source);
    await run.upload(source); session = await run.open();
    const base = await session.read('月度排班', 'A1:C3');
    const add = await execute([{op:'add_sheet', name:sheet, expected:base.workbookExpected}]);
    const read = await session.read(sheet, 'A1:C14');
    const id = read.sheet.id;
    const col = (doc, n) => doc.columns.find(c => c.column === n);
    const cell = (doc, address) => doc.cells.find(c => c.address === address);
    const common = { sheetId:id, expected:read.rangeExpected };
    const seeds = await execute([
        { ...common, op:'set_range_values', range:'A2:A3', values:[[46402],[46433]] },
        { ...common, op:'set_range_format', range:'A2:A13', numberFormat:date },
        { op:'set_cell_value', sheetId:id, cell:'C2', value:123456789, expected:cell(read,'C2').expected },
        { op:'set_column_width', sheetId:id, column:3, width:7, expected:col(read,3).expected },
        { op:'set_cell_value', sheetId:base.sheet.id, cell:'B2', value:123456789, expected:cell(base,'B2').expected },
    ]);
    const dated = await session.read(sheet,'A2:C13');
    assert.ok(col(dated,1).bestFit && col(dated,1).width > col(read,1).width);
    assert.ok(col(dated,3).customWidth && !col(dated,3).bestFit);
    assert.equal(col(await session.read('月度排班','B2'),2).nativeWidth,col(base,2).nativeWidth);

    const peer = await run.open(true);
    try {
        assert.equal(col(await peer.read(sheet,'A2'),1).nativeWidth,col(dated,1).nativeWidth);
    } finally { await peer.page.close(); }

    const stale = await session.command({action:'exec', ops:[{
        ...common, op:'set_range_values', range:'A2:A3', values:[[1],[2]],
    }]});
    assert.equal(stale.results[0].code,'CONFLICT');

    const filled = await execute([
        {op:'set_cell_formula', sheetId:id, cell:'A4', formula:'=EDATE(A3,1)', expected:cell(dated,'A4').expected},
        {op:'fill_series', sheetId:id, range:'A4:A13', seedRange:'A4', fillMode:'series', expected:dated.rangeEditExpected},
    ]);
    const horizontal = await session.read('月度排班','D2:E2');
    const fillWidth = await execute([{op:'fill_series', sheetId:base.sheet.id, range:'D2:E2', seedRange:'D2',
        fillMode:'repeat', expected:horizontal.rangeEditExpected}]);
    assert.ok(col(await session.read('月度排班','E2'),5).bestFit);
    const find = {text:'5', wholeCell:true, lookIn:'formulas'};
    const matches = await session.command({action:'read',find});
    const replaced = await execute([{op:'replace_matches',find,replacement:'1234567890',expected:matches.expected}]);
    const replacedCell = await session.read('月度排班','C2');
    assert.equal(replacedCell.cells[0].value,1234567890);
    assert.ok(col(replacedCell,3).bestFit && col(replacedCell,3).width > col(base,3).width);
    const smaller = await execute([{op:'set_cell_value',sheetId:base.sheet.id,cell:'C2',value:7,expected:replacedCell.cells[0].expected}]);
    assert.equal(col(await session.read('月度排班','C2'),3).nativeWidth,col(replacedCell,3).nativeWidth);

    await run.snapshot('edited',session); await reopen();
    const reopened = await session.read(sheet,'A2:C13');
    assert.ok(col(reopened,1).bestFit);
    assert.equal(col(reopened,1).nativeWidth,col(dated,1).nativeWidth);
    await session.editor.evaluate(name => {
        const api = Asc.editor, target = api.GetSheet(name);
        api.asc_showWorksheet(target.GetIndex());
        target.GetRange('A2:A13').Select();
    }, sheet);
    await session.page.screenshot({path:path.join(run.evidence,'reopened.png')});
    const saved = await run.snapshot('reopened',session);
    python(`from datetime import datetime
from openpyxl import load_workbook
import sys
f=sys.argv[1]; w=load_workbook(f); cached=load_workbook(f,data_only=True)
s=w['明年']; assert s.column_dimensions['A'].bestFit and s.column_dimensions['A'].width > 9
assert s.column_dimensions['C'].customWidth and not s.column_dimensions['C'].bestFit
assert w['月度排班'].column_dimensions['B'].width == 7
assert w['月度排班'].column_dimensions['E'].bestFit
assert w['月度排班']['E2'].value == datetime(2027,1,15)
for row in range(2,14):
    assert cached['明年'].cell(row,1).value == datetime(2027,row-1,15)
    assert s.cell(row,1).number_format == 'yyyy-mm-dd'
    if row >= 4: assert s.cell(row,1).value == f'=EDATE(A{row-1},1)'`,saved);

    console.log('PASS enclosing range proof, mixed cell writes, native monthly formula fill, numeric replacement, saved widths');
} finally { await run.close(); }
