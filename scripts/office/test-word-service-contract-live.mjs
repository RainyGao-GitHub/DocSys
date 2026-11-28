import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import path from 'node:path';
import { live, python } from './word-handoff-live.mjs';

const adapter = process.argv[3] === 'local'
    ? await fs.readFile(new URL('../../WebRoot/web/static/sdkjs-plugins/docsys-ai/plugin.js', import.meta.url), 'utf8') : undefined;
const run = await live(process.argv[2], 'docx', adapter);
const acceptance = new URL('../acceptance/', import.meta.url).pathname;
const fixture = path.join(run.evidence, 'source.docx');
let session;
const target = p => ({ paragraph:p.index, expectedText:p.text });
const range = (p, text, format) => ({ op:'set_text_format', ...target(p), start:p.text.indexOf(text),
    end:p.text.indexOf(text) + text.length, ...format });

async function edit(ops) {
    const result = await session.command({ action:'exec', ops });
    assert.ok(result.complete, JSON.stringify(result.results));
    return result.document;
}
async function check(label, original = false) {
    const saved = await run.snapshot(label, session);
    const report = JSON.parse(python(
        'import json,sys; sys.path.insert(0,sys.argv[1]); from office_round_checks import verify_service_contract as verify; print(json.dumps(verify(sys.argv[2],sys.argv[3],sys.argv[4]=="true")))',
        acceptance, fixture, saved, String(original)));
    await run.save(label + '-checks.json', report);
    await session.page.screenshot({ path:path.join(run.evidence, label + '.png') });
    assert.ok(Object.values(report[0]).every(Boolean), JSON.stringify(report));
}

async function checkAdditionalFormats() {
    const run = await live(process.argv[2], 'docx', adapter);
    let session;
    try {
        const source = path.join(run.evidence, 'schedule.docx');
        python(`
from docx import Document
from docx.enum.style import WD_STYLE_TYPE
import sys
doc = Document()
style = doc.styles.add_style('Schedule', WD_STYLE_TYPE.PARAGRAPH)
style.base_style = doc.styles['Normal']
doc.add_paragraph('Service schedule', style)
cell = doc.add_table(rows=1, cols=1).cell(0, 0)
cell.text = 'Tier West: 24 visits'
cell.paragraphs[0].style = style
doc.save(sys.argv[1])
`, source);
        await run.upload(source);
        session = await run.open();
        const state = await session.read();
        const style = state.styleDefinitions.find(s => s.name === 'Schedule');
        const cell = state.elements[1].cells[0][0].elements[0];
        const border = { style:'single', width:1, color:'#445566' };
        const stale = await session.command({ action:'exec', ops:[{ op:'set_style_format', style:style.name,
            expected:'stale', fill:'#ABCDEF' }] });
        assert.equal(stale.results[0].code, 'CONFLICT');
        const result = await session.command({ action:'exec', ops:[
            { op:'set_style_format', style:style.name, expected:style.expected, fill:'#EEF2F6',
                borders:{ between:border }, tabs:[{ position:1600, alignment:'decimal', leader:'dot' }] },
            range(state.elements[0], 'Service', { strikethrough:'double', characterSpacing:1.25 }),
            { op:'set_text_format', cellParagraphId:cell.id, expectedText:cell.text, start:5, end:9,
                capitalization:'allCaps', characterSpacing:-0.5 },
            { op:'set_paragraph_format', cellParagraphId:cell.id, expectedText:cell.text,
                tabs:[{ position:800, alignment:'left' }, { position:2200, alignment:'center', leader:'hyphen' }] }
        ] });
        assert.ok(result.complete, JSON.stringify(result.results));
        const edited = result.document;
        assert.equal(edited.styleDefinitions.find(s => s.name === style.name).tabs[0].alignment, 'decimal');
        assert.equal(edited.elements[1].cells[0][0].elements[0].runs.find(r => r.text === 'West').format.characterSpacing, -0.5);
        async function inspect(label, restored = false) {
            python(`
from docx import Document
from docx.oxml.ns import qn
import sys
doc = Document(sys.argv[1])
body = doc.paragraphs[0]
cell = doc.tables[0].cell(0, 0).paragraphs[0]
style = doc.styles['Schedule']
def attrs(parent, tag):
    element = parent.find('/'.join(qn('w:' + name) for name in tag.split('/')))
    return None if element is None else {key.split('}')[-1]: value for key, value in element.attrib.items()}
assert (body.text, cell.text, body.style.name, cell.style.name) == ('Service schedule', 'Tier West: 24 visits', 'Schedule', 'Schedule')
if sys.argv[2] == 'true':
    assert all(not (r.font.double_strike or r.font.all_caps) and attrs(r._r, 'rPr/spacing') is None for p in (body, cell) for r in p.runs)
    for tag in ('pBdr/between', 'shd', 'tabs/tab'):
        assert attrs(style.element, 'pPr/' + tag) is None and attrs(cell._p, 'pPr/' + tag) is None
else:
    run = next(r for r in body.runs if r.text == 'Service')
    assert run.font.double_strike and attrs(run._r, 'rPr/spacing')['val'] == '25'
    run = next(r for r in cell.runs if r.text == 'West')
    assert run.font.all_caps and attrs(run._r, 'rPr/spacing')['val'] == '-10'
    assert attrs(style.element, 'pPr/shd')['fill'].upper() == 'EEF2F6'
    border = attrs(style.element, 'pPr/pBdr/between')
    assert (border['val'], border['color'].upper(), border['sz']) == ('single', '445566', '8')
    tab = attrs(style.element, 'pPr/tabs/tab')
    assert (tab['val'], tab['pos'], tab['leader']) == ('decimal', '1600', 'dot')
    tabs = cell._p.findall(qn('w:pPr') + '/' + qn('w:tabs') + '/' + qn('w:tab'))
    assert [tuple(t.get(qn('w:' + k), 'none') for k in ('val','pos','leader')) for t in tabs] == [('left','800','none'),('center','2200','hyphen')]
`, await run.snapshot(label, session), String(restored));
        }
        await inspect('schedule-saved');
        await session.page.close(); await run.waitClosed(); session = await run.open();
        await inspect('schedule-reopened');
    } finally { await run.close(); }
}

