import fs from 'node:fs/promises';
import path from 'node:path';
import assert from 'node:assert/strict';
import { pathToFileURL } from 'node:url';
import { spawn, spawnSync } from 'node:child_process';
import { once } from 'node:events';
import readline from 'node:readline';

const [instance, runtime] = process.argv.slice(2);
const info = JSON.parse(await fs.readFile(path.join(instance, 'instance.json'), 'utf8'));
if (info.base_url !== 'http://127.0.0.1:8102/DocSystem' || !path.basename(instance).startsWith('docsys-acceptance-8102-')) throw Error('Wrong isolated instance');
const users = JSON.parse(await fs.readFile(path.join(instance, 'private/credentials.json'), 'utf8'));
const prior = JSON.parse(await fs.readFile(path.join(instance, 'evidence/p1-identity.json'), 'utf8'));
process.env.PLAYWRIGHT_BROWSERS_PATH = path.join(runtime, 'browsers');
const { chromium } = await import(pathToFileURL(path.join(runtime, 'node_modules/playwright-core/index.mjs')));
const browser = await chromium.launch({ headless: true });
const context = await browser.newContext();
const base = info.base_url;
const report = { scope: 'REAL_PRODUCT_WORKER_PLUGIN_NO_MODEL', checks: {}, receipts: [], passed: false };
const name = 'product-ops-' + Date.now() + '.docx';
const args = { reposId: prior.repositoryId, path: '', name };
report.file = name;
report.repositoryId = args.reposId;
let worker, workerExit, sequence = 0;
const pending = new Map();
async function api(route, form) {
    const response = await context.request.post(base + route, { form, headers: { 'X-Requested-With': 'XMLHttpRequest' } });
    const body = await response.json();
    if (!response.ok() || body.status !== 'ok') throw Error('API ' + route + ' failed ' + body.errorCode);
    return body.data;
}
function call(action, params = {}) {
    return new Promise((resolve, reject) => {
        const id = ++sequence;
        const timeout = setTimeout(() => { pending.delete(id); reject(Error(action + ' deadline exceeded')); }, 70000);
        pending.set(id, result => { clearTimeout(timeout); resolve(result); });
        worker.stdin.write(JSON.stringify({ id, action, params }) + '\n');
    });
}
function startWorker() {
    worker = spawn(path.join(runtime, 'bin/node'), [path.join(runtime, 'office-worker.mjs')], {
        env: { PATH: path.join(runtime, 'bin') + ':/usr/bin:/bin', PLAYWRIGHT_BROWSERS_PATH: path.join(runtime, 'browsers') }
    });
    workerExit = once(worker, 'exit');
    readline.createInterface({ input: worker.stdout }).on('line', line => {
        const result = JSON.parse(line);
        const callback = pending.get(result.id); pending.delete(result.id); callback?.(result);
    });
    let stderr = '';
    worker.stderr.on('data', data => { stderr += data; });
}
async function read() {
    const result = await call('read');
    assert.equal(result.success, true, 'Product read failed ' + result.code);
    report.lastState = result.data;
    return result.data;
}
async function edit(ops) {
    const result = await call('exec', { ops });
    report.receipts.push({ ops: ops.map(op => ({ ...op, ...(op.dataUrl ? { dataUrl: '[fixture image]' } : {}) })), response: result });
    assert.equal(result.success, true, 'Worker exec failed ' + result.code);
    assert.equal(result.data.complete, true, JSON.stringify(result.data));
    return read();
}
function paragraph(state, text) {
    const p = state.elements.find(e => e.type === 'paragraph' && e.text === text);
    assert.ok(p, 'Missing paragraph: ' + text);
    return { paragraph: p.index, expectedText: p.text };
}
function java(tool, parameters) {
    const result = spawnSync(path.join(info.java_home, 'bin', tool), parameters, { encoding: 'utf8', timeout: 30000 });
    if (result.status !== 0) throw Error('POI probe failed: ' + result.stderr);
    return result.stdout;
}
try {
    await api('/User/login.do', { userName: users.admin.name, pwd: Buffer.from(users.admin.password).toString('base64'), rememberMe: '0' });
    const fixture = await fs.readFile(path.join(instance, 'private/p0-poi/fixture.docx'));
    const uploaded = await context.request.post(base + '/Doc/uploadDoc.do', { multipart: { reposId: String(args.reposId), path: '', name, type: '1', size: String(fixture.length), uploadFile: { name, mimeType: 'application/vnd.openxmlformats-officedocument.wordprocessingml.document', buffer: fixture } } });
    assert.equal((await uploaded.json()).status, 'ok');
    const ticket = await api('/Bussiness/getAIOfficeTicket.do', args);
    startWorker();
    const opened = await call('open', { baseUrl: base, ...args, ticket: ticket.ticket });
    assert.equal(opened.success, true, 'Product worker open failed ' + opened.code);
    report.checks.workerAIIdentity = opened.data.participant === 'AI 助手（' + users.admin.name + '）';
    let state = await read();
    const initial = JSON.parse(JSON.stringify(state));
    const title = 'Product Centered Title';
    state = await edit([{ op: 'insert_paragraph', ...paragraph(state, 'Preserved introduction'), position: 'before', text: title }]);
    report.checks.insertParagraph = state.elements[0].text === title;
    state = await edit([{ op: 'replace_text', ...paragraph(state, 'Preserved introduction'), find: 'Preserved', replace: 'Edited' }]);
    report.checks.replaceText = state.elements.some(e => e.text === 'Edited introduction');
    const escaped = '中文😀 "quoted" C:\\docs\\file\nnext line';
    state = await edit([{ op: 'set_paragraph_text', ...paragraph(state, 'Edited introduction'), text: escaped }]);
    assert.ok(state.elements.some(e => e.text === escaped));
    state = await edit([{ op: 'replace_text', ...paragraph(state, escaped), find: '"quoted"', replace: '"updated"' }]);
    assert.ok(state.elements.some(e => e.text === escaped.replace('quoted', 'updated')));
    report.checks.escapedTextRoundTrip = true;
    const unicode = '中文😀alpha beta alpha';
    state = await edit([{ op: 'set_paragraph_text', ...paragraph(state, escaped.replace('quoted', 'updated')), text: unicode }]);
    const start = unicode.indexOf('alpha');
    state = await edit([{ op: 'set_text_format', ...paragraph(state, unicode), start, end: start + 5,
        bold: true, italic: true, underline: true, size: 14, font: 'Arial', color: '#123456', highlight: '#FFFF00' }]);
    report.unicodeParagraph = state.elements.find(e => e.text === unicode);
    const selected = report.unicodeParagraph.runs.filter(r => r.start >= start && r.end <= start + 5 && r.text);
    assert.equal(selected.map(r => r.text).join(''), 'alpha');
    assert.ok(selected.every(r => r.format.bold && r.format.italic && r.format.underline && r.format.size === 14
        && r.format.font === 'Arial' && r.format.color === '#123456' && r.format.highlight === '#ffff00'), JSON.stringify(selected));
    report.checks.rangeFormattingUnicode = true;
    const badRange = await call('exec', { ops: [{ op: 'set_text_format', ...paragraph(state, unicode), start: 3, end: 5, bold: true }] });
    report.checks.splitSurrogateRejected = badRange.data.results[0].code === 'INVALID_RANGE';
    state = await edit([{ op: 'set_paragraph_format', ...paragraph(state, title), alignment: 'center', left: 120, right: 240, firstLine: 60, before: 160, after: 200, line: 1.5, heading: 1 },
        { op: 'set_text_format', ...paragraph(state, title), bold: true, size: 16, font: 'Arial', color: '#AA2233' }]);
    report.title = state.elements[0];
    assert.equal(report.title.alignment, 'center');
    assert.equal(report.title.style, 'Heading 1');
    assert.equal(report.title.heading, 1);
    for (const [key, value] of Object.entries({ left: 120, right: 240, firstLine: 60, before: 160, after: 200, line: 360 })) assert.equal(report.title[key], value, key);
    assert.ok(report.title.runs.filter(r => r.text).every(r => r.format.bold && r.format.size === 16 && r.format.color === '#aa2233'));
    report.checks.paragraphFormatting = true;
    const missingStyle = await call('exec', { ops: [{ op: 'set_paragraph_format', ...paragraph(state, title), alignment: 'right', style: 'Missing Product Style' }] });
    assert.equal(missingStyle.data.results[0].code, 'STYLE_NOT_FOUND');
    assert.equal((await read()).elements[0].alignment, 'center');
    report.checks.unknownStyleRejectedBeforeEdit = true;
    state = await edit([{ op: 'delete_paragraph', ...paragraph(state, 'Preserved ending') }]);
    report.checks.deleteParagraph = !state.elements.some(e => e.text === 'Preserved ending');
    state = await edit([{ op: 'set_list', ...paragraph(state, 'Human concurrent paragraph'), type: 'bullet' }]);
    assert.ok(state.elements.find(e => e.text === 'Human concurrent paragraph').list);
    state = await edit([{ op: 'set_list', ...paragraph(state, 'Human concurrent paragraph'), type: 'numbered', level: 1 }]);
    assert.equal(state.elements.find(e => e.text === 'Human concurrent paragraph').list.level, 1);
    report.checks.bulletAndNumbered = true;
    state = await edit([{ op: 'set_list', ...paragraph(state, 'Human concurrent paragraph'), type: 'none' }]);
    report.listAfterRemoval = state.elements.find(e => e.text === 'Human concurrent paragraph').list;
    report.checks.removeList = report.listAfterRemoval === null;
    state = await edit([{ op: 'insert_table', ...paragraph(state, 'Human concurrent paragraph'), position: 'after', rows: [['A1', 'B1'], ['A2', 'B2']] }]);
    let table = state.elements.find(e => e.type === 'table');
    assert.deepEqual(table.rows, [['A1', 'B1'], ['A2', 'B2']]);
    state = await edit([{ op: 'set_table_cell_text', table: table.index, row: 1, col: 1, expectedText: 'B2', text: 'Changed cell' }]);
    assert.deepEqual(state.elements.find(e => e.type === 'table').rows, [['A1', 'B1'], ['A2', 'Changed cell']]);
    report.checks.tableAndCell = true;
    // Repository-image authorization is verified separately through Agent integration.
    const dataUrl = 'data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVQIHWP4z8DwHwAFgAI/ScLbtAAAAABJRU5ErkJggg==';
    state = await edit([{ op: 'insert_image', ...paragraph(state, 'Human concurrent paragraph'), dataUrl, width: 10, height: 10 }]);
    assert.equal(state.elements.find(e => e.text === 'Human concurrent paragraph').images, 1);
    report.checks.image = true;
    state = await edit([{ op: 'insert_page_break', ...paragraph(state, 'Human concurrent paragraph') }]);
    state = await edit([{ op: 'set_header', expectedText: '', text: 'Product header' }, { op: 'set_footer', expectedText: '', text: 'Product footer' }]);
    assert.equal(state.header, 'Product header'); assert.equal(state.footer, 'Product footer');
    report.checks.headerFooter = true;
    const conflict = await call('exec', { ops: [{ op: 'set_paragraph_text', paragraph: 0, expectedText: 'Stale title', text: 'Must not apply' },
        { op: 'delete_paragraph', ...paragraph(state, unicode) }] });
    report.conflict = conflict;
    report.checks.conflictStopsBatch = conflict.data.applied === 0 && conflict.data.results[0].code === 'CONFLICT' && conflict.data.results[1].status === 'skipped';
    const partial = await call('exec', { ops: [{ op: 'set_footer', expectedText: 'Product footer', text: 'Final footer' },
        { op: 'set_header', expectedText: 'Stale header', text: 'Must not apply' }] });
    report.partial = partial;
    report.checks.partialReceipt = partial.data.applied === 1 && !partial.data.complete && partial.data.results[1].code === 'CONFLICT';
    report.final = await read();
    const shot = await call('screenshot');
    assert.equal(shot.success, true);
    await fs.writeFile(path.join(instance, 'evidence/p23-product.png'), Buffer.from(shot.data.png, 'base64'));
    report.checks.screenshot = true;
    const closed = await call('close');
    assert.equal(closed.success, true);
    const [exitCode] = await workerExit;
    assert.equal(exitCode, 0);
    report.checks.gracefulWorkerExit = true;
    for (let i = 0; i < 45; i++) {
        const doc = await api('/Doc/getDoc.do', { ...args, docType: 1 });
        if (doc.docText?.includes(title) && doc.docText?.includes(unicode)) {
            const app = path.join(instance, 'runtime/tomcat/webapps/DocSystem');
            const probe = path.join(instance, 'private/p23-poi');
            await fs.mkdir(probe, { recursive: true });
            const cp = path.join(app, 'WEB-INF/lib/*');
            java('javac', ['-encoding', 'UTF-8', '-cp', cp, '-d', probe, new URL('./OfficeCoEditOpsProbe.java', import.meta.url).pathname]);
            report.persisted = JSON.parse(java('java', ['-cp', probe + ':' + cp, 'OfficeCoEditOpsProbe', doc.localRootPath + doc.path + doc.name]));
            break;
        }
        await new Promise(resolve => setTimeout(resolve, 1000));
    }
    assert.ok(report.persisted, 'Worker close did not persist accepted operations');
    const savedTitle = report.persisted.paragraphs.find(p => p.text === title);
    assert.equal(savedTitle.alignment, 'CENTER');
    assert.ok(savedTitle.runs.filter(r => r.text).every(r => r.bold && r.size === 16 && r.color === 'AA2233'));
    const savedUnicode = report.persisted.paragraphs.find(p => p.text === unicode);
    assert.ok(savedUnicode.runs.some(r => r.text === 'alpha' && r.bold && r.italic && r.underline === 'SINGLE'
        && r.highlight === 'yellow' && r.size === 14 && r.color === '123456'));
    assert.deepEqual(report.persisted.tables, [[['A1', 'B1'], ['A2', 'Changed cell']]]);
    assert.equal(report.persisted.images, 1);
    assert.ok(report.persisted.headers.join('').includes('Product header'));
    assert.ok(report.persisted.footers.join('').includes('Final footer'));
    report.checks.pageBreak = report.persisted.paragraphs.some(p => p.runs.some(r => r.xml.includes('type="page"')));
    report.checks.poiPersistedExact = true;
    const history = await api('/web/static/office-editor/getOfficeDocHistoryList.do', args);
    report.checks.versionAuthor = history.some(entry => entry.userName === 'AI 助手 via ' + users.admin.name);
    report.passed = Object.values(report.checks).every(value => value === true);
} catch (error) {
    report.failure = error.message;
    console.log(JSON.stringify({ failure: error.message }));
} finally {
    if (worker?.exitCode === null) { worker.kill('SIGTERM'); await workerExit; }
    await context.close(); await browser.close();
    await fs.writeFile(path.join(instance, 'evidence/p23-product-ops.json'), JSON.stringify(report, null, 2));
}
console.log(JSON.stringify({ passed: report.passed, checks: report.checks }));
if (!report.passed) process.exitCode = 1;
