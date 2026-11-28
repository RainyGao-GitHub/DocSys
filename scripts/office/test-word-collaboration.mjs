import fs from 'node:fs/promises';
import path from 'node:path';
import os from 'node:os';
import assert from 'node:assert/strict';
import { pathToFileURL } from 'node:url';
import { createHash } from 'node:crypto';
import { spawnSync } from 'node:child_process';

// Route a local adapter into a disposable document; leave deployed assets unchanged.
const [output = os.tmpdir()] = process.argv.slice(2);
const runtime = path.join(os.homedir(), '.local/share/docsys-dev/browser-runtime');
process.env.PLAYWRIGHT_BROWSERS_PATH = path.join(runtime, 'browsers');
const { chromium } = await import(pathToFileURL(path.join(runtime, 'driver/package/index.mjs')));
const evidence = await fs.mkdtemp(path.join(path.resolve(output), 'word-collaboration-'));
const source = await fs.readFile(new URL('../../WebRoot/web/static/sdkjs-plugins/docsys-ai/plugin.js', import.meta.url), 'utf8');
const base = process.env.DOCSYS_BASE || 'http://127.0.0.1:8100/DocSystem';
const pluginRoot = base + '/web/static/sdkjs-plugins/docsys-ai/';
const guid = 'asc.{57B4EFC7-45BD-421F-B953-E73060B190F7}';
const target = { reposId: 1, path: '', name: 'qinghe-word-collaboration-' + Date.now() + '.docx' };
const browser = await chromium.launch({ headless: true });
const context = await browser.newContext({ viewport: { width: 1440, height: 1000 } });
const report = { target, sourceSHA256: createHash('sha256').update(source).digest('hex'), scope: 'DISTINCT_HUMAN_AND_AI_WORD_EDITORS_NO_MODEL', passed: false };
let page, plugin, editor, editorInstance;
async function api(route, form) {
    const response = await context.request.post(base + route, { form });
    const body = await response.json();
    assert.ok(body.status === 'ok' || body.success === true, route + ': ' + JSON.stringify(body));
    return body.data;
}
async function open(participant = 'human') {
    editorInstance = participant + ':' + String(Math.random());
    const link = await api('/Bussiness/getDocOfficeLink.do', { ...target, preview: 'office', urlStyle: 'REST' });
    page = await context.newPage();
    page.on('pageerror', error => (report.pageErrors ||= []).push(error.message));
    await page.route(pluginRoot + '**', async route => {
        const file = new URL(route.request().url()).pathname.split('/').pop();
        if (file === 'plugin.js') return route.fulfill({ contentType: 'text/javascript', body: source });
        if (file === 'config.json') return route.fulfill({ contentType: 'application/json', body: JSON.stringify({ name: 'Word collaboration test', guid, variations: [{ description: 'Word collaboration test', url: 'index.html', icons: [], EditorsSupport: ['word'], isVisual: false, isViewer: false, isModal: false, isInsideMode: false, initDataType: 'none', initData: '', buttons: [] }] }) });
        if (file === 'index.html') return route.fulfill({ contentType: 'text/html', body: '<script src="../../office-editor/sdkjs-plugins/v1/plugins.js"></script><script src="plugin.js"></script>' });
        return route.continue();
    });
    const config = { documentType: 'word', type: 'desktop', width: '100%', height: '100%',
        document: { fileType: 'docx', title: target.name, key: String(link.key), url: new URL(link.fileLink, base + '/').href, permissions: { edit: true } },
        editorConfig: { mode: 'edit', lang: 'zh-CN', user: participant === 'human' ? { id:String(link.userId), name:'青禾运营' }
            : { id:'2', name:'运营助手' }, callbackUrl: new URL(link.saveFileLink, base + '/').href,
            coEditing: { mode: 'fast', change: false }, plugins: { pluginsData: [pluginRoot + 'config.json'], autostart: [guid] } } };
    await page.route('**/word-collaboration.html', route => route.fulfill({ contentType: 'text/html', body: '<!doctype html><meta charset="utf-8"><style>html,body,#editor{height:100%;margin:0}</style><div id="editor"></div><script src="' + base + '/web/static/office-editor/web-apps/apps/api/documents/api.js"></script><script>var c=' + JSON.stringify(config).replaceAll('<', '\\u003c') + ';c.events={onDocumentReady:function(){window.ready=true}};new DocsAPI.DocEditor("editor",c);</script>' }));
    await page.goto(base + '/word-collaboration.html');
    await page.waitForFunction(() => window.ready, undefined, { timeout: 45000 });
    for (let i = 0; i < 150; i++) {
        plugin = page.frames().find(frame => frame.url().startsWith(pluginRoot));
        if (plugin && await plugin.evaluate(() => window.docsysAI?.ready)) break;
        await page.waitForTimeout(100);
    }
    assert.ok(plugin && await plugin.evaluate(() => window.docsysAI?.ready));
    editor = page.frames().find(frame => frame.url().includes('/documenteditor/main/index.html'));
    return { page, editor, plugin, editorInstance, key:link.key };
}
async function command(request, session = { plugin, editorInstance }) {
    await fs.appendFile(path.join(evidence, 'commands.jsonl'), JSON.stringify({ participant:session.editorInstance, request }) + '\n');
    try {
        const result = await session.plugin.evaluate(async request => {
            let timer;
            try { return await Promise.race([window.docsysAI.command(request),
                new Promise((_, reject) => { timer = setTimeout(() => reject(Error('COMMAND_TIMEOUT')), 15000); })]); }
            finally { clearTimeout(timer); }
        }, { ...request, editorInstance:session.editorInstance, documentType:'word', imageKeys:{} });
        await fs.appendFile(path.join(evidence, 'commands.jsonl'), JSON.stringify({ action:request.action, result }) + '\n');
        return result;
    } catch (error) {
        await fs.appendFile(path.join(evidence, 'commands.jsonl'), JSON.stringify({ action:request.action, error:error.message }) + '\n');
        throw error;
    }
}
async function snapshot(label, session = { editor }) {
    await session.editor.evaluate(() => window.editor.asc_Save(true));
    await session.editor.waitForFunction(() => window.editor.P8 === true && !window.editor.isDocumentModified() && !window.AscCommon.History.L1(), undefined, { timeout: 30000 });
    const receipt = await api('/agent/office/snapshot', { vid: target.reposId, path: target.path, name: target.name });
    const bytes = Buffer.from(receipt.snapshotBase64, 'base64');
    assert.equal(createHash('sha256').update(bytes).digest('hex'), receipt.sha256);
    await fs.writeFile(path.join(evidence, label + '.docx'), bytes);
    delete receipt.snapshotBase64;
    await fs.writeFile(path.join(evidence, label + '-receipt.json'), JSON.stringify(receipt, null, 2));
}

