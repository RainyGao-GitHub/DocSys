import fs from 'node:fs/promises';
import path from 'node:path';
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { pathToFileURL } from 'node:url';

const [instance, runtime, requestPath] = process.argv.slice(2);
const info = JSON.parse(await fs.readFile(path.join(instance, 'instance.json'), 'utf8'));
assert.equal(info.base_url, 'http://127.0.0.1:8102/DocSystem');
const request = JSON.parse(await fs.readFile(requestPath, 'utf8'));
const users = JSON.parse(await fs.readFile(path.join(instance, 'private/credentials.json'), 'utf8'));
process.env.PLAYWRIGHT_BROWSERS_PATH = path.join(runtime, 'browsers');
const { chromium } = await import(pathToFileURL(path.join(runtime, 'node_modules/playwright-core/index.mjs')));
const browser = await chromium.launch({ headless: true });
const context = await browser.newContext({ viewport: { width: 1440, height: 1000 } });
const base = info.base_url;
async function api(route, form, client = context) {
    const response = await client.request.post(base + route, { form });
    const body = await response.json();
    assert.equal(body.status, 'ok'); return body.data;
}
const target = request.target;
const evidence = label => path.join(instance, 'evidence', 'office-undo-' + request.label + '-' + label);
const login = (user, client) => api('/User/login.do', { userName: user.name,
    pwd: Buffer.from(user.password).toString('base64'), rememberMe: '0' }, client);
