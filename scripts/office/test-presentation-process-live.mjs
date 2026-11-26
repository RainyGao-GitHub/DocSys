import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { live, python } from './word-handoff-live.mjs';

const output = process.argv[2];
assert.ok(output, 'Usage: node scripts/office/test-presentation-process-live.mjs OUTPUT');
await fs.mkdir(output, { recursive:true });
const run = await live(output, 'pptx');
const source = path.join(run.evidence, 'source.pptx');
const checks = fileURLToPath(new URL('../acceptance/', import.meta.url));
const pageIndex = 1;
let editor;
async function edit(ops, session = editor) {
    const result = await session.command({ action:'exec', ops });
    assert.equal(result.complete, true, JSON.stringify(result.results ?? result));
    return result;
}
async function reopen() {
    await editor.page.close();
    await run.waitClosed();
    editor = await run.open();
}
async function verify(label) {
    const result = JSON.parse(python(
        'import json,sys; sys.path.insert(0,sys.argv[1]); from office_round_checks import verify; print(json.dumps(verify("pptx-kickoff-process-diagram",sys.argv[2],sys.argv[3], False)))',
        checks, source, await run.snapshot(label, editor)));
    await run.save(label + '-checks.json', result);
    assert.equal(result.passed, true, JSON.stringify(result));
}
const shapeEdit = (op, shape, values = {}) => ({ op, slide:pageIndex, shapeId:shape.id, expected:shape.expected, ...values });
const bounds = ({ x, y, width, height }) => [x,y,width,height].map(value => Math.round(value * 12700));
try {
    python('import sys; sys.path.insert(0,sys.argv[1]); from office_round_fixtures import kickoff_process; kickoff_process(sys.argv[2])', checks, source);
    await run.upload(source);
    editor = await run.open();
    const original = (await editor.read()).slides[pageIndex];
    const scoped = (await editor.command({ action:'read', slide:pageIndex })).slides[0];
    assert.equal(original.expected, scoped.expected);
    const [, a, b, c, back] = original.shapes;
    const insert = (slide, shapeType, dimensions) => ({ op:'insert_shape', slideId:slide.id, expected:slide.expected, shapeType, ...dimensions });
    const link = (left, right, endArrow) => insert(original, 'line', { startX:left.x+left.width, startY:left.y+left.height/2,
        endX:right.x, endY:right.y+right.height/2, endArrow, lineWidth:3 });
    const first = await edit([link(a,b,'triangle'), link(b,c,'arrow'),
        insert(original, 'star5', { x:807, y:229, width:42, height:42, fill:'#D89820' }),
        shapeEdit('set_shape_rotation', back, { flipH:true })]);
    const slide = first.document.slides[pageIndex];
    const ids = [a.id,b.id,c.id,...first.results.slice(0,2).map(receipt => receipt.shapeId)];
    const groupOp = { op:'group_shapes', slideId:slide.id, shapeIds:ids, expected:slide.expected };
    const conflict = await editor.command({ action:'exec', ops:[{ ...groupOp, expected:original.expected }] });
    assert.equal(conflict.results[0].code, 'CONFLICT');
    assert.match(conflict.results[0].message, /目标页的 expected/);
    const grouped = await edit([groupOp]);
    const receipt = grouped.results[0];
    const members = grouped.document.slides[pageIndex].shapes.filter(shape => shape.groupId === receipt.groupId);
    assert.deepEqual(new Set(receipt.memberIds), new Set(ids));
    assert.deepEqual(members.map(shape => shape.id), receipt.memberIds);
    assert.equal(members[3].endArrow, 'triangle');
    assert.equal(Math.round(members[3].start.x), 268);
    await verify('edited');
    await reopen();
    await verify('reopened');
    const peer = await run.open(true);
    const peerMember = (await peer.read()).slides[pageIndex].shapes.find(shape => shape.text === c.text);
    const memberEdit = await edit([shapeEdit('set_shape_text', peerMember, { text:'上线验收完成' })], peer);
    assert.equal(memberEdit.document.slides[pageIndex].shapes.find(shape => shape.id === peerMember.id).text, '上线验收完成');
    await run.snapshot('peer-edited', peer);
    for (let attempt = 0; attempt < 20; attempt++) {
        if ((await editor.read()).slides[pageIndex].shapes.some(shape => shape.text === '上线验收完成')) break;
        await editor.page.waitForTimeout(150);
    }
    assert.ok((await editor.read()).slides[pageIndex].shapes.some(shape => shape.text === '上线验收完成'));
    await peer.page.close();
    await reopen();
    const refreshed = (await editor.read()).slides[pageIndex];
    const refreshedGroup = refreshed.shapes.find(shape => shape.type === 'group');
    const ungroup = await edit([shapeEdit('ungroup_shapes', refreshedGroup)]);
    assert.deepEqual(ungroup.results[0].memberIds, refreshedGroup.memberIds);
    const ungrouped = ungroup.document.slides[pageIndex];
    assert.ok(ungrouped.shapes.every(shape => !shape.groupId && shape.type !== 'group'));
    for (const shape of [a,b,c]) assert.deepEqual(bounds(ungrouped.shapes.find(item => item.text === (shape === c ? '上线验收完成' : shape.text))), bounds(shape));
    async function verifyUngrouped(label) {
        const saved = JSON.parse(python('import json,sys; from pptx import Presentation; s=Presentation(sys.argv[1]).slides[1]; print(json.dumps([len(s._element.xpath(".//p:grpSp")), [[a.text,a.left,a.top,a.width,a.height] for a in s.shapes if a.has_text_frame]]))',
            await run.snapshot(label, editor)));
        assert.equal(saved[0], 0);
        for (const shape of [a,b,c]) assert.deepEqual(saved[1].find(item => item[0] === (shape === c ? '上线验收完成' : shape.text))?.slice(1), bounds(shape));
    }
    await verifyUngrouped('ungrouped');
    await reopen();
    await verifyUngrouped('ungrouped-reopened');
    await editor.page.close(); await run.waitClosed();
    run.target.name = 'adjacent-' + path.basename(run.evidence) + '.pptx';
    await run.upload(source); editor = await run.open();
    const current = (await editor.read()).slides[pageIndex];
    const otherPresets = ['roundRect','triangle','chevron','rightArrow','wedgeRectCallout'];
    const adjacent = await edit([...otherPresets.map((type, i) => insert(current, type,
        { x:100+90*i, y:100, width:38, height:38, fill:'#D89820' })),
        insert(current, 'line', { startX:650, startY:155, endX:650, endY:115, startArrow:'diamond' }),
        insert(current, 'line', { startX:730, startY:155, endX:685, endY:109 }),
        shapeEdit('set_shape_rotation', current.shapes.find(shape => shape.text === '返回'), { flipV:true })]);
    await run.snapshot('adjacent', editor);
    await reopen();
    const reopened = (await editor.read()).slides[pageIndex];
    const file = await run.snapshot('adjacent-reopened', editor);
    const saved = JSON.parse(python('import json,sys; from pptx import Presentation; s=Presentation(sys.argv[1]).slides[1]._element; print(json.dumps([s.xpath(".//a:prstGeom/@prst"),s.xpath(".//p:cxnSp//a:headEnd/@type"),s.xpath(".//a:xfrm/@flipV")]))', file));
    assert.ok(otherPresets.every(type => saved[0].includes(type)));
    assert.deepEqual(saved[1], ['diamond']);
    assert.ok(saved[2].includes('1'));
    const lines = reopened.shapes.filter(shape => shape.shapeType === 'straightConnector1');
    assert.deepEqual(lines.map(({start,end,startArrow,endArrow}) => [Math.round(start.x),Math.round(start.y),Math.round(end.x),Math.round(end.y),startArrow,endArrow]),
        [[650,155,650,115,'diamond','none'],[730,155,685,109,'none','none']]);
    await run.save('result.json', { passed:true });
} catch (error) {
    if (editor && !editor.page.isClosed()) await editor.page.screenshot({ path:path.join(run.evidence, 'failed.png') }).catch(() => {});
    await run.save('result.json', { passed:false, error:error.message });
    throw error;
} finally { await run.close(); }
