import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import path from 'node:path';
import {live, python} from './word-handoff-live.mjs';

const output = process.argv[2];
await fs.mkdir(output, {recursive:true});
const run = await live(output, 'xlsx');
const source = path.join(run.evidence, 'source.xlsx'), sheet = '2026 华东';
let editor;
const read = (range = 'A1:F12') => editor.read(sheet, range);
async function edit(ops) {
    const result = await editor.command({action:'exec',ops});
    assert.ok(result.complete, JSON.stringify(result.results || result));
}
async function reopen() { await editor.page.close(); await run.waitClosed(); editor = await run.open(); }
async function check(label, original = false) {
    const file = await run.snapshot(label,editor);
    const result = JSON.parse(python(
        'import sys,json; sys.path.insert(0,"scripts/acceptance"); from office_round_checks import verify; print(json.dumps(verify("xlsx-customer-followup-sort",sys.argv[1],sys.argv[2],sys.argv[3]=="true"),ensure_ascii=False))',
        source,file,String(original)));
    await run.save(label+'-checks.json',result);
    assert.ok(result.passed,JSON.stringify(result.checks));
    console.log('PASS',label);
}
try {
    python('from pathlib import Path; from scripts.acceptance.office_round_fixtures import customer_followup; import sys; customer_followup(Path(sys.argv[1]))',source);
    await run.upload(source); editor = await run.open();
    const initial = await read(), sheetId = initial.sheet.id;
    const chart = initial.structure.charts[0];
    await edit([
        {op:'sort_range',sheetId,range:'A1:F9',hasHeader:true,keys:[{column:'C',order:'descending'}],expected:initial.rangeExpected},
        {op:'insert_rows',sheetId,row:10,count:1,expected:initial.structure.expected},
        {op:'delete_columns',sheetId,column:5,count:1,expected:initial.structure.expected},
        {op:'set_chart',sheetId,chartId:chart.id,chartExpected:chart.chartExpected,dataRange:'C1:C10',categoryRange:'A2:A10'},
    ]);
    const row = await read('A10:E10');
    await edit([{op:'set_range_values',sheetId,range:'A10:D10',expected:row.rangeExpected,values:[['云杉物流','周敏',186000,'方案']]}]);
    await check('saved');
    await reopen(); await check('reopened');
    await editor.page.screenshot({path:path.join(run.evidence,'reopened.png')});
} finally { await run.close(); }
