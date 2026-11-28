import fs from 'node:fs/promises';
import path from 'node:path';
import assert from 'node:assert/strict';
import { live, python } from './word-handoff-live.mjs';

const [output, mode] = process.argv.slice(2);
const run = await live(output, 'docx', mode === 'local' ? await fs.readFile(new URL('../../WebRoot/web/static/sdkjs-plugins/docsys-ai/plugin.js', import.meta.url), 'utf8') : undefined);
const fixture = path.join(run.evidence, 'source.docx');
const checker = new URL('../acceptance/', import.meta.url).pathname;
let author;
const tableOf = state => state.elements.find(e => e.type === 'table');
const para = (table, row, col) => {
    const p = table.cells[row][col].elements[0];
    return { cellParagraphId:p.id, expectedText:p.text };
};
async function edit(ops) {
    const result = await author.command({ action:'exec', ops });
    assert.ok(result.complete, JSON.stringify(result.results));
    return tableOf(result.document);
}
async function check(label, original = false) {
    const file = await run.snapshot(label, author);
    const result = JSON.parse(python('import sys,json; sys.path.insert(0,sys.argv[1]); from office_round_checks import verify; print(json.dumps(verify("docx-quotation-table-tidy",sys.argv[2],sys.argv[3],sys.argv[4]=="true")))', checker, fixture, file, String(original)));
    if (!original) python(
        'import sys; sys.path.insert(0,sys.argv[1]); from office_round_checks import quotation_xml,word_attr; from docx.oxml.ns import qn; _,t,rows=quotation_xml(sys.argv[2]); assert len(t.findall(qn("w:tblGrid")+"/"+qn("w:gridCol")))==5; assert [[int(word_attr(c,"tcPr/gridSpan",default=1)) for c in row] for row in rows]==[[1]*5]*6+[[3,1,1]]; assert all(c.find(qn("w:tcPr")+"/"+qn("w:vMerge")) is None for row in rows for c in row)', checker, file);
    await run.save(label + '-checks.json', result);
    await author.page.screenshot({ path:path.join(run.evidence, label + '.png') });
    assert.ok(result.passed, JSON.stringify(result.checks));
}
const target = t => ({ table:t.index, expected:t.expected });
try {
    python('import sys; sys.path.insert(0,sys.argv[1]); from office_round_fixtures import quotation; quotation(sys.argv[2])', checker, fixture);
    await run.upload(fixture);
    author = await run.open();
    const peer = await run.open(true);
    let t = tableOf(await author.read());
    assert.equal(t.grid.cells[3][0].rowSpan, 2);
    assert.equal(t.grid.cells[4][0].verticalMerge, 'continue');
    const stale = await author.command({ action:'exec', ops:[{ op:'split_table_cell', ...target(t), expected:'stale', row:3, col:0, rows:2, columns:1 }] });
    assert.equal(stale.results[0].code, 'CONFLICT');
    const header = para(t, 0, 0);
    const continuationCellId = t.grid.cells[4][0].id;
    const splitBeforeFormatting = await edit([{ op:'split_table_cell', ...target(t), row:3, col:0, rows:2, columns:1 }]);
    const invalidBatch = await author.command({ action:'exec', ops:[
        { op:'set_text_format', ...header, start:0, end:header.expectedText.length, bold:true },
        { op:'set_paragraph_text', cellParagraphId:continuationCellId, expectedText:'', text:'现场培训' }
    ] });
    assert.deepEqual(invalidBatch.results.map(({status, code}) => [status, code]),
        [['skipped', undefined], ['failed', 'CONFLICT']]);
    const afterSplit = tableOf(await author.read());
    assert.equal(afterSplit.cells[0][0].elements[0].runs.find(run => run.text === '项目').format.bold, false);
    const splitParagraph = para(afterSplit, 4, 0);
    assert.equal(splitParagraph.expectedText, '');
    assert.equal(splitParagraph.cellParagraphId, para(splitBeforeFormatting, 4, 0).cellParagraphId);
    t = await edit([{ op:'set_text_format', ...para(afterSplit, 0, 0), start:0, end:header.expectedText.length, bold:true }]);
    assert.equal(t.cells[0][0].elements[0].runs.find(run => run.text === '项目').format.bold, true);
    t = await edit([{ op:'set_table_cell_format', ...target(t), row:0, fill:'#DEEAF6', verticalAlignment:'center',
        rowHeight:{ rule:'atLeast', mm:8 }, borders:{ bottom:{ style:'single', color:'#1F4E79', width:1.5 } } },
        ...t.cells[0].slice(1).map((_, c) => ({ op:'set_text_format', ...para(t, 0, c + 1), bold:true })),
        ...t.cells[0].map((_, c) => ({ op:'set_paragraph_format', ...para(t, 0, c), alignment:'center' }))]);
    // Reproduce the batch that expanded the grid from five to seven columns.
    const rejected = await author.command({ action:'exec', ops:[
        { op:'set_paragraph_text', ...splitParagraph, text:'现场培训' },
        { op:'split_table_cell', ...target(t), row:5, col:0, rows:1, columns:3 }
    ] });
    assert.deepEqual(rejected.results.map(r => r.code || r.status), ['applied', 'SPLIT_REQUIRES_NEW_GRID_COLUMNS']);
    t = tableOf(rejected.document);
    assert.equal(t.cells[4][0].elements[0].text, '现场培训');
    assert.equal(t.grid.columnWidths.length, 5);
    t = await edit([{ op:'merge_table_cells', ...target(t), row:5, col:0, endRow:5, endCol:2 },
        { op:'set_table_cell_format', ...target(t), row:5, col:0, alignment:'center' }]);
    const totals = t.cells[5][0].elements;
    const mergedEmptyParagraphs = totals.slice(1).map(p => ({ op:'delete_paragraph', cellParagraphId:p.id, expectedText:'' }));
    t = await edit([...mergedEmptyParagraphs, { op:'set_paragraph_format', ...para(t, 5, 0), alignment:'center' }]);
    t = await edit([{ op:'set_text_format', ...para(t, 1, 4), start:0, end:2, bold:true, color:'#C00000' }]);
    const values = ['差旅费','800','1','800','按实结算'];
    const wrongWidth = await author.command({ action:'exec', ops:[{ op:'insert_table_row', ...target(t), row:4, position:'after',
        values:[values[0], '', '', ...values.slice(1)] }] });
    assert.equal(wrongWidth.results[0].code, 'INVALID_ROW_VALUES');
    t = await edit([{ op:'insert_table_row', ...target(t), row:4, position:'after' }]);
    t = await edit(values.map((text, col) => ({ op:'set_table_cell_text', table:t.index, row:5, col, expectedText:'', text })));
    assert.deepEqual(t.cells[6][0].elements.map(p => p.text), ['合计']);
    const onlyParagraph = await author.command({ action:'exec', ops:[{ op:'delete_paragraph', ...para(t, 6, 0) }] });
    assert.equal(onlyParagraph.results[0].code, 'CANNOT_DELETE_LAST_PARAGRAPH');
    t = await edit([{ op:'insert_paragraph', ...para(t, 4, 0), position:'after', text:'现场签到' }]);
    assert.deepEqual(t.cells[4][0].elements.map(p => p.text), ['现场培训', '现场签到']);
    const inserted = t.cells[4][0].elements[1];
    t = await edit([{ op:'delete_paragraph', cellParagraphId:inserted.id, expectedText:inserted.text }]);
    await check('saved');
    let other;
    for (let i = 0; i < 30; i++) {
        other = tableOf(await peer.read());
        if (other?.grid.cells[6]?.[0]?.gridSpan === 3 && other.cells[6][0].elements[0].alignment === 'center') break;
        await peer.page.waitForTimeout(150);
    }
    assert.equal(other.grid.cells[6][0].gridSpan, 3);
    assert.equal(other.cells[6][0].elements[0].alignment, 'center');
    await peer.page.close(); await author.page.close(); await run.waitClosed();
    author = await run.open();
    await check('reopened');
    await author.page.close(); await run.waitClosed();
    run.target.name = 'adjacent-' + run.target.name;
    await run.upload(fixture); author = await run.open();
    t = tableOf(await author.read());
    t = await edit([{ op:'merge_table_cells', ...target(t), row:5, col:0, endRow:5, endCol:2 }]);
    const blocked = await author.command({ action:'exec', ops:[{ op:'delete_table_column', ...target(t), col:1 }] });
    assert.equal(blocked.results[0].code, 'MERGED_COLUMN_DELETE_UNDER');
    t = await edit([{ op:'insert_table_column', ...target(t), col:4, position:'before' }]);
    assert.equal(t.grid.columnWidths.length, 6);
    t = await edit([{ op:'delete_table_column', ...target(t), col:4 }]);
    t = await edit([{ op:'replace_text', ...para(t, 2, 4), find:'含', replace:'包括' },
        { op:'set_table_cell_format', ...target(t), row:0, col:0, rowHeight:{ rule:'exact', mm:9 },
            borders:{ left:{ style:'single', color:'#006633', width:1 }, right:{ style:'none' } } },
        { op:'insert_table_row', ...target(t), row:5, position:'before', values:['差旅费','800','1','800','按实结算'] }]);
    t = await edit([{ op:'delete_table_row', ...target(t), row:5 }]);
    const adjacentFile = await run.snapshot('adjacent', author);
    python(
        'import sys; sys.path.insert(0,sys.argv[1]); from office_round_checks import quotation_xml,quotation_text,word_attr; from docx.oxml.ns import qn; _,t,c=quotation_xml(sys.argv[2]); assert [len(row) for row in c]==[5,5,5,5,5,3]; assert word_attr(c[5][0],"tcPr/gridSpan")=="3"; assert word_attr(c[4][0],"tcPr/vMerge",default="continue")=="continue"; assert c[4][0].find(qn("w:tcPr")+"/"+qn("w:vMerge")) is not None; assert word_attr(t.find(qn("w:tr")),"trPr/trHeight","hRule")=="exact"; assert word_attr(t.find(qn("w:tr")),"trPr/trHeight")=="510"; assert word_attr(c[0][0],"tcPr/tcBorders/left","color").upper()=="006633"; assert word_attr(c[0][0],"tcPr/tcBorders/right") in ("none","nil"); assert quotation_text(c[2][4])=="包括权限初始化"', checker, adjacentFile);
    await run.save('result.json', { passed:true });
} catch (error) {
    if (author && !author.page.isClosed()) await author.page.screenshot({ path:path.join(run.evidence, 'failed.png') }).catch(() => {});
    await run.save('result.json', { passed:false, error:error.message });
    throw error;
} finally { await run.close(); }
