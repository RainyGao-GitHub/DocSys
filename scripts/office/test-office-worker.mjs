import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import vm from 'node:vm';
import { createHash, randomUUID } from 'node:crypto';

const source = (await fs.readFile(new URL('../browser/office-worker.mjs', import.meta.url), 'utf8'))
    .replace(/^import .*;\n/gm, '').split('const input = readline.createInterface')[0]
    + '\nglobalThis.workerTest = { execute, bind(type, value, bridge) { documentType=type; page=value; plugin=bridge; } };';

function fixture({ dirty = true, delay = 700, connected = true, throwSave = false } = {}) {
    let now = 0, next = 0, modified = dirty, history = dirty;
    const timers = new Map(), calls = [];
    const setTimer = (callback, ms, interval) => { const id = ++next; timers.set(id, { callback, at: now + ms, interval }); return id; };
    const globals = {
        setTimeout: (fn, ms) => setTimer(fn, ms), clearTimeout: id => timers.delete(id),
        setInterval: (fn, ms) => setTimer(fn, ms, ms), clearInterval: id => timers.delete(id)
    };
    const transport = { aBa: null, s_b: null, rM: connected ? 1 : 0, Nfb() { return this.rM; },
        RTf() { calls.push('ack'); this.aBa = null; this.rM = 1; modified = false; api.P8 = true; } };
    const originalReceiver = transport.RTf;
    const api = { pl: { lm: transport }, P8: true,
        isDocumentModified: () => !api.P8 || modified,
        asc_isDocumentModified: () => !api.P8 || modified,
        asc_isDocumentCanSave: () => false,
        asc_Save(autosave) {
            assert.equal(autosave, true, 'Native autosave must not request force-save');
            calls.push('save');
            if (throwSave) throw Error('native save failed');
            if (!modified || !api.P8 || !connected) return false;
            api.P8 = false; transport.rM = 3; transport.aBa = 1;
            // Native collaboration resets its local history before the final server acknowledgement.
            history = false;
            if (delay !== null) globals.setTimeout(() => transport.RTf({ index: 4 }), delay);
            return true;
        }
    };
    let currentType = 'slide';
    const frame = { url: () => '/' + ({ slide: 'presentationeditor', cell: 'spreadsheeteditor', word: 'documenteditor' }[currentType]) + '/main/index.html',
        evaluate(fn, argument) { return vm.runInNewContext('(' + fn.toString() + ')(argument)', {
            window: { editor: currentType === 'cell' ? undefined : api, Asc: { editor: api }, AscCommon: { y8b: { K8a: 1 }, History: { L1: () => history } } }, argument,
            requestAnimationFrame: callback => callback(), ...globals
        }); } };
    const page = { isClosed: () => false, frames: () => [frame],
        screenshot: async () => Buffer.from('image') };
    const bridge = { evaluate: async (_fn, request) => {
        if (typeof request === 'string') return { images: [] };
        if (request.action === 'view') { calls.push(request); return { sheet: { id: request.sheetId }, range: request.range, selectionOnly: true }; }
        return request;
    } };
    const context = vm.createContext({ createHash, randomUUID, Buffer, process, URL });
    vm.runInContext(source, context);
    const worker = context.workerTest;
    worker.bind('slide', page, bridge);
    return { calls, transport, originalReceiver, timers,
        bind(type) { currentType = type; worker.bind(type, page, bridge); },
        execute(action, params = {}) { return worker.execute({ id: 1, action, params }); },
        advance(ms) {
            const end = now + ms;
            while (true) {
                const first = [...timers].filter(([, timer]) => timer.at <= end).sort((a, b) => a[1].at - b[1].at)[0];
                if (!first) break;
                const [id, timer] = first; now = timer.at;
                if (timer.interval) timer.at += timer.interval; else timers.delete(id);
                timer.callback();
            }
            now = end;
        }
    };
}

