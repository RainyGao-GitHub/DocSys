import fs from 'node:fs/promises';
import os from 'node:os';
import path from 'node:path';
import assert from 'node:assert/strict';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { spawn, spawnSync } from 'node:child_process';
import { randomUUID } from 'node:crypto';
import readline from 'node:readline';

// Run after deployment only: BASE_URL RUNTIME OUTPUT_DIR CREDENTIALS_JSON.
// CREDENTIALS_JSON is a file containing {username,password}; it is never logged.
// RUNTIME is the installed browser-runtime next to apache-tomcat-9.0.123.
const [base, runtimeArg, outputArg, credentialsArg] = process.argv.slice(2);
assert.ok(process.argv.length === 6, 'Usage: BASE_URL RUNTIME OUTPUT_DIR CREDENTIALS_JSON');
assert.equal(base, 'http://127.0.0.1:8100/DocSystem', 'Only the local 8100 product is allowed');
const runtime = path.resolve(runtimeArg), output = path.resolve(outputArg);
let credentials;
try { credentials = JSON.parse(await fs.readFile(path.resolve(credentialsArg), 'utf8')); }
catch { throw Error('Cannot read credentials JSON file'); }
assert.ok(typeof credentials.username === 'string' && credentials.username.length > 0
    && typeof credentials.password === 'string' && credentials.password.length > 0, 'Invalid credentials file');
const directory = 'deploy-smoke-' + Date.now() + '-' + randomUUID().slice(0, 8);
const directoryPath = directory + '/';
const samples = ['docx', 'xlsx', 'pptx'].map(format => ({ format, name: 'fixture.' + format, checks: {}, passed: false }));
const report = { scope: '8100_PRODUCT_WORKER_SMOKE_NO_MODEL_NO_HUMAN_EDITOR', baseUrl: base,
    repositoryId: 1, directory, startedAt: new Date().toISOString(), samples,
    cleanup: { worker: false, repository: false, localFixtures: false, requestContext: false, items: [] }, passed: false };
