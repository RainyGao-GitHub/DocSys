import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import path from 'node:path';
import { live, python } from './word-handoff-live.mjs';

const output = process.argv[2];
assert.ok(output, 'Usage: node scripts/office/test-presentation-merged-table-live.mjs OUTPUT');
await fs.mkdir(output, { recursive:true });
const run = await live(output, 'pptx');
const source = path.join(run.evidence, 'source.pptx');
let session;
const table = document => document.slides[1].shapes.find(shape => shape.type === 'table');
const insert = tableRange => ({ op:'insert_slide_table_bands', tableRange });
const remove = tableRange => ({ op:'delete_slide_table_bands', tableRange });
const merge = tableRange => ({ op:'merge_slide_table_cells', tableRange });
const cell = (tableRange, text) => ({ op:'set_slide_table_cell', tableRange, text });
const execute = ops => session.command({ action:'exec', ops });
const atTable = (target, ops) => ops.map(op => ({ slide:1, shapeId:target.id, expected:target.table.expected, ...op }));
const reopen = async () => {
    await session.page.close(); await run.waitClosed(); session = await run.open();
};
const verify = async (label) => {
    const file = await run.snapshot(label, session);
    const [checks, facts] = JSON.parse(python(
        'import json, sys; sys.path.insert(0,"scripts/acceptance"); from office_round_checks import verify_deck; '
        + 'print(json.dumps(verify_deck("pptx-project-schedule-merged-table", sys.argv[1], sys.argv[2], False)))',
        source, file));
    await run.save(label + '-checks.json', { checks, facts });
    assert.ok(Object.values(checks).every(Boolean), JSON.stringify({ checks, facts }));
};
try {
    python('import sys; sys.path.insert(0,"scripts/acceptance"); from office_round_fixtures import project_schedule; project_schedule(sys.argv[1])', source);
    await run.upload(source);
    session = await run.open();
    const initial = await session.read();
    const round = await execute(atTable(table(initial), [insert('6:6'), remove('2:2'), insert('D:D'),
        cell('D1', '状态'), cell('B5', '接口联调'), cell('C5', '王磊'), cell('E5', '12-08'), cell('F5', '12-12'),
        ...[2,3,4,5,6].map(row => cell('D' + row, '进行中'))]));
    assert.equal(round.complete, true, JSON.stringify(round.results));
    const stale = await execute(atTable(table(initial), [remove('5:5')]));
    assert.equal(stale.results[0].code, 'CONFLICT');
    await verify('edited');
    await reopen(); await verify('reopened');
    await session.editor.evaluate(() => window.editor.goToPage(1));
    await session.page.screenshot({ path:path.join(run.evidence, 'reopened.png') });
    const peer = await run.open(true);
    assert.equal(table(await peer.read()).table.rows[4].cells[1].text, '接口联调');
    await peer.page.close();
    await session.page.close(); await run.waitClosed();
    run.target.name = 'adjacent-' + path.basename(run.evidence) + '.pptx';
    await run.upload(source); session = await run.open();
    const base = await session.read(), target = table(base), cover = base.slides[0].shapes[0];
    // A vertical merge and a horizontal merge end up in one rectangle. Change another slide in the same batch.
    const expanded = await execute([
        { op:'set_shape_text_format', slide:0, shapeId:cover.id, expected:cover.expected, bold:true },
        ...atTable(target, [merge('B1:D1'), insert('C:D')]),
    ]);
    assert.equal(expanded.complete, true, JSON.stringify(expanded.results));
    const expandedCheck = file => python(
        'from pptx import Presentation; import sys; '
        + 't=next(s.table for s in Presentation(sys.argv[1]).slides[1].shapes if s.has_table); '
        + 'assert len(t.columns)==7 and t.cell(0,1).span_width==5; '
        + 'assert all(t.cell(0,c).is_spanned for c in range(2,6)); '
        + 'assert [t.cell(1,c).text for c in range(7)]==["设计","需求梳理","","","林悦","12-01","12-02"]', file);
    expandedCheck(await run.snapshot('expanded', session));
    await reopen(); expandedCheck(await run.snapshot('expanded-reopened', session));
    const adjacent = await execute(atTable(table(await session.read()), [remove('B:C'), remove('5:5'), merge('A1:D3')]));
    assert.equal(adjacent.complete, true, JSON.stringify(adjacent.results));
    const partial = await execute(atTable(table(adjacent.document), [merge('B1:E2')]));
    assert.equal(partial.results[0].code, 'TABLE_PARTIAL_MERGE');
    const adjacentCheck = file => python(String.raw
`from pptx import Presentation
import sys
p = Presentation(sys.argv[1])
t = next(shape.table for shape in p.slides[1].shapes if shape.has_table)
assert (len(t.rows), len(t.columns)) == (5, 5)
assert t.cell(0, 0).span_width == 4 and t.cell(0, 0).span_height == 3
assert all(t.cell(r, c).is_spanned for r in range(3) for c in range(4) if (r, c) != (0, 0))
assert [line for line in t.cell(0, 0).text.splitlines() if line] == ['阶段', '任务', '负责人', '开始', '设计', '林悦', '12-01', '周宁', '12-02']
assert [t.cell(r, 4).text for r in range(5)] == ['结束', '12-02', '12-04', '12-07', '12-15']
assert t.cell(3, 0).text == '开发' and t.cell(3, 0).span_height == 2 and t.cell(4, 0).is_spanned
assert p.slides[0].shapes[0].text_frame.paragraphs[0].runs[0].font.bold
`, file);
    adjacentCheck(await run.snapshot('adjacent', session));
    await reopen(); adjacentCheck(await run.snapshot('adjacent-reopened', session));
    await run.save('result.json', { passed:true });
} catch (error) {
    if (session && !session.page.isClosed()) await session.page.screenshot({ path:path.join(run.evidence, 'failed.png') }).catch(() => {});
    await run.save('result.json', { passed:false, error:error.message });
    throw error;
} finally { await run.close(); }
