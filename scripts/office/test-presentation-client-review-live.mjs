import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { live, python } from './word-handoff-live.mjs';

const output = process.argv[2];
assert.ok(output, 'Usage: node scripts/office/test-presentation-client-review-live.mjs OUTPUT');
await fs.mkdir(output, { recursive: true });
const run = await live(output, 'pptx');
const source = path.join(run.evidence, 'source.pptx');
const checksDirectory = fileURLToPath(new URL('../acceptance/', import.meta.url));
function verify(file) {
    const result = JSON.parse(python(String.raw`
import json, sys
sys.path.insert(0, sys.argv[1])
from office_round_checks import verify
print(json.dumps(verify('pptx-client-review-notes', sys.argv[2], sys.argv[3], False)))
`, checksDirectory, source, file));
    assert.equal(result.passed, true, JSON.stringify(result));
    return result;
}
function deckProperties(file) {
    return JSON.parse(python(String.raw`
from pptx import Presentation
from lxml import etree
from zipfile import ZipFile
import json, sys
deck = Presentation(sys.argv[1])
with ZipFile(sys.argv[1]) as archive:
    theme = etree.fromstring(archive.read('ppt/theme/theme1.xml'))
    colors = theme.xpath('//*[local-name()="clrScheme"]')[0]
    print(json.dumps(dict(size=[deck.slide_width, deck.slide_height],
                          notes=deck.slides[1].notes_slide.notes_text_frame.text,
                          scheme=colors.get('name'), palette=[dict(entry[0].attrib) for entry in colors])))
`, file));
}
let editor;
const notes = (slide, text) => ({ op:'set_slide_notes', slideId:slide.id, expected:slide.notes.expected, text });
const layout = (deck, name) => deck.layouts.find(item => item.name === name);
const resize = (deck, preset, dimensions = {}) => ({ op:'set_slide_size', expected:deck.size.expected, preset, ...dimensions });
async function edit(ops) {
    const result = await editor.command({ action:'exec', ops });
    assert.equal(result.complete, true, JSON.stringify(result.results ?? result));
    return result;
}
async function reopen() {
    await editor.page.close();
    await run.waitClosed();
    editor = await run.open();
}
try {
    python(String.raw`
import sys
sys.path.insert(0, sys.argv[1])
from office_round_fixtures import client_review
client_review(sys.argv[2])
`, checksDirectory, source);
    const originalProperties = deckProperties(source);
    await run.upload(source);
    editor = await run.open();
    const before = await editor.read();
    assert.deepEqual([before.size.width, before.size.height], [720,540]);
    const page = await editor.command({ action:'read', slide:1 });
    assert.equal(page.slides[0].notes.expected, before.slides[1].notes.expected);
    assert.equal(page.slides[0].layout.expected, before.slides[1].layout.expected);
    assert.ok(page.slides[0].notes.text.includes('约 12%'));
    const twoContent = layout(before, 'Two Content'), titleOnly = layout(before, 'Title Only');
    assert.deepEqual(twoContent.placeholders.filter(slot => slot.kind === 'content').map(slot => slot.index), [1,2]);
    const resized = await edit([resize(before, '16:9')]);
    const first = await edit([
        { op:'insert_slide', afterSlideId:before.slides[0].id, expected:before.structureExpected, layoutId:twoContent.id,
            title:'议程', bodyColumns:['季度业绩\n交付风险\n下季度计划', '林悦\n周宁\n陈晨'] },
        notes(before.slides[0], '感谢青禾零售团队抽时间参加季度回顾。'),
        notes(before.slides[1], before.slides[1].notes.text.replace('约 12%', '约 15%')),
        notes(before.slides[2], '请与客户确认网络改造的时间窗口。'),
        { op:'set_slide_layout', slideId:before.slides[3].id, expected:before.slides[3].layout.expected, layoutId:titleOnly.id },
        notes(before.slides[3], '最后请大家确认下一步的安排。'),
    ]);
    const agenda = first.document.slides[1];
    for (const [op, field] of [
        [notes(before.slides[1], '错误的旧版本。'), 'notes.expected'],
        [{ op:'set_slide_layout', slideId:before.slides[3].id, expected:before.slides[3].layout.expected, layoutId:twoContent.id }, 'layout.expected'],
    ]) {
        const conflict = await editor.command({ action:'exec', ops:[op] });
        assert.equal(conflict.results[0].code, 'CONFLICT');
        assert.ok(conflict.results[0].message.includes(field));
    }
    const second = await edit([notes(agenda, '逐项介绍今天的议程和负责人。\n最后留出时间讨论。')]);
    await run.save('edited-checks.json', verify(await run.snapshot('edited', editor)));
    await editor.editor.evaluate(() => window.editor.goToPage(1));
    await editor.page.screenshot({ path:path.join(run.evidence, 'agenda.png') });
    await reopen();
    await run.save('reopened-checks.json', verify(await run.snapshot('reopened', editor)));
    await editor.page.close(); await run.waitClosed();
    run.target.name = 'adjacent-' + path.basename(run.evidence) + '.pptx';
    await run.upload(source); editor = await run.open();
    const fresh = await editor.read();
    const adjacent = await edit([
        notes(fresh.slides[1], ''), resize(fresh, 'custom', { width: 800, height: 480 }),
        { op:'set_theme_colors', scheme:'Apex', expected:fresh.themeColors.expected },
    ]);
    const custom = deckProperties(await run.snapshot('custom', editor));
    assert.deepEqual(custom.size, [10160000, 6096000]);
    assert.equal(custom.notes, '');
    assert.equal(custom.scheme, 'Apex');
    assert.notDeepEqual(custom.palette, originalProperties.palette);
    await reopen();
    assert.deepEqual(deckProperties(await run.snapshot('custom-reopened', editor)), custom);
    await run.save('result.json', { passed:true });
} catch (error) {
    if (editor && !editor.page.isClosed()) await editor.page.screenshot({ path:path.join(run.evidence, 'failed.png') }).catch(() => {});
    await run.save('result.json', { passed:false, error:error.message });
    throw error;
} finally { await run.close(); }