await fs.mkdir(output, { recursive: true });
const reportFile = path.join(output, directory + '.json');
let context, activeWorker = null, privateDir, directoryAttempted = false;
const sleep = ms => new Promise(resolve => setTimeout(resolve, ms));
function bounded(promise, ms, label) {
    let timer;
    return Promise.race([promise, new Promise((_, reject) => { timer = setTimeout(() => reject(Error(label)), ms); })])
        .finally(() => clearTimeout(timer));
}
function target(sample) { return { reposId: 1, path: directoryPath, name: sample.name }; }
async function api(route, form) {
    let response;
    try {
        response = await context.post(base + route, { form, timeout: 15000, maxRedirects: 0,
            headers: { 'X-Requested-With': 'XMLHttpRequest' } });
    } catch { throw Error('API transport failure: ' + route); }
    assert.ok(response.ok(), 'API HTTP failure: ' + route);
    let body;
    try { body = await response.json(); } catch { throw Error('API invalid JSON: ' + route); }
    assert.equal(body.status, 'ok', 'API failure: ' + route);
    return body.data;
}
async function list(parent, name) {
    const items = await api('/Doc/getSubDocList.do', { storageType: 'repos', reposId: 1, path: parent, name });
    assert.ok(Array.isArray(items), 'Directory listing must be an array');
    return items;
}
function worker() {
    const child = spawn(path.join(runtime, 'bin/node'), [path.join(runtime, 'office-worker.mjs')], {
        env: { PATH: path.join(runtime, 'bin') + ':/usr/bin:/bin', HOME: process.env.HOME,
            PLAYWRIGHT_BROWSERS_PATH: path.join(runtime, 'browsers') }, stdio: ['pipe', 'pipe', 'pipe']
    });
    let sequence = 0, stopped = false;
    const pending = new Map();
    const exited = new Promise(resolve => {
        child.once('exit', (code, signal) => { stopped = true; resolve({ code, signal }); });
        child.once('error', () => { stopped = true; resolve({ code: null, signal: 'START_FAILED' }); });
    });
    function failAll(code) {
        for (const entry of pending.values()) { clearTimeout(entry.timer); entry.reject(Error(code)); }
        pending.clear();
    }
    child.on('error', () => failAll('WORKER_START_FAILED'));
    child.on('exit', () => failAll('WORKER_EXITED'));
    child.stdin.on('error', () => failAll('WORKER_STDIN_FAILED'));
    // SDK diagnostics may contain private links. Drain without logging or saving.
    child.stderr.resume();
    const lines = readline.createInterface({ input: child.stdout });
    lines.on('line', line => {
        let result;
        try { result = JSON.parse(line); } catch { failAll('WORKER_INVALID_JSON'); return; }
        const entry = pending.get(result.id);
        if (entry) { clearTimeout(entry.timer); pending.delete(result.id); entry.resolve(result); }
    });
    function call(action, params = {}) {
        return new Promise((resolve, reject) => {
            if (stopped) return reject(Error('WORKER_NOT_RUNNING'));
            const id = ++sequence;
            const timer = setTimeout(() => { pending.delete(id); reject(Error('WORKER_TIMEOUT_' + action)); }, 70000);
            pending.set(id, { resolve, reject, timer });
            child.stdin.write(JSON.stringify({ id, action, params }) + '\n');
        });
    }
    return { call, async close() {
        assert.equal(stopped, false, 'Worker exited before close');
        assert.equal((await call('close')).success, true, 'Worker close failed');
        const result = await bounded(exited, 10000, 'WORKER_CLOSE_TIMEOUT');
        assert.equal(result.code, 0, 'Worker exit failed');
        lines.close();
    }, async terminate() {
        failAll('WORKER_CLEANUP');
        if (!stopped) {
            child.kill('SIGTERM');
            try { await bounded(exited, 10000, 'WORKER_TERMINATION_TIMEOUT'); }
            catch { child.kill('SIGKILL'); await bounded(exited, 5000, 'WORKER_KILL_TIMEOUT'); }
        }
        lines.close();
    } };
}
async function command(action, params = {}) {
    const result = await activeWorker.call(action, params);
    assert.equal(result.success, true, 'Worker ' + action + ' failed: ' + result.code);
    return result.data;
}
async function open(sample) {
    const ticket = await api('/Bussiness/getAIOfficeTicket.do', target(sample));
    assert.equal(typeof ticket.ticket, 'string', 'Missing AI ticket');
    activeWorker = worker();
    const opened = await command('open', { baseUrl: base, ...target(sample), ticket: ticket.ticket });
    assert.ok(opened.participant === 'AI 助手（' + credentials.username + '）', 'Wrong AI participant');
    sample.checks.aiTicketIdentity = true;
}
async function closeWorker() {
    if (!activeWorker) return;
    await activeWorker.close();
    activeWorker = null;
}
async function read(sample) {
    return command('read', sample.format === 'xlsx' ? { sheet: 'Data', range: 'A1:C6' } : {});
}
function cell(state, address) {
    const item = state.cells.find(item => item.address === address);
    assert.ok(item, 'Missing cell: ' + address);
    return item;
}
function shape(state, text) {
    for (const slide of state.slides) {
        const item = slide.shapes.find(item => item.text === text);
        if (item) return { slide: slide.index, shapeId: item.id, expected: item.expected };
    }
    throw Error('Missing expected PPT fixture text');
}
function checkOnline(sample, state, edited) {
    if (sample.format === 'xlsx') {
        assert.equal(cell(state, 'B2').value, edited ? 64 : 42);
        assert.equal(typeof cell(state, 'B2').value, 'number');
        assert.equal(cell(state, 'B3').formula, edited ? '=B2*3' : '=B2*2');
        assert.equal(cell(state, 'B3').value, edited ? 192 : 84);
        assert.equal(cell(state, 'C2').value, true);
        assert.equal(cell(state, 'A1').value, 'Office collaboration 中文 😀');
    } else if (sample.format === 'pptx') {
        assert.equal(state.slides.length, 2);
        shape(state, edited ? sample.marker : 'Original title 中文 😀');
        shape(state, 'Second slide preserved');
        shape(state, 'Human elsewhere');
    } else {
        assert.deepEqual(state.elements.filter(item => item.type === 'paragraph').map(item => item.text),
            [edited ? sample.marker : 'Preserved introduction', 'Human concurrent paragraph', 'Preserved ending']);
    }
}
let javaHome, classpath;
function java(tool, args) {
    const result = spawnSync(path.join(javaHome, 'bin', tool), args, { encoding: 'utf8', timeout: 30000, maxBuffer: 8 * 1024 * 1024 });
    assert.ok(!result.error && result.status === 0, 'Java probe failed: ' + tool);
    return result.stdout;
}
function persisted(sample, file) {
    return JSON.parse(java('java', ['-cp', privateDir + path.delimiter + classpath,
        sample.format === 'docx' ? 'OfficeCoEditOpsProbe' : 'OfficeSheetsSlidesProbe',
        ...(sample.format === 'docx' ? [file] : ['read', file])]));
}
function checkSaved(sample, state, edited) {
    if (sample.format === 'xlsx') {
        const data = state.sheets.find(sheet => sheet.name === 'Data').cells;
        assert.equal(data.B2.type, 'NUMERIC'); assert.equal(data.B2.value, edited ? 64 : 42);
        assert.equal(data.B3.type, 'FORMULA'); assert.equal(data.B3.formula, edited ? 'B2*3' : 'B2*2');
        assert.equal(data.B3.cachedType, 'NUMERIC'); assert.equal(data.B3.value, edited ? 192 : 84);
        assert.equal(data.C2.type, 'BOOLEAN'); assert.equal(data.C2.value, true);
        assert.equal(data.A1.value, 'Office collaboration 中文 😀');
        assert.equal(data.B2.format.numberFormat, '0.00');
        assert.equal(state.sheets.find(sheet => sheet.name === 'Other').cells.A1.value, 'Other sheet preserved');
    } else if (sample.format === 'pptx') {
        assert.deepEqual(state.slides.map(slide => slide.filter(item => typeof item.text === 'string').map(item => item.text)),
            [[edited ? sample.marker : 'Original title 中文 😀', 'Human elsewhere', 'Conflict target', 'Deployment capability probe'],
                ['Second slide preserved', 'Reopen undo target']]);
        if (edited) assert.ok(state.slides[0][0].paragraphs.every(paragraph => paragraph.runs
            .filter(run => run.text).every(run => run.font === 'WenQuanYi Zen Hei' && run.size === 28)));
    } else {
        assert.deepEqual(state.paragraphs.map(item => item.text),
            [edited ? sample.marker : 'Preserved introduction', 'Human concurrent paragraph', 'Preserved ending']);
        assert.equal(state.tables.length, 0);
    }
}
async function waitSaved(sample, edited) {
    const deadline = Date.now() + 60000;
    let lastFailure = 'No persisted state';
    while (Date.now() < deadline) {
        const doc = await api('/Doc/getDoc.do', { ...target(sample), docType: 1 });
        assert.equal(doc.path, directoryPath, 'Persisted path mismatch');
        assert.equal(doc.name, sample.name, 'Persisted name mismatch');
        const file = path.join(doc.localRootPath, doc.path, doc.name);
        let state;
        try {
            state = persisted(sample, file);
            checkSaved(sample, state, edited);
        } catch (error) {
            lastFailure = error.message;
            await sleep(1000);
            continue;
        }
        const evidence = directory + '-' + sample.format + (edited ? '-edited' : '-restored') + '-poi.json';
        await fs.writeFile(path.join(output, evidence), JSON.stringify(state, null, 2));
        return evidence;
    }
    throw Error('Persisted ' + (edited ? 'edit' : 'undo') + ' verification timed out: ' + lastFailure);
}
async function screenshot(sample) {
    const shot = await command('screenshot', sample.format === 'docx' ? { page: 1 } : {});
    const png = Buffer.from(shot.png, 'base64');
    assert.equal(png.subarray(0, 8).toString('hex'), '89504e470d0a1a0a', 'Invalid screenshot PNG');
    assert.equal(png.readUInt32BE(16), shot.width);
    assert.equal(png.readUInt32BE(20), shot.height);
    assert.ok(shot.width > 0 && shot.height > 0);
    if (sample.format === 'docx') {
        assert.equal(shot.page, 1);
        assert.ok(Number.isSafeInteger(shot.pageCount) && shot.pageCount >= 1);
        assert.equal(shot.view, 'fit-page');
    }
    const file = directory + '-' + sample.format + '.png';
    await fs.writeFile(path.join(output, file), png);
    sample.screenshot = { file, width: shot.width, height: shot.height,
        ...(sample.format === 'docx' ? { page: shot.page, pageCount: shot.pageCount, view: shot.view } : {}) };
}
async function run(sample) {
    sample.marker = 'AI_DEPLOY_SMOKE_' + directory;
    const fixture = await fs.readFile(path.join(privateDir, sample.name));
    const response = await context.post(base + '/Doc/uploadDoc.do', { timeout: 30000, maxRedirects: 0, multipart: {
        reposId: '1', path: directoryPath, name: sample.name, type: '1', size: String(fixture.length),
        uploadFile: { name: sample.name, mimeType: 'application/octet-stream', buffer: fixture }
    } });
    assert.ok(response.ok(), 'Upload HTTP failure');
    const uploaded = await response.json();
    assert.equal(uploaded.status, 'ok', 'Normal fixture upload failed: ' + uploaded.errorCode + ' ' + uploaded.msgInfo);
    sample.checks.normalUpload = true;
    await open(sample);
    let state = await read(sample);
    checkOnline(sample, state, false);
    sample.checks.initialRead = true;
    if (sample.format === 'xlsx') {
        const range = await command('read', { sheetId: state.sheet.id, range:'H10:I11' });
        const batch = await command('exec', { ops:[{op:'set_range_values',sheetId:range.sheet.id,range:'H10:I11',
            expected:range.rangeExpected,values:[[sample.marker,42],[null,true]]}] });
        assert.equal(batch.complete,true);
        const written = await command('read',{sheetId:range.sheet.id,range:'H10:I11'});
        assert.deepEqual(written.cells.map(c=>c.value),[sample.marker,42,'',true]);
        sample.checks.rangeEditing = true;
    } else if (sample.format === 'docx') {
        const layout = state.pageLayout; assert.ok(layout.supported);
        const batch = await command('exec',{ops:[{op:'set_page_layout',expected:layout.expected,left:layout.left+120}]});
        assert.equal(batch.complete,true);
        assert.ok(Math.abs((await read(sample)).pageLayout.left-layout.left-120)<0.01);
        sample.checks.pageLayout = true;
    } else {
        const slide=state.slides[0];
        const batch=await command('exec',{ops:[{op:'insert_text_box',slideId:slide.id,expected:slide.expected,
            x:20,y:300,width:300,height:50,text:'Deployment capability probe',font:'Liberation Sans',size:18}]});
        assert.equal(batch.complete,true);
        assert.ok(batch.document.slides[0].shapes.some(s=>s.text==='Deployment capability probe'));
        sample.checks.textBoxCreation = true;
    }
    state = await read(sample);
    let ops;
    if (sample.format === 'xlsx') {
        ops = [{ op: 'set_cell_value', sheet: 'Data', cell: 'B2', expected: cell(state, 'B2').expected, value: 64 },
            { op: 'set_cell_formula', sheet: 'Data', cell: 'B3', expected: cell(state, 'B3').expected, formula: '=B2*3' }];
    } else if (sample.format === 'pptx') {
        ops = [{ op: 'set_shape_text', ...shape(state, 'Original title 中文 😀'), text: sample.marker }];
    } else {
        const paragraph = state.elements.find(item => item.type === 'paragraph' && item.text === 'Preserved introduction');
        ops = [{ op: 'set_paragraph_text', paragraph: paragraph.index, expectedText: paragraph.text, text: sample.marker }];
    }
    const result = await command('exec', { ops });
    assert.equal(result.complete, true, 'Incomplete edit batch');
    assert.equal(result.applied, ops.length, 'Incorrect applied count');
    sample.receipt = { applied: result.applied, complete: result.complete, operations: ops.map(op => op.op) };
    if (sample.format === 'pptx') {
        const current = await read(sample);
        assert.ok(current.fonts.includes('WenQuanYi Zen Hei'));
        const formatted = await command('exec', { ops: [{ op: 'set_shape_text_format',
            ...shape(current, sample.marker), font: 'WenQuanYi Zen Hei', size: 28 }] });
        assert.equal(formatted.complete, true, 'Cold font edit failed');
        sample.checks.fontLoadingAndFormatting = true;
    }
    checkOnline(sample, await read(sample), true);
    sample.checks.editAndRead = true;
    await closeWorker();
    sample.editedEvidence = await waitSaved(sample, true);
    sample.checks.editedSave = true;
    await open(sample);
    checkOnline(sample, await read(sample), true);
    sample.checks.reopenedRead = true;
    // Still verify final persistence if a deployment has a screenshot regression.
    let screenshotError;
    try { await screenshot(sample); sample.checks.screenshot = true; }
    catch (error) { screenshotError = error; sample.checks.screenshot = false; }
    await closeWorker();
    if (screenshotError) throw screenshotError;
    sample.passed = true;
}
async function cleanupRepository() {
    if (!directoryAttempted) { report.cleanup.repository = true; return; }
    assert.match(directory, /^deploy-smoke-\d+-[a-f0-9]{8}$/);
    const root = await list('', '');
    const folder = root.find(item => item.name === directory);
    if (!folder) { report.cleanup.repository = true; return; }
    assert.equal(folder.path, ''); assert.equal(folder.type, 2);
    const children = await list('', directory);
    for (const doc of children) {
        assert.equal(doc.path, directoryPath, 'Refusing cleanup outside current directory');
        assert.ok(samples.some(sample => sample.name === doc.name), 'Refusing cleanup of unexpected file');
        assert.equal(doc.type, 1, 'Refusing cleanup of unexpected directory');
    }
    for (const doc of children) {
        await api('/Doc/deleteDoc.do', { reposId: 1, path: directoryPath, name: doc.name, type: 1,
            commitMsg: 'Remove deployment smoke fixture' });
        report.cleanup.items.push({ path: directoryPath, name: doc.name, deleted: true });
    }
    assert.equal((await list('', directory)).length, 0, 'Smoke directory not empty after cleanup');
    await api('/Doc/deleteDoc.do', { reposId: 1, path: '', name: directory, type: 2, commitMsg: 'Remove deployment smoke directory' });
    report.cleanup.items.push({ path: '', name: directory, deleted: true });
    assert.ok(!(await list('', '')).some(item => item.name === directory), 'Smoke directory still exists');
    report.cleanup.repository = true;
}
try {
    privateDir = await fs.mkdtemp(path.join(os.tmpdir(), 'docsys-deploy-smoke-'));
    const homeResult = spawnSync('/usr/libexec/java_home', ['-v', '1.8'], { encoding: 'utf8', timeout: 10000 });
    assert.ok(!homeResult.error && homeResult.status === 0, 'Java 8 unavailable');
    javaHome = homeResult.stdout.trim();
    const lib = path.join(path.dirname(runtime), 'apache-tomcat-9.0.123/webapps/DocSystem/WEB-INF/lib');
    await fs.access(lib);
    classpath = path.join(lib, '*');
    java('javac', ['-encoding', 'UTF-8', '-cp', classpath, '-d', privateDir,
        ...['OfficeSheetsSlidesProbe.java', 'OfficeCoEditP0Probe.java', 'OfficeCoEditOpsProbe.java']
            .map(name => fileURLToPath(new URL('./' + name, import.meta.url)))]);
    java('java', ['-cp', privateDir + path.delimiter + classpath, 'OfficeSheetsSlidesProbe', 'create', privateDir]);
    java('java', ['-cp', privateDir + path.delimiter + classpath, 'OfficeCoEditP0Probe', 'create', path.join(privateDir, 'fixture.docx')]);
    process.env.PLAYWRIGHT_BROWSERS_PATH = path.join(runtime, 'browsers');
    const { request } = await import(pathToFileURL(path.join(runtime, 'node_modules/playwright-core/index.mjs')));
    context = await request.newContext({ timeout: 15000 });
    await api('/User/login.do', { userName: credentials.username, pwd: Buffer.from(credentials.password).toString('base64'), rememberMe: '0' });
    assert.ok(!(await list('', '')).some(item => item.name === directory), 'Smoke directory collision');
    directoryAttempted = true;
    await api('/Doc/addDoc.do', { reposId: 1, path: '', name: directory, type: 2, commitMsg: 'Create deployment smoke directory' });
    // Directory creation returns before its indexing lock is released.
    await sleep(2000);
    for (const sample of samples) {
        try { await run(sample); }
        catch (error) { sample.failure = error.message; }
        finally {
            if (activeWorker) {
                try { await closeWorker(); }
                catch {
                    sample.passed = false; sample.workerCloseFailed = true;
                    await activeWorker.terminate(); activeWorker = null;
                }
            }
            await fs.writeFile(reportFile, JSON.stringify(report, null, 2));
        }
    }
} catch (error) { report.failure = error.message; }
finally {
    if (activeWorker) {
        try { await closeWorker(); }
        catch {
            report.cleanup.workerCloseFailed = true;
            try { await activeWorker.terminate(); activeWorker = null; }
            catch { report.cleanup.workerTerminationFailed = true; }
        }
    }
    report.cleanup.worker = activeWorker === null;
    try {
        assert.equal(report.cleanup.worker, true, 'Worker still active; refusing repository cleanup');
        await cleanupRepository();
    } catch (error) { report.cleanup.repositoryFailed = true; report.cleanup.repositoryFailure = error.message; }
    if (context) {
        try { await context.dispose(); report.cleanup.requestContext = true; }
        catch { report.cleanup.requestContextFailed = true; }
    } else report.cleanup.requestContext = true;
    try { if (privateDir) await fs.rm(privateDir, { recursive: true, force: true }); report.cleanup.localFixtures = true; }
    catch { report.cleanup.localFixturesFailed = true; }
    report.passed = !report.failure && samples.every(sample => sample.passed)
        && ['worker', 'repository', 'requestContext', 'localFixtures'].every(key => report.cleanup[key] === true)
        && !report.cleanup.workerCloseFailed;
    report.finishedAt = new Date().toISOString();
    await fs.writeFile(reportFile, JSON.stringify(report, null, 2));
}
console.log(JSON.stringify({ passed: report.passed, report: reportFile,
    samples: samples.map(({ format, passed, failure }) => ({ format, passed, failure })), cleanup: report.cleanup }));
if (!report.passed) process.exitCode = 1;