try {
    python('import sys; sys.path.insert(0,sys.argv[1]); from office_round_fixtures import service_contract; service_contract(sys.argv[2])', acceptance, fixture);
    await run.upload(fixture);
    session = await run.open();
    const peer = await run.open(true);
    const start = await session.read();
    const paragraph = fragment => start.elements.find(p => p.text.includes(fragment));
    const fee = paragraph('人民币 50,000 元');
    const feeUpdated = fee.text.replace('人民币 50,000 元', '人民币 50,000 元人民币 48,000 元');
    const measurement = paragraph('面积 120');
    const liability = paragraph('违约责任');
    const company = paragraph('Qinghe Technology Co., Ltd.');
    const signatures = start.elements.filter(p => /[甲乙]方（盖章）：/.test(p.text));
    const border = { style:'single', width:0.75, color:'#595959' };
    const box = Object.fromEntries(['top', 'bottom', 'left', 'right'].map(side => [side, border]));
    const result = await edit([
        { op:'set_paragraph_text', ...target(fee), text:feeUpdated },
        { op:'set_text_format', paragraph:fee.index, expectedText:feeUpdated, find:'人民币 50,000 元', strikethrough:'single' },
        { op:'set_text_format', paragraph:fee.index, expectedText:feeUpdated, find:'人民币 48,000 元', strikethrough:'none' },
        { ...range(measurement, 'm2', { verticalAlign:'superscript' }), start:measurement.text.indexOf('m2') + 1 },
        { ...range(measurement, 'CO2', { verticalAlign:'subscript' }), start:measurement.text.indexOf('CO2') + 2 },
        range(company, 'Qinghe Technology Co., Ltd.', { capitalization:'smallCaps' }),
        { op:'set_paragraph_format', ...target(liability), fill:'#F2F2F2', borders:box },
        ...signatures.flatMap(p => {
            const text = p.text.trimEnd() + '\t';
            return [{ op:'set_paragraph_text', ...target(p), text },
                { op:'set_paragraph_format', paragraph:p.index, expectedText:text, tabs:[{ position:8505, alignment:'right', leader:'underscore' }] }];
        })
    ]);
    assert.equal(result.elements[fee.index].runs.find(r => r.text === '人民币 50,000 元').format.strikethrough, 'single');
    assert.deepEqual(result.elements[liability.index].borders, box);
    await check('saved');
    await peer.editor.waitForFunction(index => window.editor.GetDocument().GetElement(index).Ia.fa.Mb?.vb?.r === 242, liability.index);
    await peer.page.close(); await session.page.close(); await run.waitClosed();
    session = await run.open();
    await check('reopened');
    await session.page.close();
    await checkAdditionalFormats();
    console.log('Contract, peer readback, and mixed style/cell save, and reopen passed');
} finally { await run.close(); }
