import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import path from 'node:path';
import { createHash } from 'node:crypto';
import { fileURLToPath } from 'node:url';
import { live, python } from './word-handoff-live.mjs';

const output = process.argv[2];
assert.ok(output, 'Usage: node scripts/office/test-spreadsheet-onboarding-live.mjs OUTPUT');
await fs.mkdir(output, { recursive:true });
const run = await live(output, 'xlsx');
const fixture = path.join(run.evidence, 'source.xlsx');
const acceptance = fileURLToPath(new URL('../acceptance/', import.meta.url));
python('import sys; from pathlib import Path; sys.path.insert(0, sys.argv[1]); from office_round_fixtures import onboarding; onboarding(Path(sys.argv[2]))', acceptance, fixture);
const bytes = await fs.readFile(path.join(run.evidence, 'source.png'));
const dataUrl = 'data:image/png;base64,' + bytes.toString('base64');
const media = { dataUrl, hash:createHash('sha256').update(bytes).digest('hex') };
const notice = '填写完成后请发给 HR 邮箱';
let editor;
const checks = [];
function pass(label) { console.log('PASS', label); checks.push(label); }
async function images(session) {
    const sources = await session.command({ action:'image_sources' });
    const imageKeys = Object.fromEntries(sources.images.map(item => [item.source, media]));
    return { ...imageKeys, [dataUrl]:media };
}
async function read(range = 'A1:D10', session = editor) {
    return session.command({ action:'read', sheet:'入职清单', range, imageKeys:await images(session) });
}
async function edit(ops, session = editor) {
    return session.command({ action:'exec', ops, imageKeys:await images(session) });
}
async function snapshot(label, session = editor) {
    const file = await run.snapshot(label, session);
    python('from openpyxl import load_workbook; from sys import argv; load_workbook(argv[1]).close()', file);
    return file;
}
async function capture(label) {
    const file = await snapshot(label);
    const facts = JSON.parse(python(
        'import sys,json; from pathlib import Path; sys.path.insert(0, sys.argv[1]); from office_round_checks import verify; print(json.dumps(verify("xlsx-onboarding-checklist-protect", Path(sys.argv[2]), Path(sys.argv[3]), sys.argv[4] == "true"), default=str))',
        acceptance, fixture, file, 'false'));
    await run.save(label + '-checks.json', facts);
    assert.ok(facts.passed, JSON.stringify(facts));
}
async function reopen() { await editor.page.close(); await run.waitClosed(); editor = await run.open(); }
async function replayInterruptedFormatting() {
    const original = await read('D3:D10'), sheetId = original.sheet.id;
    const drawings = [
        { op:'insert_sheet_image', sheetId, expected:original.drawingsExpected, anchor:'F1', width:30, dataUrl },
        { op:'insert_sheet_text_box', sheetId, expected:original.drawingsExpected, anchor:'A12', width:60, height:10, text:notice }
    ];
    const unlock = { op:'set_range_format', sheetId, range:'D3:D10', fill:'#E6F2ED', locked:false };
    const first = await edit([...drawings, { ...unlock, expected:original.rangeExpected,
        color:'#000000', underline:'none', strike:false, bold:false, italic:false, size:11,
        numberFormat:'General', wrapText:false, verticalAlignment:'bottom', font:'Calibri' }]);
    const formatted = await snapshot('interrupted-first-batch');
    const second = await edit([{ ...unlock, expected:first.document.rangeExpected }]);
    ok(first); ok(second);
    // The model timed out before sending either protection operation.
    const saved = await snapshot('interrupted-formatting');
    await reopen();
    const reopened = await snapshot('interrupted-formatting-reopened');
    for (const file of [formatted, saved, reopened]) python(
        'from openpyxl import load_workbook; from sys import argv; s=load_workbook(argv[1]).worksheets[0]; assert all(c.fill.patternType == "solid" and c.fill.fgColor.rgb[-6:] == "E6F2ED" and not c.protection.locked for c in s["D"][2:10])', file);
    pass('interrupted formatting replay saves a valid fill');
}
try {
    await run.upload(fixture); editor = await run.open();
    await replayInterruptedFormatting();
    await editor.page.close(); await run.waitClosed();
    run.target.name = 'onboarding-protection-' + Date.now() + '.xlsx';
    await run.upload(fixture); editor = await run.open();
    const table = await read(), status = await read('D3:D10'), sheetId = table.sheet.id;
    assert.equal(status.drawingsExpected, table.drawingsExpected);
    assert.equal(status.protection.expected, table.protection.expected);
    const protectedEdit = await edit([
        { op:'insert_sheet_image', sheetId, expected:table.drawingsExpected, anchor:'F1', width:30, dataUrl },
        { op:'insert_sheet_text_box', sheetId, expected:table.drawingsExpected, anchor:'A12', width:75, height:10, text:notice },
        ...status.cells.map(cell => ({op:'set_cell_format',sheetId,cell:cell.address,expected:cell.expected,locked:false})),
        { op:'set_sheet_protection', sheetId, expected:table.protection.expected, enabled:true, allow:{ autoFilter:true } },
        { op:'set_workbook_protection', expected:table.workbookProtection.expected, enabled:true }
    ]);
    ok(protectedEdit);
    const logo = protectedEdit.results[0].drawing;
    assert.deepEqual(logo.pixels,[240,90]);
    assert.deepEqual([logo.width,logo.height],[30,11.25]);
    assert.ok(protectedEdit.document.cells.every(item => item.format.locked === false));
    await capture('first-save');
    await reopen(); await capture('reopened');
    assert.deepEqual((await read()).drawings.find(item => item.kind === 'image').pixels,logo.pixels);
    pass('original PNG, text box and native protection survive save and reopen');
    const peer = await run.open(true);
    const protectedTable = await read('A1:D10', peer);
    const op = { op:'set_cell_value', sheetId:protectedTable.sheet.id };
    const cell = address => protectedTable.cells.find(item => item.address === address);
    assert.equal((await edit([{ ...op, cell:'A3', expected:cell('A3').expected, value:'变更' }], peer)).results[0].code, 'CELL_LOCKED');
    assert.equal((await edit([{ op:'add_sheet', name:'其他事项', expected:protectedTable.workbookExpected }], peer)).results[0].code, 'WORKBOOK_PROTECTED');
    ok(await edit([{ ...op, cell:'D3', expected:cell('D3').expected, value:'完成' }], peer));
    await editor.editor.waitForFunction(() => Asc.editor.GetActiveSheet().GetRange('D3').GetValue() === '完成');
    await peer.page.close();
    await reopen();
    pass('another editor can fill the unlocked cells but is blocked from locked cells and workbook structure');
    const loaded = await read();
    const box = loaded.drawings.find(item => item.kind === 'shape');
    assert.equal(box.text, notice);
    assert.equal(loaded.protection.allow.autoFilter, true);
    const sources = await editor.command({ action:'image_sources' });
    const imageKeys = Object.fromEntries(sources.images.map(item => [item.source, media]));

    const fresh = await read();
    const sheetKey = fresh.sheet.id;
    ok(await edit([{ op:'set_sheet_protection', sheetId:sheetKey, expected:fresh.protection.expected,
        enabled:true, password:'sample-test-pass', allow:{ selectUnlockedCells:false, editObjects:true } }]));
    const latest = await read();
    assert.equal(latest.protection.hasPassword, true);
    assert.ok(!JSON.stringify(latest).includes('sample-test-pass'));
    await snapshot('password-saved'); await reopen();
    const protection = (await read()).protection;
    assert.equal(protection.allow.selectUnlockedCells, false);
    const unprotect = { op:'set_sheet_protection', sheetId:(await read()).sheet.id, expected:protection.expected, enabled:false };
    assert.equal((await edit([{ ...unprotect, password:'wrong' }])).results[0].code, 'PROTECTION_PASSWORD_INCORRECT');
    ok(await edit([{ ...unprotect, password:'sample-test-pass' }]));
    assert.equal((await read()).protection.enabled, false);
    pass('password and selection option survive reopen, wrong password fails, correct password unprotects');

    await editor.page.close(); await run.waitClosed();
    run.target.name = 'onboarding-drawings-' + Date.now() + '.xlsx';
    await run.upload(fixture); editor = await run.open();
    const blank = await read();
    const created = await edit([
        { op:'insert_sheet_image', sheetId:blank.sheet.id, expected:blank.drawingsExpected, anchor:'F1', width:30, dataUrl },
        { op:'insert_sheet_text_box', sheetId:blank.sheet.id, expected:blank.drawingsExpected, anchor:'A12', width:75, height:10, text:notice }
    ]);
    ok(created);
    const geometry = created.document.drawings;
    ok(await edit(geometry.map((item, index) => ({ op:'set_sheet_drawing', sheetId:blank.sheet.id,
        drawingId:item.id, expected:item.expected, anchor:index ? 'B14' : 'G2', width:index ? 80 : 40, height:index ? 12 : 15 }))));
    await snapshot('moved'); await reopen();
    const shifted = await read();
    assert.deepEqual(shifted.drawings.map(item => [item.anchor,item.width,item.height]), [['G2',40,15],['B14',80,12]]);
    ok(await edit(shifted.drawings.map(item => ({ op:'delete_sheet_drawing', sheetId:shifted.sheet.id, drawingId:item.id, expected:item.expected }))));
    await snapshot('deleted'); await reopen();
    assert.equal((await read()).drawings.length, 0);
    pass('image and shape geometry, and delete survive reopen');
    await run.save('result.json', { passed:true, checks });
} catch (error) {
    await run.save('result.json', { passed:false, checks, error:error.stack });
    throw error;
} finally { await run.close(); }
