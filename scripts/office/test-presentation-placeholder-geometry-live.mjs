import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import path from 'node:path';
import { live, python } from './word-handoff-live.mjs';

const output = process.argv[2];
assert.ok(output, 'Usage: node scripts/office/test-presentation-placeholder-geometry-live.mjs OUTPUT');
await fs.mkdir(output, { recursive: true });
const run = await live(output, 'pptx');
const fixture = path.join(run.evidence, 'source.pptx');
const facts = file => JSON.parse(python(String.raw`
from pptx import Presentation
import json, sys
p = Presentation(sys.argv[1])
print(json.dumps([[(s.text, s.left, s.top, s.width, s.height,
                    s._element.spPr.xfrm is not None) for s in slide.shapes] for slide in p.slides]))
`, file));

let editor;
try {
    python(String.raw`
from pptx import Presentation
import sys
p = Presentation()
for region in ('North', 'South'):
    slide = p.slides.add_slide(p.slide_layouts[1])
    slide.shapes.title.text = region + ' quarterly sales'
    slide.placeholders[1].text = region + ' forecast renewed for the quarter.'
p.save(sys.argv[1])
`, fixture);
    const original = facts(fixture);
    assert.ok(original.flat().every(shape => !shape[5]));
    await run.upload(fixture);
    editor = await run.open();
    const before = (await editor.read()).slides;
    const ops = before.map((slide, i) => ({ op:'set_shape_geometry', slide:i, shapeId:slide.shapes[0].id,
        expected:slide.shapes[0].expected, x:42, width:490 }));
    assert.ok(before.every(slide => Number.isFinite(slide.shapes[0].x) && Number.isFinite(slide.shapes[0].width)));
    const result = await editor.command({ action:'exec', ops });
    assert.equal(result.complete, true, JSON.stringify(result.results));
    const expected = structuredClone(original);
    expected.forEach(([shape]) => { shape[1] = 42 * 12700; shape[3] = 490 * 12700; shape[5] = true; });
    assert.deepEqual(facts(await run.snapshot('edited', editor)), expected);
    await editor.page.close(); await run.waitClosed();
    editor = await run.open();
    assert.deepEqual(facts(await run.snapshot('reopened', editor)), expected);
    await run.save('result.json', { passed:true });
} catch (error) {
    if (editor && !editor.page.isClosed()) await editor.page.screenshot({ path:path.join(run.evidence, 'failed.png') }).catch(() => {});
    await run.save('result.json', { passed:false, error:error.message });
    throw error;
} finally { await run.close(); }
