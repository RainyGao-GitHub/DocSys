import assert from 'node:assert/strict';
import path from 'node:path';
import { live, python } from './word-handoff-live.mjs';

const [output, mode] = process.argv.slice(2);
const run = await live(output, 'docx');
const fixture = path.join(run.evidence, 'source.docx');
const acceptance = new URL('../acceptance/', import.meta.url).pathname;
let session;

async function reopen() {
    await session.page.close();
    await run.waitClosed();
    session = await run.open();
}
async function edit(ops, editor = session) {
    const result = await editor.command({action:'exec', ops});
    assert.ok(result.complete, JSON.stringify(result.results));
    return result;
}
function decision(op, revision) {
    return {op, revisionId:revision.id, expected:revision.expected, revisionText:revision.text};
}
async function inspect(label, baseline, expected, removed = [], updated = {}) {
    const file = await run.snapshot(label, session);
    const checks = JSON.parse(python(String.raw`
from copy import deepcopy
import json, sys
sys.path.insert(0, sys.argv[1])
from office_round_checks import contract_state
before, after = map(contract_state, sys.argv[2:4])
request = json.loads(sys.argv[4])
expected, removed, updated = (request[key] for key in ('expected','removed','updated'))
comments = [deepcopy(c) for c in before['comments'] if c['text'] not in removed]
for comment in comments:
    comment.update(updated.get(comment['text'], {}))
if expected and 'from' in expected:
    i = expected['paragraph']
    diff = len(expected['to']) - len(expected['from'])
    for c in comments:
        for marker in c['markers']:
            if marker[1] == i and marker[0] != 'commentRangeStart':
                marker[2] += diff
    for paragraph in before['paragraphs']:
        paragraph['markers'] = []
    for paragraph in after['paragraphs']:
        paragraph['markers'] = []
    wanted = before['paragraphs'][i]['plain'].replace(expected['from'], expected['to'])
    before['paragraphs'][i]['plain'] = wanted
    before['paragraphs'][i]['final'] = wanted
    before['paragraphs'][i]['original'] = wanted
    before['paragraphs'][i]['runs'] = after['paragraphs'][i]['runs']
elif expected:
    i = expected['paragraph']
    before['revisions'] = [r for r in before['revisions'] if r['paragraph'] != i]
    for key in ('plain','final','original'):
        before['paragraphs'][i][key] = expected['text']
    before['paragraphs'][i]['runs'] = after['paragraphs'][i]['runs']
for state in (before, after):
    for revision in state['revisions']:
        revision.pop('id')
    for comment in state['comments']:
        comment['markers'].sort()
before['comments'] = sorted(comments, key=lambda c:c['text'])
for comment in before['comments']:
    comment['markers'].sort()
print(json.dumps({key:before[key] == after[key] for key in before}))`, acceptance, baseline, file, JSON.stringify({expected, removed, updated})));
    await run.save(label + '-checks.json', checks);
    assert.ok(Object.values(checks).every(Boolean), JSON.stringify(checks));
}

