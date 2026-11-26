import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import path from 'node:path';
import { live, python } from './word-handoff-live.mjs';

const output = process.argv[2];
assert.ok(output, 'Usage: node scripts/office/test-presentation-transition-live.mjs OUTPUT');
await fs.mkdir(output, { recursive: true });
const run = await live(output, 'pptx');
const fixture = path.join(run.evidence, 'source.pptx');
// Transitions are read from the saved XML, independent of the editor's own readback.
const facts = file => JSON.parse(python(String.raw`
from pptx import Presentation
from lxml import etree
import json, sys
P = '{http://schemas.openxmlformats.org/presentationml/2006/main}'
def transition(slide):
    found = slide._element.findall('.//' + P + 'transition')
    if not found: return None
    # The first element is the primary choice; later ones are the mc:Fallback for old readers.
    node = found[0]
    effect = [etree.QName(child).localname + ':' + ','.join(sorted(k + '=' + v for k, v in child.attrib.items())) for child in node]
    return {k.split('}')[-1]: v for k, v in node.attrib.items() if k.split('}')[-1] in ('dur', 'advClick', 'advTm')} | {'effect': effect}
p = Presentation(sys.argv[1])
print(json.dumps([{'texts': [s.text_frame.text for s in slide.shapes if s.has_text_frame],
                   'transition': transition(slide)} for slide in p.slides]))
`, file));

let editor;
try {
    python(String.raw`
from pptx import Presentation
from lxml import etree
import sys
p = Presentation()
for title, body in [('Quarterly review', 'Revenue grew 12 percent.'), ('Regional results', 'North led with 46 orders.'), ('Next steps', 'Hire two analysts.')]:
    slide = p.slides.add_slide(p.slide_layouts[1])
    slide.shapes.title.text = title
    slide.placeholders[1].text = body
existing = etree.fromstring('<p:transition xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" spd="med"><p:wipe dir="d"/></p:transition>')
p.slides[1]._element.append(existing)
p.save(sys.argv[1])
`, fixture);
    const original = facts(fixture);
    assert.equal(original[0].transition, null);
    assert.deepEqual(original[1].transition.effect, ['wipe:dir=d']);
    await run.upload(fixture);
    editor = await run.open();
    const before = (await editor.read()).slides;
    assert.deepEqual(before.map(slide => slide.transition.effect), ['none', 'wipe', 'none']);
    assert.equal(before[1].transition.variant, 'from-top');
    const body = before[0].shapes[1];
    const result = await editor.command({ action:'exec', ops:[
        { op:'set_slide_transition', slideId:before[0].id, expected:before[0].expected, effect:'push', variant:'from-bottom', duration:1.2 },
        { op:'set_slide_transition', slideId:before[1].id, expected:before[1].expected, duration:0.8 },
        { op:'set_slide_transition', slideId:before[2].id, expected:before[2].expected, effect:'fade', advanceOnClick:false, advanceAfter:3 },
        { op:'set_shape_text', slide:0, shapeId:body.id, expected:body.expected, text:'Revenue grew 14 percent.' },
    ] });
    assert.equal(result.complete, true, JSON.stringify(result.results));
    assert.deepEqual(result.document.slides.map(slide => slide.transition), [
        { effect:'push', variant:'from-bottom', duration:1.2, advanceOnClick:true, advanceAfter:null },
        { effect:'wipe', variant:'from-top', duration:0.8, advanceOnClick:true, advanceAfter:null },
        { effect:'fade', variant:'smooth', duration:2, advanceOnClick:false, advanceAfter:3 },
    ]);
    const expected = structuredClone(original);
    expected[0].texts[1] = 'Revenue grew 14 percent.';
    expected[0].transition = { dur:'1200', advClick:'1', effect:['push:dir=u'] };
    expected[1].transition = { dur:'800', advClick:'1', effect:['wipe:dir=d'] };
    expected[2].transition = { dur:'2000', advClick:'0', advTm:'3000', effect:['fade:thruBlk=0'] };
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
