import fs from 'node:fs/promises';
import path from 'node:path';
import assert from 'node:assert/strict';
import { pathToFileURL, fileURLToPath } from 'node:url';
import { spawn, spawnSync } from 'node:child_process';
import readline from 'node:readline';
import { createHash } from 'node:crypto';

// Run only after deployment: node office-sheets-slides.mjs INSTANCE RUNTIME
// Optional OFFICE_ACCEPTANCE_FORMAT=xlsx|pptx limits the run and is recorded in coverage.
// RUNTIME owns office-worker.mjs; bin/node, node_modules and browsers may be read-only symlinks.
// Read contract: XLSX cells[{address,value,formula,format,expected}], sheets[{name,id}];
// PPTX slides[{index,shapes:[{id,text,expected,...}]}], with zero-based slide coordinates.
// No private tickets, or expected signatures are written into the report.
const [instanceArg, runtimeArg] = process.argv.slice(2);
assert.ok(instanceArg && runtimeArg && process.argv.length === 4, 'Usage: INSTANCE RUNTIME');
const onlyFormat = process.env.OFFICE_ACCEPTANCE_FORMAT;
assert.ok(onlyFormat === undefined || ['xlsx', 'pptx'].includes(onlyFormat), 'OFFICE_ACCEPTANCE_FORMAT must be xlsx or pptx');
const requestedFormats = onlyFormat ? [onlyFormat] : ['xlsx', 'pptx'];
const instance = path.resolve(instanceArg), runtime = path.resolve(runtimeArg);
const info = JSON.parse(await fs.readFile(path.join(instance, 'instance.json'), 'utf8'));
assert.equal(info.base_url, 'http://127.0.0.1:8102/DocSystem');
assert.ok(path.basename(instance).startsWith('docsys-acceptance-8102-'));
const base = info.base_url;
const users = JSON.parse(await fs.readFile(path.join(instance, 'private/credentials.json'), 'utf8'));
let repositoryId = 1;
try {
    const prior = JSON.parse(await fs.readFile(path.join(instance, 'evidence/p1-identity.json'), 'utf8'));
    assert.ok(Number.isSafeInteger(prior.repositoryId), 'Invalid p1 repositoryId');
    repositoryId = prior.repositoryId;
} catch (error) { if (error.code !== 'ENOENT') throw error; }
const stamp = Date.now();
const evidence = path.join(instance, 'evidence/office-sheets-slides-' + stamp);
const privateDir = path.join(instance, 'private/office-sheets-slides-' + stamp);
await fs.mkdir(evidence, { recursive: true });
await fs.mkdir(privateDir, { recursive: true, mode: 0o700 });
const reportPath = path.join(instance, 'evidence/office-sheets-slides.json');
const report = { scope: 'PRODUCT_WORKER_AND_INDEPENDENT_HUMAN_KEYBOARD_NO_MODEL', repositoryId,
    coverage: { mode: onlyFormat ? 'filtered' : 'full', requestedFormats, passedAppliesTo: 'requestedFormats' },
    timingDefinition: 'From before worker call (including SDK lock/operation) until independent human read and two animation frames; hard limit 2000 ms',
    samples: ['xlsx', 'pptx'].map(format => ({ format, name: 'coedit-' + stamp + '.' + format, checks: {}, timings: [], receipts: [] })),
    evidenceDirectory: path.basename(evidence), startedAt: new Date().toISOString(), passed: false };
