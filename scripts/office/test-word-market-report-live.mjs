import assert from 'node:assert/strict';
import path from 'node:path';
import { live, python } from './word-handoff-live.mjs';

const run = await live(process.argv[2], 'docx');
const source = path.join(run.evidence, 'source.docx');
const checker = new URL('../acceptance/', import.meta.url).pathname;
const scenario = 'docx-market-report-references';
let editor;
const checks = {};

async function execute(ops) {
    const result = await editor.command({ action:'exec', ops });
    assert.ok(result.complete, JSON.stringify(result.results));
    return result;
}
async function reopen() {
    await editor.page.close();
    await run.waitClosed();
    editor = await run.open();
}
async function snapshot(label, original = false) {
    const file = await run.snapshot(label, editor);
    const result = JSON.parse(python(
        'import sys,json; sys.path.insert(0,sys.argv[1]); from office_round_checks import verify; print(json.dumps(verify(sys.argv[2],sys.argv[3],sys.argv[4],sys.argv[5]=="true")))',
        checker, scenario, source, file, String(original)));
    await run.save(label + '-checks.json', result);
    assert.ok(result.passed, JSON.stringify(result.checks));
    checks[label] = true;
}
function paragraph(document, phrase) {
    const p = document.elements.find(e => e.text?.includes(phrase));
    return { paragraph:p.index, expectedText:p.text };
}
function noteOp(op, note, fields = {}) {
    return { op, noteId:note.id, label:note.text, expected:note.expected, ...fields };
}
function linkOp(op, link, fields = {}) {
    return { op, hyperlinkId:link.id, label:link.text, expected:link.expected, ...fields };
}
try {
    python('import sys; sys.path.insert(0,sys.argv[1]); from office_round_fixtures import market_report; market_report(sys.argv[2],True)', checker, source);
    await run.upload(source);
    editor = await run.open();
    const peer = await run.open(true);
    const fixture = await editor.read();
    const amount = paragraph(fixture, '480 亿元');
    const appendix = paragraph(fixture, '附录A 数据来源');
    const competition = paragraph(fixture, '详见附录A');
    const start = competition.expectedText.indexOf('详见附录A');
    const originalNote = fixture.notes[0], oldLink = fixture.hyperlinks[0];
    const rejected = await editor.command({ action:'exec', ops:[linkOp('edit_hyperlink', oldLink, {expected:'stale',url:'https://www.example.com'})] });
    assert.equal(rejected.results[0].code, 'CONFLICT');
    assert.equal((await editor.read()).hyperlinks[0].url, 'https://old.example.com');
    checks.staleReference = true;
    const edited = await execute([
        { op:'insert_note', ...amount, offset:amount.expectedText.length, noteKind:'footnote', text:'中国零售行业协会《2026 年度报告》' },
        { op:'add_bookmark', ...paragraph(fixture,'二、市场规模'), start:0, end:'二、市场规模'.length, bookmarkName:'市场规模' },
        { op:'add_bookmark', ...appendix, start:0, end:appendix.expectedText.length, bookmarkName:'附录A数据来源' },
        noteOp('edit_note', originalNote, { text:originalNote.text.replace('2025','2026') }),
        linkOp('edit_hyperlink', oldLink, { url:'https://www.example.com', text:oldLink.text })
    ]);
    const inserted = edited.results[0];
    assert.deepEqual([inserted.referenceProof.number, edited.document.notes.find(note => note.id === inserted.referenceId).number],
        [undefined, 2], 'The new footnote number comes from the final document, not the per-operation proof');
    const jump = await execute([
        { op:'add_hyperlink', ...competition, start, end:start+'详见附录A'.length, bookmarkName:'附录A数据来源' }
    ]);
    await snapshot('saved');
    let shared;
    for (let attempt = 0; attempt < 30; attempt++) {
        shared = await peer.read();
        if (shared.notes.length === 2 && shared.hyperlinks.some(link => link.url === 'https://www.example.com')) break;
        await peer.page.waitForTimeout(150);
    }
    assert.deepEqual(shared.notes.map(note => note.text), edited.document.notes.map(note => note.text));
    assert.ok(shared.hyperlinks.some(link => link.text === '详见附录A' && link.bookmarkName === '附录A数据来源'));
    assert.deepEqual(shared.bookmarks.map(bookmark => bookmark.name), edited.document.bookmarks.map(bookmark => bookmark.name));
    await peer.page.close();
    checks.coeditingReadback = true;
    await reopen();
    assert.equal((await editor.read()).notes[1].number, 2);
    await snapshot('reopened');
    await editor.page.screenshot({path:path.join(run.evidence,'reopened.png')});

    await editor.page.close(); await run.waitClosed();
    run.target.name = 'references-' + run.target.name;
    await run.upload(source); editor = await run.open();
    const restored = await editor.read();
    const previousNote = restored.notes[0];
    const introduction = paragraph(restored, '中国零售数字化市场调研报告');
    const renumbered = await execute([
        { op:'insert_note', ...introduction, offset:introduction.expectedText.length, noteKind:'footnote', text:'数据范围见正文。' }
    ]);
    const shifted = renumbered.document.notes.find(note => note.id === previousNote.id);
    assert.equal(shifted.number, 2);
    assert.equal(shifted.expected, previousNote.expected);
    await execute([noteOp('edit_note', previousNote, { text:previousNote.text.replace('2025','2026') })]);
    const staleNote = await editor.command({ action:'exec', ops:[noteOp('delete_note', previousNote)] });
    assert.equal(staleNote.results[0].code, 'CONFLICT');
    checks.noteRenumbering = true;

    const table = (await editor.read()).elements.find(e => e.type === 'table');
    const cell = table.cells[0][0].elements[0];
    const cellAnchor = { cellParagraphId:cell.id, expectedText:cell.text };
    const adjacent = await execute([
        { op:'add_bookmark', ...cellAnchor, start:5, end:10, bookmarkName:'样本登记' },
        { op:'add_hyperlink', ...cellAnchor, start:0, end:4, url:'https://samples.example.com' },
        { op:'insert_cross_reference', ...competition, offset:0, headingParagraph:appendix.paragraph, headingText:appendix.expectedText, referenceKind:'text' },
        { op:'insert_cross_reference', ...cellAnchor, offset:cell.text.length, bookmarkName:'样本登记', referenceKind:'page' },
        { op:'insert_note', ...amount, offset:0, noteKind:'endnote', text:'口径按公开样本计算。' }
    ]);
    const next = adjacent.document;
    const endnote = next.notes.find(n => n.kind === 'endnote');
    const cellLink = next.hyperlinks.find(h => h.url === 'https://samples.example.com');
    const fieldParagraph = paragraph(next, '主要来源');
    await execute([
        { op:'insert_cross_reference', ...fieldParagraph, offset:0, bookmarkName:'样本登记', referenceKind:'above_below' },
        noteOp('edit_note', endnote, { text:'口径按公开样本和访谈计算。' }),
        linkOp('edit_hyperlink', cellLink, { text:'现场核验', bookmarkName:'样本登记' })
    ]);
    await run.snapshot('adjacent-saved', editor);
    await reopen();
    const extra = await editor.read();
    assert.deepEqual(extra.crossReferences.map(f=>f.instruction.split(/\s+/)[0]).sort(), ['PAGEREF','REF','REF']);
    assert.ok(extra.crossReferences.some(f=>f.instruction.includes('\\p')));
    const changedLink = extra.hyperlinks.find(h=>h.text==='现场核验');
    const changedEndnote = extra.notes.find(n=>n.kind==='endnote');
    const bookmark = extra.bookmarks.find(b=>b.name==='样本登记');
    const extraFile = await run.snapshot('adjacent-reopened', editor);
    python("import sys; from zipfile import ZipFile; from lxml import etree; z=ZipFile(sys.argv[1]); d=etree.fromstring(z.read('word/document.xml')); ns={'w':d.nsmap['w']}; find=lambda x:d.xpath(x,namespaces=ns); fields=[s.strip() for s in find('//w:instrText/text()')]; assert len(fields)==3; assert any(s.startswith('REF _Ref') for s in fields); assert any(s.startswith('PAGEREF 样本登记') for s in fields); assert any(s.startswith('REF 样本登记') and chr(92)+'p' in s for s in fields); assert find('//w:tbl//w:hyperlink[@w:anchor=\"样本登记\"]//w:t/text()')==['现场核验']; assert find('//w:endnoteReference'); notes=etree.fromstring(z.read('word/endnotes.xml')); assert notes.xpath('//w:endnote[not(@w:type)]//w:t/text()',namespaces=ns)==['口径按公开样本和访谈计算。']", extraFile);
    checks.nativeFieldsAndEndnote = true;
    const removed = await execute([
        linkOp('remove_hyperlink', changedLink), noteOp('delete_note', changedEndnote),
        { op:'delete_bookmark', bookmarkName:bookmark.name, expected:bookmark.expected }
    ]);
    assert.equal(removed.document.notes.length, next.notes.length - 1);
    assert.ok(!removed.document.hyperlinks.some(h=>h.text==='现场核验'));
    const savedRemoval = await run.snapshot('removed', editor);
    python("import sys; from zipfile import ZipFile; from lxml import etree; z=ZipFile(sys.argv[1]); d=etree.fromstring(z.read('word/document.xml')); ns={'w':d.nsmap['w']}; assert d.xpath('//w:tbl//w:t[text()=\"现场核验\"]',namespaces=ns); assert not d.xpath('//w:tbl//w:hyperlink | //w:endnoteReference | //w:bookmarkStart[@w:name=\"样本登记\"]',namespaces=ns)", savedRemoval);
    checks.nativeRemoval = true;
    await run.save('result.json', {passed:true,checks});
} catch (error) {
    if (editor && !editor.page.isClosed()) await editor.page.screenshot({path:path.join(run.evidence,'failed.png')}).catch(()=>{});
    await run.save('result.json', {passed:false,checks,error:error.message});
    throw error;
} finally { await run.close(); }
