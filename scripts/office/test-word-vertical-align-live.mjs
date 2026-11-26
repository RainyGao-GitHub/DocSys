import assert from 'node:assert/strict';
import path from 'node:path';
import { live, python } from './word-handoff-live.mjs';

const run = await live(process.argv[2], 'docx');
const source = path.join(run.evidence, 'source.docx');
const expected = ['superscript', 'subscript', 'superscript', 'subscript'];
const checks = {};
let session;

function savedAlignment(file) {
    return JSON.parse(python(`
import json, sys
from zipfile import ZipFile
from lxml import etree

with ZipFile(sys.argv[1]) as package:
    document = etree.fromstring(package.read('word/document.xml'))
    styles = etree.fromstring(package.read('word/styles.xml'))
ns = {'w': document.nsmap['w']}
alignments = []
for run in document.xpath('//w:r[w:t="2"]', namespaces=ns):
    pr = run.find('w:rPr', ns)
    direct = pr.xpath('w:vertAlign/@w:val', namespaces=ns)
    style = pr.xpath('w:rStyle/@w:val', namespaces=ns)
    assert bool(direct) != bool(style), (direct, style)
    alignments.append((direct or styles.xpath('w:style[@w:styleId=$id]/w:rPr/w:vertAlign/@w:val', id=style[0], namespaces=ns))[0])
print(json.dumps(alignments))
`, file));
}

async function observe(label) {
    const doc = await session.read();
    const observed = doc.elements.flatMap(p => p.runs.filter(r => r.text === '2').map(r => r.format.verticalAlign));
    const native = await session.editor.evaluate(() => {
        const doc = window.editor.GetDocument();
        return [0, 1, 2, 3].map(i => doc.GetElement(i).GetElement(1).qf.oh().ti);
    });
    await run.save(label + '-alignment.json', { observed, native });
    await session.page.screenshot({path:path.join(run.evidence, label + '.png')});
    checks[label] = { observed, native };
}

try {
    python(`
from docx import Document
from docx.enum.style import WD_STYLE_TYPE
from docx.shared import Pt
import sys

doc = Document()
doc.styles['Normal'].font.size = Pt(28)
for inherited in (False, True):
    for prefix, suffix, align in [('Area: m', ' per panel', 'superscript'), ('Compound: H', 'O', 'subscript')]:
        paragraph = doc.add_paragraph(prefix)
        run = paragraph.add_run('2')
        if inherited:
            style = doc.styles.add_style('Specification ' + align, WD_STYLE_TYPE.CHARACTER)
            setattr(style.font, align, True)
            run.style = style
        else:
            setattr(run.font, align, True)
        paragraph.add_run(suffix)
doc.add_paragraph('Specification notes')
doc.save(sys.argv[1])
`, source);
    assert.deepEqual(savedAlignment(source), expected);
    await run.upload(source);
    session = await run.open();
    await observe('opened');
    // A real text edit forces conversion of the original formatting on save.
    const result = await session.command({action:'exec', ops:[{op:'replace_text', paragraph:4,
        expectedText:'Specification notes', find:'notes', replace:'reviewed'}]});
    assert.ok(result.complete);
    checks.saved = savedAlignment(await run.snapshot('saved', session));
    await session.page.close();
    await run.waitClosed();
    session = await run.open();
    await observe('reopened');
    checks.reopenedFile = savedAlignment(await run.snapshot('reopened', session));
    await run.save('alignment.json', checks);
    for (const label of ['opened', 'reopened']) {
        assert.deepEqual(checks[label].native, [1, 2, 1, 2], label + ' native layout');
        assert.deepEqual(checks[label].observed, expected, label + ' office_read');
    }
    assert.deepEqual(checks.saved, expected);
    assert.deepEqual(checks.reopenedFile, expected);
    await run.save('result.json', {passed:true});
} catch (error) {
    await run.save('result.json', {passed:false, error:error.message});
    throw error;
} finally { await run.close(); }
