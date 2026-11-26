import fs from 'node:fs/promises';
import path from 'node:path';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { live, python } from './word-handoff-live.mjs';

const [output, mode = 'current'] = process.argv.slice(2);
assert.ok(output);
const previous = mode === 'baseline' ? execFileSync('git', ['show', '2bfd0e084:scripts/office/docsys-ai/plugin.js'], { encoding:'utf8' }) : undefined;
const run = await live(output, 'docx', previous);
const font = 'WenQuanYi Zen Hei';
const sentence = '服务器巡检已完成，备件库存等待复核。';
const selected = '服务器巡检已完成';
const op = { op:'set_text_format', paragraph:1, expectedText:sentence, start:0, end:selected.length, font, bold:true };
const fixture = path.join(run.evidence, 'source.docx');
python(`
from docx import Document
import sys
doc = Document()
doc.add_heading('青禾机房交接', 0)
doc.add_paragraph(sys.argv[2])
doc.add_paragraph('下一班由林凡负责。').runs[0].italic = True
doc.save(sys.argv[1])`, fixture, sentence);
async function checked(label, session, changed, partial = false) {
    const file = await run.snapshot(label, session);
    const facts = JSON.parse(python(`
from docx import Document
from docx.oxml.ns import qn
import sys,json
d = Document(sys.argv[1]); p = d.paragraphs[1]
print(json.dumps({'paragraphs':[p.text for p in d.paragraphs], 'italic':d.paragraphs[2].runs[0].italic,
    'runs': [[r.text, r.font.name, r.bold, r._r.xpath('./w:rPr/w:rFonts')[0].get(qn('w:eastAsia')) if r._r.xpath('./w:rPr/w:rFonts') else None] for r in p.runs if r.text]}))`, file));
    await run.save(label + '-checks.json', facts);
    assert.deepEqual(facts.paragraphs, ['青禾机房交接', sentence, '下一班由林凡负责。']);
    assert.equal(facts.italic, true);
    if (changed && !partial) assert.deepEqual(facts.runs, [[selected, font, true, font], [sentence.slice(selected.length), null, null, null]]);
    if (!changed) assert.deepEqual(facts.runs, [[sentence, null, null, null]]);
    if (partial) assert.ok(facts.runs.some(r => r[2] === true), 'The old failed receipt left bold in the saved file');
}
try {
    await run.upload(fixture);
    const author = await run.open();
    assert.ok((await author.read()).fonts.includes(font));
    const cold = await author.editor.evaluate(font => window.AscCommon.QJ.Snb([{ name:font }]), font);
    assert.equal(cold, true, 'Fixture must start with an unloaded font');
    if (previous) {
        const failure = await author.command({ action:'exec', ops:[op] });
        assert.equal(failure.results[0].code, 'FONT_NOT_AVAILABLE');
        await checked('legacy-failed', author, true, true);
    } else {
        const denied = await author.command({ action:'exec', ops:[{ ...op, font:undefined }, { ...op, font:'DocSys Missing Family' }] });
        assert.deepEqual(denied.results.map(r => [r.status,r.code]), [['skipped',undefined],['failed','FONT_NOT_AVAILABLE']]);
        await checked('missing-font', author, false);
        const peer = await run.open(true);
        const applied = await author.command({ action:'exec', ops:[op] });
        assert.equal(applied.complete, true, JSON.stringify(applied.results));
        await checked('cold-font', author, true);
        const readsFont = state => state.elements[1].runs.some(r => r.text === selected && r.format.font === font && r.format.bold);
        for (let attempt = 0; attempt < 15 && !readsFont(await peer.read()); attempt++) await peer.page.waitForTimeout(200);
        assert.ok(readsFont(await peer.read()), 'Peer must see the new format');
        await peer.page.close(); await author.page.close(); await run.waitClosed();
        const reopened = await run.open();
        assert.ok(readsFont(await reopened.read()));
        await checked('reopened', reopened, true);
        await reopened.page.screenshot({ path:path.join(run.evidence, 'reopened.png') });
    }
    await run.save('result.json', { passed:true, mode });
} catch (error) {
    await run.save('result.json', { passed:false, mode, error:error.message });
    throw error;
} finally { await run.close(); }
