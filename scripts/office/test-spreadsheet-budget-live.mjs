import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import path from 'node:path';
import { spawnSync } from 'node:child_process';
import { live } from './word-handoff-live.mjs';

const [output, adapterFile] = process.argv.slice(2);
await fs.mkdir(output, { recursive:true });
const run = await live(output, 'xlsx', adapterFile && await fs.readFile(adapterFile, 'utf8'));
const detail = '预算明细', summary = '汇总', source = path.join(run.evidence, 'source.xlsx');
const scenario = 'xlsx-budget-supplier-rename', query = { text:'华信科技' };
const python = process.env.DOCSYS_ACCEPTANCE_PYTHON || 'python3';
function checkPython(args) {
    const result = spawnSync(python, args, { encoding:'utf8' });
    assert.equal(result.status, 0, result.stderr || args.at(-1));
}
let session;
async function check(label, original = false) {
    const file = await run.snapshot(label, session);
    checkPython(['scripts/acceptance/office_round_checks.py', scenario, source, file, path.join(run.evidence, label + '-checks.json'),
        ...(original ? ['--expect-original'] : [])]);
}
async function reopen() {
    await session.page.close();
    await run.waitClosed();
    session = await run.open();
}
async function edit(ops) {
    const result = await session.command({ action:'exec', ops });
    assert.equal(result.complete, true, JSON.stringify(result.results));
    return result;
}
try {
    checkPython(['scripts/acceptance/office_round_fixtures.py', 'budget-supplier', source]);
    await run.upload(source);
    session = await run.open();
    const find = (q = query) => session.command({ action:'read', find:q });
    const oldMatches = await find(), matchCells = oldMatches.matches.map(({ sheetId, cell }) => ({ sheetId, cell }));
    assert.equal(oldMatches.totalMatches, 9);
    assert.equal((await find({ ...query, wholeCell:true, lookIn:'values' })).totalMatches, 7);
    assert.equal((await find({ text:'sumif', lookIn:'formulas' })).totalMatches, 4);
    assert.equal((await find({ text:'sumif', lookIn:'formulas', matchCase:true })).totalMatches, 0);
    assert.equal((await find({ text:'SUMIF', lookIn:'values' })).totalMatches, 0);
    const replace = { op:'replace_matches', find:query, replacement:'华信数智', expected:oldMatches.expected };
    const selected = await edit([{ ...replace, matchCells:[matchCells.at(-1)] }]);
    assert.equal(selected.results[0].replacedCount, 1);
    assert.equal((await session.command({action:'exec',ops:[replace]})).results[0].code, 'CONFLICT');
    const read = await session.read(detail, 'A1:E22');
    const format = { op:'set_range_format', sheetId:read.sheet.id, range:'D3:D4', bold:true, expected:read.rangeExpected };
    const formatted = await edit([format]);
    const stale = await session.command({ action:'exec', ops:[{ ...format, bold:false }] });
    assert.equal(stale.results[0].code, 'CONFLICT');
    await session.page.close(); await run.waitClosed();
    run.target.name = 'budget-mixed-batch-' + Date.now() + '.xlsx';
    await run.upload(source); session = await run.open();
    const mixed = await session.read(detail, 'A1:E22');
    const rows = [13, 5].map(row => ({ op:'delete_rows', sheetId:mixed.sheet.id, row, count:1, expected:mixed.rowReadExpected }));
    const batch = await edit([{ ...replace, expected:(await find()).expected }, ...rows]);
    assert.equal(batch.results[0].replacedCount, 9);
    await check('saved');
    await reopen();
    await check('reopened');
    for (const [sheet, label] of [[detail,'detail'], [summary,'summary']]) {
        await session.command({ action:'view', sheet, range:'A1' });
        await session.page.screenshot({ path:path.join(run.evidence, label + '.png') });
    }
    console.log('PASS workbook search, selected/all replace, stale proof, mixed batch, save/reopen');
} catch (error) {
    if (session && !session.page.isClosed()) await session.page.screenshot({ path:path.join(run.evidence, 'failed.png') });
    await run.save('error.json', { error:error.stack });
    throw error;
} finally { await run.close(); }
