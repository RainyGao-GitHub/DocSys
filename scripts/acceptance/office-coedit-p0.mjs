import fs from 'node:fs/promises';
import path from 'node:path';
import { pathToFileURL } from 'node:url';
import { spawnSync } from 'node:child_process';

const [instance, runtime, fixtureName] = process.argv.slice(2);
const info = JSON.parse(await fs.readFile(path.join(instance, 'instance.json'), 'utf8'));
if (info.base_url !== 'http://127.0.0.1:8102/DocSystem' || !path.basename(instance).startsWith('docsys-acceptance-8102-')) throw new Error('Wrong isolated instance');
const users = JSON.parse(await fs.readFile(path.join(instance, 'private/credentials.json'), 'utf8'));
process.env.PLAYWRIGHT_BROWSERS_PATH = path.join(runtime, 'browsers');
const { chromium } = await import(pathToFileURL(path.join(runtime, 'node_modules/playwright-core/index.mjs')));
const browser = await chromium.launch({ headless: true });
const context = await browser.newContext({ viewport: { width: 1440, height: 1000 } });
const report = { backend: 'SOURCE_SERVICE_RELEASED_ENGINE', checks: {}, errors: [] };
const pages = [];
const base = info.base_url;
const guid = 'asc.{CE7B2F38-9AB6-470F-9E60-E1C82F964AB0}';
const pluginRoot = base + '/web/static/office-editor/sdkjs-plugins/docsys-p0/';
const name = fixtureName || 'p0-coedit-' + Date.now() + '.docx';
report.file = name;
const app = path.join(instance, 'runtime/tomcat/webapps/DocSystem');
const probe = path.join(instance, 'private/p0-poi');
const successChecks = ['openHuman', 'openAI', 'liveSyncWithin2s', 'visibleAICursorLabel', 'concurrentDifferentParagraphs', 'persistedAfterBothClose', 'versionHistoryAdded', 'poiReadbackExact'];
function runJava(tool, args) {
    const result = spawnSync(path.join(info.java_home, 'bin', tool), args, { encoding: 'utf8', timeout: 30000 });
    if (result.error || result.status !== 0) throw new Error('P0 ' + tool + ' failed: ' + (result.error?.message || result.stderr));
    return result.stdout;
}
async function api(route, form) {
    const response = await context.request.post(base + route, { form });
    const body = await response.json();
    if (!response.ok() || body.status !== 'ok') throw new Error('API failed: ' + route + ' status=' + response.status() + ' message=' + body.msgInfo);
    return body;
}
async function open(id, displayName) {
    const link = (await api('/Bussiness/getDocOfficeLink.do', { reposId: 1, path: '', name, preview: 'office', urlStyle: 'REST' })).data;
    const config = {
        documentType: 'word', type: 'desktop', width: '100%', height: '100%',
        document: { fileType: 'docx', title: name, key: String(link.key), url: new URL(link.fileLink, base + '/').href, permissions: { edit: true, download: true } },
        editorConfig: { mode: 'edit', lang: 'en', user: { id, name: displayName }, callbackUrl: new URL(link.saveFileLink, base + '/').href,
            coEditing: { mode: 'fast', change: false }, plugins: { pluginsData: [pluginRoot + 'config.json'], autostart: [guid] }, customization: { autosave: true, forcesave: false, compactHeader: true } }
    };
    const page = await context.newPage();
    pages.push(page);
    page.on('pageerror', error => report.errors.push(error.message));
    await page.route('**/p0-editor.html', route => route.fulfill({ contentType: 'text/html', body: '<!doctype html><html><head><meta charset="utf-8"><style>html,body,#editor{height:100%;margin:0}</style></head><body><div id="editor"></div><script src="' + base + '/web/static/office-editor/web-apps/apps/api/documents/api.js"></script><script>var config=' + JSON.stringify(config).replaceAll('<', '\\u003c') + ';window.p0States=[];config.events={onDocumentReady:function(){window.p0DocumentReady=true;},onDocumentStateChange:function(event){window.p0Dirty=event.data;window.p0States.push(event.data);}};window.editor=new DocsAPI.DocEditor("editor",config);</script></body></html>' }));
    await page.goto(base + '/p0-editor.html');
    await page.waitForFunction(() => window.p0DocumentReady === true, undefined, { timeout: 45000 });
    const deadline = Date.now() + 45000;
    let plugin;
    while (Date.now() < deadline) {
        plugin = page.frames().find(frame => frame.url().startsWith(pluginRoot));
        if (plugin && await plugin.evaluate(() => window.p0?.ready).catch(() => false)) break;
        await page.waitForTimeout(100);
    }
    if (!plugin || !(await plugin.evaluate(() => window.p0?.ready))) {
        await page.screenshot({ path: path.join(instance, 'evidence/p0-' + id + '-open-failed.png') });
        report.framePaths = page.frames().map(frame => new URL(frame.url()).pathname);
        throw new Error('Plugin autostart not ready for ' + id);
    }
    report['ready-' + id] = await plugin.evaluate(() => ({ parentPath: window.parent.location.pathname, frameId: window.frameElement?.id, siblings: [...window.parent.document.querySelectorAll('iframe')].map(frame => ({ id: frame.id, path: new URL(frame.src).pathname })) }));
    return { page, plugin, command: operation => plugin.evaluate(operation => Promise.race([window.p0.command(operation), new Promise((_, reject) => setTimeout(() => reject(new Error('Command result deadline exceeded')), 8000))]), operation) };
}
try {
    const plugin = path.join(app, 'web/static/office-editor/sdkjs-plugins/docsys-p0');
    await fs.mkdir(plugin, { recursive: true });
    for (const file of ['config.json', 'index.html', 'p0.js']) await fs.copyFile(new URL('./office-coedit-p0/' + file, import.meta.url), path.join(plugin, file));
    await fs.mkdir(probe, { recursive: true });
    const classpath = path.join(app, 'WEB-INF/lib/*');
    runJava('javac', ['-g', '-encoding', 'UTF-8', '-cp', classpath, '-d', probe, new URL('./OfficeCoEditP0Probe.java', import.meta.url).pathname]);
    await api('/User/login.do', { userName: users.admin.name, pwd: Buffer.from(users.admin.password).toString('base64'), rememberMe: '0' });
    if (fixtureName) {
        const fixture = await api('/Doc/getDoc.do', { reposId: 1, path: '', name, docType: 1 });
        if (!fixture.data.docText?.includes('Preserved introduction')) throw new Error('Expected existing P0 fixture content');
    } else {
        const fixture = path.join(probe, 'fixture.docx');
        runJava('java', ['-cp', probe + ':' + classpath, 'OfficeCoEditP0Probe', 'create', fixture]);
        const source = await fs.readFile(fixture);
        const response = await context.request.post(base + '/Doc/uploadDoc.do', { multipart: { reposId: '1', path: '', name, type: '1', size: String(source.length), uploadFile: { name, mimeType: 'application/vnd.openxmlformats-officedocument.wordprocessingml.document', buffer: source }, commitMsg: 'P0 clean collaboration fixture' } });
        const result = await response.json();
        if (result.status !== 'ok') throw new Error('P0 fixture upload failed: ' + result.msgInfo);
        report.fixtureCreatedVia = 'uploadDoc';
    }
    const human = await open('1', 'Human P0');
    report.checks.openHuman = true;
    console.log('Human editor and background plugin ready');
    const ai = await open('2', 'AI 助手');
    report.checks.openAI = true;
    console.log('AI editor and background plugin ready');
    report.initial = await human.command({ action: 'read' });
    const marker = 'AI P0 Centered Bold Title ' + Date.now();
    const started = Date.now();
    report.aiResult = await ai.command({ action: 'title', text: marker });
    for (let i = 0; i < 40; i++) {
        const state = await human.command({ action: 'read' });
        if (state.some(paragraph => paragraph.text.includes(marker))) {
            report.synchronizationMs = Date.now() - started;
            report.humanResult = state;
            break;
        }
        await human.page.waitForTimeout(100);
    }
    report.checks.liveSyncWithin2s = report.synchronizationMs <= 2000;
    await human.page.screenshot({ path: path.join(instance, 'evidence/p0-human-after-title.png') });
    await ai.page.screenshot({ path: path.join(instance, 'evidence/p0-ai-after-title.png') });
    const humanEditor = human.page.frames().find(frame => frame.url().includes('/documenteditor/main/index.html'));
    const aiEditor = ai.page.frames().find(frame => frame.url().includes('/documenteditor/main/index.html'));
    report.cursorLabels = await humanEditor.evaluate(() => [...document.querySelectorAll('div')].filter(element => element.childElementCount === 0 && element.textContent === 'AI 助手').map(element => { const rect = element.getBoundingClientRect(); return { id: element.id, x: rect.x, y: rect.y, width: rect.width, height: rect.height }; }));
    report.checks.visibleAICursorLabel = report.cursorLabels.some(rect => rect.width > 0 && rect.height > 0 && rect.y > 100);
    const humanMarker = ' HUMAN_' + Date.now();
    const aiMarker = ' AI_' + Date.now();
    const humanIndex = report.humanResult.findIndex(paragraph => paragraph.text.includes('Human concurrent paragraph'));
    const aiIndex = report.humanResult.findIndex(paragraph => paragraph.text.includes('Preserved introduction'));
    await human.command({ action: 'select', index: humanIndex });
    await ai.command({ action: 'select', index: aiIndex });
    await humanEditor.locator('#area_id').focus();
    await human.page.keyboard.press('ArrowLeft');
    const concurrentStarted = Date.now();
    await Promise.all([
        human.page.keyboard.type(humanMarker, { delay: 25 }),
        ai.command({ action: 'append', index: aiIndex, text: aiMarker })
    ]);
    for (let i = 0; i < 40; i++) {
        const [humanState, aiState] = await Promise.all([human.command({ action: 'read' }), ai.command({ action: 'read' })]);
        if ([humanState, aiState].every(state => state.some(paragraph => paragraph.text.includes(humanMarker)) && state.some(paragraph => paragraph.text.includes(aiMarker)))) {
            report.concurrentHumanState = humanState;
            report.concurrentAIState = aiState;
            report.concurrentConvergenceMs = Date.now() - concurrentStarted;
            break;
        }
        await human.page.waitForTimeout(100);
    }
    report.checks.concurrentDifferentParagraphs = !!report.concurrentHumanState && !!report.concurrentAIState;
    await human.page.screenshot({ path: path.join(instance, 'evidence/p0-concurrent-human.png') });
    await humanEditor.locator('#area_id').focus();
    await human.page.keyboard.press('ControlOrMeta+s');
    await aiEditor.locator('#area_id').focus();
    await ai.page.keyboard.press('ControlOrMeta+s');
    await human.page.waitForTimeout(2000);
    report.saveStates = { human: await human.page.evaluate(() => window.p0States), ai: await ai.page.evaluate(() => window.p0States) };
    await human.page.close();
    await ai.page.close();
    for (let i = 0; i < 45; i++) {
        const persisted = await api('/Doc/getDoc.do', { reposId: 1, path: '', name, docType: 1 });
        const text = persisted.data.docText || '';
        if (text.includes(marker) && text.includes(humanMarker) && text.includes(aiMarker)) {
            report.persistedText = text;
            report.persistedDataPath = persisted.data.localRootPath + persisted.data.path + persisted.data.name;
            break;
        }
        await new Promise(resolve => setTimeout(resolve, 1000));
    }
    report.checks.persistedAfterBothClose = !!report.persistedText;
    const history = await api('/web/static/office-editor/getOfficeDocHistoryList.do', { reposId: 1, path: '', name });
    report.history = history.data;
    report.checks.versionHistoryAdded = history.data.length >= 2;
    if (report.checks.persistedAfterBothClose) {
        report.poiReadback = JSON.parse(runJava('java', ['-cp', probe + ':' + classpath, 'OfficeCoEditP0Probe', 'verify', report.persistedDataPath, marker, humanMarker, aiMarker]));
        report.checks.poiReadbackExact = JSON.stringify(report.poiReadback.texts) === JSON.stringify(report.concurrentHumanState.map(paragraph => paragraph.text));
    }
    report.passed = successChecks.every(check => report.checks[check] === true);
    console.log(JSON.stringify({ synchronizationMs: report.synchronizationMs, checks: report.checks }));
} catch (error) {
    report.failure = error.message;
    console.log(JSON.stringify({ failure: error.message }));
} finally {
    for (const page of pages) if (!page.isClosed()) await page.close();
    await fs.writeFile(path.join(instance, 'evidence/p0-spike.json'), JSON.stringify(report, null, 2));
    await browser.close();
}
if (!report.passed) process.exitCode = 1;
