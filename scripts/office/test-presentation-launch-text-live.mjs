import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { live, python } from './word-handoff-live.mjs';

const output = process.argv[2];
assert.ok(output, 'Usage: node scripts/office/test-presentation-launch-text-live.mjs OUTPUT');
await fs.mkdir(output, { recursive:true });
const run = await live(output, 'pptx');
const acceptance = fileURLToPath(new URL('../acceptance/', import.meta.url));
const source = path.join(run.evidence, 'source.pptx');
let editor;
const format = (slide, shape, change) => ({ op:'set_shape_text_format', slide, shapeId:shape.id, expected:shape.expected, ...change });
async function verify(label) {
    const file = await run.snapshot(label, editor);
    const result = JSON.parse(python(
        'import json,sys; sys.path.insert(0,sys.argv[1]); from office_round_checks import verify; print(json.dumps(verify("pptx-launch-text-polish",sys.argv[2],sys.argv[3], False)))',
        acceptance, source, file));
    await run.save(label + '-checks.json', result);
    assert.equal(result.passed, true, JSON.stringify(result));
}
async function reopen() {
    await editor.page.close();
    await run.waitClosed();
    editor = await run.open();
}
try {
    python('import sys; sys.path.insert(0,sys.argv[1]); from office_round_fixtures import launch_text_polish; launch_text_polish(sys.argv[2])', acceptance, source);
    await run.upload(source);
    editor = await run.open();
    const before = await editor.read();
    const [, body] = before.slides[1].shapes;
    const [, chemical, footnote] = before.slides[2].shapes;
    assert.ok(before.slides[1].layoutCheck.issues.some(issue => issue.code === 'TEXT_OVERFLOW' && issue.shapeId === body.id));
    assert.equal((await editor.command({ action:'read', slide:1 })).slides[0].shapes[1].expected, body.expected);
    const ambiguous = await editor.command({ action:'exec', ops:[format(2, chemical, { textRange:{ exactText:'2' }, baseline:'subscript' })] });
    assert.equal(ambiguous.results[0].code, 'AMBIGUOUS_TEXT_RANGE');
    const result = await editor.command({ action:'exec', ops:[
        format(1, body, { textBox:{ left:14.4, right:14.4, top:14.4, bottom:14.4, anchor:'middle', autofit:'shrink' } }),
        format(1, body, { textRange:{ exactText:'30%' }, underlineStyle:'single' }),
        format(1, body, { paragraph:1, textRange:{ exactText:'15 分钟' }, underlineStyle:'single' }),
        format(1, body, { lineSpacing:{ multiple:1.2 }, spaceAfter:6 }),
        format(2, chemical, { textRange:{ start:2, end:3 }, baseline:'subscript' }),
        { ...format(2, footnote, { paragraph:0, strikethrough:'single' }), op:'set_shape_text',
            text:footnote.text + String.fromCharCode(10) + '*数据来自第三方检测机构（2026 年 10 月）' },
    ] });
    assert.equal(result.complete, true, JSON.stringify(result.results));
    assert.deepEqual(result.results.map(receipt => receipt.rangeText), [undefined, '30%', '15 分钟', undefined, '2', undefined]);
    const stale = await editor.command({ action:'exec', ops:[format(2, chemical, { baseline:'normal' })] });
    assert.equal(stale.results[0].code, 'CONFLICT');
    await verify('saved');
    await reopen();
    await verify('reopened');
    const read = await editor.read();
    assert.deepEqual(read.slides[1].layoutCheck.issues, []);
    assert.deepEqual(read.slides[1].shapes[1].textBox, { left:14.4, right:14.4, top:14.4, bottom:14.4, anchor:'middle', autofit:'shrink', wrap:true });
    for (const slide of [1, 2]) {
        await editor.editor.evaluate(index => window.editor.goToPage(index), slide);
        await editor.page.screenshot({ path:path.join(run.evidence, 'edited-slide-' + (slide + 1) + '.png') });
    }
    await run.save('result.json', { passed:true, phases:4 });
} catch (error) {
    if (editor && !editor.page.isClosed()) await editor.page.screenshot({ path:path.join(run.evidence, 'failure.png') });
    throw error;
} finally { await run.close(); }