let cases = 0;
const delayed = fixture();
let settled = false;
const pending = delayed.execute('flush').then(value => { settled = true; return value; });
delayed.advance(600);
await Promise.resolve();
assert.equal(settled, false, 'Unsent local history becoming empty is not a server acknowledgement');
delayed.advance(200);
const flushed = await pending;
assert.equal(flushed.saveAcknowledged, true);
assert.equal(flushed.persistence, 'collaboration');
assert.equal(flushed.saveStatus.acknowledgements, 1);
assert.equal(delayed.transport.RTf, delayed.originalReceiver);
assert.equal(delayed.timers.size, 0);
cases++;

const noAck = fixture({ delay: null });
const never = assert.rejects(noAck.execute('flush'), /SAVE_TIMEOUT/);
noAck.advance(20000);
await never;
assert.equal(noAck.transport.RTf, noAck.originalReceiver, 'Timeout must restore the native receiver');
assert.equal(noAck.timers.size, 0);
cases++;

const offline = fixture({ dirty: false, connected: false });
const disconnected = assert.rejects(offline.execute('flush'), /SAVE_TIMEOUT/);
offline.advance(20000);
await disconnected;
cases++;

const clean = fixture({ dirty: false });
assert.equal((await clean.execute('flush')).saveAcknowledged, true);
assert.deepEqual(clean.calls, ['save']);
assert.equal(clean.transport.RTf, clean.originalReceiver);
cases++;
const spreadsheet = fixture();
spreadsheet.bind('cell');
const cellSave = spreadsheet.execute('flush');
spreadsheet.advance(800);
assert.equal((await cellSave).saveAcknowledged, true, 'XLSX uses Asc.editor and asc_isDocumentModified');
cases++;

const error = fixture({ throwSave: true });
await assert.rejects(error.execute('flush'), /SAVE_FAILED/);
assert.equal(error.transport.RTf, error.originalReceiver);
cases++;

const validation = fixture();
await assert.rejects(validation.execute('flush', { page: 1 }), /INVALID_ARGUMENTS/);
assert.equal((await validation.execute('read', { slide: 0 })).slide, 0);
for (const slide of ['1', -1, 0.5, null]) await assert.rejects(validation.execute('read', { slide }), /INVALID_ARGUMENTS/);
validation.bind('cell');
assert.equal((await validation.execute('read', { sheet: 'Data', range: 'A1' })).range, 'A1');
assert.equal((await validation.execute('exec', { ops: [{ op: 'delete_rows' }], undoBudgetBytes: 12345 })).undoBudgetBytes, 12345);
for (const undoBudgetBytes of [-1, 0.5, '123', null, 8 * 1024 * 1024 + 1]) {
    await assert.rejects(validation.execute('exec', { ops: [{}], undoBudgetBytes }), /INVALID_ARGUMENTS/);
}
assert.equal((await validation.execute('exec', { ops: Array.from({ length: 50 }, () => ({})), undoBudgetBytes: 0 })).ops.length, 50);
await assert.rejects(validation.execute('exec', { ops: Array.from({ length: 51 }, () => ({})), undoBudgetBytes: 0 }), /INVALID_ARGUMENTS/);
await assert.rejects(validation.execute('read', { slide: 0 }), /INVALID_ARGUMENTS/);
assert.equal((await validation.execute('screenshot')).width, 1440);
const region = await validation.execute('screenshot', { sheetId: 'sheet-two', range: 'C5:E12' });
assert.equal(region.sheet.id, 'sheet-two');
assert.equal(region.range, 'C5:E12');
assert.equal(region.view, 'viewport');
assert.deepEqual(JSON.parse(JSON.stringify(validation.calls.at(-1))), { action: 'view', documentType: 'cell', sheetId: 'sheet-two', range: 'C5:E12' });
await assert.rejects(validation.execute('screenshot', { page: 1 }), /INVALID_ARGUMENTS/);
await assert.rejects(validation.execute('screenshot', { range: '' }), /INVALID_ARGUMENTS/);
validation.bind('word');
await assert.rejects(validation.execute('exec', { ops: [{}], undoBudgetBytes: 1 }), /INVALID_ARGUMENTS/);
await assert.rejects(validation.execute('read', { slide: 0 }), /INVALID_ARGUMENTS/);
cases++;

console.log(JSON.stringify({ passed: true, cases, scope: 'WORKER_VM_WITH_DELAYED_SAVE_ACK_AND_TIMEOUT' }));
