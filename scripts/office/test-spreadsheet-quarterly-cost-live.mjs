import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import path from 'node:path';
import { live, python } from './word-handoff-live.mjs';

const output = process.argv[2];
assert.ok(output, 'Usage: node scripts/office/test-spreadsheet-quarterly-cost-live.mjs OUTPUT');
await fs.mkdir(output, { recursive:true });
const run = await live(output, 'xlsx');
const source = path.join(run.evidence, 'source.xlsx');
const helpers = path.resolve('scripts/acceptance');
python('import sys; sys.path.insert(0,sys.argv[1]); from office_round_fixtures import quarterly_cost; quarterly_cost(sys.argv[2])', helpers, source);
async function check(label, session, original = false) {
    const file = await run.snapshot(label, session);
    const result = JSON.parse(python('import sys,json; sys.path.insert(0,sys.argv[1]); from office_round_checks import verify; print(json.dumps(verify("xlsx-quarterly-cost-outline",sys.argv[2],sys.argv[3],sys.argv[4]=="true")))', helpers, source, file, String(original)));
    await run.save(label + '-checks.json', result);
    assert.equal(result.passed, true, JSON.stringify(result));
}
let editor;
try {
    await run.upload(source);
    editor = await run.open();
    const before = await editor.read('费用明细', 'A1:E14'), summary = await editor.read('汇总', 'B2');
    const range = async address => (await editor.read('费用明细', address)).rangeExpected;
    const cell = address => before.cells.find(entry => entry.address === address).expected;
    const outline = (start, end, outlineAction) => ({op:'set_outline', axis:'row', start, end, outlineAction, expected:before.outline.expected});
    const result = await editor.command({action:'exec', ops:[
        ...[
            outline(4, 7, 'group'), outline(9, 12, 'group'), outline(9, 12, 'collapse'),
            {op:'add_defined_name', definedName:'季度总费用', nameScope:'workbook', reference:"'费用明细'!$E$14", expected:before.definedNamesExpected},
            {op:'set_cell_format', cell:'E14', expected:cell('E14'), underline:'double'},
            {op:'set_range_format', range:'A3:E3', expected:await range('A3:E3'), textRotation:45},
            {op:'set_cell_format', cell:'A2', expected:cell('A2'), richText:[{text:'一次性审计费用', bold:true, color:'#C00000'}]},
            {op:'set_range_format', range:'A4:A7', expected:await range('A4:A7'), indent:1},
            {op:'set_range_format', range:'A9:A12', expected:await range('A9:A12'), indent:1},
        ].map(op => ({...op, sheetId:before.sheet.id})),
        {op:'set_cell_formula', sheetId:summary.sheet.id, cell:'B2', formula:'=季度总费用', expected:summary.cells[0].expected},
    ]});
    assert.equal(result.complete, true, JSON.stringify(result.results));
    const subtotal = () => editor.read('费用明细', 'A8');
    const indent = async level => {
        const { sheet, cells } = await subtotal();
        return editor.command({action:'exec', ops:[{op:'set_cell_format', cell:'A8', sheetId:sheet.id, expected:cells[0].expected, indent:level}]});
    };
    const addedIndent = await indent(1), removedIndent = await indent(0);
    assert.equal(addedIndent.complete && removedIndent.complete, true);
    await check('edited', editor);
    await editor.page.close(); await run.waitClosed(); editor = await run.open();
    await check('reopened', editor);
    await editor.page.screenshot({path:path.join(run.evidence, 'reopened.png')});
    await editor.page.close(); await run.waitClosed();
    run.target.name = 'quarterly-cost-nested-' + Date.now() + '.xlsx';
    await run.upload(source); editor = await run.open();
    const initial = await editor.read('费用明细', 'A1:E14');
    const write = async ops => {
        const result = await editor.command({action:'exec', ops:ops.map(op => ({sheetId:initial.sheet.id, ...op}))});
        assert.equal(result.complete, true, JSON.stringify(result.results));
        return result;
    };
    const col = (start, end, outlineAction) => ({op:'set_outline', axis:'column', start, end, outlineAction, expected:initial.outline.expected});
    const scoped = (op, extra = {}) => ({op, nameScope:'sheet', definedName:'部门费用', expected:initial.definedNamesExpected, ...extra});
    const add = await write([
        col(2, 4, 'group'), col(3, 3, 'group'), col(3, 3, 'collapse'),
        scoped('add_defined_name', {reference:'SUM(B4:D4)'}),
        {op:'set_cell_format', cell:'A2', expected:initial.cells.find(c => c.address === 'A2').expected,
            richText:[{text:'二月', italic:false, underline:'single'}]},
        {op:'set_cell_format', cell:'A4', expected:initial.cells.find(c => c.address === 'A4').expected,
            strike:true, vertical:'subscript', textRotation:255, shrinkToFit:true},
    ]);
    const first = await run.snapshot('nested', editor);
    await editor.page.close(); await run.waitClosed(); editor = await run.open();
    for (const file of [first, await run.snapshot('nested-reopened', editor)]) python(
        'import sys; from openpyxl import load_workbook; w=load_workbook(sys.argv[1],rich_text=True); s=w["费用明细"]; assert [(s.column_dimensions[c].outlineLevel,s.column_dimensions[c].hidden,s.column_dimensions[c].collapsed) for c in "BCD"]==[(1,False,False),(2,True,False),(1,False,True)]; assert s.defined_names["部门费用"].attr_text=="SUM(B4:D4)" and not w.defined_names; f=s["A4"]; assert f.font.strike and f.font.vertAlign=="subscript" and f.alignment.textRotation==255 and f.alignment.shrinkToFit; assert s["A2"].value[1].font.u=="single" and not s["A2"].value[1].font.i', file);
    const current = await editor.read('费用明细', 'A1:E14');
    const name = await editor.command({action:'exec', ops:[
        {...scoped('change_defined_name', {newName:'抽样费用', reference:'SUM(B5:D5)'}), sheetId:current.sheet.id, expected:current.definedNamesExpected},
        {...col(3, 3, 'expand'), sheetId:current.sheet.id, expected:current.outline.expected},
        {...col(3, 3, 'ungroup'), sheetId:current.sheet.id, expected:current.outline.expected},
    ]});
    assert.equal(name.complete, true, JSON.stringify(name.results));
    assert.equal(name.results[0].definedName.name, '抽样费用');
    assert.equal(name.results[0].definedName.reference, 'SUM(B5:D5)');
    assert.equal(name.results[0].referencesUpdatedNatively, true);
    assert.deepEqual(name.document.outline.columns.map(g => [g.start,g.end,g.level,g.collapsed]), [[2,4,1,false]]);
    const removed = await editor.command({action:'exec', ops:[{...scoped('delete_defined_name'), definedName:'抽样费用',
        sheetId:current.sheet.id, expected:name.document.definedNamesExpected}]});
    assert.equal(removed.complete, true, JSON.stringify(removed.results));
    assert.deepEqual(removed.document.definedNames, []);
    await run.save('result.json', {passed:true});
} catch (error) {
    if (editor && !editor.page.isClosed()) await editor.page.screenshot({path:path.join(run.evidence, 'failed.png')}).catch(() => {});
    await run.save('result.json', {passed:false, error:error.message});
    throw error;
} finally { await run.close(); }