const deployedPlugin = path.join(instance, 'runtime/tomcat/webapps/DocSystem/web/static/office-editor/sdkjs-plugins/docsys-ai');
report.runtimeSha256 = {};
for (const [name, file] of [['office-worker.mjs', path.join(runtime, 'office-worker.mjs')],
    ...['plugin.js', 'spreadsheet.js', 'presentation.js', 'config.json', 'index.html'].map(name => [name, path.join(deployedPlugin, name)])]) {
    report.runtimeSha256[name] = createHash('sha256').update(await fs.readFile(file)).digest('hex');
}
let browser, context, activeWorker, human;
const cp = path.join(instance, 'runtime/tomcat/webapps/DocSystem/WEB-INF/lib/*');
const sleep = ms => new Promise(resolve => setTimeout(resolve, ms));
function bounded(promise, ms, label) {
    let timer;
    return Promise.race([promise, new Promise((_, reject) => { timer = setTimeout(() => reject(Error(label + ' deadline exceeded')), ms); })])
        .finally(() => clearTimeout(timer));
}
function java(tool, args) {
    const result = spawnSync(path.join(info.java_home, 'bin', tool), args, { encoding: 'utf8', timeout: 30000, maxBuffer: 8 * 1024 * 1024 });
    assert.equal(result.error, undefined, 'Java process failed');
    assert.equal(result.status, 0, 'POI probe failed: ' + result.stderr);
    return result.stdout;
}
function poi(file) { return JSON.parse(java('java', ['-cp', privateDir + ':' + cp, 'OfficeSheetsSlidesProbe', 'read', file])); }
async function api(route, form) {
    const response = await context.request.post(base + route, { form, timeout: 15000, headers: { 'X-Requested-With': 'XMLHttpRequest' } });
    const body = await response.json();
    assert.ok(response.ok() && body.status === 'ok', 'API failed: ' + route + ' code=' + body.errorCode);
    return body.data;
}
function worker() {
    const child = spawn(path.join(runtime, 'bin/node'), [path.join(runtime, 'office-worker.mjs')], {
        env: { PATH: path.join(runtime, 'bin') + ':/usr/bin:/bin', HOME: process.env.HOME,
            PLAYWRIGHT_BROWSERS_PATH: path.join(runtime, 'browsers') }, stdio: ['pipe', 'pipe', 'pipe']
    });
    let sequence = 0, stopped = false;
    const pending = new Map();
    const exited = new Promise(resolve => child.once('exit', (code, signal) => { stopped = true; resolve({ code, signal }); }));
    function failAll(error) { for (const entry of pending.values()) { clearTimeout(entry.timer); entry.reject(error); } pending.clear(); }
    child.on('error', () => { stopped = true; failAll(Error('WORKER_START_FAILED')); });
    child.on('exit', () => failAll(Error('WORKER_EXITED')));
    child.stdin.on('error', () => failAll(Error('WORKER_STDIN_FAILED')));
    // Drain stderr without persisting possible access-bearing SDK diagnostics.
    child.stderr.resume();
    const lines = readline.createInterface({ input: child.stdout });
    lines.on('line', line => {
        let result;
        try { result = JSON.parse(line); } catch { failAll(Error('WORKER_INVALID_JSON')); return; }
        const entry = pending.get(result.id);
        if (entry) { clearTimeout(entry.timer); pending.delete(result.id); entry.resolve(result); }
    });
    function call(action, params = {}) {
        return new Promise((resolve, reject) => {
            if (stopped) return reject(Error('WORKER_NOT_RUNNING'));
            const id = ++sequence;
            const timer = setTimeout(() => { pending.delete(id); reject(Error('Worker ' + action + ' deadline exceeded')); }, action === 'open' ? 65000 : 35000);
            pending.set(id, { resolve, reject, timer });
            child.stdin.write(JSON.stringify({ id, action, params }) + '\n');
        });
    }
    return { call, async close() {
        if (!stopped) {
            const result = await call('close'); assert.equal(result.success, true, 'Worker close failed');
        }
        const exit = await bounded(exited, 10000, 'Worker exit');
        assert.equal(exit.code, 0, 'Worker did not exit cleanly'); lines.close();
    }, async kill() {
        failAll(Error('WORKER_CLEANUP'));
        if (!stopped) {
            child.kill('SIGTERM');
            try { await bounded(exited, 9000, 'Worker termination'); }
            catch { child.kill('SIGKILL'); await bounded(exited, 3000, 'Worker kill'); }
        }
        lines.close();
    } };
}
async function openWorker(sample) {
    const ticket = await api('/Bussiness/getAIOfficeTicket.do', target(sample));
    activeWorker = worker();
    const opened = await activeWorker.call('open', { baseUrl: base, ...target(sample), ticket: ticket.ticket });
    assert.equal(opened.success, true, 'Worker open failed: ' + opened.code);
    assert.equal(opened.data.participant, 'AI 助手（' + users.admin.name + '）');
    sample.checks.ticketAIIdentity = true;
}
function target(sample) { return { reposId: repositoryId, path: '', name: sample.name }; }
async function read(sample, sheet = 'Data', range = 'A1:C6') {
    const result = await activeWorker.call('read', sample.format === 'xlsx' ? { sheet, range } : {});
    assert.equal(result.success, true, 'Worker read failed: ' + result.code);
    return result.data;
}
function cell(state, address) {
    assert.ok(Array.isArray(state.cells), 'XLSX read contract: cells[] required');
    const found = state.cells.find(c => c.address === address);
    assert.ok(found, 'Missing cell ' + address); assert.equal(typeof found.expected, 'string'); return found;
}
function shape(state, text) {
    assert.ok(Array.isArray(state.slides), 'PPTX read contract: slides[] required');
    for (const slide of state.slides) {
        assert.ok(Array.isArray(slide.shapes), 'PPTX read contract: slide.shapes[] required');
        const found = slide.shapes.find(s => s.text === text);
        if (found) { assert.equal(typeof found.expected, 'string'); assert.ok(found.id !== undefined); assert.ok(Number.isSafeInteger(slide.index), 'PPTX read contract: slide.index required'); return { slide: slide.index, shapeId: found.id, expected: found.expected }; }
    }
    throw Error('Missing shape: ' + text);
}
function operation(sample, state, text, value) {
    return sample.format === 'xlsx'
        ? { op: 'set_cell_value', sheet: 'Data', cell: text, expected: cell(state, text).expected, value }
        : { op: 'set_shape_text', ...shape(state, text), text: value };
}
async function exec(sample, ops) {
    const result = await activeWorker.call('exec', { ops });
    assert.equal(result.success, true, 'Worker exec failed: ' + result.code);
    sample.receipts.push({ operations: ops.map(op => op.op), applied: result.data.applied, complete: result.data.complete,
        results: result.data.results.map(({ index, op, status, code }) => ({ index, op, status, code })) });
    assert.equal(result.data.complete, true, 'Batch incomplete'); assert.equal(result.data.applied, ops.length);
}

