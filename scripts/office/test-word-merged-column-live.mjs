import assert from 'node:assert/strict';
import path from 'node:path';
import { live, python } from './word-handoff-live.mjs';

const run = await live(process.argv[2], 'docx');
const source = path.join(run.evidence, 'source.docx');
let session;
const header = [[1,'工号'],[2,'部门与岗位'],[1,'备注']];
const data = [[1,'A-01'],[1,'研发部'],[1,'工程师'],[1,'在岗']];
async function inspect(label, inserted = false) {
    const file = await run.snapshot(label, session);
    const facts = JSON.parse(python(
        'from docx import Document; from docx.oxml.ns import qn; import json,sys; t=Document(sys.argv[1]).tables[0]._tbl; print(json.dumps(dict(columns=len(t.tblGrid),rows=[[[int(c.xpath("string(w:tcPr/w:gridSpan/@w:val)") or 1),"".join(c.xpath(".//w:t/text()"))] for c in r.findall(qn("w:tc"))] for r in t.findall(qn("w:tr"))])))', file));
    await run.save(label + '-checks.json', facts);
    assert.deepEqual(facts, { columns:inserted ? 5 : 4, rows:inserted
        ? [[...header.slice(0,2),[1,''],header[2]], [...data.slice(0,3),[1,''],data[3]]] : [header,data] });
}
async function reopen() {
    await session.page.close(); await run.waitClosed(); session = await run.open();
}
try {
    python('from docx import Document; import sys; d=Document(); d.add_heading("员工岗位台账",2); t=d.add_table(rows=2,cols=4,style="Table Grid"); t.cell(0,0).text="工号"; t.cell(0,1).merge(t.cell(0,2)).text="部门与岗位"; t.cell(0,3).text="备注"; [setattr(cell,"text",value) for cell,value in zip(t.rows[1].cells,["A-01","研发部","工程师","在岗"])]; d.add_paragraph("人事部留存"); d.save(sys.argv[1])', source);
    await run.upload(source);
    session = await run.open();
    const before = await session.read(), table = before.elements.find(element => element.type === 'table');
    const target = { table:table.index, expected:table.expected };
    for (const [op, code] of [
        [{op:'insert_table_column',col:1,position:'after'}, 'MERGED_COLUMN_INSERT_INSIDE'],
        [{op:'delete_table_column',col:1}, 'MERGED_COLUMN_DELETE_UNDER']
    ]) {
        const result = await session.command({action:'exec',ops:[{...target,...op}]});
        assert.equal(result.results[0].code,code);
        assert.equal(result.document.elements[table.index].expected,table.expected);
    }
    const title = before.elements[0];
    const result = await session.command({action:'exec',ops:[
        {op:'insert_table_column', ...target, col:2, position:'after'},
        {op:'set_paragraph_format',paragraph:title.index,expectedText:title.text,keepNext:true}
    ]});
    assert.ok(result.complete, JSON.stringify(result.results));
    await inspect('saved', true);
    await reopen();
    await inspect('reopened', true);
    await session.page.screenshot({path:path.join(run.evidence,'reopened.png')});
    await run.save('result.json',{passed:true});
} catch (error) {
    await run.save('result.json',{passed:false,error:error.message});
    if (session && !session.page.isClosed()) await session.page.screenshot({path:path.join(run.evidence,'failed.png')});
    throw error;
} finally { await run.close(); }
