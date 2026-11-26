import assert from 'node:assert/strict';
import path from 'node:path';
import { live, python } from './word-handoff-live.mjs';

const run = await live(process.argv[2], 'docx');
const fixture = path.join(run.evidence, 'source.docx');
const checks = new URL('../acceptance/', import.meta.url).pathname;
let session;
async function inspect(label, original = false) {
    const file = await run.snapshot(label, session);
    const result = JSON.parse(python(
        'import sys,json; sys.path.insert(0,sys.argv[1]); from office_round_checks import verify_docx_onboarding; print(json.dumps(verify_docx_onboarding(sys.argv[2],sys.argv[3],sys.argv[4]=="true")))',
        checks, fixture, file, String(original)));
    if (!original) python('import sys; from docx import Document; from docx.oxml.ns import qn; s=Document(sys.argv[1]).styles["条款正文"]; assert s.element.find(qn("w:next")).get(qn("w:val")) == s.style_id', file);
    await run.save(label + '-checks.json', result);
    assert.ok(Object.values(result[0]).every(Boolean), JSON.stringify(result));
}
async function edit(ops) {
    const result = await session.command({action:'exec', ops});
    assert.ok(result.complete, JSON.stringify(result));
    return result.document;
}
async function reopen() {
    await session.page.close();
    await run.waitClosed();
    session = await run.open();
}
try {
    python('import sys; sys.path.insert(0,sys.argv[1]); from office_round_fixtures import docx_onboarding; docx_onboarding(sys.argv[2])', checks, fixture);
    await run.upload(fixture);
    session = await run.open();
    const initial = await session.read();
    const heading = initial.styleDefinitions.find(style => style.name === 'Heading 2');
    const table = initial.elements.find(element => element.type === 'table');
    const controls = [
        {controlType:'plainText', title:'姓名', placeholder:'请输入姓名'},
        {controlType:'dropDown', title:'部门', items:['研发部','市场部','行政部']},
        {controlType:'date', title:'入职日期', dateFormat:'yyyy年M月d日'},
        {controlType:'checkbox', title:'已签保密协议', value:false}
    ];
    const invalidDate = await session.command({action:'exec', ops:[{op:'insert_content_control',
        cellParagraphId:table.cells[2][1].elements[0].id,expectedText:'',...controls[2],value:'2026-02-30'}]});
    assert.equal(invalidDate.results[0].code,'INVALID_CONTROL_VALUE');
    assert.equal(invalidDate.document.contentControls.length,0);
    for (const nextStyle of ['缺少的段落样式', initial.styles.run[0]]) {
        const rejected = await session.command({action:'exec',ops:[{op:'create_style',style:'条款正文', styleType:'paragraph',nextStyle}]});
        assert.equal(rejected.results[0].code, 'STYLE_LINK_NOT_FOUND');
        assert.ok(!rejected.document.styleDefinitions.some(style => style.name === '条款正文'));
    }
    const edited = await edit([
        {op:'create_style',style:'条款正文',styleType:'paragraph',basedOn:'Normal',nextStyle:'条款正文',alignment:'both',firstLineChars:2,line:1.5,after:120},
        {op:'set_style_format', style:heading.name,expected:heading.expected,keepNext:true,before:240},
        ...initial.elements.slice(2,6).map(p => ({op:'set_paragraph_format',paragraph:p.index,expectedText:p.text,style:'条款正文'})),
        ...controls.map((control, r) => ({op:'insert_content_control',cellParagraphId:table.cells[r][1].elements[0].id,expectedText:'',...control}))
    ]);
    const department = edited.contentControls.find(control => control.title === '部门');
    const checkbox = edited.contentControls.find(control => control.title === '已签保密协议');
    await edit([{op:'set_content_control_value',controlId:department.id,expected:department.expected,value:'市场部'},
        {op:'set_content_control_value',controlId:checkbox.id,expected:checkbox.expected,value:false}]);
    await inspect('saved');
    await reopen();
    await inspect('reopened');
    await session.page.screenshot({path:path.join(run.evidence,'reopened.png')});
    await session.page.close(); await run.waitClosed();
    run.target.name = 'variants-' + run.target.name;
    await run.upload(fixture); session = await run.open();
    const original = await session.read(), clauses = original.elements.slice(2,6);
    const [rich, combo, date, box] = clauses;
    const variant = await edit([
        {op:'create_style',style:'人事提示',styleType:'character',basedOn:original.styles.run[0],size:14},
        {op:'create_style',style:'办理备注',styleType:'paragraph',basedOn:'Normal',nextStyle:'Heading 2',alignment:'right',
            firstLine:180,left:240,right:120,exactLine:320,keepLines:true,pageBreakBefore:true,outlineLevel:2},
        ...[[rich,{controlType:'richText',end:rich.text.length}], [combo,{controlType:'comboBox',offset:combo.text.length,items:['人事部'],value:'法务部'}],
            [date,{controlType:'date',dateFormat:'yyyy年M月d日',value:'2026-12-01'}], [box,{controlType:'checkbox',value:true}]]
            .map(([p, options], i) => ({op:'insert_content_control',paragraph:p.index,expectedText:p.text,tag:'variant-'+i,...options}))
    ]);
    await run.snapshot('variants', session);
    await reopen();
    const loaded = await session.read();
    const opts = Object.fromEntries(loaded.contentControls.map(c => [c.tag,c]));
    assert.equal(opts['variant-0'].value, rich.text);
    assert.equal(opts['variant-1'].value, '法务部');
    assert.equal(opts['variant-2'].value, '2026-12-01T00:00:00Z');
    assert.equal(opts['variant-3'].value, true);
    for (const name of ['人事提示','办理备注']) {
        const definition = loaded.styleDefinitions.find(s => s.name === name);
        assert.deepEqual(definition, variant.styleDefinitions.find(s => s.name === name));
    }
    const remove = await edit([opts['variant-0'], opts['variant-1']].map((c, i) => ({op:'delete_content_control',
        controlId:c.id, expected:c.expected, keepContents:i === 0})));
    assert.equal(remove.elements[rich.index].text,rich.text);
    assert.equal(remove.elements[combo.index].text,combo.text);
    await run.snapshot('removed-controls', session);
    await reopen();
    const lockedFixture = path.join(run.evidence, 'locked-source.docx');
    python(
        `from docx import Document; from docx.oxml import parse_xml; from docx.oxml.ns import nsdecls; import sys; d=Document(); d.add_heading("入职档案",2); p=d.add_paragraph(); [p._p.append(parse_xml(f'<w:sdt {nsdecls("w")}><w:sdtPr><w:tag w:val="{kind}"/><w:lock w:val="{kind}"/><w:text/></w:sdtPr><w:sdtContent><w:r><w:t>已核对</w:t></w:r></w:sdtContent></w:sdt>')) for kind in ["contentLocked","sdtLocked","sdtContentLocked"]]; d.save(sys.argv[1])`,
        lockedFixture);
    await session.page.close(); await run.waitClosed();
    run.target.name = "locked-" + run.target.name;
    await run.upload(lockedFixture); session = await run.open();
    const locked = (await session.read()).contentControls;
    assert.deepEqual(locked.map(c => c.lock), ['contentLocked','controlLocked','bothLocked']);
    for (const [index, operation, code] of [[0,{op:'set_content_control_value',value:'待确认'},'CONTROL_CONTENT_LOCKED'],
        [0,{op:'delete_content_control',keepContents:false},'CONTROL_CONTENT_LOCKED'],
        [1,{op:'delete_content_control',keepContents:true},'CONTROL_WRAPPER_LOCKED'],
        [2,{op:'set_content_control_value',value:'待确认'},'CONTROL_CONTENT_LOCKED']]) {
        const control = locked[index];
        const result = await session.command({action:'exec',ops:[{...operation,controlId:control.id,expected:control.expected}]});
        assert.equal(result.results[0].code,code);
        assert.deepEqual(result.document.contentControls,locked);
    }
    await run.save('result.json',{passed:true});
} catch (error) {
    await run.save('result.json',{passed:false,error:error.message});
    if (session && !session.page.isClosed()) await session.page.screenshot({path:path.join(run.evidence,'failed.png')});
    throw error;
} finally { await run.close(); }
