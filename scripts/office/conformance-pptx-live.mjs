import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import path from 'node:path';
import { createHash } from 'node:crypto';
import { fileURLToPath } from 'node:url';
import { live, python } from './word-handoff-live.mjs';

const catalog = await fs.readFile(new URL('../../src/com/DocSystem/agent/tool/OfficeToolFactory.java', import.meta.url), 'utf8');
const catalogNames = Array.from(catalog.matchAll(/"pptx:([a-z_]+)\|/g), match => match[1]);
const adapterSource = await fs.readFile(new URL('../../WebRoot/web/static/sdkjs-plugins/docsys-ai/presentation.js', import.meta.url), 'utf8');
const conflictTable = adapterSource.match(/var conflictExpectedFields = \{([^}]+)\};/u);
assert.ok(conflictTable, 'PPTX adapter is missing its CONFLICT-message table');
const conflictOps = new Set([...conflictTable[1].matchAll(/\b([a-z_]+):\s*'([^']+)'/g)]
    .filter(match => match[2].trim()).map(match => match[1]));
const missingConflictOps = catalogNames.filter(op => !conflictOps.has(op));
assert.equal(missingConflictOps.length, 0, 'PPTX CONFLICT-message table missing: ' + missingConflictOps.join(', '));
console.log('PPTX CONFLICT-message table: ' + catalogNames.length + '/' + catalogNames.length + ' catalog operations');
const failureTable = adapterSource.match(/var messages = \{([\s\S]*?)\n\s*\};/u);
assert.ok(failureTable, 'PPTX adapter is missing its failure-message table');
const failureMessages = new Set([...failureTable[1].matchAll(/\b([A-Z_]+):\s*'([^']+)'/g)]
    .filter(match => match[2].trim()).map(match => match[1]));
failureMessages.add('CONFLICT'); // Its per-operation messages are checked above.
const failureCodes = new Set([...adapterSource.matchAll(/\bfail\('([A-Z_]+)'\)|\bresponse\.error = '([A-Z_]+)'/g)]
    .map(match => match[1] || match[2]));
const missingFailureCodes = [...failureCodes].filter(code => !failureMessages.has(code)).sort();
assert.deepEqual(missingFailureCodes, [], 'PPTX failure-message table missing: ' + missingFailureCodes.join(', '));
console.log('PPTX failure-message table: ' + failureCodes.size + '/' + failureCodes.size + ' adapter codes');
if (process.argv[2] === '--check-conflict-table') process.exit(0);
assert.ok(process.env.DOCSYS_HOME && process.env.DOCSYS_BASE, 'Export variables for the PPTX dev instance');
const output = process.argv[2] || path.join(process.env.DOCSYS_HOME, 'evidence/c1/matrix');
const pluginSource = await fs.readFile(new URL('../../WebRoot/web/static/sdkjs-plugins/docsys-ai/plugin.js', import.meta.url), 'utf8');
// Load the working-tree PPTX command last in the plugin frame, leaving Tomcat running.
const localAdapter = pluginSource + '\nwindow.addEventListener("DOMContentLoaded", function () {\n' + adapterSource + '\n});';

process.env.PYTHONPATH = fileURLToPath(new URL('../acceptance', import.meta.url));
const fixture = 'import sys; from pathlib import Path; from office_round_fixtures import sales_review; '
    + 'from pptx import Presentation; file=Path(sys.argv[1]); sales_review(file); '
    + 'deck=Presentation(file); deck._element.sldSz.set("type", "screen16x9"); deck.save(file); '
    + 'file.with_name("logo.png").write_bytes(deck.slides[2].shapes[3].image.blob)';

const page = (d, i = 0) => d.slides.find(slide => slide.index === i);
const shape = (d, i = 0, j = 0) => page(d,i).shapes[j];
const atPage = (d, i = 0) => ({ slideId:page(d,i).id, expected:page(d,i).expected });
const atShape = (d, i = 0, j = 0) => ({ slide:i, shapeId:shape(d,i,j).id, expected:shape(d,i,j).expected });
const table = d => shape(d,3,2).table;
const atTable = d => ({ ...atShape(d,3,2), expected:table(d).expected });
const master = d => d.masters[0];
const atMaster = d => ({ masterId:master(d).id, expected:master(d).expected });
const masterObject = (d, type) => master(d).objects.find(o => o.editable && o.type === type);
const atMasterObject = (d, type) => ({ ...atMaster(d), shapeId:masterObject(d,type).id });
const atComment = d => {
    const c = page(d).comments[0];
    return { slideId:page(d).id, commentId:c.id, commentText:c.text, expected:c.expected };
};
const bounds = { x:450, y:350, width:160, height:80 };
const chart = { chartType:'column', categories:['North','South'], series:[{ name:'November', values:[120,86] }] };
const keep = (value, keys) => Object.fromEntries(keys.split(' ').filter(key => value[key] != null).map(key => [key,value[key]]));
const make = (op, target, fields = {}) => ({op,...target,...fields});
const move = d => make('move_slide', atPage(d,4), {expected:d.structureExpected,toIndex:0});
const resize = d => make('set_slide_size', d.size, {preset:'custom',width:930,height:520});
const editText = (d,i = 0,j = 0) => make('set_shape_text',atShape(d,i,j),{text:'Updated sales forecast'});
const editSibling = (d, original = d) => editText(d,d.slides.find(s => s.id === page(original).id).index,1);
const removePage = (d,i = 0) => make('delete_slide',atPage(d,i));
const removeShape = (d,i = 0,j = 0) => make('delete_shape',atShape(d,i,j));
const masterStyle = d => make('set_master_text_style',atMaster(d),{style:'title',bold:true,color:'#124370'});
const noteTarget = (d,i = 0) => ({slideId:page(d,i).id,expected:page(d,i).notes.expected});
const note = (d,i = 0) => make('set_slide_notes',noteTarget(d,i),{text:'Confirm the revised delivery forecast.'});
const cell = d => make('set_slide_table_cell',atTable(d),{tableRange:'B2',text:'Confirmed in November'});
const addComment = d => make('add_slide_comment',atPage(d),{text:'Confirm Q4 dates.'});
const flipComment = d => make('resolve_slide_comment',atComment(d),{resolved:!page(d).comments[0].resolved});
const sections = d => ({expected:d.sectionsExpected});
const animate = d => ({slideId:page(d).id,expected:page(d).animationsExpected});
const section = (d,name,i) => ({sectionAction:'add',sectionName:name,slideIds:[page(d,i).id]});
const show = (d,i) => make('set_slide_hidden',atPage(d,i),{hidden:!page(d,i).hidden});
const fontFields = 'font fontEastAsia fontComplexScript bold italic size color underlineStyle strikethrough baseline characterSpacing';
const paragraphFields = 'alignment list lineSpacing spaceBefore spaceAfter firstLineIndent';
const inheritableFields = fontFields.split(' ').concat(['lineSpacing','spaceBefore','spaceAfter','firstLineIndent']);
const inheritedSource = value => ['master','layout','theme'].includes(value);
const assertSource = (format, fields, expected) => fields.split(' ').forEach(key => {
    const source = format.formatSource?.[key];
    assert.equal(expected ? inheritedSource(source) : source, expected ? true : 'explicit', key + ' source');
});
const readbackFields = (d, index = 4) => {
    const s = shape(d,index), p = s.paragraphs[0];
    return {...keep(p,paragraphFields),...keep(p.runs[0].format,fontFields),textBox:s.textBox};
};
function readbackInherited(d) {
    const s = shape(d,4), p = s.paragraphs[0];
    assertSource(p.runs[0].format, fontFields, true);
    assertSource(p, 'lineSpacing spaceBefore spaceAfter firstLineIndent', true);
    return readbackFields(d);
}
function readbackExplicit(d) {
    const p = shape(d).paragraphs[0];
    assertSource(p.runs[0].format, 'bold size color', false);
    return {...keep(p,paragraphFields),...keep(p.runs[0].format,'bold size color')};
}

// Target, independent mutation, peer mutation, target removal, and small read scope.
const families = {
    page:[atPage,resize,d => show(d,0),removePage,0],
    shape:[atShape,move,(d,anchor = atShape(d)) => editText(d,0,page(d).shapes.findIndex(s => s.id === anchor.shapeId)),removeShape,0],
    placeholder:[d => atShape(d,4),masterStyle,d => editText(d,4),d => removeShape(d,4),4],
    image:[d => atShape(d,2,1),move,d => make('set_shape_geometry',atShape(d,2,1),{x:740}),d => removeShape(d,2,1),2],
    link:[d => atShape(d,0,2),move,d => editText(d,0,2),d => removeShape(d,0,2),0],
    group:[d => atShape(d,2,2),move,d => make('set_shape_rotation',atShape(d,2,2),{rotation:15}),d => removeShape(d,2,2),2],
    chart:[d => atShape(d,1,1),move,d => make('set_slide_chart',atShape(d,1,1),{title:'Interim report'}),d => removeShape(d,1,1),1],
    table:[atTable,move,cell,d => removeShape(d,3,2),3],
    comment:[atComment,resize,flipComment,d => make('delete_slide_comment',atComment(d)),0],
    notes:[noteTarget,resize,d => ({...note(d),text:'Bring the regional delivery totals.'}),removePage,0],
    layout:[d => ({slideId:page(d,4).id,expected:page(d,4).layout.expected}),resize,d => editText(d,4),d => removePage(d,4),4],
    animation:[animate,resize,d => make('set_slide_animation',animate(d),{animationAction:'add',animationEffect:'fade',shapeId:shape(d,0,2).id}),removePage,0,
        d => make('set_slide_animation',animate(d),{animationAction:'add',animationEffect:'fly-in',shapeId:shape(d).id,direction:'from-right',trigger:'after-previous',duration:1,delay:.25})],
    master:[atMaster,editSibling,masterStyle,null,0],
    masterImage:[d => atMasterObject(d,'image'),editSibling,masterStyle,d => make('delete_master_object',atMasterObject(d,'image')),0],
    masterText:[d => atMasterObject(d,'shape'),editSibling,masterStyle,d => make('delete_master_object',atMasterObject(d,'shape')),0],
    structure:[d => ({expected:d.structureExpected}),editSibling,move,removePage,0],
    size:[d => ({expected:d.size.expected}),editSibling,resize,null,0],
    sections:[sections,editSibling,d => make('set_slide_section',sections(d),section(d,'Sales appendix',3)),null,0,
        d => make('set_slide_section',sections(d),section(d,'Sales overview',0))],
    colors:[d => ({expected:d.themeColors.expected}),editSibling,d => make('set_theme_colors',d.themeColors,{scheme:'Apex'}),null,0],
    fonts:[d => ({expected:d.themeFonts.expected}),editSibling,d => make('set_theme_fonts',d.themeFonts,{majorLatin:'Qinghe Display'}),null,0],
};

// Every schema row supplies an edit. Property setters also project the native read fields.
const cases = {
    set_shape_text:['shape',{text:'November retail sales review'},d => ({text:shape(d).text})],
    set_shape_text_format:['placeholder',{bold:true,size:32},d => {
        const s = shape(d,4), p = s.paragraphs[0];
        return {...keep(p,paragraphFields),...keep(p.runs[0].format,fontFields),textBox:s.textBox};
    }],
    set_shape_text_format_inherited:['placeholder',{bold:true,size:32},readbackInherited,'set_shape_text_format'],
    set_shape_text_format_explicit:['shape',{bold:true,size:32},readbackExplicit,'set_shape_text_format'],
    set_shape_geometry:['shape',{x:75},d => keep(shape(d),'x y width height')],
    insert_slide:['structure',d => ({afterSlideId:page(d).id,title:'November agenda',body:'Performance and next steps'})],
    delete_slide:['page',{}],
    move_slide:['structure',d => ({slideId:page(d).id,toIndex:2})],
    duplicate_slide:['page',{}],
    insert_text_box:['page',{...bounds,text:'Approved by Finance'}],
    insert_shape:['page',{...bounds,shapeType:'rect',text:'Regional totals'}],
    group_shapes:['page',d => ({shapeIds:page(d).shapes.slice(0,2).map(s => s.id)})],
    ungroup_shapes:['group',{}],
    insert_slide_image:['page',(d,m) => ({...bounds,dataUrl:m.logo.dataUrl})],
    replace_slide_image:['image',(d,m) => ({dataUrl:m.replacement.dataUrl})],
    duplicate_shape:['shape',{x:200,y:385}],
    reorder_shape:['shape',{toIndex:1}],
    set_shape_rotation:['shape',{rotation:15,flipH:true},d => keep(shape(d),'rotation flipH flipV')],
    set_slide_chart:['chart',{title:'November sales confirmed',legend:'right'},d => {
        const chart = shape(d,1,1).chart;
        return {...keep(chart,'chartType categories title legend xAxisTitle yAxisTitle dataLabels'),
            series:chart.series.map(s => keep(s,'name values')),
            seriesColors:chart.series.flatMap((s,seriesIndex) => s.color ? [{seriesIndex,color:s.color}] : [])};
    }],
    set_slide_hyperlink:['link',{textRange:{exactText:'公司官网'},url:'https://www.example.com/sales'}],
    insert_slide_chart:['page',{...bounds,...chart}],
    insert_slide_table:['page',{...bounds,values:[['Region','Sales'],['North','120']]}],
    set_slide_table_cell:['table',{tableRange:'B2',text:'Included in November'},d => ({tableRange:'B2',text:table(d).rows[1].cells[1].text})],
    set_slide_table_cell_format:['table',{tableRange:'B2',bold:true,textRange:{exactText:'计入当月'}},d => {
        const cell = table(d).rows[1].cells[1], p = cell.paragraphs[0];
        return {tableRange:'B2',...keep(cell,'fill verticalAlignment'),...keep(p,paragraphFields),...keep(p.runs[0].format,fontFields),
            ...(Object.keys(cell.borders).length ? {cellBorders:Object.fromEntries(Object.entries(cell.borders).map(([k,v]) => [k,keep(v,'color width dash')]))} : {})};
    }],
    insert_slide_table_bands:['table',{tableRange:'2:2'}],
    delete_slide_table_bands:['table',{tableRange:'2:2'}],
    merge_slide_table_cells:['table',{tableRange:'A1:B1'}],
    split_slide_table_cell:['table',{tableRange:'A3'}],
    set_slide_table_size:['table',d => ({columnWidths:table(d).columnWidths.map(w => w * .94)}),
        d => ({columnWidths:table(d).columnWidths,height:shape(d,3,2).height})],
    delete_shape:['shape',{}],
    set_shape_style:['shape',{fill:'#B0C4D4',lineColor:'#123456',lineWidth:2},
        d => keep(shape(d).style,'fill lineColor lineWidth lineDash lineTransparency startArrow endArrow startArrowSize endArrowSize shadow')],
    set_slide_background:['page',{fill:'#F0F8F9'},d => ({fill:page(d).background.fill})],
    set_slide_section:['sections',d => ({...d.sections[0],sectionName:'November review',slideIds:[page(d,1).id]}),d => d.sections[0]],
    set_slide_animation:['animation',d => ({...page(d).animations[0],duration:1.5}),d => {
        const animation = page(d).animations[0], {id,name} = shape(d);
        assert.deepEqual(animation.readOnly.targets,[{shapeId:id,name}]);
        return animation;
    }],
    set_slide_hidden:['page',{hidden:true},d => ({hidden:page(d).hidden})],
    add_slide_comment:['page',{text:'The November forecast is approved.'}],
    reply_slide_comment:['comment',{text:'Confirmed against Finance records.'}],
    resolve_slide_comment:['comment',{resolved:true},d => ({resolved:page(d).comments[0].resolved})],
    delete_slide_comment:['comment',{}],
    set_slide_transition:['page',{effect:'fade',duration:1.25,advanceOnClick:false,advanceAfter:3},d => page(d).transition],
    set_slide_notes:['notes',{text:'Confirm the forecast with Finance.'},d => ({text:page(d).notes.text})],
    set_slide_layout:['layout',d => ({layoutId:d.layouts.find(l => l.name === 'Title Only').id}),d => ({layoutId:page(d,4).layout.id})],
    set_slide_size:['size',{preset:'custom',width:930,height:520},d => ({preset:'custom',...keep(d.size,'width height')})],
    set_theme_colors:['colors',{scheme:'Apex'},d => ({scheme:d.themeColors.names[0]})],
    set_theme_fonts:['fonts',{majorLatin:'Qinghe Display',majorEastAsia:'Qinghe CJK'},
        d => keep(d.themeFonts.themes[0],'majorLatin majorEastAsia minorLatin minorEastAsia')],
    set_master_text_style:['master',{style:'title',bold:true,size:32},d => ({style:'title',...keep(master(d).styles.title,'bold size color')})],
    set_master_background:['master',{fill:'#EAF1F6'},d => ({fill:master(d).background.fill})],
    insert_master_image:['master',(d,m) => ({x:790,y:450,width:110,height:110 * m.replacement.pixels[1] / m.replacement.pixels[0],dataUrl:m.replacement.dataUrl})],
    replace_master_image:['masterImage',(d,m) => ({dataUrl:m.replacement.dataUrl})],
    insert_master_text_box:['master',{...bounds,text:'Approved sales figures'}],
    move_master_object:['masterText',{x:680,y:18},d => keep(masterObject(d,'shape'),'x y')],
    delete_master_object:['masterText',{}],
};
const readbackVia = {
    insert_slide:'set_slide_hidden', delete_slide:'set_slide_hidden', move_slide:'set_slide_hidden', duplicate_slide:'set_slide_hidden',
    insert_text_box:'set_shape_text', insert_shape:'set_shape_text', group_shapes:'set_shape_text', ungroup_shapes:'set_shape_geometry',
    insert_slide_image:'set_shape_geometry', replace_slide_image:'set_shape_geometry', duplicate_shape:'set_shape_text', reorder_shape:'set_shape_text',
    set_slide_hyperlink:'set_shape_text_format', insert_slide_chart:'set_slide_chart', insert_slide_table:'set_slide_table_cell',
    insert_slide_table_bands:'set_slide_table_cell_format', delete_slide_table_bands:'set_slide_table_cell_format',
    merge_slide_table_cells:'set_slide_table_cell_format', split_slide_table_cell:'set_slide_table_cell_format', delete_shape:'set_shape_text',
    set_slide_section:'set_slide_section', set_slide_animation:'set_slide_animation', add_slide_comment:'resolve_slide_comment',
    reply_slide_comment:'resolve_slide_comment', delete_slide_comment:'resolve_slide_comment', insert_master_image:'set_master_text_style',
    replace_master_image:'move_master_object', insert_master_text_box:'move_master_object', delete_master_object:'move_master_object'
};
assert.deepEqual(Object.keys(cases).filter(name => !name.startsWith('set_shape_text_format_')).sort(), catalogNames.slice().sort());
Object.entries(readbackVia).forEach(([name, via]) => assert.ok(cases[via]?.[2], name + ' requires readbackVia ' + via));
assert.equal(Object.keys(readbackVia).length, 29);
const names = catalogNames.concat(['set_shape_text_format_inherited','set_shape_text_format_explicit']);
const keys = ['setup','a','b','c','d','writeback'];
const [casePattern = '', opPattern = ''] = process.argv.slice(3);
const caseFilter = new RegExp(casePattern), opFilter = new RegExp(opPattern);
const selected = names.filter(name => opFilter.test(name));
assert.ok(selected.length && keys.some(key => caseFilter.test(key)), 'No matching PPTX matrix rows');
const matrix = {};
await fs.mkdir(output,{recursive:true});
const compare = (before, after) => JSON.parse(python(
    'import json,sys; from office_round_ppt_semantics import pptx_restoration_differences; print(json.dumps(pptx_restoration_differences(sys.argv[1],sys.argv[2],limit=12)))', before, after));
const imageData = bytes => ({dataUrl:'data:image/png;base64,' + bytes.toString('base64'),
    hash:createHash('sha256').update(bytes).digest('hex'),pixels:[bytes.readUInt32BE(16),bytes.readUInt32BE(20)]});
// The server grants only one live snapshot conversion at a time.
let snapshotQueue = Promise.resolve();
function snapshot(run, ...args) {
    const conversion = snapshotQueue.then(() => run.snapshot(...args));
    snapshotQueue = conversion.catch(() => {});
    return conversion;
}
async function runCase(name) {
    const [family,edit,readback,operation] = cases[name];
    const [target,disturb,peerChange,remove,slice,seed] = families[family];
    const run = await live(output,'pptx',localAdapter);
    const row = matrix[name] = {evidence:run.evidence};
    const source = path.join(run.evidence,'source.pptx'), media = {};
    const op = (d, fields = typeof edit === 'function' ? edit(d,media) : edit) => make(operation || name,target(d),fields);
    let editor;
    async function command(action, fields, session = editor) {
        const imageKeys = Object.fromEntries(Object.values(media).map(m => [m.dataUrl,m]));
        for (const {source,url} of (await session.command({action:'image_sources'})).images) {
            if (imageKeys[source]) continue;
            const src = new URL(url,process.env.DOCSYS_BASE + '/');
            if (src.protocol === 'data:') imageKeys[source] = imageData(Buffer.from(src.href.split(',')[1],'base64'));
            else {
                const response = await session.page.request.get(src.href);
                assert.ok(response.ok(), 'Unable to read fixture media: ' + src.pathname);
                imageKeys[source] = imageData(await response.body());
            }
        }
        return session.command({action,imageKeys,...fields});
    }
    const exec = (ops,s) => command('exec',{ops},s);
    const read = (fields,s) => command('read',fields,s);
    const applied = result => assert.ok(result.complete, JSON.stringify(result.results));
    const conflict = (result,i = 0) => assert.equal(result.results[i]?.code,'CONFLICT',JSON.stringify(result.results));
    async function open(peer = false) {
        const session = await run.open(peer);
        // The document-ready event can precede the WebSocket auth reply.
        await session.editor.waitForFunction(() => window.editor.pl.Nfb() === window.AscCommon.y8b.K8a);
        return session;
    }
    async function record(key, fn) {
        if (!caseFilter.test(key)) return;
        try { row[key] = await fn() ?? 'pass'; }
        catch (error) {
            row[key] = error.message;
            await run.save('matrix-row.json',row);
            if (key !== 'b') await reset();
        }
        await run.save('matrix-row.json',row);
    }
    let before;
    let copyNumber = 0;
    async function reset() {
        await editor.page.close();
        await run.waitClosed();
        run.target.name = 'handoff-review-' + path.basename(run.evidence) + '-' + ++copyNumber + '.pptx';
        await run.upload(before);
        editor = await open();
    }
    try {
        python(fixture,source);
        const logo = path.join(run.evidence,'logo.png'), replacement = path.join(run.evidence,'replacement.png');
        python('from PIL import Image; import sys; Image.open(sys.argv[1]).transpose(Image.Transpose.FLIP_LEFT_RIGHT).save(sys.argv[2])',logo,replacement);
        media.logo = imageData(await fs.readFile(logo)); media.replacement = imageData(await fs.readFile(replacement));
        await run.upload(source); editor = await open();
        const d = await read();
        assert.equal(d.slides.length,4);
        const newPage = {op:'insert_slide', afterSlideId:page(d,3).id, expected:d.structureExpected,
            layoutId:d.layouts[0].id, title:'Regional sales outlook', body:'Demand and returns'};
        applied(await exec([newPage, note(d),
            make('merge_slide_table_cells',atTable(d),{tableRange:'A3:A4'}),
            make('group_shapes',atPage(d,2),{shapeIds:page(d,2).shapes.slice(1,3).map(s => s.id)}),
            make('insert_master_text_box',atMaster(d),{...bounds,text:'Internal draft'})]));
        if (family === 'comment') applied(await exec([addComment(await read())]));
        if (family === 'masterImage') applied(await exec([make('insert_master_image',atMaster(await read()),{
            x:730,y:450,width:90,height:90 * media.logo.pixels[1] / media.logo.pixels[0],dataUrl:media.logo.dataUrl})]));
        if (seed) applied(await exec([seed(await read())]));
        assert.equal((await read()).slides.length,5, 'Fixture did not open in the editor');
        before = await snapshot(run,'baseline',editor);
        await record('b',async () => assert.equal(target(await read({slide:slice})).expected,target(await read()).expected));
        if (readback) await record('writeback',async () => {
            const d = await read(), fields = readback(d), prior = await snapshot(run,'readback-before',editor);
            applied(await exec([op(d,fields)]));
            assert.deepEqual(readback(await read()),fields);
            assert.deepEqual(compare(prior,await snapshot(run,'readback-saved',editor)),[]);
        }); else if (caseFilter.test('writeback')) { row.writeback = 'not-applicable: read back via ' + readbackVia[name]; row.readbackVia = readbackVia[name]; }
        await record('a',async () => {
            const d = await read(), result = await exec([disturb(d),op(d)]);
            applied(result);
            await snapshot(run,'batch-a',editor);
            await reset();
        });
        for (const [key, interference] of [['c',peerChange],['d',remove]]) {
            if (!caseFilter.test(key)) continue;
            if (!interference) { row[key] = 'not-applicable: no native deletion'; continue; }
            await record(key,async () => {
                const stale = op(await read()), peer = await open(true);
                let result;
                try { result = await exec([interference(await read({},peer))],peer); applied(result); await snapshot(run,'peer-' + key,peer); }
                finally { await peer.page.close(); }
                await editor.editor.waitForFunction(() => window.editor.pl.Nfb() === window.AscCommon.y8b.K8a && !window.AscCommon.Gd.Wra());
                conflict(await exec([stale]));
                if (key === 'c' && remove) await reset();
            });
        }
    } catch (error) { row.setup = error.message; }
    finally { await run.save('matrix-row.json',row); await run.close(); }
}
let next = 0, reports = Promise.resolve();
async function lane() {
    while (next < selected.length) {
        await runCase(selected[next++]);
        reports = reports.then(() => fs.writeFile(path.join(output,'matrix.json'),JSON.stringify({catalog:names.length,matrix},null,2)));
        await reports;
    }
}
await Promise.all(Array.from({length:Math.min(3,selected.length)}, lane));
const outcome = value => value === 'pass' ? 'pass' : String(value).startsWith('not-applicable') ? 'na' : 'fail';
const summary = Object.fromEntries(keys.map(key => [key,
    selected.reduce((counts, name) => {
        const value = matrix[name][key];
        if (value !== undefined) counts[outcome(value)] = (counts[outcome(value)] || 0) + 1;
        return counts;
    }, {})]));
console.log(JSON.stringify({output,catalog:catalogNames.length,executed:selected.length,summary}));
process.exitCode = Number(Object.values(summary).some(counts => counts.fail));
