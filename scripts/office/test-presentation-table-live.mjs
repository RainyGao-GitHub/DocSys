import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import path from 'node:path';
import { live, python } from './word-handoff-live.mjs';

const output = process.argv[2];
assert.ok(output, 'Usage: node scripts/office/test-presentation-table-live.mjs OUTPUT');
await fs.mkdir(output, { recursive:true });
const run = await live(output, 'pptx');
const source = path.join(run.evidence, 'source.pptx');
let session;
const table = document => document.slides[1].shapes.find(shape => shape.type === 'table');
const insert = tableRange => ({ op:'insert_slide_table_bands', tableRange });
const remove = tableRange => ({ op:'delete_slide_table_bands', tableRange });
const cell = (tableRange, text) => ({ op:'set_slide_table_cell', tableRange, text });
const columnWidths = [150, 110, 100, 100, 116];
function checkTableWidth(document) {
    const frame = table(document);
    const gridWidth = frame.table.columnWidths.reduce((sum, width) => sum + width, 0);
    assert.equal(Math.round(gridWidth * 12700), 7315200);
    assert.equal(Math.round(frame.width * 12700), 7315200);
    assert.equal(Math.round(frame.renderedBounds.width * 12700), 7315200);
}
const independentlyCheck = (file) => JSON.parse(python(String.raw
`import json, sys
sys.path.insert(0, 'scripts/acceptance')
from office_round_checks import verify_deck
print(json.dumps(verify_deck('pptx-weekly-status-table', sys.argv[1], sys.argv[2], False)))
`, source, file));
const read = async () => (await session.read());
const command = (ops, initial) => session.command({ action:'exec', ops:ops.map(op => ({ slide:1, shapeId:initial.id,
    expected:initial.table.expected, ...op })) });
