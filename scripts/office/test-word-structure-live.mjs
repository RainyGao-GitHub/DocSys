import fs from 'node:fs/promises';
import path from 'node:path';
import assert from 'node:assert/strict';
import { live, python } from './word-handoff-live.mjs';

const [output, mode] = process.argv.slice(2);
const adapter = await fs.readFile(new URL('../../WebRoot/web/static/sdkjs-plugins/docsys-ai/plugin.js', import.meta.url), 'utf8');
assert.ok(!adapter.includes(String.fromCharCode(92)), 'Serialized Word command must contain no backslashes');
const run = await live(output, 'docx', mode === 'local' ? adapter : undefined);
const fixture = path.join(run.evidence, 'source.docx');
const checker = new URL('../acceptance/', import.meta.url).pathname;
const font = 'WenQuanYi Zen Hei', color = '17365D';
const title = '青禾云服务第三季度运营报告', quote = '本季度服务器费用为18.6万元。';
const comment = '请财务确认金额', reply = '已核对采购台账，金额属实。';
function inspect(file) {
    return JSON.parse(python('import sys,json; sys.path.insert(0,sys.argv[1]); from docx_structure_checks import inspect; print(json.dumps(inspect(sys.argv[2])))', checker, file));
}
async function checked(label, session, original = false, expectReply = false) {
    const file = await run.snapshot(label, session);
    const result = JSON.parse(python('import sys,json; sys.path.insert(0,sys.argv[1]); from docx_structure_checks import verify; print(json.dumps(verify(sys.argv[2],sys.argv[3],sys.argv[4]=="true",sys.argv[5],sys.argv[6],sys.argv[7]=="true")))',
        checker, fixture, file, String(original), font, color, String(expectReply)));
    await run.save(label + '-checks.json', result);
    assert.ok(result.passed, label + ': ' + JSON.stringify(result.checks));
}
function opFor(state) {
    const style = state.styleDefinitions.find(s => s.name === 'Heading 1');
    const anchor = state.elements.find(p => p.text?.includes(quote));
    return [ { op:'set_style_format', style:style.name, expected:style.expected, font, size:16, color:'#' + color },
        { op:'add_comment', paragraph:anchor.index, expectedText:anchor.text, quote, text:comment },
        { op:'insert_toc', paragraph:0, expectedText:title, position:'after' } ];
}
let author;
try {
    python('import sys; sys.path.insert(0,sys.argv[1]); from docx_structure_checks import fixture; fixture(sys.argv[2])', checker, fixture);
    assert.equal(inspect(fixture).paragraphs.filter(p => p[1] === 'heading 1').length, 5);
    await run.upload(fixture);
    author = await run.open();
    const peer = await run.open(true);
    const before = await author.read();
    const ops = opFor(before);
    const invalid = await author.command({ action:'exec', ops:[{ ...ops[0], expected:'stale' }] });
    assert.equal(invalid.results[0].code, 'CONFLICT');
    const result = await author.command({ action:'exec', ops });
    assert.equal(result.complete, true, JSON.stringify(result.results));
    assert.equal(result.document.comments[0].anchorText, quote);
    assert.equal(result.document.elements[1].type, 'tableOfContents');
    assert.equal(result.document.styleDefinitions.find(s => s.name === 'Heading 1').format.font, font);
    await checked('changed', author);
    let review;
    for (let i = 0; i < 30; i++) {
        review = await peer.read();
        if (review.comments.length && review.elements[1]?.type === 'tableOfContents' && review.styleDefinitions.find(s => s.name === 'Heading 1').format.font === font) break;
        await peer.page.waitForTimeout(150);
    }
    assert.equal(review.elements[1].type, 'tableOfContents');
    assert.equal(review.styleDefinitions.find(s => s.name === 'Heading 1').format.font, font);
    const existing = review.comments.find(c => c.text === comment);
    assert.equal(existing.anchorText, quote);
    assert.ok(existing.author);
    const responded = await peer.command({ action:'exec', ops:[{ op:'reply_comment', commentId:existing.id, commentText:existing.text, expected:existing.expected, text:reply }] });
    assert.equal(responded.complete, true, JSON.stringify(responded.results));
    await checked('reply', peer, false, true);
    await author.page.close(); await peer.page.close(); await run.waitClosed();
    author = await run.open();
    await checked('reopened', author, false, true);
    const opened = await author.read();
    assert.equal(opened.comments[0].replies[0].text, reply);
    await author.page.screenshot({ path:path.join(run.evidence,'reopened.png') });
    const restored = await author.read();
    const paragraphs = restored.elements.filter(p => p.type === 'paragraph' && p.text);
    const [first, second, third] = paragraphs;
    const batch = await author.command({ action:'exec', ops:[
        { op:'delete_paragraph', paragraph:second.index, expectedText:second.text },
        { op:'set_paragraph_text', paragraph:third.index, expectedText:third.text, text:'运营复盘：服务器费用 18.6 万元。' },
        { op:'insert_paragraph', paragraph:first.index, expectedText:first.text, position:'after', text:'本次复盘已完成。' }
    ] });
    assert.ok(batch.complete, JSON.stringify(batch.results));
    const rewritten = await run.snapshot('mixed-batch', author);
    python('from docx import Document; import sys; d=Document(sys.argv[1]); texts=[p.text for p in d.paragraphs]; assert sys.argv[2] not in texts; assert texts[1]=="本次复盘已完成。"; assert texts[2]=="运营复盘：服务器费用 18.6 万元。"', rewritten, second.text);
    await run.save('result.json', { passed:true });
} catch (error) {
    if (author && !author.page.isClosed()) await author.page.screenshot({ path:path.join(run.evidence,'failed.png') }).catch(() => {});
    await run.save('result.json', { passed:false, error:error.message });
    throw error;
} finally { await run.close(); }
