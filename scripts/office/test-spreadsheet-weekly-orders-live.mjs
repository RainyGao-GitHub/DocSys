import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import path from 'node:path';
import { live, python } from './word-handoff-live.mjs';

const output = process.argv[2];
assert.ok(output, 'Usage: node scripts/office/test-spreadsheet-weekly-orders-live.mjs OUTPUT');
await fs.mkdir(output, { recursive:true });
const run = await live(output, 'xlsx');
const source = path.join(run.evidence, 'source.xlsx');
const acceptance = new URL('../acceptance/', import.meta.url).pathname;
const read = editor => editor.read('订单', 'A1:H33');
async function edit(editor, state, op) {
    const result = await editor.command({ action:'exec', ops:[{ sheetId:state.sheet.id,
        expected:op.op === 'set_print_settings' ? state.pageSetup.expected : state.structure.filter.expected, ...op }] });
    assert.equal(result.complete, true, JSON.stringify(result.results));
    if (op.op !== 'set_print_settings') {
        assert.equal(result.results[0].filteredRowCount, result.document.structure.filter.filteredRows.length);
    }
    return result.document;
}
async function checkFile(editor, label, original = false) {
    const file = await run.snapshot(label, editor);
    const result = JSON.parse(python(
        'import json, sys; sys.path.insert(0, sys.argv[1]); from office_round_checks import verify; print(json.dumps(verify("xlsx-weekly-orders-print", sys.argv[2], sys.argv[3], sys.argv[4] == "true")))',
        acceptance, source, file, String(original)));
    await run.save(label + '-checks.json', result);
    assert.equal(result.passed, true, JSON.stringify(result.checks));
    console.log('PASS', label);
}
try {
    python('import sys; sys.path.insert(0, sys.argv[1]); from office_round_fixtures import weekly_orders; weekly_orders(sys.argv[2])', acceptance, source);
    await run.upload(source);
    let editor = await run.open();
    const before = await read(editor);
    const peer = await run.open(true);
    let state = await edit(editor, before, { op:'set_filter_criteria', filterColumn:'D', criteria:{ values:['华东'] } });
    const stale = await editor.command({ action:'exec', ops:[{ op:'set_filter_criteria', sheetId:before.sheet.id,
        filterColumn:'H', criteria:{ values:['未发货'] }, expected:before.structure.filter.expected }] });
    assert.equal(stale.results[0].code, 'CONFLICT');
    assert.equal((await editor.read('订单', 'D1')).structure.filter.expected, state.structure.filter.expected);
    state = await edit(editor, state, { op:'set_filter_criteria', filterColumn:'H', criteria:{ values:['未发货'] } });
    state = await edit(editor, state, { op:'set_print_settings', orientation:'landscape', paperSize:'A4', fit:{ wide:1, tall:0 },
        margins:{ left:0.25, right:0.25, top:0.75, bottom:0.75, header:0.3, footer:0.3 },
        printArea:'A1:H33', repeatRows:'1:1', header:'周会订单清单', footer:'第 &P 页 / 共 &N 页' });
    await checkFile(editor, 'first-save');
    const peerState = await read(peer);
    assert.deepEqual(peerState.structure.filter.criteria, state.structure.filter.criteria);
    assert.deepEqual(peerState.pageSetup.margins, state.pageSetup.margins);
    assert.equal(peerState.pageSetup.header, state.pageSetup.header);
    console.log('PASS peer receives criteria and print settings');
    await peer.page.close(); await editor.page.close(); await run.waitClosed();
    editor = await run.open();
    await checkFile(editor, 'reopened');
    await editor.page.screenshot({ path:path.join(run.evidence, 'orders-reopened.png') });
    await editor.editor.locator('#slot-btn-dt-print button').click({ timeout:10000 });
    await editor.editor.getByText('打印设置', { exact:true }).first().waitFor({ timeout:10000 });
    await editor.page.screenshot({ path:path.join(run.evidence, 'print-settings.png'), animations:'disabled' });
    await editor.page.keyboard.press('Escape');
    await editor.page.close(); await run.waitClosed();
    run.target.name = 'weekly-orders-adjacent-' + Date.now() + '.xlsx';
    await run.upload(source); editor = await run.open();
    state = await read(editor);
    state = await edit(editor, state, { op:'set_filter_criteria', filterColumn:'E', criteria:{ contains:'扫码器' } });
    assert.deepEqual(state.structure.filter.filteredRows, Array.from({ length:30 }, (_, i) => i + 2).filter(row => (row - 2) % 5 !== 0));
    state = await edit(editor, state, { op:'set_filter_criteria', filterColumn:'F', criteria:{ comparison:'greaterThanOrEqual', number:10 } });
    state = await edit(editor, state, { op:'clear_filter_criteria', filterColumn:'E' });
    assert.deepEqual(state.structure.filter.filteredRows, Array.from({ length:30 }, (_, i) => i + 2).filter(row => 2 + ((row - 2) * 13) % 29 < 10));
    state = await edit(editor, state, { op:'set_filter_criteria', filterColumn:'F', criteria:{ topN:3 } });
    state = await edit(editor, state, { op:'set_print_settings', scalePercent:85, repeatColumns:'A:B' });
    const adjacent = await run.snapshot('adjacent', editor);
    python(String.raw`
from lxml import etree
from zipfile import ZipFile
import sys
with ZipFile(sys.argv[1]) as archive:
    sheet = etree.fromstring(archive.read('xl/worksheets/sheet1.xml'))
    book = etree.fromstring(archive.read('xl/workbook.xml'))
    ns = {'s': sheet.nsmap[None]}
    assert sheet.xpath('s:autoFilter/s:filterColumn/@colId', namespaces=ns) == ['5']
    assert [float(value) for value in sheet.xpath('s:autoFilter/s:filterColumn/s:top10/@val', namespaces=ns)] == [3]
    assert sheet.xpath('s:pageSetup/@scale', namespaces=ns) == ['85']
    assert sheet.xpath('s:sheetPr/s:pageSetUpPr/@fitToPage', namespaces=ns) == ['0']
    assert book.xpath('s:definedNames/s:definedName[@name="_xlnm.Print_Titles"]/@localSheetId', namespaces=ns) == ['0']
    assert book.xpath('s:definedNames/s:definedName[@name="_xlnm.Print_Titles"]/text()', namespaces=ns)[0].endswith('!$A:$B')
`, adjacent);
    state = await edit(editor, state, { op:'clear_filter_criteria' });
    assert.deepEqual(state.structure.filter.criteria, {});
    assert.deepEqual(state.structure.filter.filteredRows, []);
    const notes = await editor.read('说明', 'A1:A3');
    const created = await edit(editor, notes, { op:'set_filter_criteria', range:'A1:A3', filterColumn:'A', criteria:{ contains:'数据截至' } });
    assert.equal(created.structure.filter.range, 'A1:A3');
    assert.deepEqual(created.structure.filter.filteredRows, [3]);
    console.log('PASS new filter creation');
    console.log('PASS contains, numeric comparison, top N, clear one/all, percent scaling and repeating columns');
} finally { await run.close(); }