const verify = async (label) => {
    const file = await run.snapshot(label, session);
    const [checks, details] = independentlyCheck(file);
    await run.save(label + '-checks.json', { checks, details });
    assert.ok(Object.values(checks).every(Boolean), JSON.stringify({ checks, details }));
    python(String.raw
`from pptx import Presentation
import sys
frame = next(shape for shape in Presentation(sys.argv[1]).slides[1].shapes if shape.has_table)
assert frame.width == sum(column.width for column in frame.table.columns) == 7315200
`, file);
};
const reopen = async () => {
    await session.page.close(); await run.waitClosed(); session = await run.open();
};
try {
    python('import sys; sys.path.insert(0,"scripts/acceptance"); from office_round_fixtures import weekly_status_table; weekly_status_table(sys.argv[1])', source);
    await run.upload(source);
    session = await run.open();
    const initial = await read(), target = table(initial), caption = initial.slides[1].shapes.at(-1);
    const captionMove = { op:'set_shape_geometry', slide:1, shapeId:caption.id, expected:caption.expected, y:360 };
    const moved = await session.command({ action:'exec', ops:[captionMove] });
    assert.equal(moved.complete, true, JSON.stringify(moved.results));
    assert.equal(table(moved.document).table.expected, target.table.expected);
    const borders = Array.from('ABCDE', column => ({ op:'set_slide_table_cell_format', tableRange:column + '2',
        cellBorders:{ bottom:{color:'#1F4E79',width:1.5} } }));
    const updated = await command([
        insert('5:5'), remove('6:6'), insert('1:1'), insert('E:E'),
        { op:'merge_slide_table_cells', tableRange:'A1:E1' },
        cell('A1', '第 47 周项目状态'), cell('E2', '备注'), cell('E4', '需求变更'),
        ...['消息推送', '陈晨', '40%', '进行中'].map((value, c) => cell('ABCD'[c] + '6', value)), ...borders,
        { op:'set_slide_table_size', columnWidths },
    ], target);
    assert.equal(updated.complete, true, JSON.stringify(updated.results));
    checkTableWidth(updated.document);
    checkTableWidth(await read());
    const conflict = await command([insert('7:7')], target);
    assert.equal(conflict.results[0].code, 'CONFLICT');
    assert.match(conflict.results[0].message, /table\.expected/);
    await verify('edited');
    await reopen(); await verify('reopened');
    const readAfterReopen = await read();
    checkTableWidth(readAfterReopen);
    const reopened = table(readAfterReopen);
    assert.equal(reopened.table.rows[0].cells[0].gridSpan, 5);
    assert.equal(reopened.table.rows[3].cells[4].address, 'E4');
    assert.ok(reopened.table.rows[0].cells.slice(1).every(cell => cell.hMerge));
    await session.editor.evaluate(() => window.editor.goToPage(1));
    await session.page.screenshot({ path:path.join(run.evidence, 'reopened.png') });
    const peer = await run.open(true);
    const peerTarget = table(await peer.read());
    const review = await peer.command({ action:'exec', ops:[{ ...cell('E4','待确认'), slide:1, shapeId:peerTarget.id, expected:peerTarget.table.expected }] });
    assert.equal(review.complete, true, JSON.stringify(review.results));
    await run.snapshot('peer-edited', peer);
    await peer.page.close();
    await session.page.close(); await run.waitClosed();
    run.target.name = 'adjacent-' + path.basename(run.evidence) + '.pptx';
    await run.upload(source); session = await run.open();
    const original = table(await read());
    const adjacent = await command([
        insert('C:D'), remove('C:D'), insert('5:6'), remove('5:6'),
        { op:'merge_slide_table_cells', tableRange:'A3:B4' },
    ], original);
    assert.equal(adjacent.complete, true, JSON.stringify(adjacent.results));
    const merged = table(adjacent.document).table;
    assert.equal(merged.rows[2].cells[0].rowSpan, 2);
    assert.equal(merged.rows[3].cells[1].vMerge, true);
    const mergedFile = await run.snapshot('merged-rectangle', session);
    python(String.raw`
from pptx import Presentation
import sys
t = next(shape.table for shape in Presentation(sys.argv[1]).slides[1].shapes if shape.has_table)
assert (len(t.rows), len(t.columns)) == (5, 4)
assert t.cell(2,0).span_height == t.cell(2,0).span_width == 2
assert all(t.cell(r,c).is_spanned for r,c in [(2,1), (3,0), (3,1)])
`, mergedFile);
    await reopen();
    const afterMerge = table(await read());
    const split = await command([
        {op:'split_slide_table_cell',tableRange:'A3'},
        {op:'set_slide_table_size',columnWidths:[140,100,145,135],height:190},
        {op:'set_slide_table_cell_format',tableRange:'A1',cellBorders:{top:{color:'#1F4E79',width:1.5,dash:'dash'},
            left:{color:'#000000',width:0.75,dash:'dot'},right:{color:'#D95150',width:0.5,dash:'dashDot'}}},
    ], afterMerge);
    assert.equal(split.complete, true, JSON.stringify(split.results));
    const splitCheck = (file) => python(String.raw`
from pptx import Presentation
from pptx.oxml.ns import _nsmap
import sys
frame = next(shape for shape in Presentation(sys.argv[1]).slides[1].shapes if shape.has_table)
t = frame.table
assert (len(t.rows), len(t.columns)) == (5,4)
assert not any(cell.is_merge_origin or cell.is_spanned for row in t.rows for cell in row.cells)
assert [col.width for col in t.columns] == [140*12700,100*12700,145*12700,135*12700]
assert (frame.width, frame.height) == (520*12700,190*12700)
for side, width, dash, color in [('T',19050,'dash','1F4E79'),('L',9525,'dot','000000'),('R',6350,'dashDot','D95150')]:
    edge = t.cell(0,0)._tc.xpath('a:tcPr/a:ln'+side)[0]
    assert edge.get('w') == str(width) and edge.xpath('a:prstDash/@val', namespaces=_nsmap) == [dash], (side, edge.xml)
    assert edge.xpath('a:solidFill/a:srgbClr/@val', namespaces=_nsmap) == [color]
`, file);
    splitCheck(await run.snapshot('split', session));
    await reopen(); splitCheck(await run.snapshot('split-reopened', session));
    await run.save('result.json', { passed:true });
} catch (error) {
    if (session && !session.page.isClosed()) await session.page.screenshot({ path:path.join(run.evidence, 'failed.png') }).catch(() => {});
    await run.save('result.json', { passed:false, error:error.message });
    throw error;
} finally { await run.close(); }
