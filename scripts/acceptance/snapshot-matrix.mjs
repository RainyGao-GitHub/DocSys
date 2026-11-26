import fs from 'node:fs/promises';
import path from 'node:path';
import os from 'node:os';
import assert from 'node:assert/strict';
import { spawn, spawnSync } from 'node:child_process';
import readline from 'node:readline';
import { pathToFileURL } from 'node:url';
import { createHash } from 'node:crypto';

// Probe real adapters and saved bytes, retaining every failed case independently.
const [manifest, output, filter = '', mode = 'read'] = process.argv.slice(2);
const root = path.resolve(new URL('../../', import.meta.url).pathname);
const runtime = path.join(os.homedir(), '.local/share/docsys-dev/browser-runtime');
const base = 'http://127.0.0.1:8100/DocSystem';
const java = spawnSync('/usr/libexec/java_home', ['-v', '1.8'], { encoding: 'utf8' }).stdout.trim() + '/bin/java';
const verifier = path.join(root, 'WebRoot/WEB-INF/office-verifier');
const { request } = await import(pathToFileURL(path.join(runtime, 'node_modules/playwright-core/index.mjs')));
const client = await request.newContext();
await fs.mkdir(output, { recursive: true });
const results = [], stamp = Date.now();
const save = (file, data) => fs.writeFile(file, JSON.stringify(data, null, 2));
const pause = ms => new Promise(resolve => setTimeout(resolve, ms));
async function api(route, form) {
    const response = await client.post(base + route, { form, timeout: 60000 });
    const body = await response.json();
    if (!response.ok() || !(body.status === 'ok' || body.success === true)) {
        const error = Error(route + ': ' + (body.errorCode || body.msgInfo)); error.code = body.errorCode; throw error;
    }
    return body.data;
}
function worker() {
    const child = spawn(path.join(runtime, 'bin/node'), [path.join(runtime, 'office-worker.mjs')], {
        env: { ...process.env, PLAYWRIGHT_BROWSERS_PATH: path.join(runtime, 'browsers') }, stdio: ['pipe', 'pipe', 'pipe'] });
    const pending = new Map(); let sequence = 0;
    child.stderr.resume(); const exited = new Promise(resolve => child.once('exit', resolve));
    const lines = readline.createInterface({ input: child.stdout });
    lines.on('line', line => {
        let reply; try { reply = JSON.parse(line); } catch { return; }
        const p = pending.get(reply.id); if (!p) return;
        pending.delete(reply.id); clearTimeout(p.timer);
        reply.success ? p.resolve(reply.data) : p.reject(Error(reply.code));
    });
    function call(action, params = {}) {
        return new Promise((resolve, reject) => {
            const id = ++sequence, timer = setTimeout(() => { pending.delete(id); reject(Error(action + ' timed out')); }, 65000);
            pending.set(id, { resolve, reject, timer }); child.stdin.write(JSON.stringify({ id, action, params }) + '\n');
        });
    }
    return { call, async close() {
        try { if (child.exitCode === null) await call('close'); }
        finally { await Promise.race([exited, pause(8000)]); if (child.exitCode === null) child.kill('SIGTERM'); lines.close(); }
    } };
}
try {
    const credentials = JSON.parse(await fs.readFile(path.join(os.homedir(), '.local/share/docsys-dev/credentials.json')));
    await api('/User/login.do', { userName: credentials.username, pwd: Buffer.from(credentials.password).toString('base64'), rememberMe: '0' });
    for (const item of JSON.parse(await fs.readFile(manifest)).filter(x => !filter || x.id.includes(filter))) {
        const folder = path.join(output, item.id); await fs.mkdir(folder, { recursive: true });
        const target = { reposId: 1, path: '', name: 'matrix-' + stamp + '-' + item.id + '.' + item.format };
        const row = { ...item, target, stages: [] }; results.push(row); let current;
        try {
            const bytes = await fs.readFile(item.file); await fs.writeFile(path.join(folder, 'source.' + item.format), bytes);
            row.sourceHash = createHash('sha256').update(bytes).digest('hex');
            const response = await client.post(base + '/Doc/uploadDoc.do', { multipart: { ...target, type: '1', size: String(bytes.length),
                uploadFile: { name: target.name, mimeType: 'application/octet-stream', buffer: bytes } } });
            assert.equal((await response.json()).status, 'ok');
            let previous, edit;
            for (const stage of mode === 'edit' ? ['opened', 'edited', 'reopened'] : ['opened', 'reopened']) {
                if (!current) {
                    const ticket = await api('/Bussiness/getAIOfficeTicket.do', target); current = worker();
                    await current.call('open', { baseUrl: base, ...target, ticket: ticket.ticket });
                }
                if (stage === 'edited') {
                    let op;
                    if (item.format === 'pptx') {
                        const change = item.textChange || {slide:1,shape:0,text:'本周进展已复核'};
                        const shape = previous.slides[change.slide].shapes[change.shape];
                        op = { op:'set_shape_text', slide:change.slide, shapeId:shape.id, expected:shape.expected, text:change.text };
                    } else if (item.format === 'docx') {
                        const change = item.textChange || { before:'本周按原计划推进。', after:'本周完成接口联调，下周进入验收。' };
                        const p = previous.elements.find(x => x.text === change.before);
                        op = { op:'set_paragraph_text', paragraph:p.index, expectedText:p.text, text:change.after };
                    } else {
                        const change = item.cellChange || {cell:'B2',value:'联调连接线已复核'};
                        const cell = previous.cells.find(x => x.address === change.cell);
                        op = { op:'set_cell_value', sheet:item.sheet || '明细', cell:change.cell, expected:cell.expected, value:change.value };
                    }
                    await save(path.join(folder,'edit-request.json'),op);
                    edit = await current.call('exec',{ops:[op]}); await save(path.join(folder,'edit-receipt.json'),edit);
                    assert.equal(edit.complete,true,JSON.stringify(edit.results));
                }
                await current.call('flush');
                const params = item.format === 'xlsx' ? { sheet: item.sheet || '明细', range: item.range || 'A1:M12' } : {};
                const observed = await current.call('read', params); await save(path.join(folder, stage + '.json'), observed);
                previous = observed;
                const receipt = await api('/agent/office/snapshot', { vid: 1, path: '', name: target.name });
                const snapshot = Buffer.from(receipt.snapshotBase64, 'base64'); delete receipt.snapshotBase64;
                assert.equal(createHash('sha256').update(snapshot).digest('hex'), receipt.sha256);
                await fs.writeFile(path.join(folder, stage + '.' + item.format), snapshot); await save(path.join(folder, stage + '-receipt.json'), receipt);
                const result = spawnSync(java, ['-Xmx512m', '-cp', verifier + '/classes:' + verifier + '/lib/*',
                    'com.DocSystem.agent.office.OfficeVerificationWorker', item.format, path.join(folder, stage + '.json'),
                    path.join(folder, stage + '.' + item.format), path.join(folder, stage + '-verification.json')], { encoding: 'utf8', timeout: 45000 });
                assert.equal(result.status, 0, result.stderr);
                const verified = JSON.parse(await fs.readFile(path.join(folder, stage + '-verification.json')));
                row.stages.push({ stage, ...verified });
                if (item.format === 'docx' && item.textChange && mode === 'edit') {
                    const checked = spawnSync('python3', [path.join(root,'scripts/acceptance/office_journey_checks.py'),
                        '--scenario','docx-numbering','--before',path.join(folder,'source.docx'),
                        '--after',path.join(folder,stage+'.docx'),'--output',path.join(folder,stage+'-independent.json'),
                        ...(stage === 'opened' ? ['--expect-original'] : [])], { encoding:'utf8' });
                    row.stages[row.stages.length - 1].independentPassed = checked.status === 0;
                }
                if (item.format === 'pptx' && item.textChange && mode === 'edit') {
                    const checked = spawnSync('python3', [path.join(root,'scripts/acceptance/ppt_numbering_checks.py'),
                        '--before',path.join(folder,'source.pptx'),'--after',path.join(folder,stage+'.pptx'),
                        '--output',path.join(folder,stage+'-independent.json'),
                        ...(stage === 'opened' ? ['--expect-original'] : [])], { encoding:'utf8' });
                    row.stages[row.stages.length - 1].independentPassed = checked.status === 0;
                }
                if (item.format === 'xlsx' && item.cellChange && mode === 'edit') {
                    const checked = spawnSync('python3', [path.join(root,'scripts/acceptance/finance_checks.py'),
                        '--before',path.join(folder,'source.xlsx'),'--after',path.join(folder,stage+'.xlsx'),
                        '--output',path.join(folder,stage+'-independent.json'),
                        ...(stage === 'opened' ? ['--expect-original'] : [])], { encoding:'utf8' });
                    row.stages[row.stages.length - 1].independentPassed = checked.status === 0;
                }
                if (stage === 'reopened') {
                    const shot = await current.call('screenshot', item.format === 'xlsx' ? params : { page: item.screenshotPage || 1 });
                    await fs.writeFile(path.join(folder, 'page-01.png'), Buffer.from(shot.png, 'base64'));
                }
                if (mode === 'edit' && (stage === 'opened' || stage === 'reopened')) continue;
                await current.close(); current = null;
                for (let attempt = 0; attempt < 90; attempt++) {
                    let state;
                    try { state = await api('/agent/office/document-state', { vid: 1, path: '', name: target.name }); }
                    catch (error) { if (error.code !== 'OFFICE_BUSY' || attempt === 89) throw error; await pause(500); continue; }
                    if (state.repositoryUpdated && state.source === 'REPOSITORY_FILE' && state.editing.editors === 0) break;
                    if (attempt === 89) throw Error('Repository save not materialized'); await pause(500);
                }
            }
        } catch (error) { row.error = error.stack; }
        finally { if (current) await current.close().catch(() => {}); }
        await save(path.join(output, 'report.json'), results);
        console.log(JSON.stringify({ id: item.id, stages: row.stages.map(s => ({ stage:s.stage, status:s.verification?.status,
            failures:s.verification?.failures, unverifiedCount:s.verification?.unverified?.length })), error: row.error }));
    }
} finally { await client.dispose(); }
