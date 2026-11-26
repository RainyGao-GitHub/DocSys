import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import os from 'node:os';
import path from 'node:path';
import {live, python} from './word-handoff-live.mjs';

process.env.DOCSYS_ACCEPTANCE_PYTHON ||= path.join(os.homedir(), '.local/share/docsys-dev/acceptance-python/bin/python');
const output = process.argv[2];
await fs.mkdir(output, {recursive:true});
const run = await live(output, 'docx');
const source = path.join(run.evidence, 'source.docx');
const acceptance = new URL('../acceptance/', import.meta.url).pathname;
const obsolete = '上线前请核对公司官网地址。';
const retained = '调研口径已与采购组复核。';
await run.save('request.json', {user:'市场调研报告的归档负责人', request:'请删除提醒核对公司官网地址的过期批注，把采购组复核的批注标为已解决。保留报告的其余内容。'});

async function verify(label, file) {
    const checks = JSON.parse(python(String.raw`
from hashlib import sha256
import json, sys
from docx import Document
from docx.oxml.ns import qn
from zipfile import ZipFile
sys.path.insert(0, sys.argv[1])
from office_round_checks import contract_state, market_report_state

source, saved, obsolete, retained = sys.argv[2:]
before, after = map(contract_state, (source, saved))
expected = [dict(c, resolved=True) for c in before['comments'] if c['text'] == retained]
original, actual = map(market_report_state, (source, saved))

def styled_text(state):
    # Splitting or joining equal-format runs is immaterial; compare each character's properties.
    return [(text, props, [(ch, style) for value, style in runs for ch in value])
            for text, props, runs in state['paragraphs']]

def media(file):
    doc = Document(file)
    drawings = [(p, i, int(node.extent.cx), int(node.extent.cy),
                 sha256(doc.part.related_parts[node.xpath('.//a:blip')[0].get(qn('r:embed'))].blob).hexdigest())
                for p, paragraph in enumerate(doc.paragraphs)
                for i, node in enumerate(paragraph._p.xpath('.//wp:inline'))]
    with ZipFile(file) as z:
        assets = sorted(sha256(z.read(name)).hexdigest() for name in z.namelist() if name.startswith('word/media/'))
    return drawings, assets

checks = dict(
    comments=after['comments'] == expected and len(expected) == 1 and any(c['text'] == obsolete for c in before['comments']),
    commentMarkers=after['extendedComplete'] and not after['orphanMarkers'],
    textAndFormatting=styled_text(actual) == styled_text(original),
    styles=all(actual['styleDefinitions'].get(name) == value for name, value in original['styleDefinitions'].items()),
    bodyStructure=actual['body'] == original['body'],
    links=all(actual[key] == original[key] for key in ('links','targets','bookmarks','unpaired','fields')),
    notes=all(actual[key] == original[key] for key in ('anchors','noteCount','orphanNotes')),
    image=media(saved) == media(source) and len(media(source)[0]) == 1,
)
print(json.dumps(checks))`, acceptance, source, file, obsolete, retained));
    await run.save(label + '-checks.json', checks);
    assert.ok(Object.values(checks).every(Boolean), JSON.stringify(checks));
}

let session;
try {
    python(String.raw`
from io import BytesIO
import sys
from docx import Document
from docx.opc.packuri import PackURI
from docx.opc.part import Part
from docx.oxml.ns import qn
from docx.shared import Cm
from lxml import etree
from PIL import Image, ImageDraw
sys.path.insert(0, sys.argv[1])
from office_round_fixtures import market_report

file, obsolete, retained = sys.argv[2:]
market_report(file)
doc = Document(file)
title, contact = doc.paragraphs[0], doc.paragraphs[-1]
title._p.addnext(contact._p)
contact.runs[-1].text = '，可查看公开版报告。'
# The plain-text suffix follows a real hyperlink, an inline object the old undo offset skipped.
comments = [doc.add_comment(contact.runs[-1], obsolete, author='市场部'),
            doc.add_comment(doc.paragraphs[3].runs[0], retained, author='采购组')]
w14 = 'http://schemas.microsoft.com/office/word/2010/wordml'
w15 = 'http://schemas.microsoft.com/office/word/2012/wordml'
extensions = etree.Element(f'{{{w15}}}commentsEx', nsmap={'w15': w15})
for i, c in enumerate(comments, 1):
    identifier = f'{i:08X}'
    c._element.set(qn('w:date'), '2026-11-21T02:30:00Z')
    c.paragraphs[-1]._p.set(f'{{{w14}}}paraId', identifier)
    etree.SubElement(extensions, f'{{{w15}}}commentEx', {f'{{{w15}}}paraId':identifier, f'{{{w15}}}done':'0'})
part = Part(PackURI('/word/commentsExtended.xml'),
            'application/vnd.openxmlformats-officedocument.wordprocessingml.commentsExtended+xml',
            etree.tostring(extensions), doc.part.package)
doc.part.relate_to(part, 'http://schemas.microsoft.com/office/2011/relationships/commentsExtended')
logo = Image.new('RGB', (128, 48), '#164568')
ImageDraw.Draw(logo).text((12, 18), 'QINGHE RESEARCH', fill='white')
png = BytesIO()
logo.save(png, 'PNG')
png.seek(0)
contact.add_run().add_picture(png, width=Cm(3.2))
doc.save(file)`, acceptance, source, obsolete, retained);

    await run.upload(source);
    session = await run.open();
    const state = await session.read();
    const target = state.comments.find(c => c.text === obsolete);
    const other = state.comments.find(c => c.text === retained);
    // Confirm the live editor imported the unsupported marker shape, rather than flattening the link.
    const anchor = await session.editor.evaluate(commentId => {
        const comment = window.editor.Ea.Ua.Oi.pg(commentId);
        const marker = window.AscCommon.Mg.pg(comment.yVa);
        const items = marker.mg().aa;
        return {linkBeforeStart:items.slice(0, items.indexOf(marker)).some(item => item instanceof window.AscCommonWord.MU)};
    }, target.id);
    await run.save('anchor.json', anchor);
    assert.ok(anchor.linkBeforeStart, 'Expected a native hyperlink before the deleted comment marker');
    await session.page.screenshot({path:path.join(run.evidence, 'before.png')});
    const commentTarget = c => ({commentId:c.id, commentText:c.text, expected:c.expected});
    const receipt = await session.command({action:'exec', ops:[
        {op:'delete_comment', ...commentTarget(target)},
        {op:'resolve_comment', ...commentTarget(other), resolved:true},
    ]});
    assert.ok(receipt.complete, JSON.stringify(receipt.results));
    assert.deepEqual(receipt.results[0].deleted, {kind:'comments', id:target.id});
    await verify('saved', await run.snapshot('saved', session));
    await session.page.close();
    await run.waitClosed();
    session = await run.open();
    await session.page.screenshot({path:path.join(run.evidence, 'reopened.png')});
    await verify('reopened', await run.snapshot('reopened', session));
    await run.save('result.json', {passed:true});
    console.log('PASS delete_comment after a hyperlink: saved and reopened DOCX verified (comments, formatting, links, footnotes, image)');
} catch (error) {
    await run.save('result.json', {passed:false, error:error.message});
    if (session && !session.page.isClosed()) await session.page.screenshot({path:path.join(run.evidence, 'failed.png')}).catch(() => {});
    throw error;
} finally {
    await run.close();
}
