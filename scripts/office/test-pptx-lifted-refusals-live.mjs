import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { live, python } from './word-handoff-live.mjs';

const output = process.argv[2];
assert.ok(output && process.env.DOCSYS_BASE, 'Set DOCSYS_BASE and supply an evidence directory');
await fs.mkdir(output, { recursive:true });
process.env.PYTHONPATH = fileURLToPath(new URL('../acceptance/', import.meta.url));
const [plugin, adapter] = await Promise.all(['plugin.js','presentation.js'].map(name =>
    fs.readFile(new URL('../../WebRoot/web/static/sdkjs-plugins/docsys-ai/' + name, import.meta.url), 'utf8')));
const run = await live(output, 'pptx', plugin + '\nwindow.addEventListener("DOMContentLoaded", function () {\n' + adapter + '\n});');
const source = path.join(run.evidence, 'source.pptx');
const replacement = path.join(run.evidence, 'replacement.png');
const story = '请更新十一月销售复盘稿：在数据口径页保留旧标志作对照，替换原位置的标志，并复制一份历史数据口径标签。把说明卡片拆开方便分别移动，去掉旧图片底纹。保留已有动画、链接、备注和销售数据。';
const fixture = String.raw`
from copy import deepcopy
from io import BytesIO
from pathlib import Path
import sys
from PIL import Image
from pptx import Presentation
from pptx.enum.shapes import MSO_SHAPE
from pptx.oxml.xmlchemy import OxmlElement
from pptx.oxml.ns import qn
from pptx.util import Pt
from office_round_fixtures import sales_review

file, replacement = sys.argv[1:]
sales_review(Path(file))
deck = Presentation(file)
deck._element.sldSz.set('type', 'screen16x9')
cover, _, details, appendix = deck.slides
cover.shapes[2].text_frame.paragraphs[0].runs[0].hyperlink.address = 'https://example.com/retail'
details.notes_slide.notes_text_frame.text = '会前请复核退货数据，并保留历史标志用作说明。'
logo = details.shapes[3]
logo.crop_left = 0.1
logo.click_action.hyperlink.address = 'https://example.com/retail/brand'
Image.open(BytesIO(logo.image.blob)).transpose(Image.Transpose.FLIP_LEFT_RIGHT).save(replacement)
fill = deepcopy(logo._element.blipFill)
fill.tag = qn('a:blipFill')
fill.attrib.clear()
fill.remove(fill.find(qn('a:srcRect')))
background = details._element.cSld.get_or_add_bgPr()
background.replace(background.find(qn('a:noFill')), deepcopy(fill))
badge = details.shapes.add_shape(MSO_SHAPE.RECTANGLE, Pt(650), Pt(330), Pt(100), Pt(36))
badge.text = '旧底纹示例'
badge._element.spPr.insert_element_before(deepcopy(fill), 'a:ln')
# Run-level picture paint is collected by kJ, but was not representable by the old drawing snapshot.
painted = details.shapes.add_textbox(Pt(55), Pt(310), Pt(210), Pt(38))
run = painted.text_frame.paragraphs[0].add_run()
run.text = '历史数据口径'
run.font.size = Pt(23)
run._r.get_or_add_rPr().append(deepcopy(fill))

group = appendix.shapes.add_group_shape()
for i, label in enumerate(('计入已确认订单', '剔除已退货订单')):
    member = group.shapes.add_shape(MSO_SHAPE.ROUNDED_RECTANGLE, Pt(65 + 220*i), Pt(430), Pt(196), Pt(48))
    member.text = label
    member._element.spPr.insert_element_before(OxmlElement('a:grpFill'), 'a:ln')
group_paint = OxmlElement('a:solidFill')
color = OxmlElement('a:srgbClr')
color.set('val', 'D6E8F2')
group_paint.append(color)
group._element.grpSpPr.append(group_paint)
deck.save(file)
`;
const inspect = String.raw`
from copy import deepcopy
from hashlib import sha256
from pathlib import Path
import sys
import xml.etree.ElementTree as ET
from zipfile import ZipFile
from lxml import etree
from pptx import Presentation
from pptx.enum.shapes import MSO_SHAPE_TYPE
from pptx.oxml.ns import qn
from pptx.util import Pt
from office_journey_checks import NS, ppt_semantic, relationships, semantic_differences, xml
from office_round_ppt_semantics import embedded_workbook_state, normalize

before, after, replacement = sys.argv[1:]
old, new = Presentation(before), Presentation(after)
assert len(old.slides) == len(new.slides) == 4
sha = lambda bytes_: sha256(bytes_).hexdigest()

def same(a, b):
    differences = semantic_differences(a, b)
    assert not differences, differences

def geometry(shape):
    return shape.left, shape.top, shape.width, shape.height

def check_bounds(a, b):
    assert all(abs(i-j) <= 1 for i, j in zip(a, b)), (a, b)

def fill_hash(part, node):
    blip = node.xpath('.//a:blip/@r:embed')[0]
    return sha(part.related_part(blip).blob)

with ZipFile(before) as left, ZipFile(after) as right:
    def semantic(package, part, element):
        path = str(part.partname).lstrip('/')
        root = ET.fromstring(etree.tostring(element))
        normalize(root, placeholder_animations=True, explicit_header_footer=True)
        return ppt_semantic(root, package, relationships(package, path))

    for i in (0, 1):
        a, b = old.slides[i], new.slides[i]
        same(semantic(left, a.part, a._element), semantic(right, b.part, b._element))
    a, b = old.slides[1].shapes[1].chart, new.slides[1].shapes[1].chart
    assert [(s.name, s.values) for s in a.series] == [(s.name, s.values) for s in b.series]
    assert [c.label for c in a.plots[0].categories] == [c.label for c in b.plots[0].categories]
    assert embedded_workbook_state(a.part.chart_workbook.xlsx_part.blob) == embedded_workbook_state(b.part.chart_workbook.xlsx_part.blob)

    a, b = old.slides[2], new.slides[2]
    assert len(a.shapes) == 6 and len(b.shapes) == 8
    for i in (0, 1, 2):
        same(semantic(left, a.part, a.shapes[i]._element), semantic(right, b.part, b.shapes[i]._element))
    old_logo, new_logo, copy_logo = a.shapes[3], b.shapes[3], b.shapes[6]
    assert new_logo.image.blob == Path(replacement).read_bytes()
    assert copy_logo.image.blob == old_logo.image.blob
    for photo, x, y in [(new_logo, old_logo.left, old_logo.top), (copy_logo, Pt(540), Pt(412))]:
        check_bounds(geometry(photo), (x, y, old_logo.width, old_logo.height))
        assert abs(photo.crop_left - 0.1) < 0.0001
        assert photo.click_action.hyperlink.address == old_logo.click_action.hyperlink.address == 'https://example.com/retail/brand'
    assert a.background.fill.type != b.background.fill.type
    assert str(b.background.fill.fore_color.rgb) == 'F2F6F8'
    assert fill_hash(a.part, a.shapes[4]._element) == sha(old_logo.image.blob)
    assert str(b.shapes[4].fill.fore_color.rgb) == 'D6E8F2'
    assert b.shapes[4].text == a.shapes[4].text
    old_label, new_label, copy_label = a.shapes[5], b.shapes[5], b.shapes[7]
    same(semantic(left, a.part, old_label._element), semantic(right, b.part, new_label._element))
    projected = deepcopy(copy_label._element)
    projected.spPr.xfrm.off.set('x', str(old_label.left))
    projected.spPr.xfrm.off.set('y', str(old_label.top))
    same(semantic(left, a.part, old_label._element), semantic(right, b.part, projected))
    assert fill_hash(b.part, projected) == sha(old_logo.image.blob)
    check_bounds(geometry(copy_label), (Pt(285), Pt(310), old_label.width, old_label.height))
    old_notes, new_notes = a.notes_slide, b.notes_slide
    same(semantic(left, old_notes.part, old_notes._element), semantic(right, new_notes.part, new_notes._element))
    assert new_notes.notes_text_frame.text == '会前请复核退货数据，并保留历史标志用作说明。'
    owner = str(b.part.partname).lstrip('/')
    original_timing = xml(left, str(a.part.partname).lstrip('/')).find('p:timing', NS)
    timing = xml(right, owner).find('p:timing', NS)
    same(ppt_semantic(original_timing), ppt_semantic(timing))
    assert {int(t.get('spid')) for t in timing.findall('.//p:spTgt', NS)} == {new_logo.shape_id}
    assert timing.findall('.//p:animEffect', NS)[0].get('filter') == 'fade'

    a, b = old.slides[3], new.slides[3]
    assert len(a.shapes) == 4 and len(b.shapes) == 5
    for i in (0, 1, 2):
        same(semantic(left, a.part, a.shapes[i]._element), semantic(right, b.part, b.shapes[i]._element))
    group = a.shapes[3]
    for i, member in enumerate(group.shapes):
        item = b.shapes[3+i]
        assert item.shape_type == MSO_SHAPE_TYPE.AUTO_SHAPE
        check_bounds(geometry(item), (Pt(65 + 220*i), Pt(430), Pt(196), Pt(48)))
        assert member._element.spPr.find(qn('a:grpFill')) is not None
        assert str(item.fill.fore_color.rgb) == group._element.xpath('p:grpSpPr/a:solidFill/a:srgbClr/@val')[0] == 'D6E8F2'
        expected = deepcopy(item._element)
        expected.spPr.xfrm.off.set('x', str(member.left))
        expected.spPr.xfrm.off.set('y', str(member.top))
        fill = expected.spPr.find(qn('a:solidFill'))
        fill.getparent().replace(fill, deepcopy(member._element.spPr.find(qn('a:grpFill'))))
        original = semantic(left, a.part, member._element)
        same(original, semantic(right, b.part, expected))
        # Explicit zero rotation is a default; a real rotation must still be detected.
        expected.spPr.xfrm.set('rot', '60000')
        assert semantic_differences(original, semantic(right, b.part, expected))
print('独立核对通过：原图与新图、裁剪和链接、动画、备注、表格、图表及工作簿、拆组后的填充和位置')
`;

