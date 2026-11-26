import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import path from 'node:path';
import { live, python } from './word-handoff-live.mjs';

const output = process.argv[2];
assert.ok(output, 'Usage: node scripts/office/test-presentation-training-live.mjs OUTPUT');
await fs.mkdir(output, { recursive:true });
const run = await live(output, 'pptx');
const fixture = path.join(run.evidence, 'source.pptx');
const acceptance = new URL('../acceptance/', import.meta.url).pathname;
const scenario = 'pptx-training-deck-sections-animations';
const commentText = '请确认组织架构图是否为最新版本';
python('import sys; sys.path.insert(0, sys.argv.pop(1)); from office_round_fixtures import training_deck; training_deck(sys.argv[1])', acceptance, fixture);
function check(file) {
    const result = JSON.parse(python('import json, sys; sys.path.insert(0,sys.argv.pop(1)); from office_round_checks import verify; print(json.dumps(verify(sys.argv[1], sys.argv[2], sys.argv[3], False)))', acceptance, scenario, fixture, file));
    assert.equal(result.passed, true, JSON.stringify(result));
}
let editor, peer;
try {
    await run.upload(fixture);
    editor = await run.open();
    const initial = await editor.read(), [, agenda, , review, backup] = initial.slides;
    const section = (action, fields, document = initial) => ({ op:'set_slide_section', sectionAction:action, expected:document.sectionsExpected, ...fields });
    const animation = (action, fields, slide = agenda) => ({ op:'set_slide_animation', slideId:slide.id, animationAction:action, expected:slide.animationsExpected, ...fields });
    const hidden = (slide, value) => ({ op:'set_slide_hidden', slideId:slide.id, expected:slide.expected, hidden:value });
    const comment = (action, slide, thread, fields = {}) => ({ op:action + '_slide_comment', slideId:slide.id,
        expected:thread?.expected ?? slide.expected, ...(thread ? { commentId:thread.id, commentText:thread.text } : {}), ...fields });
    async function edit(ops) {
        const result = await editor.command({ action:'exec', ops });
        assert.equal(result.complete, true, JSON.stringify(result.results || result));
        return result;
    }
    const first = await edit([
        section('add', { sectionName:'开场', slideIds:initial.slides.slice(0,2).map(s => s.id) }),
        section('add', { sectionName:'正文', slideIds:initial.slides.slice(2,5).map(s => s.id) }),
        section('add', { sectionName:'结尾', slideIds:[initial.slides[5].id] }),
        hidden(backup, true), ...agenda.shapes.slice(2,5).map(shape => animation('add', { shapeId:shape.id, animationEffect:'fade' })),
        comment('add', review, null, { text:commentText, shapeId:review.shapes[3].id }),
    ]);
    check(await run.snapshot('saved', editor));
    peer = await run.open(true);
    const peerRead = await peer.read();
    assert.deepEqual(peerRead.sections.map(item => item.sectionName), ['开场','正文','结尾']);
    assert.equal(peerRead.slides[1].animations.length, 3);
    assert.equal(peerRead.slides[3].comments[0].text, commentText);
    assert.equal(peerRead.slides[4].hidden, true);
    await peer.page.close(); await editor.page.close(); await run.waitClosed();
    editor = await run.open();
    const reopened = await editor.read();
    check(await run.snapshot('reopened', editor));
    const [, a, , r, b, last] = reopened.slides;
    const updates = await edit([
        section('rename', { sectionId:reopened.sections[0].sectionId, sectionName:'欢迎' }, reopened),
        section('move', { sectionId:reopened.sections[2].sectionId, slideIds:[b.id] }, reopened),
        hidden(b, false), animation('change', { animationIndex:0, animationEffect:'fly-in', direction:'from-right', trigger:'after-previous', duration:1, delay:0.25 }, a),
        animation('move', { animationIndex:2, toIndex:1 }, a),
        comment('reply', r, r.comments[0], { text:'组织图已经复核。' }),
        comment('add', last, null, { text:'保留五分钟答疑。', shapeId:last.shapes[0].id }),
    ]);
    const state = updates.document, page = state.slides[3], other = state.slides[5];
    const lastUpdate = await edit([
        section('remove', { sectionId:state.sections[2].sectionId }, state),
        animation('remove', { animationIndex:1 }, state.slides[1]),
        comment('resolve', page, page.comments[0], { resolved:true }),
        comment('delete', other, other.comments[0]),
    ]);
    assert.equal(lastUpdate.document.slides[3].comments[0].resolved, true);
    assert.equal(lastUpdate.document.slides[5].comments.length, 0);
    assert.equal(lastUpdate.document.slides[1].animations.length, 2);
    await run.snapshot('updated', editor);
    await editor.page.close(); await run.waitClosed(); editor = await run.open();
    const updateReopened = await editor.read();
    assert.equal(updateReopened.slides[3].comments[0].replies[0].text, '组织图已经复核。');
    assert.equal(updateReopened.slides[3].comments[0].resolved, true);
    assert.equal(updateReopened.slides[1].animations[0].animationEffect, 'fly-in');
    assert.equal(updateReopened.slides[1].animations[0].trigger, 'after-previous');
    assert.equal(updateReopened.slides[1].animations[0].duration, 1);
    assert.equal(updateReopened.slides[1].animations[0].delay, 0.25);
    assert.equal(updateReopened.slides[4].hidden, false);
    assert.deepEqual(updateReopened.sections.map(item => item.sectionName), ['欢迎','正文']);
    await run.save('result.json', { passed:true });
} catch (error) {
    if (editor && !editor.page.isClosed()) await editor.page.screenshot({ path:path.join(run.evidence, 'failed.png') }).catch(() => {});
    await run.save('result.json', { passed:false, error:error.message });
    throw error;
} finally { await run.close(); }
