import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import path from 'node:path';
import { live, python } from './word-handoff-live.mjs';

const output = process.argv[2];
assert.ok(output, 'Usage: node scripts/office/test-spreadsheet-sheets-live.mjs OUTPUT');
await fs.mkdir(output, { recursive:true });
const run = await live(output, 'xlsx');
const report = { checks: [], passed: false };
function check(message) { report.checks.push(message); console.log('PASS', message); }
const source = path.join(run.evidence, 'source.xlsx');
python(`
import sys
from openpyxl import Workbook
from openpyxl.styles import Font, PatternFill
w = Workbook(); s = w.active; s.title = '本月费用'
s.append(['类别', '金额', '上月金额', '净变化']); s.append(['差旅', 50, "='旧底稿'!B2", '=B2-C2'])
a = w.create_sheet('旧底稿'); a.append(['金额归档']); a.merge_cells('A1:C1'); a.append(['差旅', 23]); a.append(['合计', '=SUM(B2:B2)'])
a.column_dimensions['A'].width = 27; a.row_dimensions[1].height = 29
a['A1'].font = Font(bold=True, size=15, color='FFFFFF'); a['A1'].fill = PatternFill('solid', fgColor='305E6B')
a['B2'].number_format = '0.00'; a.sheet_properties.tabColor = '426580'
h = w.create_sheet('报销规则'); h.append(['单笔上限', 600]); h.sheet_properties.tabColor = 'DD9955'
w.save(sys.argv[1])`, source);
function inspect(file) {
    return JSON.parse(python(`
import sys, json
from openpyxl import load_workbook
from zipfile import ZipFile
from lxml import etree as E
w = load_workbook(sys.argv[1]); out = []
for s in w:
    c = s.sheet_properties.tabColor
    out.append(dict(name=s.title, state=s.sheet_state, tabColor=c.rgb[-6:] if c else None,
        merges=sorted(str(r) for r in s.merged_cells.ranges), width=s.column_dimensions['A'].width, height=s.row_dimensions[1].height,
        cells={v.coordinate:[v.value, v.data_type, v.number_format, v.font.bold, v.font.sz,
                v.font.color.rgb[-6:] if v.font.color and v.font.color.type == 'rgb' else None,
                v.fill.fgColor.rgb[-6:] if v.fill.patternType == 'solid' else None]
                for row in s for v in row if v.value is not None}))
with ZipFile(sys.argv[1]) as z:
    n = {'s':'http://schemas.openxmlformats.org/spreadsheetml/2006/main'}
    root = E.fromstring(z.read('xl/workbook.xml'))
    assert [e.attrib['name'] for e in root.xpath('//s:sheets/s:sheet', namespaces=n)] == w.sheetnames
print(json.dumps(out, ensure_ascii=False))`, file));
}
async function exec(session, op) {
    const out = await session.command({ action:'exec', ops:[op] });
    assert.equal(out.complete, true, JSON.stringify(out.results));
    return out;
}
async function blocked(session, op, code) {
    const out = await session.command({ action:'exec', ops:[op] });
    assert.equal(out.applied, 0);
    assert.equal(out.results[0].code, code, JSON.stringify(out.results));
}
try {
    await run.upload(source);
    let session = await run.open(false);
    let doc = await session.read('旧底稿', 'A1:B3');
    const initial = inspect(source);
    assert.deepEqual(doc.sheets.map(s => [s.name, s.index, s.hidden, s.tabColor]), [
        ['本月费用', 0, false, null], ['旧底稿', 1, false, '#426580'], ['报销规则', 2, false, '#DD9955']]);
    check('sheet inventory returns identity, index, visibility and tab color');
    const archive = doc.sheet.id;
    await blocked(session, {op:'copy_sheet', sheetId:archive, name:'往期备份', toIndex:3, expected:'stale'}, 'CONFLICT');
    await exec(session, {op:'copy_sheet', sheetId:archive, name:'往期备份', toIndex:3, expected:doc.sheet.expected});
    doc = await session.read('往期备份', 'A1:B3');
    await exec(session, {op:'move_sheet', sheetId:doc.sheet.id, toIndex:0, expected:doc.workbookExpected});
    doc = await session.read('报销规则', 'A1:B1');
    await exec(session, {op:'set_sheet_properties', sheetId:doc.sheet.id, hidden:true, tabColor:'#225588', expected:doc.sheet.propertiesExpected});
    doc = await session.read('旧底稿', 'A1:B3');
    const deleted = await exec(session, {op:'delete_sheet', sheetId:doc.sheet.id, expected:doc.sheet.expected});
    assert.equal(deleted.results[0].deletedSheetId, archive);
    assert.equal(deleted.changes[0].label, '删除工作表');
    doc = await session.read('本月费用', 'A1:D2');
    assert.equal(doc.cells.find(c => c.address === 'C2').formula, '=#REF!');
    check('native copy, move, tab properties and deletion return verified receipts');
    const assertEdited = file => {
        const [copy, main, helper] = inspect(file);
        assert.deepEqual(inspect(file).map(s => s.name), ['往期备份', '本月费用', '报销规则']);
        assert.deepEqual(copy, {...initial[1], name:'往期备份'});
        assert.deepEqual(helper, {...initial[2], state:'hidden', tabColor:'225588'});
        assert.deepEqual(main, {...initial[0], cells:{...initial[0].cells, C2:['=#REF!', ...initial[0].cells.C2.slice(1)]}});
    };
    assertEdited(await run.snapshot('edited', session));
    const peer = await run.open(true);
    assert.deepEqual((await peer.read('本月费用', 'A1:D2')).sheets.map(s => s.name), ['往期备份', '本月费用', '报销规则']);
    await peer.page.close();
    await session.page.close(); await run.waitClosed(); session = await run.open();
    assertEdited(await run.snapshot('reopened', session));
    await session.command({action:'view', sheet:'本月费用', range:'A1'});
    await session.page.screenshot({path:path.join(run.evidence, 'reopened.png')});
    check('peer and independently parsed saved/reopened workbook preserve copied cells, formula, merge, format and dimensions');
    for (const name of ['往期备份', '报销规则']) {
        const state = await session.read(name, 'A1');
        await exec(session, {op:'set_sheet_properties', sheetId:state.sheet.id, hidden:true, expected:state.sheet.propertiesExpected});
    }
    doc = await session.read('本月费用', 'A1');
    await blocked(session, {op:'set_sheet_properties', sheetId:doc.sheet.id, hidden:true, expected:doc.sheet.propertiesExpected}, 'LAST_VISIBLE_SHEET');
    await blocked(session, {op:'delete_sheet', sheetId:doc.sheet.id, expected:doc.sheet.expected}, 'LAST_VISIBLE_SHEET');
    check('last visible sheet can neither be hidden nor deleted');
    report.passed = true;
} catch (error) {
    report.error = error.stack;
    throw error;
} finally {
    await run.save('report.json', report);
    await run.close();
}