let editor;
const edit = async ops => {
    const result = await editor.command({ action:'exec', ops });
    assert.equal(result.complete, true, JSON.stringify(result.results));
    return result;
};
const at = (page, shape) => ({ slide:page.index, shapeId:shape.id, expected:shape.expected });
try {
    await run.save('request.json', { user:'青禾零售销售运营负责人', request:story });
    python(fixture, source, replacement);
    await run.upload(source);
    editor = await run.open();
    let [, , details] = (await editor.read()).slides;
    const logo = details.shapes[3];
    await edit([{ op:'set_slide_animation', slideId:details.id, expected:details.animationsExpected,
        animationAction:'add', shapeId:logo.id, animationEffect:'fade' }]);
    const baseline = await run.snapshot('baseline', editor);
    let appendix;
    [, , details, appendix] = (await editor.read()).slides;
    const [, , , picture, badge, paintedText] = details.shapes;
    const group = appendix.shapes.find(shape => shape.type === 'group');
    const dataUrl = 'data:image/png;base64,' + (await fs.readFile(replacement)).toString('base64');
    // Do not supply imageKeys for any media already in the file.
    await edit([
        { op:'duplicate_shape', ...at(details, picture), x:540, y:412 },
        { op:'replace_slide_image', ...at(details, picture), dataUrl },
        { op:'duplicate_shape', ...at(details, paintedText), x:285, y:310 },
        { op:'set_shape_style', ...at(details, badge), fill:'#D6E8F2' },
        { op:'set_slide_background', slideId:details.id, expected:details.expected, fill:'#F2F6F8' },
        { op:'ungroup_shapes', ...at(appendix, group) }
    ]);
    const saved = await run.snapshot('saved', editor);
    await editor.page.close();
    await run.waitClosed();
    editor = await run.open();
    const reopened = await run.snapshot('reopened', editor);
    for (const index of [2, 3]) {
        await editor.editor.evaluate(page => window.editor.goToPage(page), index);
        await editor.editor.waitForFunction(page => window.editor.getCurrentPage() === page && !window.editor.Ea.$Wb, index);
        await editor.page.screenshot({ path:path.join(run.evidence, 'reopened-slide-' + (index + 1) + '.png') });
    }
    const checks = [saved, reopened].map(file => python(inspect, baseline, file, replacement).trim());
    await run.save('result.json', { passed:true, checks });
    console.log('PPTX lifted refusals: 6 edits applied; save, close and reopen passed.');
    console.log(checks[1]);
} catch (error) {
    if (editor && !editor.page.isClosed()) await editor.page.screenshot({ path:path.join(run.evidence, 'failed.png') });
    await run.save('result.json', { passed:false, error:error.message });
    throw error;
} finally { await run.close(); }
