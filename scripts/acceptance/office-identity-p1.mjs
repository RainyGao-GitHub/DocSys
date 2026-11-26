import fs from 'node:fs/promises';
import path from 'node:path';
import { pathToFileURL } from 'node:url';
import { spawnSync } from 'node:child_process';

const [instance, runtime] = process.argv.slice(2);
const info = JSON.parse(await fs.readFile(path.join(instance, 'instance.json'), 'utf8'));
if (info.base_url !== 'http://127.0.0.1:8102/DocSystem' || !path.basename(instance).startsWith('docsys-acceptance-8102-')) throw new Error('Wrong isolated instance');
const users = JSON.parse(await fs.readFile(path.join(instance, 'private/credentials.json'), 'utf8'));
process.env.PLAYWRIGHT_BROWSERS_PATH = path.join(runtime, 'browsers');
const { chromium } = await import(pathToFileURL(path.join(runtime, 'node_modules/playwright-core/index.mjs')));
const browser = await chromium.launch({ headless: true });
const owner = await browser.newContext({ viewport: { width: 1440, height: 1000 } });
const ordinary = await browser.newContext();
const ai = await browser.newContext({ viewport: { width: 1440, height: 1000 } });
const base = info.base_url;
const report = { scope: 'REAL_SOURCE_BACKEND_IDENTITY_NO_MODEL', checks: {}, passed: false };
const pages = [];
async function post(context, route, form) {
    return (await context.request.post(base + route, { form, headers: { 'X-Requested-With': 'XMLHttpRequest' } })).json();
}
async function ok(context, route, form) {
    const body = await post(context, route, form);
    if (body.status !== 'ok') throw new Error('P1 API failed: ' + route + ' code=' + body.errorCode);
    return body;
}
async function open(context, link, displayedName) {
    const page = await context.newPage();
    pages.push(page);
    const config = {
        documentType: 'word', type: 'desktop', width: '100%', height: '100%',
        document: { fileType: 'docx', title: 'P1 identity acceptance', key: String(link.key), url: new URL(link.fileLink, base + '/').href, permissions: { edit: true } },
        editorConfig: { mode: 'edit', lang: 'en', callbackUrl: new URL(link.saveFileLink, base + '/').href,
            user: { id: String(link.userId), name: displayedName }, coEditing: { mode: 'fast', change: false },
            plugins: { pluginsData: [base + '/web/static/office-editor/sdkjs-plugins/docsys-p0/config.json'], autostart: ['asc.{CE7B2F38-9AB6-470F-9E60-E1C82F964AB0}'] } }
    };
    await page.route('**/p1-editor.html', route => route.fulfill({ contentType: 'text/html', body: '<html><head><meta charset="utf-8"><style>html,body,#editor{height:100%;margin:0}</style></head><body><div id="editor"></div><script src="' + base + '/web/static/office-editor/web-apps/apps/api/documents/api.js"></script><script>var config=' + JSON.stringify(config).replaceAll('<', '\\u003c') + ';config.events={onDocumentReady:function(){window.ready=true;}};window.editor=new DocsAPI.DocEditor("editor",config);</script></body></html>' }));
    await page.goto(base + '/p1-editor.html');
    await page.waitForFunction(() => window.ready === true, undefined, { timeout: 45000 });
    let plugin;
    for (let i = 0; i < 100; i++) {
        plugin = page.frames().find(frame => frame.url().includes('/sdkjs-plugins/docsys-p0/'));
        if (plugin && await plugin.evaluate(() => window.p0?.ready)) break;
        await page.waitForTimeout(100);
    }
    if (!plugin) throw new Error('P1 test plugin not ready');
    return { page, plugin, command: operation => plugin.evaluate(operation => window.p0.command(operation), operation) };
}
try {
    for (const [context, user] of [[owner, users.admin], [ordinary, users.user]]) {
        await ok(context, '/User/login.do', { userName: user.name, pwd: Buffer.from(user.password).toString('base64'), rememberMe: '0' });
    }
    const suffix = Date.now();
    const store = path.join(instance, 'runtime/data/office-p1-' + suffix);
    await fs.mkdir(store);
    const repositoryName = 'Office P1 ' + suffix;
    await ok(owner, '/Repos/addRepos.do', { name: repositoryName, type: 1, path: store + '/', verCtrl: 2, verCtrl1: 0, isRemote: 0, isRemote1: 0, encryptType: 0 });
    const repos = (await ok(owner, '/Repos/getReposList.do', {})).data;
    const vid = repos.find(repository => repository.name === repositoryName).id;
    const name = 'identity-' + suffix + '.docx';
    const args = { reposId: vid, path: '', name, preview: 'office', urlStyle: 'REST' };
    report.repositoryId = vid;
    report.file = name;
    const fixture = await fs.readFile(path.join(instance, 'private/p0-poi/fixture.docx'));
    const upload = await owner.request.post(base + '/Doc/uploadDoc.do', { multipart: { reposId: String(vid), path: '', name, type: '1', size: String(fixture.length), uploadFile: { name, mimeType: 'application/vnd.openxmlformats-officedocument.wordprocessingml.document', buffer: fixture } } });
    if ((await upload.json()).status !== 'ok') throw new Error('P1 upload failed');
    report.checks.noEditPermissionDenied = (await post(ordinary, '/Bussiness/getAIOfficeTicket.do', args)).errorCode === 'NO_PERMISSION';
    report.checks.unauthenticatedDenied = (await post(ai, '/Bussiness/getAIOfficeTicket.do', args)).errorCode === 'NOT_LOGIN';
    const expires = (await ok(owner, '/Bussiness/getAIOfficeTicket.do', args)).data;
    const expiryStarted = Date.now();
    const wrongDocument = (await ok(owner, '/Bussiness/getAIOfficeTicket.do', args)).data;
    report.checks.crossDocumentTicketDenied = (await post(ai, '/Bussiness/getDocOfficeLink.do', { ...args, name: 'other.docx', aiTicket: wrongDocument.ticket })).status !== 'ok';
    const ticket = (await ok(owner, '/Bussiness/getAIOfficeTicket.do', args)).data;
    const aiLink = (await ok(ai, '/Bussiness/getDocOfficeLink.do', { ...args, aiTicket: ticket.ticket })).data;
    report.checks.reusedTicketDenied = (await post(ai, '/Bussiness/getDocOfficeLink.do', { ...args, aiTicket: ticket.ticket })).status !== 'ok';
    report.checks.distinctAIIdentity = String(aiLink.userId).startsWith('ai:') && aiLink.realName === 'AI 助手（' + users.admin.name + '）';
    const humanLink = (await ok(owner, '/Bussiness/getDocOfficeLink.do', args)).data;
    const parts = new URL(aiLink.fileLink, base + '/').pathname.split('/');
    const code = parts[parts.indexOf('downloadDoc') + 6];
    report.checks.capabilityCannotCallGenericAPI = (await post(ai, '/Doc/getDocHistory.do', { ...args, authCode: code })).status !== 'ok';
    const altered = new URL(aiLink.fileLink, base + '/');
    const alteredParts = altered.pathname.split('/');
    alteredParts[alteredParts.indexOf('downloadDoc') + 3] = Buffer.from('other.docx').toString('base64').replaceAll('/', '-');
    altered.pathname = alteredParts.join('/');
    report.checks.crossDocumentDownloadDenied = !(await ai.request.get(altered.href)).ok();
    const human = await open(owner, humanLink, 'Human P1');
    const assistant = await open(ai, aiLink, 'Forged Client Name');
    report.checks.joinedWithoutHumanCookie = true;
    const marker = 'P1 Server Identity ' + suffix;
    await assistant.command({ action: 'title', text: marker });
    const humanEditor = human.page.frames().find(frame => frame.url().includes('/documenteditor/main/index.html'));
    for (let i = 0; i < 30; i++) {
        const body = await humanEditor.locator('body').innerText();
        if (body.includes(aiLink.realName)) { report.checks.serverNameOverridesClient = true; break; }
        await human.page.waitForTimeout(100);
    }
    await human.page.screenshot({ path: path.join(instance, 'evidence/p1-ai-identity.png') });
    const aiEditor = assistant.page.frames().find(frame => frame.url().includes('/documenteditor/main/index.html'));
    await aiEditor.locator('#area_id').focus();
    await assistant.page.keyboard.press('ControlOrMeta+s');
    await assistant.page.waitForTimeout(1000);
    await assistant.page.close();
    for (let i = 0; i < 30; i++) {
        if (!(await ai.request.get(new URL(aiLink.fileLink, base + '/').href)).ok()) { report.checks.capabilityRevokedOnLeave = true; break; }
        await new Promise(resolve => setTimeout(resolve, 100));
    }
    await human.page.close();
    for (let i = 0; i < 45; i++) {
        const read = await ok(owner, '/Doc/getDoc.do', { reposId: vid, path: '', name, docType: 1 });
        if (read.data.docText?.includes(marker)) { report.checks.persisted = true; break; }
        await new Promise(resolve => setTimeout(resolve, 1000));
    }
    const history = (await ok(owner, '/web/static/office-editor/getOfficeDocHistoryList.do', args)).data;
    const author = 'AI 助手 via ' + users.admin.name;
    report.officeHistoryAuthors = history.map(entry => entry.userName);
    report.checks.officeHistoryAuthor = history.some(entry => entry.userName === author);
    const commits = (await ok(owner, '/Doc/getDocHistory.do', { reposId: vid, path: '', name, historyType: 0, maxLogNum: 20 })).data;
    report.commitAuthors = commits.map(entry => entry.commitUser);
    report.checks.repositoryCommitAuthor = commits.some(entry => entry.commitUser === author);
    console.log(JSON.stringify({ stage: 'identity-and-persistence', checks: report.checks }));
    const wait = Math.max(0, expiryStarted + 122000 - Date.now());
    await new Promise(resolve => setTimeout(resolve, wait));
    report.checks.expiredTicketDenied = (await post(ai, '/Bussiness/getDocOfficeLink.do', { ...args, aiTicket: expires.ticket })).status !== 'ok';
    const required = ['noEditPermissionDenied', 'unauthenticatedDenied', 'crossDocumentTicketDenied', 'reusedTicketDenied', 'distinctAIIdentity', 'capabilityCannotCallGenericAPI', 'crossDocumentDownloadDenied', 'joinedWithoutHumanCookie', 'serverNameOverridesClient', 'capabilityRevokedOnLeave', 'persisted', 'officeHistoryAuthor', 'repositoryCommitAuthor', 'expiredTicketDenied'];
    report.passed = required.every(check => report.checks[check] === true);
} catch (error) {
    report.failure = error.message;
    console.log(JSON.stringify({ failure: error.message }));
} finally {
    for (const page of pages) if (!page.isClosed()) await page.close();
    await fs.writeFile(path.join(instance, 'evidence/p1-identity.json'), JSON.stringify(report, null, 2));
    await browser.close();
}
console.log(JSON.stringify({ passed: report.passed, checks: report.checks }));
if (!report.passed) process.exitCode = 1;
