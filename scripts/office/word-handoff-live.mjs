import fs from 'node:fs/promises';
import path from 'node:path';
import os from 'node:os';
import assert from 'node:assert/strict';
import { pathToFileURL } from 'node:url';
import { createHash } from 'node:crypto';
import { spawnSync } from 'node:child_process';

export async function live(output, format, adapter) {
    // A git worktree has its own instance; without DOCSYS_BASE its tests would write into the live 8100 instance.
    if (!process.env.DOCSYS_BASE && (await fs.stat(new URL('../../.git', import.meta.url))).isFile())
        throw new Error('This is a worktree: set DOCSYS_BASE to its own instance before running live tests.');
    const evidence = await fs.mkdtemp(path.join(path.resolve(output), format + '-'));
    console.log('Evidence:', evidence);
    const runtime = path.join(os.homedir(), '.local/share/docsys-dev/browser-runtime');
    process.env.PLAYWRIGHT_BROWSERS_PATH ||= path.join(runtime, 'browsers');
    const { chromium } = await import(pathToFileURL(path.join(runtime, 'node_modules/playwright-core/index.mjs')));
    const browser = await chromium.launch();
    const context = await browser.newContext({ viewport: { width:1440, height:1000 } });
    context.setDefaultTimeout(30000);
    const base = process.env.DOCSYS_BASE || 'http://127.0.0.1:8100/DocSystem';
    const root = base + '/web/static/office-editor/sdkjs-plugins/docsys-ai/';
    const guid = 'asc.{57B4EFC7-45BD-421F-B953-E73060B190F7}';
    const type = { docx:'word', xlsx:'cell', pptx:'slide' }[format];
    const editorPath = { word:'documenteditor', cell:'spreadsheeteditor', slide:'presentationeditor' }[type];
    const target = { reposId:1, path:'', name:'handoff-review-' + path.basename(evidence) + '.' + format };
    const ref = () => ({ vid:target.reposId, path:target.path, name:target.name });
    const save = (file, data) => fs.writeFile(path.join(evidence, file), JSON.stringify(data, null, 2));
    async function api(route, form) {
        const response = await context.request.post(base + route, { form });
        const body = await response.json();
        if (body.status !== 'ok' && body.success !== true) throw Object.assign(new Error(route + ' ' + (body.code || body.errorCode || '')), { code:body.code || body.errorCode });
        return body.data;
    }
    async function login() {
        const credentials = JSON.parse(await fs.readFile(path.join(os.homedir(), '.local/share/docsys-dev/credentials.json'), 'utf8'));
        await api('/User/login.do', { userName:credentials.username, pwd:Buffer.from(credentials.password).toString('base64'), rememberMe:'0' });
    }
    async function upload(file, commitMsg) {
        await login();
        const buffer = await fs.readFile(file);
        const response = await context.request.post(base + '/Doc/uploadDoc.do', { multipart:{ ...target, reposId:String(target.reposId),
            ...(commitMsg ? {commitMsg} : {}),
            type:'1', size:String(buffer.length), uploadFile:{ name:target.name, mimeType:'application/octet-stream', buffer } } });
        assert.equal((await response.json()).status, 'ok');
    }
    async function open(peer = false) {
        const link = await api('/Bussiness/getDocOfficeLink.do', { ...target, preview:'office', urlStyle:'REST' });
        const page = await context.newPage();
        page.on('pageerror', error => {
            fs.appendFile(path.join(evidence, 'page-errors.log'), String(error.stack || error.message).replace(/https?:[^ )]+/g, '[URL]') + String.fromCharCode(10)).catch(() => {});
        });
        if (adapter) await page.route(root + (type === 'cell' ? 'spreadsheet.js' : 'plugin.js'), route => route.fulfill({ contentType:'text/javascript', body:adapter }));
        const config = { documentType:type, type:'desktop', width:'100%', height:'100%',
            document:{ fileType:format, title:target.name, key:String(link.key), url:new URL(link.fileLink, base + '/').href, permissions:{ edit:true } },
            editorConfig:{ mode:'edit', lang:'zh-CN', user:{ id:peer ? '2' : String(link.userId), name:peer ? '财务复核' : '青禾运营' },
                callbackUrl:new URL(link.saveFileLink, base + '/').href, coEditing:{ mode:'fast', change:false },
                plugins:{ pluginsData:[root + 'config.json'], autostart:[guid] } } };
        await page.route('**/handoff-review.html', route => route.fulfill({ contentType:'text/html', body:'<!doctype html><meta charset="utf-8"><style>html,body,#editor{height:100%;margin:0}</style><div id="editor"></div><script src="' + base + '/web/static/office-editor/web-apps/apps/api/documents/api.js"></script><script>var c=' + JSON.stringify(config).replaceAll('<', String.fromCharCode(92) + 'u003c') + ';c.events={onDocumentReady:function(){window.ready=true}};new DocsAPI.DocEditor("editor",c);</script>' }));
        await page.goto(base + '/handoff-review.html');
        await page.waitForFunction(() => window.ready, undefined, { timeout:45000 });
        let plugin;
        for (let attempt = 0; attempt < 200; attempt++) {
            plugin = page.frames().find(frame => frame.url().startsWith(root));
            if (plugin && await plugin.evaluate(() => window.docsysAI?.ready).catch(() => false)) break;
            await page.waitForTimeout(100);
        }
        assert.ok(plugin && await plugin.evaluate(() => window.docsysAI?.ready), 'Editor plugin did not initialize');
        const editor = page.frames().find(f => f.url().includes('/' + editorPath + '/main/'));
        assert.ok(editor);
        const editorInstance = String(Math.random());
        async function command(request) {
            const imageKeys = {};
            if (['word','cell'].includes(type) && ['read','exec'].includes(request.action)) {
                const sources = await plugin.evaluate(documentType => Promise.race([window.docsysAI.command({ action:'image_sources', documentType }), new Promise((_, reject) => setTimeout(() => reject(Error('IMAGE_SOURCES_TIMEOUT')), 20000))]), type);
                for (const {source, url} of sources.images) {
                    const bytes = url.startsWith('data:') ? Buffer.from(url.split(',')[1], 'base64')
                        : await (await context.request.get(new URL(url, base + '/').href)).body();
                    const mime = bytes[0] === 137 ? 'png' : 'jpeg';
                    imageKeys[source] = { hash:createHash('sha256').update(bytes).digest('hex'), dataUrl:'data:image/' + mime + ';base64,' + bytes.toString('base64') };
                }
            }
            const result = await plugin.evaluate(request => {
                let timer;
                return Promise.race([window.docsysAI.command(request), new Promise((_, reject) => {
                    timer = setTimeout(() => reject(Error('COMMAND_TIMEOUT')), 20000);
                })]).finally(() => clearTimeout(timer));
            }, { ...request, imageKeys:{...imageKeys,...request.imageKeys}, editorInstance, documentType:type });
            await fs.appendFile(path.join(evidence, 'commands.jsonl'), JSON.stringify({ peer, request, result }) + '\n');
            return result;
        }
        return { page, editor, command, read:(sheet, range) => command({ action:'read', sheet, range }) };
    }
    async function snapshot(label, session) {
        await session.editor.evaluate(() => (window.editor || window.Asc.editor).asc_Save(true));
        await session.editor.waitForFunction(() => {
            const api = window.editor || window.Asc.editor;
            return api.P8 === true && !(window.editor ? api.isDocumentModified() : api.asc_isDocumentModified()) && !window.AscCommon.History.L1();
        }, undefined, { timeout:35000 });
        const receipt = await api('/agent/office/snapshot', ref());
        const buffer = Buffer.from(receipt.snapshotBase64, 'base64');
        assert.equal(createHash('sha256').update(buffer).digest('hex'), receipt.sha256);
        const file = path.join(evidence, label + '.' + format);
        await fs.writeFile(file, buffer);
        delete receipt.snapshotBase64;
        await save(label + '-receipt.json', receipt);
        return file;
    }
    async function waitClosed() {
        for (let attempt = 0; attempt < 60; attempt++) {
            const state = await api('/agent/office/document-state', ref()).catch(error => { if (error.code !== 'OFFICE_BUSY') throw error; });
            if (state?.source === 'REPOSITORY_FILE' && state.editing.editors === 0 && state.repositoryUpdated) return;
            await new Promise(resolve => setTimeout(resolve, 500));
        }
        assert.fail('Closed editors did not persist to the repository');
    }
    return { evidence, target, save, login, api, upload, open, snapshot, waitClosed, close:() => browser.close() };
}

export function python(code, ...args) {
    const result = spawnSync(process.env.DOCSYS_ACCEPTANCE_PYTHON || 'python3', ['-c', code, ...args], { encoding:'utf8' });
    assert.equal(result.status, 0, result.stderr);
    return result.stdout;
}