async function snapshot(label) {
    const response = await context.request.post(base + '/agent/office/snapshot', { form: target });
    const result = await response.json();
    assert.equal(result.success, true, result.message);
    assert.equal(result.data.repositoryStale, false);
    const bytes = Buffer.from(result.data.snapshotBase64, 'base64');
    await fs.writeFile(evidence(label) + '.docx', bytes);
    return bytes;
}
function paragraphs(bytes) {
    const code = [
        'import io, json, sys, zipfile',
        'from xml.etree import ElementTree as ET',
        'with zipfile.ZipFile(io.BytesIO(sys.stdin.buffer.read())) as doc:',
        '    root = ET.fromstring(doc.read("word/document.xml"))',
        'print(json.dumps(["".join(t.text or "" for t in p.findall(".//{*}t")) for p in root.findall("./{*}body/{*}p")]))'
    ].join('\n');
    const read = spawnSync('python3', ['-c', code], { input: bytes, encoding: 'utf8' });
    assert.equal(read.status, 0, read.stderr);
    return JSON.parse(read.stdout);
}
async function saveLaterEdit() {
    const peer = await browser.newContext({ viewport: { width: 1440, height: 1000 } });
    const user = await login(users.user, peer);
    const rights = { userId: user.id, reposId: target.vid, isAdmin: 0, access: 1,
        editEn: 1, addEn: 0, deleteEn: 0, downloadEn: 1, heritable: 1 };
    await api('/Repos/configReposAuth.do', rights);
    await api('/Repos/configDocAuth.do', { ...rights, docId: 0, pid: 0, path: '', name: '', level: 0, type: 2 });
    const link = await api('/Bussiness/getDocOfficeLink.do', { reposId: target.vid, path: target.path,
        name: target.name, preview: 'office', urlStyle: 'REST' }, peer);
    const human = await peer.newPage();
    const pluginRoot = base + '/web/static/office-editor/sdkjs-plugins/docsys-p0/';
    const config = { documentType: 'word', type: 'desktop', width: '100%', height: '100%',
        document: { fileType: 'docx', title: target.name, key: String(link.key),
            url: new URL(link.fileLink, base + '/').href, permissions: { edit: true } },
        editorConfig: { mode: 'edit', lang: 'en', callbackUrl: new URL(link.saveFileLink, base + '/').href,
            user: { id: String(link.userId), name: users.user.name }, coEditing: { mode: 'fast', change: false },
            plugins: { pluginsData: [pluginRoot + 'config.json'], autostart: ['asc.{CE7B2F38-9AB6-470F-9E60-E1C82F964AB0}'] } } };
    await human.route(base + '/undo-human.html', route => route.fulfill({ contentType: 'text/html',
        body: '<html><head><style>html,body,#editor{height:100%;margin:0}</style></head><body><div id="editor"></div>'
            + '<script src="' + base + '/web/static/office-editor/web-apps/apps/api/documents/api.js"></script><script>var c='
            + JSON.stringify(config).replaceAll('<', '\\u003c')
            + ';c.events={onDocumentReady:function(){window.ready=true;}};new DocsAPI.DocEditor("editor",c);</script></body></html>' }));
    await human.goto(base + '/undo-human.html');
    await human.waitForFunction(() => window.ready === true, undefined, { timeout: 45000 });
    let plugin;
    for (let i = 0; i < 150; i++) {
        plugin = human.frames().find(frame => frame.url().startsWith(pluginRoot));
        if (plugin && await plugin.evaluate(() => window.p0?.ready).catch(() => false)) break;
        await human.waitForTimeout(100);
    }
    assert.ok(plugin);
    const command = op => plugin.evaluate(op => window.p0.command(op), op);
    const editor = human.frames().find(frame => frame.url().includes('/documenteditor/main/index.html'));
    await command({ action: 'select', index: 0 });
    await editor.locator('#area_id').focus();
    await human.keyboard.press('ArrowLeft');
    await human.keyboard.type(request.marker);
    for (let i = 0; i < 50; i++) {
        if ((await command({ action: 'read' }))[0].text.includes(request.marker)) break;
        await human.waitForTimeout(100);
    }
    assert.ok((await command({ action: 'read' }))[0].text.includes(request.marker));
    await editor.evaluate(() => window.editor.asc_Save(true));
    await editor.waitForFunction(() => window.editor.P8 && !window.editor.isDocumentModified());
    await peer.close();
    const saved = await snapshot('before-cancel');
    assert.ok(paragraphs(saved)[0].includes(request.marker), 'The later edit must reach the saved file');
    return saved;
}
try {
    await login(users.admin, context);
    const beforeCancel = request.conflict && await saveLaterEdit();
    const chat = await context.newPage();
    await chat.goto(base + '/web/agent/index.html?chatSessionId=' + encodeURIComponent(request.sid));
    await chat.locator('#appContainer.active').waitFor();
    await chat.locator('.session-item[data-id="' + request.sid + '"]').waitFor({ state: 'attached' });
    if (!(await chat.locator('.session-item[data-id="' + request.sid + '"]').getAttribute('class')).includes('active')) {
        await chat.locator('#sessionToggleBtn').click();
        await chat.locator('.session-item[data-id="' + request.sid + '"]').click();
    }
    const undo = chat.getByRole('button', { name: '撤销 AI 本轮修改', exact: true }).last();
    const undoUrl = base + '/agent/sessions/' + encodeURIComponent(request.sid) + '/office/undo/' + encodeURIComponent(request.runId);
    const responseFor = url => chat.waitForResponse(r => r.url() === url && r.request().method() === 'POST');
    const submitConflict = async accept => {
        const dialog = chat.waitForEvent('dialog');
        const conflictResponse = responseFor(undoUrl);
        const forceResponse = accept && responseFor(undoUrl + '?force=true');
        const click = undo.click();
        const question = await dialog;
        const message = question.message();
        if (accept) await question.accept(); else await question.dismiss();
        await click;
        assert.equal(question.type(), 'confirm');
        assert.ok(message.includes(users.user.name), message);
        const conflict = await (await conflictResponse).json();
        assert.equal(conflict.success, false, JSON.stringify(conflict));
        assert.equal(conflict.errorCode, 'CONFLICT');
        const file = conflict.data.conflicts.find(({ target: item }) =>
            String(item.vid) === String(target.vid) && item.path === target.path && item.name === target.name);
        assert.ok(file?.laterEdits.some(edit => edit.user === users.user.name && edit.time > 0), JSON.stringify(conflict));
        await fs.writeFile(evidence(accept ? 'confirm-dialog' : 'cancel-dialog') + '.txt', message);
        if (accept) return (await forceResponse).json();
    };
    let restored;
    if (request.conflict) {
        let forced = false;
        const recordForce = req => { if (req.url() === undoUrl + '?force=true' && req.method() === 'POST') forced = true; };
        chat.on('request', recordForce);
        await submitConflict(false);
        await undo.waitFor();
        assert.equal(await undo.isEnabled(), true);
        assert.deepEqual(await snapshot('after-cancel'), beforeCancel);
        assert.equal(forced, false);
        chat.off('request', recordForce);
        restored = await submitConflict(true);
    } else {
        const [response] = await Promise.all([responseFor(undoUrl), undo.click()]);
        restored = await response.json();
    }
    assert.equal(restored.success, true, JSON.stringify(restored));
    const after = paragraphs(await snapshot('restored'));
    assert.equal(after[0], request.original);
    if (request.conflict) {
        assert.deepEqual(after.slice(1), paragraphs(beforeCancel).slice(1));
        assert.ok(after.every(text => !text.includes(request.marker)));
    }
    const acknowledged = chat.getByRole('button', { name: '已撤销 AI 本轮修改', exact: true }).last();
    await acknowledged.waitFor();
    await chat.reload();
    await chat.locator('#appContainer.active').waitFor();
    await acknowledged.scrollIntoViewIfNeeded();
    assert.equal(await acknowledged.isDisabled(), true);
    await chat.screenshot({ path: path.join(instance, 'evidence/office-undo-' + request.label + '.png'), fullPage: true, animations: 'disabled' });
    console.log(JSON.stringify({ passed: true, conflict: !!request.conflict, restored: true, historyButtonRestored: true }));
} finally { await context.close(); await browser.close(); }