try {
    python('import sys;sys.path.insert(0,sys.argv[1]);from office_round_fixtures import contract_review;contract_review(sys.argv[2],"青禾运营")', acceptance, fixture);
    if (mode === 'comments') python(String.raw`
from docx import Document
from docx.oxml.ns import qn
from lxml import etree
import sys
d = Document(sys.argv[1])
p = d.paragraphs[5]
w14 = 'http://schemas.microsoft.com/office/word/2010/wordml'
w15 = 'http://schemas.microsoft.com/office/word/2012/wordml'
rel = next(r for r in d.part.rels.values() if r.reltype.endswith('/commentsExtended'))
root = etree.fromstring(rel.target_part.blob)
for i, value in enumerate(('财务留存','法务复和'),5):
    c = d.add_comment(p.runs, value, author='法务')
    c._element.set(qn('w:date'),'2026-11-21T02:30:00Z')
    identity = f'{i:08X}'
    c.paragraphs[-1]._p.set(f'{{{w14}}}paraId', identity)
    etree.SubElement(root, f'{{{w15}}}commentEx', {f'{{{w15}}}paraId':identity,f'{{{w15}}}done':'0'})
rel.target_part._blob = etree.tostring(root)
d.save(sys.argv[1])`, fixture);
    await run.upload(fixture);
    session = await run.open();
    const before = await session.read();
    if (mode === 'comments') {
        const paragraph = before.elements.find(p => p.text?.includes('十个工作日'));
        const [client, finance, legal] = ['验收意见可以通过电子邮件出具吗？','财务留存','法务复和'].map(text => before.comments.find(c => c.text === text));
        const target = c => ({commentId:c.id, expected:c.expected, commentText:c.text});
        const batch = await edit([
            {op:'replace_text', paragraph:paragraph.index,expectedText:paragraph.text,find:'十个',replace:'十五个'},
            {op:'resolve_comment', ...target(client),resolved:true},
            {op:'delete_comment', ...target(finance)},
            {op:'edit_comment', ...target(legal),text:'法务复核'}
        ]);
        const expected = {paragraph:paragraph.index, from:'十个', to:'十五个'};
        const updated = {[client.text]:{resolved:true},[legal.text]:{text:'法务复核'}};
        await inspect('saved', fixture, expected, [finance.text], updated);
        await reopen();
        await inspect('reopened', fixture, expected, [finance.text], updated);
        await session.page.screenshot({path:path.join(run.evidence,'reopened.png')});
    } else {
        const accepted = await edit([decision('accept_revision',before.revisions.items.find(r => r.type === 'insert'))]);
        const clause = accepted.document.elements.find(p => p.text?.startsWith('第七条'));
        const prepared = await edit([{op:'set_track_changes',enabled:true,expected:before.trackChanges.expected},
            {op:'replace_text',paragraph:clause.index,expectedText:clause.text,find:'三年',replace:'五年'}]);
        const [five, three] = ['五','三'].map(text => prepared.document.revisions.items.find(r => r.text === text));
        assert.equal(five.location.bodyIndex, clause.index);
        assert.equal(three.location.bodyIndex, clause.index);
        const tracked = await run.snapshot('before-decisions',session);
        const actions = {reject:['reject_revision','reject_revision'],accept:['accept_revision','accept_revision'],mixed:['reject_revision','accept_revision']}[mode];
        const targets = [five,three].map((r,i) => decision(actions[i],r));
        const batch = await edit(targets);
        assert.deepEqual(batch.results.flatMap(r=>r.revisionIds), [five.id,three.id]);
        const expected = {paragraph:clause.index,text:clause.text.replace('三年', {reject:'三年',accept:'五年',mixed:'年'}[mode])};
        await inspect('saved', tracked, expected);
        await reopen();
        await inspect('reopened', tracked, expected);
        await session.page.screenshot({path:path.join(run.evidence,'reopened.png')});
        if (mode === 'reject') {
            const prior = await session.read();
            const stale = decision('reject_revision', prior.revisions.items.find(r => r.text === '五'));
            const peer = await run.open(true);
            const peerState = await peer.read();
            await edit([decision('accept_revision', peerState.revisions.items.find(r => r.text === '五'))], peer);
            let updated;
            for (let attempt = 0; attempt < 30; attempt++) {
                updated = await session.read();
                if (!updated.revisions.items.some(r => r.text === '五')) break;
                await session.page.waitForTimeout(150);
            }
            assert.ok(!updated.revisions.items.some(r => r.text === '五'), 'Peer decision did not reach the first editor');
            const conflict = await session.command({action:'exec',ops:[stale]});
            assert.equal(conflict.results[0].code,'CONFLICT');
            assert.deepEqual(conflict.document.revisions, updated.revisions);
            await peer.page.close();
        }
    }
    await run.save('result.json', {passed:true});
} catch (error) {
    await run.save('result.json', {passed:false,error:error.message});
    if (session && !session.page.isClosed()) await session.page.screenshot({path:path.join(run.evidence,'failed.png')});
    throw error;
} finally { await run.close(); }
