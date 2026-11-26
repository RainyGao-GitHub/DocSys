import path from 'node:path';
import assert from 'node:assert/strict';
import { live, python } from './word-handoff-live.mjs';
import { placeSelection } from '../acceptance/office-selection-native.mjs';

const [output] = process.argv.slice(2);
const run = await live(output, 'docx');
const fixture = path.join(run.evidence, 'source.docx');
const scenario = 'docx-contract-review-revisions';
const checker = new URL('../acceptance/', import.meta.url).pathname;
const author = '青禾运营';
let active;
const checks = {};

async function snapshot(label, original = false) {
    const file = await run.snapshot(label, active);
    const result = JSON.parse(python(
        'import sys,json; sys.path.insert(0,sys.argv[1]); from office_round_checks import verify; print(json.dumps(verify(sys.argv[2],sys.argv[3],sys.argv[4],sys.argv[5]=="true",revision_author=sys.argv[6])))',
        checker, scenario, fixture, file, String(original), author));
    await run.save(label + '-checks.json', result);
    checks[label] = result.passed;
}
async function reopen() {
    await active.page.close();
    await run.waitClosed();
    active = await run.open();
}
async function execute(ops, targets) {
    const result = await active.command({ action:'exec', ops, ...(targets ? { targets } : {}) });
    assert.ok(result.complete, JSON.stringify(result.results));
    return result;
}
try {
    python('import sys; sys.path.insert(0,sys.argv[1]); from office_round_fixtures import contract_review; contract_review(sys.argv[2],sys.argv[3])',
        checker, fixture, author);
    await run.upload(fixture);
    active = await run.open();
    const before = await active.read();
    assert.equal(before.trackChanges.enabled, false);
    assert.equal(before.revisions.items.length, 2);
    const [insertion, deletion] = ['insert','delete'].map(type => before.revisions.items.find(r => r.type === type));
    assert.ok([insertion,deletion].every(r => r.author === '张律师' && r.date && r.text && r.location.bodyIndex >= 0));
    const [client, finance, own] = ['客户','张律师',author].map(name => before.comments.find(c => c.author === name));
    assert.ok(client.id && client.expected && client.anchorText && !client.resolved && client.replies[0].author === '张律师');
    const payment = before.elements.find(p => p.text?.includes('30日'));
    const tracking = { op:'set_track_changes', enabled:true, expected:before.trackChanges.expected };
    const replacement = { op:'replace_text', paragraph:payment.index, expectedText:payment.text, find:'30日', replace:'45日' };
    const operations = [tracking, replacement,
        { op:'accept_revision', revisionId:insertion.id, expected:insertion.expected },
        { op:'reject_revision', revisionId:deletion.id, expected:deletion.expected },
        { op:'resolve_comment', commentId:client.id, commentText:client.text, expected:client.expected, resolved:true },
        { op:'delete_comment', commentId:finance.id, commentText:finance.text, expected:finance.expected },
        { op:'edit_comment', commentId:own.id, commentText:own.text, expected:own.expected, text:'回传前复核接口文档清单。' }];
    const rejected = await active.command({ action:'exec', ops:[{ ...operations[2], expected:'stale' }] });
    assert.equal(rejected.results[0].code, 'CONFLICT');
    assert.equal((await active.read()).revisions.allExpected, before.revisions.allExpected);
    await execute(operations);
    await snapshot('saved');
    await reopen();
    const opened = await active.read();
    assert.ok(opened.trackChanges.enabled);
    assert.ok(opened.comments.find(c => c.author === '客户').resolved);
    await snapshot('reopened');
    await active.page.screenshot({ path:path.join(run.evidence,'reopened.png') });
    const resolved = opened.comments.find(c => c.author === '客户');
    const reopenedThread = await execute([{ op:'resolve_comment', commentId:resolved.id, commentText:resolved.text,
        expected:resolved.expected, resolved:false }]);
    const thread = reopenedThread.document.comments.find(c => c.id === resolved.id);
    assert.equal(thread.resolved, false);
    assert.deepEqual(thread.replies, resolved.replies);

    await active.page.close(); await run.waitClosed();
    run.target.name = "scoped-" + run.target.name;
    await run.upload(fixture); active = await run.open();
    const current = await active.read();
    await execute([{...tracking, expected:current.trackChanges.expected}]);
    await placeSelection(active.editor, 'docx', { paragraph:payment.index, text:payment.text });
    const { anchor } = await active.command({ action:'selection' });
    const scoped = await execute([replacement], [anchor]);
    assert.equal(scoped.document.elements[payment.index].finalText, payment.text.replace('30','45'));
    const reviewed = await execute([{ op:'reject_revision', revisionId:'all', expected:scoped.document.revisions.allExpected }]);
    assert.equal(reviewed.document.revisions.items.length, 0);
    assert.equal(reviewed.document.elements[payment.index].text, payment.text);
    checks.scopedTrackedReplacementAndRejectAll = true;

    const clause = reviewed.document.elements.find(p => p.text?.startsWith('第九条'));
    const removed = await execute([{ op:'delete_paragraph', paragraph:clause.index, expectedText:clause.text }]);
    assert.ok(removed.document.revisions.items.some(r => r.type === 'delete' && r.text === clause.text));
    const adjacent = await run.snapshot('tracked-paragraph-deletion', active);
    const savedDeletions = JSON.parse(python(
        'import json,sys,zipfile; from lxml import etree; root=etree.fromstring(zipfile.ZipFile(sys.argv[1]).read("word/document.xml")); print(json.dumps(["".join(n.xpath(".//w:delText/text()",namespaces={"w":root.nsmap["w"]})) for n in root.xpath(".//w:del",namespaces={"w":root.nsmap["w"]})]))', adjacent));
    assert.ok(savedDeletions.includes(clause.text));
    const accepted = await execute([{ op:'accept_revision', revisionId:'all', expected:removed.document.revisions.allExpected }]);
    assert.equal(accepted.document.revisions.items.length, 0);
    assert.ok(!accepted.document.elements.some(p => p.text?.includes(clause.text)));
    checks.nativeParagraphDeletionAndAcceptAll = true;
    assert.ok(Object.values(checks).every(Boolean), JSON.stringify(checks));
    await run.save('result.json', { passed:true, checks });
} catch (error) {
    if (active && !active.page.isClosed()) await active.page.screenshot({ path:path.join(run.evidence,'failed.png') }).catch(() => {});
    await run.save('result.json', { passed:false, checks, error:error.message });
    throw error;
} finally {
    await run.close();
}
