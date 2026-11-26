import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { live, python } from './word-handoff-live.mjs';

const [output, dataRange = 'B2:B5'] = process.argv.slice(2);
assert.ok(output, 'Usage: node scripts/office/test-spreadsheet-expense-review-live.mjs OUTPUT [DATA_RANGE]');
await fs.mkdir(output, { recursive:true });
const run = await live(output, 'xlsx');
const source = path.join(run.evidence, 'source.xlsx');
const acceptance = fileURLToPath(new URL('../acceptance', import.meta.url));
const detail = '十一月费用明细', summary = '十一月费用汇总', helper = '费用核算参数', draft = '十月废弃草稿';
const originalNote = '请补交十一月班车月结单', editedNote = '请同时核对班车月结单和实付金额';
const checks = [];
function pass(check) { checks.push(check); console.log('PASS', check); }
python('import sys; sys.path.insert(0,sys.argv[1]); from office_round_fixtures import expense_review; expense_review(sys.argv[2])', acceptance, source);

function verify(file, original) {
    return JSON.parse(python(
        'import json,sys; sys.path.insert(0,sys.argv[1]); from office_round_checks import verify; print(json.dumps(verify("xlsx-expense-review",sys.argv[2],sys.argv[3],original=sys.argv[4]=="true"),ensure_ascii=False))',
        acceptance, source, file, String(original)));
}
async function inspect(label, session, original = false) {
    const report = verify(await run.snapshot(label, session), original);
    await run.save(label + '-checks.json', report);
    assert.ok(report.passed, JSON.stringify(report));
    return report;
}
let session;
async function reopen() {
    await session.page.close(); await run.waitClosed(); session = await run.open();
}
async function apply(ops) {
    const result = await session.command({ action:'exec', ops });
    assert.ok(result.complete, JSON.stringify(result.results));
    return result;
}

try {
    await run.upload(source); session = await run.open();
    const selected = await session.read(detail, 'A1:G9');
    const single = await session.read(detail, 'G4');
    assert.deepEqual(selected.sheets.map(sheet => sheet.expected), single.sheets.map(sheet => sheet.expected));
    const archive = selected.sheets.find(item => item.name === draft);
    const parameters = selected.sheets.find(item => item.name === helper);
    const conflict = await session.command({ action:'exec', ops:[{ op:'delete_sheet', sheetId:archive.id, expected:selected.cells[0].expected }] });
    assert.equal(conflict.results[0].code, 'CONFLICT');
    await apply([{ op:'set_data_validation', sheetId:selected.sheet.id, range:'F3:F8', expected:selected.validationExpected,
        rule:{ type:'list', items:['待复核','已复核','待补件'], allowBlank:true, inCellDropdown:true,
            errorAlert:{ show:true, style:'stop', title:'复核状态', text:'只能填写：待复核、已复核、待补件' } } }]);
    const expectedCell = address => selected.cells.find(cell => cell.address === address).expected;
    await apply([{ op:'set_cell_hyperlink', sheetId:selected.sheet.id, cell:'G4', expected:expectedCell('G4'),
        url:'https://example.com/finance/shuttle/november' },
    { op:'set_sheet_properties', sheetId:parameters.id, expected:parameters.propertiesExpected, hidden:true },
    { op:'delete_sheet', sheetId:archive.id, expected:archive.expected }]);
    pass('sheet inventory from a different sheet is sufficient for destructive and property operations');
    await apply([{ op:'add_cell_note', sheetId:selected.sheet.id, cell:'E4', expected:expectedCell('E4'), text:originalNote },
        { op:'add_cell_note', sheetId:selected.sheet.id, cell:'E5', expected:expectedCell('E5'), text:'请复核签收数量' }]);
    const plot = await session.read(summary, 'A1:C6'), chart = plot.structure.charts[0];
    assert.equal((await session.read(summary, 'A1')).structure.charts.find(item => item.id === chart.id).chartExpected, chart.chartExpected);
    assert.ok(chart.width > 0 && chart.height > 0, JSON.stringify(chart));
    await apply([{ op:'set_chart', sheetId:plot.sheet.id, chartId:chart.id, chartExpected:chart.chartExpected, dataRange,
        dataSheetId:chart.dataSheetId, seriesInRows:chart.seriesInRows, chartType:chart.chartType, title:chart.title,
        legend:chart.legend, anchor:chart.anchor, width:chart.width, height:chart.height }]);
    await inspect('edited', session);
    await reopen();
    await inspect('reopened', session);
    await session.command({ action:'view', sheet:summary, range:'A1' });
    await session.page.screenshot({ path:path.join(run.evidence, 'chart-reopened.png') });
    pass('native chart retains the exact actual series, appearance and updated workbook after save and reopen');

    const notesRead = await session.read(detail, 'A1:G9');
    const link = notesRead.cells.find(cell => cell.address === 'G4');
    assert.ok(link.hyperlink);
    assert.equal((await session.read(detail, 'G4')).cells[0].expected, link.expected);
    assert.equal(notesRead.comments.find(note => note.cell === 'E4').author, '青禾运营');
    let note = notesRead.comments.find(item => item.cell === 'E4');
    assert.equal((await session.read(detail, 'E4')).comments[0].expected, note.expected);
    await apply([{ op:'edit_cell_note', sheetId:notesRead.sheet.id, cell:'E4', expected:note.expected, text:editedNote }]);
    const proposed = await session.read(detail, 'E4');
    note = proposed.comments[0];
    assert.equal(note.text, editedNote);
    const changedNote = verify(await run.snapshot('note-edited', session), false);
    assert.equal(changedNote.facts.nativeObjects[detail].notes.find(item => item.cell === 'E4')?.text, editedNote);
    await apply([{ op:'delete_cell_note', sheetId:proposed.sheet.id, cell:'E4', expected:note.expected }]);
    const deletedNote = verify(await run.snapshot('note-deleted', session), false);
    assert.deepEqual(deletedNote.facts.nativeObjects[detail].notes.map(item => item.cell), ['E5']);
    await reopen();
    const without = verify(await run.snapshot('note-deleted-reopened', session), false);
    assert.deepEqual(without.facts.nativeObjects[detail].notes.map(item => item.cell), ['E5']);
    pass('notes retain the editing identity and survive native edit and deletion');
    await run.save('result.json', { passed:true, checks, dataRange });
} catch (error) {
    await run.save('result.json', { passed:false, checks, error:error.stack, dataRange });
    throw error;
} finally { await run.close(); }