// Independent reader, restricted to one read action; it neither selects nor edits anything.
// Pinned SDK fields are the same 7.0.1 build 37 fields used by the existing probes.
function humanPlugin() {
    window.officeProbe = { ready: false, pending: null };
    Asc.plugin.init = function () { window.officeProbe.ready = true; };
    window.addEventListener('message', function (event) {
        if (event.source !== parent || event.origin !== location.origin || event.data?.type !== 'office-read-result'
                || event.data.id !== window.officeProbe.pending?.id) return;
        window.officeProbe.pending.response = event.data;
    });
    window.officeProbe.read = function (format) {
        if (window.officeProbe.pending) return Promise.reject(Error('READER_BUSY'));
        Asc.scope.format = format; Asc.scope.requestId = Date.now() + ':' + Math.random();
        Asc.plugin.info.interface = true;
        return new Promise(function (resolve, reject) {
            window.officeProbe.pending = { id: Asc.scope.requestId };
            Asc.plugin.callCommand(function () {
                var response = { type: 'office-read-result', id: Asc.scope.requestId };
                try {
                    if (Asc.scope.format === 'xlsx') {
                        var sheet = Api.GetSheet('Data'), cells = {};
                        function hex(c) { return c ? '#' + [c.xK(), c.qX(), c.oX()].map(function (n) { return ('0' + n.toString(16)).slice(-2); }).join('') : null; }
                        ['A1', 'B2', 'C2', 'B3', 'A4', 'A5', 'A6'].forEach(function (address) {
                            var c = sheet.GetRange(address), raw = c.Zh, f = raw.zM(), align = raw.JHa().Lz;
                            cells[address] = { value: c.GetValue2(), text: c.GetText(), formula: raw.$K() ? '=' + raw.Ps() : null,
                                format: { bold: f.rCa(), italic: f.Ewa(), font: f.Si(), size: f.eB(), color: hex(f.z2()), fill: hex(raw.Lyc()), numberFormat: raw.eha(),
                                    alignment: align === AscCommon.Rq ? 'left' : align === AscCommon.vF ? 'right' : align === AscCommon.vw ? 'center' : align === AscCommon.jU ? 'justify' : null } };
                        });
                        response.result = { cells: cells };
                    } else {
                        var deck = Api.GetPresentation(), slides = [];
                        for (var i = 0; i < deck.$D.Le.length; i++) {
                            var shapes = deck.GetSlideByIndex(i).Slide.rg.Kc, texts = [];
                            for (var j = 0; j < shapes.length; j++) {
                                if (!shapes[j].Yc?.content) continue;
                                var content = Api.Epd(shapes[j].Yc.content), paragraphs = [];
                                for (var p = 0; p < content.GetElementsCount(); p++) {
                                    var paragraph = content.GetElement(p), text = '', runs = [];
                                    for (var r = 0; r < paragraph.GetElementsCount(); r++) {
                                        var run = paragraph.GetElement(r);
                                        if (run.GetClassType() !== 'run') continue;
                                        var t = run.qf.tn(true, false, { Ze: false, cya: true, sGf: String.fromCharCode(9) });
                                        text += t;
                                        var f = run.qf.oh(), color = f.hb ? f.hgf() : f.va;
                                        runs.push({ text: t, bold: f.gd, italic: f.Fe, size: f.Pb, font: f.Nb?.Af?.Fa || f.hf?.Fa || null,
                                            color: color && !color.gf ? '#' + [color.r, color.rb, color.b].map(function (n) { return ('0' + n.toString(16)).slice(-2); }).join('') : null });
                                    }
                                    paragraphs.push({ text: text, alignment: paragraph.GetParaPr().GetJc(), runs: runs });
                                }
                                texts.push({ index: j, text: paragraphs.map(function (p) { return p.text; }).join('\n'), paragraphs: paragraphs });
                            }
                            slides.push(texts);
                        }
                        response.result = { slides: slides };
                    }
                } catch (error) { response.error = String(error.message || error); }
                document.querySelectorAll('iframe').forEach(function (frame) {
                    if (frame.src.includes('/sdkjs-plugins/office-read-probe/')) frame.contentWindow.postMessage(response, location.origin);
                });
            }, false, false, function () {
                var pending = window.officeProbe.pending; window.officeProbe.pending = null;
                if (!pending?.response) reject(Error('READER_NO_RESULT'));
                else if (pending.response.error) reject(Error(pending.response.error));
                else resolve(pending.response.result);
            });
        });
    };
}
async function openHuman(sample) {
    const link = await api('/Bussiness/getDocOfficeLink.do', { ...target(sample), preview: 'office', urlStyle: 'REST' });
    const page = await context.newPage();
    human = { page };
    const diagnostics = { requests: [], errors: [] };
    page.on('pageerror', error => diagnostics.errors.push(error.message));
    page.on('console', message => { if (message.type() === 'error') diagnostics.errors.push(message.text()); });
    page.on('response', response => {
        const url = new URL(response.url());
        if (url.pathname.includes('/sdkjs-plugins/')) diagnostics.requests.push({ path: url.pathname, status: response.status() });
    });
    const root = base + '/web/static/office-editor/sdkjs-plugins/office-read-probe/';
    const guid = 'asc.{71F3F847-5EB7-4A03-8299-84D7EB83897F}';
    await page.route(root + '**', route => {
        const file = new URL(route.request().url()).pathname.split('/').pop();
        if (file === 'config.json') return route.fulfill({ json: { name: 'Acceptance read only', guid, version: '1.0', variations: [{ description: 'Read only observer', url: 'index.html', icons: [], EditorsSupport: ['cell', 'slide'], isViewer: false, isVisual: false, isModal: false, isInsideMode: false, initDataType: 'none', initData: '', buttons: [] }] } });
        if (file === 'index.html') return route.fulfill({ contentType: 'text/html', body: '<script src="../v1/plugins.js"></script><script>(' + humanPlugin.toString() + ')();</script>' });
        return route.abort();
    });
    const config = { documentType: sample.format === 'xlsx' ? 'cell' : 'slide', type: 'desktop', width: '100%', height: '100%',
        document: { fileType: sample.format, title: sample.name, key: String(link.key), url: new URL(link.fileLink, base + '/').href, permissions: { edit: true } },
        editorConfig: { mode: 'edit', lang: 'en', callbackUrl: new URL(link.saveFileLink, base + '/').href,
            user: { id: String(link.userId), name: users.admin.name }, coEditing: { mode: 'fast', change: false },
            plugins: { pluginsData: [root + 'config.json'], autostart: [guid] }, customization: { autosave: true } } };
    const url = base + '/office-human-' + sample.format + '-' + stamp + '.html';
    await page.route(url, route => route.fulfill({ contentType: 'text/html', body:
        '<!doctype html><html><head><meta charset="utf-8"><style>html,body,#editor{height:100%;margin:0}</style></head><body><div id="editor"></div><script src="'
        + base + '/web/static/office-editor/web-apps/apps/api/documents/api.js"></script><script>var config='
        + JSON.stringify(config).replaceAll('<', '\u003c')
        + ';config.events={onDocumentReady:function(){window.ready=true;}};window.editor=new DocsAPI.DocEditor("editor",config);</script></body></html>' }));
    page.on('dialog', dialog => dialog.dismiss());
    await page.goto(url);
    await page.waitForFunction(() => window.ready === true, undefined, { timeout: 45000 });
    const deadline = Date.now() + 20000;
    let plugin;
    while (Date.now() < deadline) {
        plugin = page.frames().find(frame => frame.url().startsWith(root));
        if (plugin && await plugin.evaluate(() => window.officeProbe?.ready).catch(() => false)) break;
        await sleep(100);
    }
    if (!plugin || !await plugin.evaluate(() => window.officeProbe?.ready)) {
        diagnostics.frames = await Promise.all(page.frames().map(async frame => ({ path: new URL(frame.url()).pathname,
            state: await frame.evaluate(() => ({ probe: !!window.officeProbe, ready: window.officeProbe?.ready, asc: !!window.Asc?.plugin })).catch(() => null) })));
        await fs.writeFile(path.join(evidence, sample.format + '-reader-diagnostics.json'), JSON.stringify(diagnostics, null, 2));
        throw Error('Independent human reader not ready');
    }
    assert.equal(page.frames().some(frame => frame.url().includes('/sdkjs-plugins/docsys-ai/')), false);
    const editor = page.frames().find(frame => /\/(spreadsheeteditor|presentationeditor)\/main\/index.html/.test(frame.url()));
    assert.ok(editor, 'Human editor frame not found');
    return { page, editor, read: () => bounded(plugin.evaluate(format => window.officeProbe.read(format), sample.format), 1500, 'Human read') };
}
async function visible(sample, label, since, predicate) {
    const deadline = since + 2000;
    let lastState;
    while (Date.now() < deadline) {
        const state = await human.read();
        lastState = state;
        if (predicate(state)) {
            await bounded(human.editor.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve)))), Math.max(1, deadline - Date.now()), 'Human paint');
            const elapsed = Date.now() - since;
            sample.timings.push({ label, elapsedMs: elapsed, limitMs: 2000 });
            assert.ok(elapsed <= 2000, label + ' exceeded 2 seconds'); return state;
        }
        await sleep(50);
    }
    sample.timings.push({ label, elapsedMs: Date.now() - since, limitMs: 2000, passed: false });
    await fs.writeFile(path.join(evidence, sample.format + '-visibility-failure.json'), JSON.stringify({ label, state: lastState }, null, 2));
    await shots(sample, 'visibility-failure');
    throw Error(label + ': human did not observe change within 2 seconds');
}
function humanText(state, sample, address, text) {
    return sample.format === 'xlsx' ? String(state.cells[address].value) === text
        : state.slides.some(slide => slide.some(shape => shape.text === text));
}
async function keyboard(sample, address, slideIndex, shapeIndex, text) {
    await human.page.bringToFront();
    const before = sample.format === 'pptx' ? await human.read() : null;
    if (sample.format === 'xlsx') {
        const nameBox = human.editor.locator('#ce-cell-name');
        await nameBox.fill(address); await nameBox.press('Enter');
        const formulaBar = human.editor.locator('#ce-cell-content');
        await formulaBar.dblclick();
        await human.editor.waitForFunction(() => ['ce-cell-content', 'area_id'].includes(document.activeElement?.id), undefined, { timeout: 3000 });
        await human.page.keyboard.press('ControlOrMeta+a');
        await sleep(150);
        await human.page.keyboard.type(text, { delay: 10 }); await human.page.keyboard.press('Enter');
    } else {
        await human.editor.locator('#area_id').focus();
        await human.page.keyboard.press('Escape'); await human.page.keyboard.press('Escape');
        await human.page.keyboard.press('Control+Home');
        for (let i = 0; i < slideIndex; i++) await human.page.keyboard.press('PageDown');
        // The synthetic deck is 960x540, fitted inside this fixed viewport with 16px side margins.
        const overlay = human.editor.locator('#id_viewer_overlay');
        const box = await overlay.boundingBox(); assert.ok(box);
        const scale = (box.width - 32) / 960;
        const x = shapeIndex === 2 ? 800 : 80;
        const y = shapeIndex === 2 ? 320 : 185;
        await overlay.dblclick({ position: { x: 16 + x * scale, y: (box.height - 540 * scale) / 2 + y * scale } });
        // Wait for the real text-edit transition and collaboration lock before selecting text.
        await sleep(300);
        await human.page.keyboard.press('End');
        await human.page.keyboard.press('ControlOrMeta+a');
        await sleep(150);
        await human.page.keyboard.type(text, { delay: 10 }); await human.page.keyboard.press('Escape');
        await human.page.keyboard.press('Escape');
    }
    const deadline = Date.now() + 5000;
    while (Date.now() < deadline) {
        const current = await human.read();
        if (sample.format === 'xlsx' ? humanText(current, sample, address, text)
            : current.slides[slideIndex]?.some(shape => shape.index === shapeIndex && shape.text === text)) {
            if (before) {
                const withoutTarget = state => state.slides.map((slide, index) => slide.filter(shape => index !== slideIndex || shape.index !== shapeIndex));
                assert.deepEqual(withoutTarget(current), withoutTarget(before), 'Human keyboard changed another shape');
            }
            return;
        }
        await sleep(100);
    }
    await fs.writeFile(path.join(evidence, sample.format + '-keyboard-failure.json'), JSON.stringify({ address, slideIndex, shapeIndex,
        state: await human.read(), ui: await human.editor.evaluate(() => ({ active: document.activeElement?.outerHTML,
            name: document.querySelector('#ce-cell-name')?.value,
            inputs: Array.from(document.querySelectorAll('textarea,input')).filter(e => e.getBoundingClientRect().width > 0).map(e => ({ id: e.id, value: e.value })) })) }, null, 2));
    await shots(sample, 'keyboard-failure');
    throw Error('Human keyboard target not changed: ' + (sample.format === 'xlsx' ? address : slideIndex + '/' + shapeIndex));
}
async function workerSees(sample, address, text) {
    const deadline = Date.now() + 5000;
    while (Date.now() < deadline) {
        const state = await read(sample);
        if (sample.format === 'xlsx' ? cell(state, address).value === text : state.slides.some(s => s.shapes.some(shape => shape.text === text))) return state;
        await sleep(100);
    }
    throw Error('Worker did not read human keyboard change');
}
async function shots(sample, label) {
    await human.page.screenshot({ path: path.join(evidence, sample.format + '-' + label + '-human.png'), timeout: 15000 });
    const result = await activeWorker.call('screenshot'); assert.equal(result.success, true, 'Worker screenshot failed');
    await fs.writeFile(path.join(evidence, sample.format + '-' + label + '-ai.png'), Buffer.from(result.data.png, 'base64'));
}
async function closeEditors() {
    if (human) {
        await human.editor.locator(human.format === 'xlsx' ? '#ws-canvas' : '#area_id').focus();
        await human.page.keyboard.press('ControlOrMeta+s');
        await human.page.close({ runBeforeUnload: false }); human = null;
    }
    if (activeWorker) { await activeWorker.close(); activeWorker = null; }
}
async function saved(sample, label, check) {
    const deadline = Date.now() + 60000;
    let last = 'No saved file';
    while (Date.now() < deadline) {
        const doc = await api('/Doc/getDoc.do', { ...target(sample), docType: 1 });
        const file = path.join(doc.localRootPath, doc.path, doc.name);
        try {
            const state = poi(file); check(state);
            await fs.writeFile(path.join(evidence, sample.format + '-' + label + '-poi.json'), JSON.stringify(state, null, 2)); return state;
        } catch (error) { last = error.code || error.message.split('\n')[0]; }
        await sleep(1000);
    }
    throw Error('POI persistence check failed: ' + label + ': ' + last);
}
function persistedCell(state, address) { return state.sheets.find(s => s.name === 'Data').cells[address]; }
function persistedShape(state, text) {
    const found = state.slides.flat().find(s => s.text === text); assert.ok(found, 'POI missing shape: ' + text); return found;
}
function assertFormat(actual, expected) {
    for (const [key, value] of Object.entries(expected)) {
        const got = typeof actual[key] === 'string' && ['color', 'fill'].includes(key) ? actual[key].toLowerCase() : actual[key];
        assert.equal(got, value, 'Format ' + key);
    }
}
async function run(sample) {
    console.log(JSON.stringify({ phase: 'sample-start', format: sample.format, name: sample.name }));
    const fixture = await fs.readFile(path.join(privateDir, 'fixture.' + sample.format));
    const upload = await context.request.post(base + '/Doc/uploadDoc.do', { multipart: { reposId: String(repositoryId), path: '', name: sample.name, type: '1', size: String(fixture.length),
        uploadFile: { name: sample.name, mimeType: sample.format === 'xlsx' ? 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet' : 'application/vnd.openxmlformats-officedocument.presentationml.presentation', buffer: fixture } }, timeout: 30000 });
    assert.equal((await upload.json()).status, 'ok', 'Normal upload failed'); sample.checks.normalUpload = true;
    await openWorker(sample); human = { ...await openHuman(sample), format: sample.format };
    sample.checks.independentReadOnlyHumanPlugin = true;
    let state = await read(sample);
    if (sample.format === 'xlsx') {
        assert.equal(state.sheet.name, 'Data'); assert.equal(state.truncated, false);
        assert.deepEqual(state.sheets.map(s => s.name), ['Data', 'Other']);
        assert.equal(cell(state, 'B2').value, 42); assert.equal(cell(state, 'C2').value, true);
        assert.equal(cell(state, 'B3').formula, '=B2*2');
        const other = await read(sample, 'Other', 'A1:B1');
        assert.equal(cell(other, 'A1').value, 'Other sheet preserved');
    } else { assert.equal(state.slides.length, 2); shape(state, 'Second slide preserved'); }
    sample.checks.fixtureAndReadCoordinates = true;
    const aiTitle = 'AI title 中文 😀 "quoted"', humanMarker = 'HUMAN_ELSEWHERE_' + stamp;
    const conflictMarker = 'HUMAN_TARGET_' + stamp;
    const format = { bold: true, italic: true, font: sample.format === 'pptx' ? 'Liberation Sans' : 'Arial', size: 18, color: '#123456', alignment: 'center' };
    if (sample.format === 'pptx') assert.ok(state.fonts.includes(format.font));
    let started = Date.now();
    await exec(sample, [operation(sample, state, sample.format === 'xlsx' ? 'A1' : 'Original title 中文 😀', aiTitle)]);
    await visible(sample, 'AI text', started, h => humanText(h, sample, 'A1', aiTitle));
    state = await read(sample);
    if (sample.format === 'xlsx') {
        started = Date.now();
        await exec(sample, [{ op: 'set_cell_value', sheet: 'Data', cell: 'B2', expected: cell(state, 'B2').expected, value: 64 },
            { op: 'set_cell_value', sheet: 'Data', cell: 'C2', expected: cell(state, 'C2').expected, value: false }]);
        await visible(sample, 'AI number and boolean', started, h => Number(h.cells.B2.value) === 64 && /^(false|0)$/i.test(String(h.cells.C2.value)));
        state = await read(sample); started = Date.now();
        await exec(sample, [{ op: 'set_cell_formula', sheet: 'Data', cell: 'B3', expected: cell(state, 'B3').expected, formula: '=B2*3' }]);
        await visible(sample, 'AI formula', started, h => /^=?B2\*3$/.test(h.cells.B3.formula) && Number(h.cells.B3.value) === 192);
        state = await read(sample); started = Date.now();
        await exec(sample, [{ op: 'set_cell_format', sheet: 'Data', cell: 'B2', expected: cell(state, 'B2').expected,
            ...format, fill: '#fff2cc', numberFormat: '0.000' }]);
        await visible(sample, 'AI cell formatting', started, h => { try { assertFormat(h.cells.B2.format, { ...format, fill: '#fff2cc', numberFormat: '0.000' }); return true; } catch { return false; } });
    } else {
        started = Date.now();
        await exec(sample, [{ op: 'set_shape_text_format', ...shape(state, aiTitle), ...format }]);
        await visible(sample, 'AI full shape formatting', started, h => h.slides.flat().some(s => s.text === aiTitle && s.paragraphs.every(p => p.alignment === 'center'
            && p.runs.filter(r => r.text).length > 0 && p.runs.filter(r => r.text).every(r => r.bold && r.italic && r.size === 18 && r.font === format.font && r.color === '#123456'))));
    }
    sample.checks.aiChangesVisibleWithin2s = true;
    await keyboard(sample, 'A4', 0, 1, humanMarker); await workerSees(sample, 'A4', humanMarker);
    sample.checks.humanKeyboardElsewhereReadableByAI = true;
    const stale = await read(sample);
    const staleOp = operation(sample, stale, sample.format === 'xlsx' ? 'A5' : 'Conflict target', 'MUST_NOT_APPLY');
    await keyboard(sample, 'A5', 0, 2, conflictMarker); await workerSees(sample, 'A5', conflictMarker);
    const conflict = await activeWorker.call('exec', { ops: [staleOp] });
    assert.equal(conflict.success, true, 'Conflict must produce receipt'); assert.equal(conflict.data.applied, 0);
    assert.equal(conflict.data.results[0].code, 'CONFLICT');
    await workerSees(sample, 'A5', conflictMarker); sample.checks.staleWriteRejectedAndHumanPreserved = true;
    await shots(sample, 'edited');
    await savedAfterClose();
    async function savedAfterClose() {
        await closeEditors();
        await saved(sample, 'edited', saved => {
            if (sample.format === 'xlsx') {
                assert.equal(persistedCell(saved, 'A1').value, aiTitle);
                assert.equal(persistedCell(saved, 'B2').value, 64); assert.equal(persistedCell(saved, 'B2').type, 'NUMERIC');
                assert.equal(persistedCell(saved, 'C2').value, false); assert.equal(persistedCell(saved, 'C2').type, 'BOOLEAN');
                assert.equal(persistedCell(saved, 'B3').formula, 'B2*3'); assert.equal(persistedCell(saved, 'B3').value, 192);
                assertFormat(persistedCell(saved, 'B2').format, { ...format, fill: '#fff2cc', numberFormat: '0.000' });
                assert.equal(saved.sheets[1].cells.A1.value, 'Other sheet preserved');
                assert.equal(persistedCell(saved, 'A4').value, humanMarker); assert.equal(persistedCell(saved, 'A5').value, conflictMarker);
            } else {
                assert.equal(saved.slides.length, 2);
                const box = persistedShape(saved, aiTitle);
                assert.ok(box.paragraphs.flatMap(p => p.runs).some(r => r.text));
                const { alignment, ...runFormat } = format;
                for (const p of box.paragraphs) { assert.equal(p.alignment, alignment); for (const r of p.runs.filter(r => r.text)) assertFormat(r, runFormat); }
                persistedShape(saved, humanMarker); persistedShape(saved, conflictMarker); persistedShape(saved, 'Second slide preserved');
            }
        });
        sample.checks.poiSavedValuesTypesFormulaAndFormats = true;
    }
    sample.passed = Object.values(sample.checks).every(value => value === true);
}
try {
    java('javac', ['-encoding', 'UTF-8', '-cp', cp, '-d', privateDir, fileURLToPath(new URL('./OfficeSheetsSlidesProbe.java', import.meta.url))]);
    java('java', ['-cp', privateDir + ':' + cp, 'OfficeSheetsSlidesProbe', 'create', privateDir]);
    process.env.PLAYWRIGHT_BROWSERS_PATH = path.join(runtime, 'browsers');
    const { chromium } = await import(pathToFileURL(path.join(runtime, 'node_modules/playwright-core/index.mjs')));
    browser = await chromium.launch({ headless: true, timeout: 15000 });
    context = await browser.newContext({ viewport: { width: 1440, height: 1000 } });
    context.setDefaultTimeout(10000);
    await api('/User/login.do', { userName: users.admin.name, pwd: Buffer.from(users.admin.password).toString('base64'), rememberMe: '0' });
    for (const sample of report.samples) {
        if (!requestedFormats.includes(sample.format)) { sample.skipped = true; sample.skipReason = 'Excluded by OFFICE_ACCEPTANCE_FORMAT'; continue; }
        try { await run(sample); }
        catch (error) { sample.failure = error.message; sample.passed = false; }
        finally {
            if (human) { await human.page.close().catch(() => {}); human = null; }
            if (activeWorker) { try { await activeWorker.kill(); } catch { sample.cleanupFailed = true; sample.passed = false; } activeWorker = null; }
            await fs.writeFile(reportPath, JSON.stringify(report, null, 2));
        }
    }
    report.passed = report.samples.filter(sample => !sample.skipped).every(sample => sample.passed);
} catch (error) { report.failure = error.message; }
finally {
    if (activeWorker) await activeWorker.kill().catch(() => { report.cleanupFailed = true; });
    if (browser) await bounded(browser.close(), 10000, 'Browser cleanup').catch(() => { report.cleanupFailed = true; });
    report.passed = report.passed && !report.cleanupFailed;
    report.finishedAt = new Date().toISOString();
    await fs.writeFile(reportPath, JSON.stringify(report, null, 2));
    await fs.writeFile(path.join(evidence, 'report.json'), JSON.stringify(report, null, 2));
}
console.log(JSON.stringify({ passed: report.passed, coverage: report.coverage, report: reportPath, samples: report.samples.map(({ format, name, passed, failure, skipped }) => ({ format, name, passed, failure, skipped })) }));
if (!report.passed) process.exitCode = 1;