async function adjacentChecks(run) {
    let editor;
    async function reopen() {
        await editor.page.close(); await run.waitClosed(); editor = await run.open();
    }
    try {
        const adjacentSource = path.join(run.evidence, 'source.pptx');
        python(String.raw`
import sys
from pptx import Presentation
from pptx.util import Inches, Pt
sys.path.insert(0, sys.argv[2])
from office_round_fixtures import launch_text_polish
launch_text_polish(sys.argv[1])
p = Presentation(sys.argv[1])
f = p.slides[0].shapes.add_table(2, 2, Inches(5), Inches(4), Inches(6), Inches(1))
r = f.table.cell(0, 0).text_frame.paragraphs[0].add_run()
r.text = '净重 45 克'
r.font.size = Pt(19)
f.table.cell(0, 1).text = '未改说明'
p.slides[2].shapes[1].text_frame.paragraphs[0].runs[0].font.name = 'P4 Design Sans'
p.save(sys.argv[1])
`, adjacentSource, acceptance);
        await run.upload(adjacentSource);
        editor = await run.open();
        const initial = await editor.read();
        const table = initial.slides[0].shapes.find(s => s.type === 'table');
        const [, label, footnote] = initial.slides[2].shapes;
        const eastAsia = 'WenQuanYi Zen Hei', complexScript = 'Liberation Sans';
        const font = table.table.rows[0].cells[0].paragraphs[0].runs[0].format.font;
        assert.equal(font, 'Calibri');
        assert.ok(!initial.fonts.includes(font));
        const unavailable = await editor.command({ action:'exec', ops:[
            format(2, label, { fontComplexScript:'Unavailable font for quarterly review' }),
        ] });
        assert.equal(unavailable.results[0].code, 'FONT_NOT_AVAILABLE');
        const extra = await editor.command({ action:'exec', ops:[
            { op:'set_slide_table_cell_format', slide:0, shapeId:table.id, expected:table.table.expected, tableRange:'A1',
                font, fontEastAsia:eastAsia, fontComplexScript:complexScript,
                textRange:{ exactText:'45' }, underlineStyle:'double', characterSpacing:1.25, baseline:'superscript',
                lineSpacing:{ points:23 }, spaceBefore:3, firstLineIndent:8 },
            format(2, label, { font, fontEastAsia:eastAsia, fontComplexScript:complexScript,
                lineSpacing:{ points:42 }, textBox:{ anchor:'bottom', autofit:'resize', wrap:false } }),
            { ...format(2, footnote, { fontEastAsia:'P4 Design Sans', fontComplexScript:complexScript }),
                op:'set_shape_text', text:'*数据来自季度质检 / نتائج الفحص' },
        ] });
        assert.equal(extra.complete, true, JSON.stringify(extra.results));
        const peer = await run.open(true);
        function confirmAdjacent(doc) {
            const cell = doc.slides[0].shapes.find(s => s.type === 'table').table.rows[0].cells[0];
            const chosen = cell.paragraphs[0].runs.find(r => r.text === '45');
            assert.deepEqual([chosen.format.font, chosen.format.underlineStyle, chosen.format.characterSpacing, chosen.format.baseline], [font, 'double', 1.25, 'superscript']);
            assert.deepEqual([chosen.format.fontEastAsia, chosen.format.fontComplexScript], [eastAsia, complexScript]);
            assert.deepEqual(cell.paragraphs[0].lineSpacing, { points:23 });
            const box = doc.slides[2].shapes[1];
            assert.deepEqual(box.paragraphs[0].runs.map(r => [r.format.fontEastAsia, r.format.fontComplexScript]), [[eastAsia, complexScript]]);
            const note = doc.slides[2].shapes[2];
            assert.deepEqual(note.paragraphs[0].runs.map(r => [r.format.fontEastAsia, r.format.fontComplexScript]), [['P4 Design Sans', complexScript]]);
            assert.deepEqual([box.textBox.anchor, box.textBox.autofit, box.textBox.wrap], ['bottom', 'resize', false]);
            assert.notEqual(box.height, label.height);
        }
        confirmAdjacent(await peer.read());
        await peer.page.close();
        async function verifyAdjacent(name) {
            const file = await run.snapshot(name, editor);
            python(String.raw`
from pptx import Presentation
from lxml import etree
import sys
ns={'a':'http://schemas.openxmlformats.org/drawingml/2006/main'}
original,p=[Presentation(f) for f in sys.argv[1:3]]
table=p.slides[0].shapes[-1].table
cell=table.cell(0,0)
label=p.slides[2].shapes[1]
note=p.slides[2].shapes[2]
def scripts(run):
    return [run._r.xpath(f'a:rPr/a:{slot}/@typeface') for slot in ('ea','cs')]
assert cell.text=='净重 45 克' and table.cell(0,1).text=='未改说明'
assert [(r.text,r._r.rPr.get('u'),r._r.rPr.get('spc'),r._r.rPr.get('baseline')) for r in cell.text_frame.paragraphs[0].runs] == [('净重 ',None,None,None),('45','dbl','125','30000'),(' 克',None,None,None)]
assert cell._tc.xpath('a:txBody/a:p/a:pPr/a:lnSpc/a:spcPts/@val')==['2300']
assert cell._tc.xpath('a:txBody/a:p/a:pPr/a:spcBef/a:spcPts/@val')==['300']
assert cell._tc.xpath('a:txBody/a:p/a:pPr/@indent')==['101600']
body=label.text_frame._txBody.bodyPr
assert body.get('anchor')=='b' and body.get('wrap')=='none' and body.find('{'+ns['a']+'}spAutoFit') is not None
assert label.height!=original.slides[2].shapes[1].height
assert label.text_frame.paragraphs[0].runs[0].font.name=='Calibri'
assert scripts(label.text_frame.paragraphs[0].runs[0])==[['WenQuanYi Zen Hei'],['Liberation Sans']]
assert [scripts(r) for r in cell.text_frame.paragraphs[0].runs]==[[[],[]],[['WenQuanYi Zen Hei'],['Liberation Sans']],[[],[]]]
assert scripts(note.text_frame.paragraphs[0].runs[0])==[['P4 Design Sans'],['Liberation Sans']]
`, adjacentSource, file);
        }
        await verifyAdjacent('adjacent-saved');
        await reopen();
        confirmAdjacent(await editor.read());
        await verifyAdjacent('adjacent-reopened');
        await editor.editor.evaluate(() => window.editor.goToPage(0));
        await editor.page.screenshot({ path:path.join(run.evidence, 'double-underline.png') });
        await run.save('result.json', { passed:true, phases:4 });
    } catch (error) {
        if (editor && !editor.page.isClosed()) await editor.page.screenshot({ path:path.join(run.evidence, 'failure.png') });
        throw error;
    } finally { await run.close(); }
}
await adjacentChecks(await live(output, 'pptx'));