const reminder = '交接提醒：周四下班前提交巡检汇总。';
const updated = '交接提醒：周五中午前汇总异常清单。';
const paragraphs = ['青禾运营｜11 月交接', '本周值班记录', reminder, '下周排班参考：异常由仓配同事汇总。', '上周交接留档', reminder,
    '附件交接人：林凡。', '一号仓交接标记：📦 完成登记。', ...Array.from({ length:2 }, () => ['排班说明', '现场交接待复核', '留档说明']).flat()];
const expected = paragraphs.map((text, i) => i === 2 ? updated : text);
function python(code, args) {
    const result = spawnSync('python3', ['-c', code, ...args], { encoding:'utf8' });
    assert.equal(result.status, 0, result.stdout + result.stderr);
    return result.stdout;
}
function fixture(file) {
    python(
        'import sys,zipfile,json,html\n' +
        'p="".join("<w:p><w:r><w:t>"+html.escape(t)+"</w:t></w:r></w:p>" for t in json.loads(sys.argv[2]))\n' +
        'with zipfile.ZipFile(sys.argv[1],"w",zipfile.ZIP_DEFLATED) as z:\n' +
        ` z.writestr("[Content_Types].xml",'<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/></Types>')\n` +
        ` z.writestr("_rels/.rels",'<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/></Relationships>')\n` +
        ` z.writestr("word/document.xml",'<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body>'+p+'<w:sectPr/></w:body></w:document>')`,
        [file, JSON.stringify(paragraphs)]);
}
function verifySaved(label, values) {
    const actual = python('import sys,zipfile,json,xml.etree.ElementTree as E\n' +
        'w="{http://schemas.openxmlformats.org/wordprocessingml/2006/main}"\n' +
        'root=E.fromstring(zipfile.ZipFile(sys.argv[1]).read("word/document.xml"))\n' +
        'print(json.dumps(["".join(t.text or "" for t in p.iter(w+"t")) for p in root.findall(w+"body/"+w+"p")]))',
        [path.join(evidence, label + '.docx')]);
    assert.deepEqual(JSON.parse(actual), values, label);
}
async function highlight(index, start, end, session = { editor }, backwards = false) {
    // Word's own canvas selection, with the SDK endpoint using inclusive character indices.
    await session.editor.evaluate(({ index, start, end, backwards }) => {
        const doc = window.g_asc_plugins.api.GetDocument();
        doc.RemoveSelection();
        const range = doc.GetElement(index).GetRange(start, end - 1);
        if (backwards) [range.ta, range.sa] = [range.sa, range.ta];
        range.Select();
    }, { index, start, end, backwards });
}
async function caret() { await editor.evaluate(() => window.g_asc_plugins.api.GetDocument().RemoveSelection()); }
async function texts(session) { return (await command({ action:'read' }, session)).elements.map(item => item.text); }
async function waitForTexts(session, expected) {
    for (let attempt = 0; attempt < 30; attempt++) {
        const actual = await texts(session);
        if (JSON.stringify(actual) === JSON.stringify(expected)) return;
        await session.page.waitForTimeout(100);
    }
    assert.deepEqual(await texts(session), expected);
}
try {
    console.log('Evidence:', evidence);
    const credentials = JSON.parse(await fs.readFile(path.join(os.homedir(), '.local/share/docsys-dev/credentials.json'), 'utf8'));
    await api('/User/login.do', { userName:credentials.username, pwd:Buffer.from(credentials.password).toString('base64'), rememberMe:'0' });
    const file = path.join(evidence, 'before.docx');
    fixture(file);
    verifySaved('before', paragraphs);
    const buffer = await fs.readFile(file);
    const upload = await (await context.request.post(base + '/Doc/uploadDoc.do', { multipart:{ reposId:'1', path:'',
        name:target.name, type:'1', size:String(buffer.length), uploadFile:{ name:target.name,
            mimeType:'application/vnd.openxmlformats-officedocument.wordprocessingml.document', buffer } } })).json();
    assert.equal(upload.status, 'ok', JSON.stringify(upload));
    const human = await open();
    assert.deepEqual(await texts(), paragraphs);
    await assert.rejects(command({ action:'selection' }), /NO_SELECTION/);
    await editor.evaluate(() => window.g_asc_plugins.api.GetDocument().GetRange(0, 30).Select());
    await assert.rejects(command({ action:'selection' }), /UNSUPPORTED_SELECTION/);
    const emoji = paragraphs[7].indexOf('📦');
    await highlight(7, emoji, emoji + 2, human, true);
    const reversed = await command({ action:'selection' }, human);
    assert.equal(reversed.preview, '📦 ');
    assert.deepEqual([reversed.anchor.start, reversed.anchor.end], [emoji, emoji + 3]);
    await highlight(9, 0, 4, human);
    const ambiguous = await command({ action:'selection' }, human);
    assert.equal(ambiguous.anchor.reopen, false);
    const start = reminder.indexOf('周四'), end = reminder.indexOf('。');
    await highlight(2, start, end);
    const picked = await command({ action:'selection' });
    assert.equal(picked.preview, reminder.slice(start,end));
    assert.equal(picked.anchor.start, start);
    assert.equal(picked.anchor.end, end);
    await highlight(3, 0, 6);
    const reference = await command({ action:'selection' });
    assert.equal(reference.preview, paragraphs[3].slice(0,6));
    await caret();
    await assert.rejects(command({ action:'selection' }), /NO_SELECTION/);
    const ai = await open('ai');
    assert.equal(ai.key, human.key);
    assert.deepEqual(await texts(ai), paragraphs);
    await highlight(2, start, end, ai);
    const aiRange = await command({ action:'selection' }, ai);
    assert.notEqual(aiRange.anchor.epoch, picked.anchor.epoch);
    assert.deepEqual(aiRange.anchor.context, picked.anchor.context);
    report.distinctParticipantEpochs = true;
    await assert.rejects(command({ action:'locate', anchor:ambiguous.anchor }, ai), /ANCHOR_EXPIRED/);
    const op = { op:'set_paragraph_text', paragraph:2, expectedText:reminder, text:updated };
    const denied = await command({ action:'exec', targets:[picked.anchor], ops:[op, { ...op, paragraph:5 }] }, ai);
    assert.equal(denied.complete,false);
    assert.equal(denied.applied,0);
    assert.match(denied.results[0].code,/^SCOPE_/);
    assert.deepEqual(denied.changes, []);
    assert.deepEqual(await texts(ai), paragraphs);
    const sequential = await command({ action:'exec', targets:[picked.anchor], ops:[op,
        { ...op, expectedText:updated, text:reminder }] }, ai);
    assert.equal(sequential.applied, 0);
    assert.equal(sequential.results[0].code, 'SCOPE_MULTIPLE_TEXT_EDITS');
    assert.deepEqual(await texts(ai), paragraphs);
    const styleDenied = await command({ action:'exec', targets:[picked.anchor], ops:[
        { op:'set_text_format', paragraph:2, expectedText:reminder, bold:true }
    ] }, ai);
    assert.equal(styleDenied.applied, 0);
    assert.equal(styleDenied.results[0].code, 'SCOPE_VIOLATION');
    await ai.editor.evaluate(() => {
        const collaboration = window.g_asc_plugins.api.GetDocument().Document.Gd;
        const original = collaboration.r0b;
        collaboration.r0b = function (fast, callback) {
            collaboration.r0b = original;
            window.releaseWordScopeLock = () => callback(true);
        };
    });
    const racing = command({ action:'exec', targets:[picked.anchor], ops:[op] }, ai);
    await ai.editor.waitForFunction(() => typeof window.releaseWordScopeLock === 'function');
    await ai.editor.evaluate(() => window.releaseWordScopeLock());
    const refusedLock = await racing;
    assert.equal(refusedLock.applied, 0);
    assert.equal(refusedLock.results[0].code, 'CONFLICT_OR_BUSY');
    assert.deepEqual(await texts(ai), paragraphs);
    await ai.editor.evaluate(() => {
        const collaboration = window.g_asc_plugins.api.GetDocument().Document.Gd;
        const original = collaboration.r0b;
        collaboration.r0b = function (fast, callback) {
            collaboration.r0b = original;
            window.releaseWordScopeLock = () => original.call(collaboration, fast, callback);
        };
    });
    const contextRace = command({ action:'exec', targets:[picked.anchor], ops:[op] }, ai);
    await ai.editor.waitForFunction(() => typeof window.releaseWordScopeLock === 'function');
    const newReference = paragraphs[3] + '已确认。';
    const humanOp = { op:'set_paragraph_text', paragraph:3, expectedText:paragraphs[3], text:newReference };
    assert.equal((await command({ action:'exec', ops:[humanOp] }, human)).complete, true);
    await ai.editor.waitForFunction(value => window.g_asc_plugins.api.GetDocument().GetElement(3).GetText() === value, newReference);
    await ai.editor.evaluate(() => window.releaseWordScopeLock());
    const staleAfterLock = await contextRace;
    assert.equal(staleAfterLock.applied, 0);
    assert.equal(staleAfterLock.results[0].code, 'SCOPE_TARGET_EXPIRED');
    assert.equal((await texts(ai))[2], reminder);
    assert.equal((await command({ action:'exec', ops:[{ ...humanOp, expectedText:newReference, text:paragraphs[3] }] }, human)).complete, true);
    await waitForTexts(ai, paragraphs);
    const fit = await command({ action:'exec', targets:[picked.anchor], ops:[op] }, ai);
    assert.equal(fit.complete,true, JSON.stringify(fit.results));
    assert.equal(fit.changes.length,1);
    assert.equal(fit.changes[0].before, reminder.slice(start+1,end));
    assert.equal(fit.changes[0].after, updated.slice(start+1,-1));
    await waitForTexts(human, expected);
    const stale = await command({ action:'exec', targets:[picked.anchor], ops:[{ ...op, expectedText:updated, text:reminder }] }, ai);
    assert.equal(stale.applied, 0);
    assert.equal(stale.results[0].code, 'SCOPE_TARGET_EXPIRED');
    await assert.rejects(command({ action:'locate', anchor:picked.anchor }, human), /ANCHOR_EXPIRED/);
    assert.deepEqual(await command({ action:'locate', anchor:fit.changes[0].anchor }, human), { located:true });
    assert.equal((await command({ action:'selection' }, human)).preview, fit.changes[0].after);
    await human.page.screenshot({ path:path.join(evidence,'located.png') });
    await snapshot('after', ai);
    verifySaved('after', expected);
    await ai.page.close();
    await human.page.close();
    await open();
    assert.deepEqual(await texts(), expected);
    assert.deepEqual(await command({ action:'locate', anchor:fit.changes[0].anchor }), { located:true });
    assert.equal((await command({ action:'selection' })).preview, fit.changes[0].after);
    assert.equal(await editor.evaluate(() => editor.isDocumentModified()), false);
    const formatStart = updated.indexOf('周五'), formatEnd = updated.indexOf('。');
    await highlight(2, formatStart, formatEnd);
    const formatTarget = await command({ action:'selection' });
    const bold = await command({ action:'exec', targets:[formatTarget.anchor], ops:[{
        op:'set_text_format', paragraph:2, expectedText:updated, start:formatStart, end:formatEnd, bold:true
    }] });
    assert.equal(bold.complete, true, JSON.stringify(bold.results));
    assert.equal(bold.changes.length, 1);
    assert.match(bold.changes[0].after, /"bold":true/);
    assert.doesNotMatch(bold.changes[0].before, /"bold":true/);
    assert.deepEqual(report.pageErrors || [], []);
    report.passed = true;
} catch (error) {
    report.error = error.stack;
    process.exitCode = 1;
    if (page && !page.isClosed()) await page.screenshot({ path:path.join(evidence,'failed.png') }).catch(() => {});
    console.error(error);
} finally {
    await fs.writeFile(path.join(evidence, 'result.json'), JSON.stringify(report, null, 2));
    await browser.close();
}
