import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import path from 'node:path';
import { live, python } from './word-handoff-live.mjs';

const output = process.argv[2];
assert.ok(output, 'Usage: node scripts/office/test-word-append-after-table-live.mjs OUTPUT');
await fs.mkdir(output, { recursive: true });
const run = await live(output, 'docx');
const fixture = path.join(run.evidence, 'source.docx');
const summary = '本期新增 32 个客户，下一步跟进未交付的采购订单。';
function facts(file) {
    return JSON.parse(python(`
from docx import Document
from docx.oxml.ns import qn
import json, sys

doc = Document(sys.argv[1])
print(json.dumps({"blocks": [el.tag.split('}')[-1] for el in doc.element.body],
    "paragraphs": [[p.text, p.style.name.casefold()] for p in doc.paragraphs],
    "table": [[c.text for c in row.cells] for row in doc.tables[0].rows]}))
`, file));
}
let editor;
try {
    python(`
from docx import Document
import sys

doc = Document()
doc.add_heading('采购周报', 0)
doc.add_paragraph('订单正在按计划交付。')
table = doc.add_table(2, 2)
for row, values in zip(table.rows, [('指标', '数量'), ('新增客户', '32')]):
    for cell, value in zip(row.cells, values):
        cell.text = value
doc.save(sys.argv[1])
`, fixture);
    const original = facts(fixture);
    assert.deepEqual(original.blocks, ['p', 'p', 'tbl', 'sectPr']);
    await run.upload(fixture);
    editor = await run.open();
    const table = (await editor.read()).elements.at(-1);
    assert.equal(table.type, 'table');
    const op = { op:'insert_paragraph_after_table', table:table.index, expected:table.expected, text:summary };
    const stale = await editor.command({ action:'exec', ops:[{...op, expected:'stale'}] });
    assert.equal(stale.results[0].code, 'CONFLICT');
    assert.equal(stale.applied, 0);
    const edited = await editor.command({ action:'exec', ops:[op] });
    assert.equal(edited.complete, true, JSON.stringify(edited.results));
    const expected = structuredClone(original);
    expected.blocks.splice(3, 0, 'p');
    expected.paragraphs.push([summary, 'normal']);
    assert.deepEqual(facts(await run.snapshot('edited', editor)), expected);
    await editor.page.close(); await run.waitClosed();
    editor = await run.open();
    assert.deepEqual(facts(await run.snapshot('reopened', editor)), expected);
    await run.save('result.json', { passed:true });
} catch (error) {
    if (editor && !editor.page.isClosed()) await editor.page.screenshot({ path:path.join(run.evidence, 'failed.png') }).catch(() => {});
    await run.save('result.json', { passed:false, error:error.message });
    throw error;
} finally { await run.close(); }
