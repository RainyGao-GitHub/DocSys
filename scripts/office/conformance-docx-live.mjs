import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import os from 'node:os';
import path from 'node:path';
import {live, python} from './word-handoff-live.mjs';

process.env.DOCSYS_ACCEPTANCE_PYTHON ||= path.join(os.homedir(), '.local/share/docsys-dev/acceptance-python/bin/python');

const catalog = await fs.readFile(new URL('../../src/com/DocSystem/agent/tool/OfficeToolFactory.java', import.meta.url), 'utf8');
const catalogNames = [...catalog.matchAll(/"docx:([a-z_]+)\|/g)].map(match => match[1]);
const adapterSource = await fs.readFile(new URL('../../WebRoot/web/static/sdkjs-plugins/docsys-ai/plugin.js', import.meta.url), 'utf8');
const conflictTable = adapterSource.match(/var conflictReadFields = \{([^}]+)\};/u);
assert.ok(conflictTable, 'DOCX adapter is missing its CONFLICT-message table');
const conflictOps = new Set([...conflictTable[1].matchAll(/\b([a-z_]+):\s*'([^']+)'/g)]
    .filter(match => match[2].trim()).map(match => match[1]));
const missingConflictOps = catalogNames.filter(op => !conflictOps.has(op));
assert.equal(missingConflictOps.length, 0, 'DOCX CONFLICT-message table missing: ' + missingConflictOps.join(', '));
console.log('DOCX CONFLICT-message table: ' + catalogNames.length + '/' + catalogNames.length + ' catalog operations');
const wordCommand = adapterSource.split('window.docsysAI.presentationCommand : function () {')[1];
const failCodes = new Set([
    ...wordCommand.matchAll(/\b(?:fail|new Error)\s*\(\s*'([A-Z_]+)'/g),
    ...wordCommand.matchAll(/\b(?:code|stale)\s*[:=]\s*'([A-Z_]+)'/g),
    ...wordCommand.matchAll(/\b(?:missingTarget|referenceRange|referencePoint|textRange|resolveLocation)\b[^;\n]*?'([A-Z_]+)'/g),
    ...wordCommand.matchAll(/\bfail\([^;]+?\?\s*'([A-Z_]+)'/g),
    ...wordCommand.match(/var code = typeof[^;]+/)[0].matchAll(/\?\s*'([A-Z_]+)'/g),
].map(match => match[1]));
// DOCX failure guidance comes from the adapter and the Java receipt formatter.
const adapterMessages = wordCommand.match(/var docxFailureMessages = \{([^}]*)\};/u);
assert.ok(adapterMessages, 'DOCX adapter is missing its failure-message table');
const messageCodes = new Set(['CONFLICT', ...[...adapterMessages[1].matchAll(/\b([A-Z_]+):\s*'([^']+)'/g)]
    .filter(match => match[2].trim()).map(match => match[1])]);
const javaMessages = catalog.match(/private static String officeFailure\b[\s\S]*?\n    }/)[0]
    + catalog.match(/if \(docx && "failed"[^\n]*\n[\s\S]*?\n                }/)[0];
for (const [, labels, message] of javaMessages.matchAll(/((?:case "[A-Z_]+":\s*)+)(?:guidance =|receipt.put\("message",)\s*"([^"]+)"/g)) {
    if (message.trim()) for (const [, code] of labels.matchAll(/case "([A-Z_]+)"/g)) messageCodes.add(code);
}
const missingMessages = [...failCodes].filter(code => !messageCodes.has(code)).sort();
assert.deepEqual(missingMessages, [], 'DOCX failure-message table missing: ' + missingMessages.join(', '));
console.log('DOCX failure-message table: ' + failCodes.size + '/' + failCodes.size + ' failure codes');
if (['--check-conflict-table', '--check-failure-table'].includes(process.argv[2])) process.exit(0);

const matrix = {};
const textFields = ['bold','italic','underline','size','font','color','highlight','strikethrough','verticalAlign','characterSpacing','capitalization'];
const pageFields = ['orientation','width','height','left','right','top','bottom','columnCount','columnSpacing','columnSeparator','titlePage'];
const pick = (source, fields) => Object.fromEntries(fields.filter(key => source[key] != null).map(key => [key, source[key]]));
const anchor = p => ({paragraph:p.index, expectedText:p.text});
const caption = s => s.elements.find(p => p.text?.includes('验收意见'));
const body = s => anchor(caption(s));
const table = s => s.elements.find(p => p.type === 'table');
const cell = s => table(s).cells[1][0].elements[0];
const matchAnchor = s => anchor(s.elements.find(p => p.type === 'paragraph' && p.text.includes(find.text)));
const tableAnchor = s => ({table:table(s).index, expected:table(s).expected});
const section = s => s.sections.at(-1);
const comment = s => s.comments.find(c => c.text.includes('电子邮件'));
const reply = s => ({commentId:comment(s).id, commentText:comment(s).text, expected:comment(s).expected});
const reference = (key, idField) => s => ({[idField]:s[key][0].id,expected:s[key][0].expected,label:s[key][0].text});
const note = s => ({...reference('notes','noteId')(s),label:String(s.notes[0].number)});
const revision = s => ({revisionId:s.revisions.items[0].id, revisionText:s.revisions.items[0].text, expected:s.revisions.items[0].expected});
const style = s => s.styleDefinitions.find(d => d.name === 'Normal');
const styleAnchor = s => ({style:style(s).name,expected:style(s).expected});
const control = s => ({controlId:s.contentControls[0].id,expected:s.contentControls[0].expected});
const image = s => ({imageId:s.images[0].imageId,expected:s.images[0].expected});
const shape = s => ({shapeId:s.shapes[0].id,expected:s.shapes[0].expected});
const tracking = s => ({expected:s.trackChanges.expected});
const watermark = s => ({expected:s.watermarkExpected});
const page = s => ({sectionId:section(s).id,expected:section(s).expected});
const region = name => s => ({sectionId:section(s).id,expectedText:section(s)[name+'Variants'].default.paragraphs[0].text});
const png = 'data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aVnUAAAAASUVORK5CYII=';
const find = {text:'十五个工作日'};
const findTargets = s => ({find,expected:s.matches.expected});
const bodyCases = {
    insert_paragraph:[{position:'after',text:'材料由项目组统一归档。'}],
    delete_paragraph:[{}],
    set_paragraph_text:[{text:'第三条 由财务部出具验收意见。'},s => ({text:caption(s).text})],
    replace_text:[{find:'十个',replace:'十五个'}],
    set_text_format:[{bold:true},s => pick(caption(s).runs[0].format,textFields)],
    set_paragraph_format:[{alignment:'center'},s => caption(s).writableFormat],
    insert_content_control:[{controlType:'plainText',placeholder:'请输入经办人',offset:0}],
    add_hyperlink:[{start:0,end:3,url:'https://example.com/contract'}],
    add_bookmark:[{start:0,end:3,bookmarkName:'AcceptanceClause'}],
    insert_cross_reference:[{offset:0,referenceKind:'text',bookmarkName:'ExistingClause'}],
    insert_note:[{offset:0,noteKind:'footnote',text:'验收应留存签字版。'}],
    insert_word_shape:[{wordShape:'rect',text:'归档',x:20,y:10,width:30,height:15}],
    insert_image:[{dataUrl:png,width:25,height:25}],
    set_list:[{type:'bullet'},s => ({type:caption(s).list?.format ?? 'none',level:caption(s).list?.level ?? 0})],
    insert_page_break:[{}],
    insert_table:[{position:'after',rows:[['项目','金额'],['培训','900']]}],
    insert_section_break:[{breakType:'continuous'}],
};
const tableCases = {
    insert_paragraph_after_table:[{text:'财务部门复核。'}], delete_table:[{}],
    insert_table_row:[{row:1,position:'before',values:['到场培训','900','备注']}], delete_table_row:[{row:1}],
    insert_table_column:[{col:1,position:'before'}],delete_table_column:[{col:1}],
    set_table_column_widths:[{widths:[1200,1400,1600]},s => ({widths:table(s).grid.columnWidths})],
    merge_table_cells:[{row:1,col:0,endRow:1,endCol:1}],
    split_table_cell:[{row:1,col:0,rows:1,columns:2}],
    set_table_cell_format:[{row:1,col:0,fill:'#C8DEF0'},s => ({row:1,col:0,fill:table(s).cells[1][0].shading.direct?.color})],
    set_table_format:[{headerRow:true},s => pick({...table(s),...table(s).look}, ['style','headerRow','bandedRows'])],
};
function entries(target, group, data, fixture='contract') {
    for (const [op,[fields,writeback]] of Object.entries(data)) matrix[op] = {target,group,fields,writeback,fixture};
}
entries(body,'body',bodyCases);
entries(tableAnchor,'table',tableCases);
matrix.set_table_format.target = s => ({table:table(s).index,expected:table(s).formatExpected});
matrix.split_table_cell.fixture = 'split';
entries(s => ({table:table(s).index,row:1,col:0,expectedText:cell(s).text}),'table',{
    set_table_cell_text:[{text:'线下加训'},s => ({text:cell(s).text})],
});
entries(body,'structured',{insert_toc:[{position:'before'}],add_comment:[{quote:'验收意见',text:'需确认签字版'}]});
entries(s => ({expected:s.stylesExpected}),'structured',{create_style:[{style:'复核说明',styleType:'paragraph',basedOn:'Normal'}]});
entries(styleAnchor,'structured',{set_style_format:[{size:15},s => pick(style(s),['font','size','color','alignment','left','right','firstLine','before','after','line','keepNext','keepLines','pageBreakBefore','borders','fill','tabs'])]});
entries(control,'object',{set_content_control_value:[{value:'采购部'},s => ({value:s.contentControls[0].value})],delete_content_control:[{keepContents:true}]});
entries(reply,'structured',{reply_comment:[{text:'可以，需抄送商务部。'}]});
entries(reply,'object',{edit_comment:[{text:'请走验收系统'},s => ({text:comment(s).text})],delete_comment:[{}],resolve_comment:[{resolved:true},s => ({resolved:comment(s).resolved})]});
entries(reference('hyperlinks','hyperlinkId'),'object',{edit_hyperlink:[{url:'https://example.com/update'},s => pick(s.hyperlinks[0],['text','url','bookmarkName'])],remove_hyperlink:[{}]});
entries(s => ({bookmarkName:s.bookmarks[0].name,expected:s.bookmarks[0].expected}),'object',{delete_bookmark:[{}]});
entries(note,'object',{edit_note:[{text:'修订后的脚注说明'},s => ({text:s.notes[0].text})],delete_note:[{}]});
entries(tracking,'object',{set_track_changes:[{enabled:true},s => ({enabled:s.trackChanges.enabled})]});
entries(revision,'object',{accept_revision:[{}],reject_revision:[{}]});
entries(image,'object',{delete_image:[{}],replace_image:[{dataUrl:png}],set_image_layout:[{width:35},s => pick(s.images[0],['width','height','wrap','positionH','positionV','crop'])]});
entries(shape,'object',{delete_word_shape:[{}],set_word_shape:[{width:35},s => pick(s.shapes[0],['width','height','positionH','positionV'])]});
entries(page,'object',{set_page_layout:[{left:1200},s => pick(section(s),pageFields)]});
entries(s => ({sectionId:section(s).id,expected:section(s).footerExpected}),'object',{set_page_numbers:[{region:'footer',numberFormat:'pageOfTotal'}]});
entries(watermark,'object',{set_watermark:[{text:'经办留存'}],remove_watermark:[{}]},'watermark');
for (const kind of ['header','footer']) entries(region(kind),'object',{
    ['set_'+kind]:[{text:'内部合约复核'},s => ({text:region(kind)(s).expectedText})]
});
entries(findTargets,'object',{replace_matches:[{replacement:'二十个工作日'}]},'matches');
matrix.set_page_layout.deleted = 'N/A (section page layout cannot be deleted by a peer)';
matrix.set_page_numbers.deleted = 'N/A (page-number fields cannot be deleted by a peer)';
matrix.set_watermark.deleted = 'N/A (the fixture starts without a watermark)';
matrix.set_header.deleted = 'N/A (header parts cannot be deleted by a peer)';
matrix.set_footer.deleted = 'N/A (footer parts cannot be deleted by a peer)';
matrix.set_track_changes.deleted = 'N/A (document tracking can be toggled but not deleted)';
matrix.create_style.deleted = 'N/A (the requested style does not exist yet)';
matrix.set_style_format.deleted = 'N/A (the built-in Normal style cannot be deleted)';
const readbackVia = {
    insert_paragraph:'set_paragraph_text', delete_paragraph:'set_paragraph_text', replace_text:'set_paragraph_text',
    insert_toc:'set_paragraph_format',
    add_comment:'edit_comment', create_style:'set_style_format', insert_content_control:'set_content_control_value',
    add_hyperlink:'edit_hyperlink', add_bookmark:'delete_bookmark', insert_cross_reference:'delete_bookmark',
    insert_paragraph_after_table:'set_table_format', replace_matches:'replace_text', delete_content_control:'set_content_control_value',
    reply_comment:'edit_comment', delete_comment:'edit_comment', remove_hyperlink:'edit_hyperlink',
    delete_bookmark:'add_bookmark', insert_note:'edit_note', delete_note:'edit_note',
    accept_revision:'reject_revision', reject_revision:'accept_revision', delete_image:'set_image_layout',
    replace_image:'set_image_layout', insert_image:'set_image_layout', insert_word_shape:'set_word_shape',
    delete_word_shape:'set_word_shape', insert_page_break:'set_paragraph_format', insert_table:'set_table_format',
    delete_table:'set_table_format', insert_table_row:'set_table_format', delete_table_row:'set_table_format',
    insert_table_column:'set_table_format', delete_table_column:'set_table_format', merge_table_cells:'set_table_cell_format',
    split_table_cell:'set_table_cell_format', insert_section_break:'set_page_layout', set_page_numbers:'set_page_layout',
    remove_watermark:'set_watermark', set_watermark:'remove_watermark',
};
for (const [op, via] of Object.entries(readbackVia)) matrix[op].readbackVia = via;
function peerChange(name, state, scenario) {
    const {group, target, fields} = matrix[name];
    const change = (op, values = {}) => ({op,...target(state),...values});
    if (group === 'body' || ['insert_toc','add_comment','replace_matches'].includes(name)) {
        const paragraph = name === 'replace_matches' ? matchAnchor(state) : body(state);
        return scenario === 'deleted' ? {op:'delete_paragraph', ...paragraph}
            : {op:'set_paragraph_text', ...paragraph, text:'同事已更新复核意见。'};
    }
    if (scenario === 'deleted') {
        if (group === 'table') return {op:'delete_table', ...tableAnchor(state)};
        const removal = {
            accept_revision:'accept_revision', reject_revision:'accept_revision', reply_comment:'delete_comment',
            edit_comment:'delete_comment', resolve_comment:'delete_comment', delete_comment:'delete_comment',
            edit_note:'delete_note', delete_note:'delete_note', edit_hyperlink:'remove_hyperlink', remove_hyperlink:'remove_hyperlink',
            delete_bookmark:'delete_bookmark', set_content_control_value:'delete_content_control', delete_content_control:'delete_content_control',
            delete_image:'delete_image', replace_image:'delete_image', set_image_layout:'delete_image',
            set_word_shape:'delete_word_shape', delete_word_shape:'delete_word_shape', remove_watermark:'remove_watermark',
        }[name];
        assert.ok(removal, 'Missing peer deletion for ' + name);
        return change(removal, removal === 'delete_content_control' ? {keepContents:true} : {});
    }
    if (name === 'set_table_cell_text') return change(name, {text:'同事已更新单元格'});
    if (name === 'set_table_cell_format') return change(name, {row:1,col:0,fill:'#E0E0E0'});
    if (group === 'table') return {op:'set_table_format', ...matrix.set_table_format.target(state), headerRow:!table(state).look.headerRow};
    if (name.includes('comment')) return change('edit_comment', {text:'同事已更新批注'});
    if (name.includes('note')) return change('edit_note', {text:'同事已更新脚注'});
    if (name.includes('content_control')) return change('set_content_control_value', {value:'同事已更新'});
    if (name.includes('image')) return change('set_image_layout', {width:40});
    if (name.includes('word_shape')) return change('set_word_shape', {width:40});
    if (name.includes('watermark')) return change('set_watermark', {text:'同事已更新'});
    if (name.includes('hyperlink')) return change('edit_hyperlink', {url:'https://example.com/peer'});
    if (name === 'delete_bookmark') {
        const p = state.elements.find(item => item.index === state.bookmarks[0].location.element);
        return {op:'replace_text', ...anchor(p), find:'附件', replace:'补充协议'};
    }
    if (name === 'set_page_numbers') return change(name, {region:'footer', numberFormat:'page'});
    if (name === 'set_page_layout') return change(name, {left:1300});
    if (name === 'set_header' || name === 'set_footer') return change(name, {text:'同事已更新'});
    if (name === 'create_style') return change(name, fields);
    if (name === 'set_style_format') return change(name, {size:18});
    if (name === 'set_track_changes') return change(name, {enabled:!state.trackChanges.enabled});
    assert.ok(name === 'accept_revision' || name === 'reject_revision', 'Missing peer change for ' + name);
    // A peer can resolve the revision, making the original decision stale.
    return change('reject_revision');
}
assert.deepEqual(Object.keys(matrix).sort(), catalogNames.slice().sort(), 'Every catalog operation needs fixture data');

const evidenceRoot = process.argv[2] ?? process.env.DOCSYS_EVIDENCE ?? path.join(os.homedir(),'.local/share/docsys-dev/instances/docx/evidence/C1/conformance');
await fs.mkdir(evidenceRoot, {recursive:true});
const caseFilter = new RegExp(process.argv[3] ?? '');
const opFilter = new RegExp(process.argv[4] ?? '');
const selected = Object.keys(matrix).filter(op => opFilter.test(op));
const acceptance = new URL('../acceptance/', import.meta.url).pathname;
const results = {};
for (const name of selected) {
    const {target,group,fields,writeback,fixture} = matrix[name];
    const run = await live(evidenceRoot,'docx',process.env.DOCSYS_ADAPTER ? await fs.readFile(process.env.DOCSYS_ADAPTER,'utf8') : undefined);
    const file = path.join(run.evidence,'fixture.docx');
    const outcomes = results[name] = {};
    let session, peer;
    try {
        python(String.raw
`import sys
from pathlib import Path
sys.path.insert(0,sys.argv[1])
from office_round_fixtures import contract_review
from docx import Document
from docx.shared import Cm
from PIL import Image
path, variant = sys.argv[2:4]
contract_review(path,'青禾运营')
d = Document(path)
if variant == 'matches':
    d.add_paragraph('补充说明：十五个工作日内完成。')
t = d.add_table(rows=3,cols=3,style='Table Grid')
for row, values in zip(t.rows,[['项目','金额','说明'],['项目培训','900','财务复核'],['材料制作','300','归档留存']]):
    for cell, value in zip(row.cells,values): cell.text=value
if variant == 'split': t.cell(1,0).merge(t.cell(1,1))
d.sections[-1].header.paragraphs[0].text = '客户服务部'
d.sections[-1].footer.paragraphs[0].text = '财务存档'
im = str(Path(path).with_suffix('.png'))
Image.new('RGB',(120,80),'#164568').save(im)
d.add_picture(im,width=Cm(3))
d.add_paragraph('本合同及附件由双方妥善保存。')
d.save(path)`, acceptance, file, fixture);
        await run.upload(file); session = await run.open();
        async function read(editor=session) {
            const state = await editor.read();
            if (name === 'replace_matches') state.matches = await editor.command({action:'read',find});
            return state;
        }
        const exec = (ops, editor=session) => editor.command({action:'exec',ops});
        const expectApplied = r => assert.ok(r.complete, JSON.stringify(r.results));
        let baseline = await read();
        const setup = [];
        const tail = [...baseline.elements].reverse().find(element => element.type === 'paragraph');
        if (['insert_cross_reference','delete_bookmark'].includes(name)) setup.push({op:'add_bookmark',...anchor(tail),bookmarkName:'ExistingClause'});
        if (['edit_hyperlink','remove_hyperlink'].includes(name)) setup.push({op:'add_hyperlink',...anchor(tail),start:0,end:3,url:'https://example.com/source'});
        if (['set_content_control_value','delete_content_control'].includes(name)) setup.push({op:'insert_content_control',...anchor(tail),offset:0,controlType:'plainText',value:'商务部'});
        if (['set_word_shape','delete_word_shape'].includes(name)) setup.push({op:'insert_word_shape',...anchor(tail),...bodyCases.insert_word_shape[0]});
        if (['edit_note','delete_note'].includes(name)) setup.push({op:'insert_note',...anchor(tail),...bodyCases.insert_note[0]});
        if (fixture === 'watermark' && name === 'remove_watermark') setup.push({op:'set_watermark',...watermark(baseline),text:'仅限内部'});
        if (name === 'insert_toc' && baseline.elements.some(p=>p.type==='toc')) throw new Error('Unexpected existing TOC');
        if (setup.length) expectApplied(await exec(setup));
        const start = setup.length ? await run.snapshot('setup', session) : file;
        async function reopen() {
            await session.page.close(); await run.waitClosed(); session = await run.open();
        }
        const semantic = file => JSON.parse(python(String.raw
`import sys,json,hashlib
sys.path.insert(0,sys.argv[1])
from office_round_checks import contract_state, market_report_state
from docx import Document
from docx.oxml.ns import qn
from lxml import etree
from zipfile import ZipFile
state = contract_state(sys.argv[2])
for r in state.get('revisions', []): r.pop('id',None)
def normalize(value):
    if isinstance(value, list):
        if value and isinstance(value[0], str) and value[0].split('}')[-1] in ('drawing', 'pict'):
            return ['drawing']
        if value and isinstance(value[0], str) and value[0].endswith('effectExtent'):
            return None
        if len(value) == 4 and isinstance(value[0], str) and value[0].endswith('AlternateContent'):
            wrappers = [item for item in value[3] if isinstance(item, list) and item
                        and (str(item[0]).endswith('Choice') or str(item[0]).endswith('Fallback'))]
            selected = next((item for item in wrappers if str(item[0]).endswith('Choice')), wrappers[0] if wrappers else None)
            children = selected[3] if selected and len(selected) == 4 else []
            if len(children) == 1: return normalize(children[0])
            return [normalize(item) for item in children]
        if value and isinstance(value[0], str) and value[0].endswith('picLocks'):
            return None
        if len(value) == 4 and isinstance(value[0], str) and value[0].startswith('{') and isinstance(value[1], dict):
            return [value[0], normalize(value[1]), value[2], normalize(value[3])]
        return [item for item in (normalize(item) for item in value) if item is not None]
    if isinstance(value, dict):
        return {key:normalize(item) for key,item in value.items()
                if not (isinstance(key, str) and (key.split('}')[-1].startswith('dist') or key.split('}')[-1] == 'hidden'))}
    return value
state = normalize(state)
# Closing comments may split a plain text run without changing its properties or text.
for p in state['paragraphs']:
    merged = []
    for run in p['runs']:
        if len(run) == 4 and run[0] == qn('w:r') and not run[1] and len(run[3]) == 1 and run[3][0][0] == qn('w:t'):
            if merged and isinstance(merged[-1], str): merged[-1] += run[3][0][2]
            else: merged.append(run[3][0][2])
        else: merged.append(run)
    p['runs'] = merged
with ZipFile(sys.argv[2]) as z:
    state['media'] = sorted(hashlib.sha256(z.read(p)).hexdigest() for p in z.namelist() if '/media/' in p)
    # Separator-only parts and absent parts both have zero authored footnotes.
    notes = market_report_state(sys.argv[2]) if 'word/footnotes.xml' in z.namelist() else dict(anchors=[], orphanNotes=[], noteCount=0)
    state['footnotes'] = {key:notes[key] for key in ('anchors','orphanNotes','noteCount')}
doc = Document(sys.argv[2])
state['tables'] = [[[(c.text, c.vertical_alignment, c.width) for c in row.cells] for row in table.rows] for table in doc.tables]
state['sections'] = [dict(size=[sec.page_width,sec.page_height], margins=[sec.left_margin,sec.top_margin,sec.right_margin,sec.bottom_margin],
    regions=[[p.text for p in getattr(sec, name).paragraphs] for name in ('header','footer','first_page_header','first_page_footer','even_page_header','even_page_footer')]) for sec in doc.sections]
state['drawings'] = [(etree.QName(node).localname, sorted(node.find(qn('wp:extent')).attrib.items()),
    [shape.get('prst') for shape in node.iter(qn('a:prstGeom'))], [text.text for text in node.iter(qn('w:t'))])
    for node in doc.element.xpath('.//wp:inline | .//wp:anchor')]
print(json.dumps(state,sort_keys=True,default=str))`,acceptance,file));
        if (setup.length || name === 'insert_note') {
            if (!setup.length) await run.snapshot('no-edit-save',session);
            await reopen();
            baseline = await read();
        }
        if (name === 'insert_note') {
            const reopened = await run.snapshot('no-edit-reopened',session);
            assert.deepEqual(semantic(reopened).footnotes, semantic(file).footnotes);
        }
        const original = semantic(start);
        if (name === 'insert_cross_reference') assert.equal(baseline.bookmarks[0].name, fields.bookmarkName);
        const op = (s, values=fields) => ({op:name,...target(s),...values});
        async function test(key, runCase) {
            if (!caseFilter.test(key)) return;
            try { outcomes[key] = (await runCase()) ?? 'PASS'; }
            catch (error) { outcomes[key]=String(error.message).slice(0,600); }
        }
        await test('writeback',async () => {
            if (!writeback) {
                assert.ok(matrix[name].readbackVia, 'Missing readbackVia for ' + name);
                return 'N/A';
            }
            const result = await exec([op(baseline,writeback(baseline))]);
            expectApplied(result);
            assert.deepEqual(writeback(await read()),writeback(baseline));
            assert.deepEqual(semantic(await run.snapshot('writeback',session)),original);
        });
        await test('slice',async () => {
            const first = await read();
            const second = await session.command({action:'read',bodyRange:'0:' + (Math.max(0, ...first.elements.slice(0,-1).map(element=>element.index)) + 1)});
            if (name === 'replace_matches') second.matches = await session.command({action:'read',find});
            assert.deepEqual(target(second),target(first));
            assert.notEqual(second.elements.length, first.elements.length, 'DOCX read did not apply the requested slice');
        });
        baseline = await read();
        const interference = group === 'structured'
            ? {op:'set_style_format',...(name === 'set_style_format' ? {style:'Heading 1',expected:baseline.styleDefinitions.find(s=>s.name==='Heading 1').expected} : styleAnchor(baseline)),size:17}
            : {op:'insert_paragraph',...anchor(baseline.elements[0]),position:'before',text:'归档记录备忘'};
        await test('batch',async () => {
            const result = await exec([interference,op(baseline)]);
            expectApplied(result);
            if (/^(delete_|remove_)/.test(name)) {
                const {deleted} = result.results[1];
                assert.ok(deleted?.kind && typeof deleted.id === 'string' && deleted.id.length, 'Deletion has no typed identity');
            }
        });
        const originalName = run.target.name;
        for (const scenario of ['concurrent','deleted']) await test(scenario,async () => {
            if (scenario === 'deleted' && matrix[name].deleted) return matrix[name].deleted;
            // Start each peer scenario from its own copy.
            await session.page.close();
            run.target.name = scenario + '-' + originalName;
            await run.upload(start); session = await run.open();
            const stale = op(await read());
            peer = await run.open(true);
            try {
                const change = peerChange(name, await read(peer), scenario);
                const receipt = await exec([change],peer);
                assert.ok(receipt.complete, 'Peer change failed: ' + JSON.stringify(receipt.results));
                await run.snapshot(scenario+'-peer',peer);
                const result = await exec([stale]);
                assert.equal(result.results[0].status,'failed',JSON.stringify(result.results));
                assert.equal(result.results[0].code,'CONFLICT',JSON.stringify(result.results));
                assert.match(result.results[0].message, /请重读 (?!undefined).+/);
                if (name === 'create_style') {
                    assert.match(result.results[0].message, /stylesExpected/);
                    const {expected, ...withoutRead} = stale;
                    assert.equal((await exec([withoutRead])).results[0].code, 'STYLE_NAME_EXISTS');
                }
                if (name === 'delete_image' && scenario === 'deleted') {
                    assert.match(result.results[0].message, /images.*expected/);
                    const {expected, ...withoutRead} = stale;
                    assert.equal((await exec([{...withoutRead,imageId:'unknown-image'}])).results[0].code, 'IMAGE_NOT_FOUND');
                }
            } finally { await peer.page.close(); peer = null; }
        });
        await session.page.screenshot({path:path.join(run.evidence,'editor.png'),timeout:15000});
    } catch (error) { outcomes.setup=String(error.message).slice(0,600); }
    finally {
        await run.save('matrix.json',{[name]:outcomes});
        await fs.writeFile(path.join(evidenceRoot,'matrix.json'), JSON.stringify(results,null,2)+'\n');
        await run.close();
        console.log(JSON.stringify({[name]:outcomes}));
    }
}
await fs.writeFile(path.join(evidenceRoot,'matrix.json'), JSON.stringify(results,null,2)+'\n');
const totals = {PASS:0, 'N/A':0, FAIL:0};
for (const row of Object.values(results)) {
    for (const status of Object.values(row)) totals[status === 'PASS' ? 'PASS' : status.startsWith('N/A') ? 'N/A' : 'FAIL']++;
}
console.log(JSON.stringify(totals));
assert.ok(Object.values(results).every(row => ['concurrent','deleted'].every(key => !caseFilter.test(key) || row[key])), 'DOCX conformance matrix has missing concurrency coverage');
