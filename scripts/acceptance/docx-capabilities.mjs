// VM acceptance: no server, files, or document sessions are created.
import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import vm from 'node:vm';
import { createHash } from 'node:crypto';

const source = await fs.readFile(new URL('../../WebRoot/web/static/sdkjs-plugins/docsys-ai/plugin.js', import.meta.url), 'utf8');
const sdk = await fs.readFile(new URL('../../WebRoot/web/static/office-editor/sdkjs/word/sdk-all.js', import.meta.url), 'utf8');
for (const entry of ['Version: 7.0.1 (build:37)', 'Tb.prototype.SetPageSize=Tb.prototype.FZa',
    'Tb.prototype.SetPageMargins=Tb.prototype.wya', 'Za.prototype.AddRow=Za.prototype.NAc',
    'Za.prototype.RemoveRow=Za.prototype.rob', 'Za.prototype.Delete=Za.prototype.MY',
    'Za.prototype.AddColumn=Za.prototype.DGb', 'Za.prototype.RemoveColumn=', 'Za.prototype.MergeCells=Za.prototype.dKa',
    'Za.prototype.Split=Za.prototype.Mo', 'Pd.prototype.Delete=Pd.prototype.MY', 'this.zo=Sa',
    'Rc(nc){return 25.4/72/20*nc}', 'Qq=1,In=2', 'pk:function(){return this.oh(!1).Il}']) {
    assert.ok(sdk.includes(entry), 'Pinned SDK contract changed: ' + entry);
}
assert.ok(!new RegExp('(?:Undo|asc_Undo)' + String.fromCharCode(92) + 's*' + String.fromCharCode(92) + '(').test(source), 'Global undo is prohibited');
const clone = value => JSON.parse(JSON.stringify(value));
let id = 0;
function imageFixture(source) {
    const raw = { Ya: 'image' + ++id, zo: { qj: source, mb() { return { qj: this.qj }; } }, U$(value) { this.zo = value; } };
    const fg = { Ya: 'drawing' + id, width: 40, height: 20, AUb() { return this.width; }, BUb() { return this.height; } };
    raw.parent = fg;
    return { Image: raw, fg, GetParentParagraph: () => ({}), SetSize(w, h) { fg.width = w / 36000; fg.height = h / 36000; }, Delete() {
        const table = body.find(e => e.images?.includes(this)); table.images.splice(table.images.indexOf(this), 1); return true;
    } };
}
class Paragraph {
    constructor(raw = {}) {
        this.Ia = { Ya: raw.id || 'p' + ++id, fa: {}, ib: { qa: {} }, aa: [{}],
            vd() {}, tn: () => raw.text || '', ym: () => ({ Fb: {}, ib: {} }) };
        nativeLock(this.Ia);
        this.raw = raw;
    }
    GetClassType() { return 'paragraph'; }
    GetElementsCount() { return 0; }
    GetAllImages() { return []; }
    GetNumbering() { return null; }
    GetParaPr() { return { GetStyle: () => null, GetJc: () => 'left', GetIndLeft: () => 0, GetIndRight: () => 0,
        GetIndFirstLine: () => 0, GetSpacingBefore: () => 0, GetSpacingAfter: () => 0,
        GetSpacingLineValue: () => 240, GetSpacingLineRule: () => 'auto' }; }
    Select() {}
}
class Table {
    constructor(raw = {}) {
        this.Table = { Ya: raw.id || 't' + ++id, aA: raw.style || 'table', WN: raw.look || {},
            Jg: Array.from({ length: raw.cols || 2 }, (_, i) => (i + 1) * 40) };
        this.Table.nna = widths => { let edge = 0; this.Table.Jg = widths.map(width => edge += width); };
        this.Table.rwa = value => { this.layout = value; };
        this.Table.ria = (type, value) => { this.preferredWidth = value; };
        this.rows = raw.rows || [['A', 'B'], ['C', 'D']];
        this.format = raw.format || 'original';
        if (raw.widths) this.Table.nna(raw.widths);
        this.span = raw.span || 1;
        this.merge = raw.merge || 1;
        this.images = (raw.images || []).map(source => imageFixture(typeof source === 'string' ? source : source.Image.zo.qj));
    }
    GetClassType() { return 'table'; }
    GetRowsCount() { return this.rows.length; }
    GetRow(r) {
        const table = this;
        return { GetCellsCount: () => table.rows[r].length, GetCell: c => ({
            r, c, Kb: { pk: () => table.span, jm: () => table.merge },
            SetWidth() {},
            GetContent: () => ({ GetElementsCount: () => 1, GetElement: () => {
                const p = new Paragraph({ text: table.rows[r][c] });
                p.GetAllImages = () => r === 0 && c === 0 ? table.images : [];
                return p;
            } })
        }) };
    }
    AddRow(cell, before) { this.rows.splice(cell.r + (before ? 0 : 1), 0, this.rows[0].map(() => '')); return this.GetRow(cell.r); }
    RemoveRow(cell) { this.rows.splice(cell.r, 1); return false; }
    AddColumn(cell, before) { this.rows.forEach(row => row.splice(cell.c + (before ? 0 : 1), 0, '')); this.Table.Jg.push(this.Table.Jg.at(-1) + 40); }
    RemoveColumn(cell) { this.rows.forEach(row => row.splice(cell.c, 1)); this.Table.Jg.pop(); return false; }
    Delete() { body.splice(body.indexOf(this), 1); return true; }
    Select() {}
    SetStyle(style) { this.Table.aA = style.GetName(); return true; }
    SetTableLook(a, b, c, d, e, f) { this.Table.WN = { vja: a, Hba: b, Coa: c, wja: d, eua: e, xAa: f }; }
}
let body, sectionCount, rawSection;
const section = { get Bs() { return rawSection; } };
function reset() {
    body = [new Paragraph({ text: 'Preserved introduction' }), new Table(), new Paragraph({ text: 'Preserved conclusion' })];
    sectionCount = 1;
    rawSection = { Ya: 'section1', Or: { W: 210.000123, Eb: 297.000234, cna: 0 },
        am: { Da: 25.400123, Qa: 25.400234, Sa: 25.400345, Ta: 25.400456 },
        FZa(w, h) { this.Or.W = w; this.Or.Eb = h; },
        eub(value) { if ((this.Or.W > this.Or.Eb ? 1 : 0) !== value) this.Or.cna = value; },
        wya(l, t, r, b) { Object.assign(this.am, { Da: l, Qa: t, Sa: r, Ta: b }); } };
}
const styles = { normal: { Fa: 'Normal', ea: 1 }, table: { Fa: 'table', ea: 3 } };
const style = name => ({ GetName: () => name, GetType: () => name === 'table' ? 'table' : 'paragraph' });
const doc = {
    Document: { gg: { cf: styles, ob: {} }, kd() {}, cVa: () => true,
        Gd: { nbc() { lockIds = []; }, r0b(value, callback) { lockCallback = callback; if (!deferLock) callback(lockBusy); } } },
    GetElementsCount: () => body.length, GetElement: i => body[i],
    GetFinalSection: () => section, GetSections: () => new Array(sectionCount).fill(section),
    GetDefaultStyle: () => style('Normal'), GetStyle: style,
    GetAllImages: () => body.filter(e => e instanceof Table).flatMap(t => t.images),
    AddElement(i, element) { body.splice(i, 0, element); }, RemoveElement(i) { body.splice(i, 1); }
};
function serializeElement(raw) {
    const table = body.find(e => e instanceof Table && e.Table === raw);
    if (table) return { type: 'table', rows: table.rows, style: raw.aA, look: raw.WN,
        format: table.format, cols: raw.Jg.length, span: table.span, merge: table.merge,
        widths: raw.Jg.map((edge, i, edges) => edge - (i ? edges[i - 1] : 0)),
        images: table.images.map(image => image.Image.zo.qj), styles: clone(styles) };
    return { type: 'paragraph', text: raw.tn() };
}
class Writer {
    constructor() { this.er = { SRa: {} }; }
    rFd() {}
    nLb(raw) { this.data = serializeElement(raw); }
    oLb(raw) { this.data = serializeElement(raw); }
    mFd() {}
    eYa() {
        const payload = Buffer.from(JSON.stringify(this.data));
        const header = Buffer.alloc(10);
        header[0] = 1; header[1] = 6; header.writeUInt32LE(6, 2); header.writeUInt32LE(payload.length, 6);
        return 'DOCY;v1;x;' + Buffer.concat([header, payload]).toString('base64');
    }
}
class Reader {
    fOe(binary) {
        const bytes = Buffer.from(binary.split(';').at(-1), 'base64');
        return { content: [JSON.parse(bytes.subarray(10).toString())] };
    }
}
let listener;
let deferLock = false, lockBusy = false, lockCallback, lockIds = [];
const window = { Asc:{c_oAscPageOrientation:{PagePortrait:0,PageLandscape:1}}, location: { origin: 'http://127.0.0.1', href: 'http://127.0.0.1/plugin.html' },
    addEventListener(type, fn) { listener = fn; }, document: { querySelectorAll: () => [{
        src: '/sdkjs-plugins/docsys-ai/index.html', contentWindow: { postMessage(data) {
            listener({ source: window.parent, origin: window.location.origin, data });
        } }
    }] } };
window.parent = {};
window.editor = { Ea: { Ua: { Bf() {} } }, hUc() {}, fUc(callback) { callback(); } };
function nativeLock(raw) { raw.Ib = () => raw.Ya; raw.cg = { Vn(value) { lockIds.push(value); } }; }
const prepareLocks = () => { body.forEach(e => { nativeLock(e.Ia || e.Table); e.images?.forEach(i => nativeLock(i.fg)); }); };
const Asc = { scope: {}, plugin: { info: {}, callCommand(fn, close, recalculate, callback) { fn(); callback(); } } };
const context = vm.createContext({ window, Asc, Api: { GetDocument: () => doc, CreateParagraph: () => new Paragraph(), CreateTable: () => new Table() },
    AscCommonWord: { Vk: Writer, bVa: Reader }, AscCommon: { dH: { Ryc: source => source, B2: source => source } },
    AscFonts: { Xxb: {} }, AscFormat: { hla: class {} },
    AscDFH: { Zkc: 1 },
    atob: s => Buffer.from(s, 'base64').toString('binary'), btoa: s => Buffer.from(s, 'binary').toString('base64'),
});
vm.runInContext(source, context);
const invoke = request => window.docsysAI.command({ documentType: 'word', editorInstance: 'vm', ...request });
const read = () => invoke({ action: 'read', imageKeys: {} });
const exec = ops => { prepareLocks(); return invoke({ action: 'exec', ops, imageKeys: {} }); };
const tableOp = async (op, extra = {}) => { const t = (await read()).elements.find(e => e.type === 'table'); return exec([{ op, table: t.index, expected: t.expected, ...extra }]); };
let checks = 0;
async function test(name, run) { reset(); await run(); checks++; console.log('PASS', name); }

await test('compact SHA-256 native signature detects format changes', async () => {
    const t = (await read()).elements[1];
    assert.match(t.expected, /^sha256:[a-f0-9]{64}$/);
    const helper = source.slice(source.indexOf('                function fingerprint('), source.indexOf('                function tableExpected('));
    for (const input of ['', 'abc', '中文🙂', 'x'.repeat(200)]) {
        assert.equal(vm.runInNewContext(helper + '\nfingerprint(' + JSON.stringify(input) + ')'),
            'sha256:' + createHash('sha256').update(input).digest('hex'));
    }
    body[1].format = 'human changed borders';
    assert.notEqual((await read()).elements[1].expected, t.expected);
    assert.equal((await exec([{ op: 'delete_table', table: 1, expected: t.expected }])).results[0].code, 'CONFLICT');
    assert.equal(body.length, 3);
});
await test('same text with changed style, merge, or identity invalidates expected', async () => {
    for (const change of [() => { styles.table.color = 'red'; }, () => { body[1].span = 2; }, () => { body[1].Table.Ya += 'other'; }]) {
        const before = (await read()).elements[1].expected; change();
        assert.notEqual((await read()).elements[1].expected, before);
    }
    delete styles.table.color;
});
await test('binary media SHA-256 covers every byte without Unicode encoding', async () => {
    const helper = source.slice(source.indexOf('                function fingerprint('), source.indexOf('                function tableExpected('));
    const bytes = String.fromCharCode(...Array.from({ length: 256 }, (_, i) => i));
    assert.equal(vm.runInNewContext(helper + ';fingerprint(' + JSON.stringify(bytes) + ', true)'),
        'sha256:' + createHash('sha256').update(Buffer.from(bytes, 'latin1')).digest('hex'));
});
await test('image byte hashes participate in table expected and missing media rejects read', async () => {
    const source = 'http://127.0.0.1/image.png';
    body[1].images = [imageFixture(source)];
    const state = hash => invoke({ action: 'read', imageKeys: { [source]: { hash, dataUrl: 'data:image/png;base64,YQ==' } } });
    const before = (await state('bytes-a')).elements[1].expected;
    assert.notEqual((await state('bytes-b')).elements[1].expected, before);
    assert.equal(body[1].images[0].Image.zo.qj, source, 'Temporary normalization must restore original source');
    await assert.rejects(read(), /IMAGE_SOURCE_UNAVAILABLE/);
});
await test('delete table preserve neighboring content and native format', async () => {
    const reply = await tableOp('delete_table');
    assert.equal(reply.complete, true); assert.equal(body.length, 2);
    assert.equal(body[0].raw.text, 'Preserved introduction'); assert.equal(body[1].raw.text, 'Preserved conclusion');
});
await test('insert before/after and delete row', async () => {
    const original = clone(body[1].rows);
    const first = await tableOp('insert_table_row', { row: 0, position: 'before' });
    assert.deepEqual(body[1].rows, [['', ''], ...original]);
    const second = await tableOp('insert_table_row', { row: 1, position: 'after' });
    assert.deepEqual(body[1].rows[2], ['', '']);
    const third = await tableOp('delete_table_row', { row: 1 });
    assert.equal(third.complete, true);
});
await test('reject missing expected, invalid rows/position, merges and final row', async () => {
    for (const [extra, code] of [[{ expected: undefined }, 'EXPECTED_REQUIRED'], [{ row: -1 }, 'INVALID_TABLE_ROW'],
        [{ row: 10 }, 'INVALID_TABLE_ROW'], [{ row: 0, position: 'invalid' }, 'INVALID_POSITION']]) {
        const reply = await tableOp('insert_table_row', { row: 0, position: 'after', ...extra });
        assert.equal(reply.results[0].code, code); assert.equal(reply.applied, 0);
    }
    for (const field of ['span', 'merge']) {
        body[1][field] = 2;
        assert.equal((await tableOp('delete_table_row', { row: 0 })).results[0].code, 'MERGED_TABLE_UNSUPPORTED');
        body[1][field] = 1;
    }
    body[1].rows = [['A', 'B']];
    assert.equal((await tableOp('delete_table_row', { row: 0 })).results[0].code, 'CANNOT_DELETE_LAST_ROW');
});
await test('page layout uses twips', async () => {
    const original = clone(rawSection); const before = (await read()).pageLayout;
    const reply = await exec([{ op: 'set_page_layout', expected: before.expected, width: 16838, height: 11906, left: 1000, bottom: 1200 }]);
    assert.equal(reply.complete, true);
    assert.equal(rawSection.Or.cna, 1, 'Landscape orientation is recorded before changing dimensions');
});
await test('page validation precedes mutation; reject stale and multi-section state', async () => {
    const before = (await read()).pageLayout; const original = clone(rawSection);
    for (const extra of [{}, { width: 12000 }, { left: -1 }, { width: 10, height: 10 }, { left: 20000 }, { top: Infinity }]) {
        const reply = await exec([{ op: 'set_page_layout', expected: before.expected, ...extra }]);
        assert.equal(reply.results[0].code, 'INVALID_PAGE_LAYOUT'); assert.deepEqual(clone(rawSection), original);
    }
    assert.equal((await exec([{ op: 'set_page_layout', expected: 'stale', left: 1000 }])).results[0].code, 'CONFLICT');
    sectionCount = 2;
    assert.equal((await read()).pageLayout.code, 'MULTI_SECTION_UNSUPPORTED');
    assert.equal((await exec([{ op: 'set_page_layout', expected: before.expected, left: 1000 }])).results[0].code, 'MULTI_SECTION_UNSUPPORTED');
});
await test('partial success stops later operations', async () => {
    const original = clone(rawSection), expected = (await read()).pageLayout.expected;
    const reply = await exec([{ op: 'set_page_layout', expected, left: 1000 },
        { op: 'delete_table', table: 1, expected: 'stale' }, { op: 'delete_table', table: 1, expected: 'stale' }]);
    assert.deepEqual(clone(reply.results).map(r => r.status), ['applied', 'failed', 'skipped']);
    assert.equal(reply.applied, 1);
    assert.ok(reply.document?.elements); assert.equal(reply.document.pageLayout.left, 1000);
});
await test('image failure returns definite precondition rejection without mutations', async () => {
    body[1].images = [imageFixture('https://external.invalid/image.png')];
    await assert.rejects(read(), /IMAGE_SOURCE_UNAVAILABLE/);
    const reply = await exec([{ op: 'delete_table', table: 1, expected: 'stale' }]);
    assert.equal(reply.results[0].code, 'IMAGE_SOURCE_UNAVAILABLE'); assert.equal(reply.applied, 0);
    assert.equal(reply.sideEffect, 'NONE_PRECONDITION_REJECTION'); assert.equal(body.length, 3);
});
await test('table formatting uses its own expected signature', async () => {
    const reply = await exec([{ op: 'set_table_format', table: 1, expected: (await read()).elements[1].formatExpected, headerRow: true }]);
    assert.equal(reply.complete, true); assert.equal(body[1].Table.WN.Hba, true);
});
await test('column operations use native target locks', async () => {
    const before = clone(body[1].rows);
    const added = await tableOp('insert_table_column', { col: 0, position: 'before' });
    assert.equal(added.complete, true, JSON.stringify(added)); assert.deepEqual(body[1].rows, before.map(row => ['', ...row]));
    assert.ok(lockIds.includes(body[1].Table.Ya)); assert.equal(added.results[0].columnCount, 3);
    const deleted = await tableOp('delete_table_column', { col: 1 });
    assert.equal(deleted.complete, true);
});
await test('column widths validate all values before setting native grid', async () => {
    for (const widths of [[2000], [0, 100], [2000, Infinity]])
        assert.equal((await tableOp('set_table_column_widths', { widths })).results[0].code, 'INVALID_COLUMN_WIDTHS');
    const before = (await read()).elements[1].grid.columnWidths;
    const changed = await tableOp('set_table_column_widths', { widths: [2500, 5000] });
    assert.equal(changed.complete, true); assert.equal(body[1].layout, 0);
    assert.ok((await read()).elements[1].grid.columnWidths.every((w, i) => Math.abs(w - [2500, 5000][i]) < 1e-7));
});
await test('native lock rejection prevents column mutation and has definite no-side-effect receipt', async () => {
    lockBusy = true;
    try {
        const before = clone(body[1].rows), reply = await tableOp('delete_table_column', { col: 0 });
        assert.equal(reply.results[0].code, 'CONFLICT_OR_BUSY'); assert.equal(reply.sideEffect, 'NONE_PRECONDITION_REJECTION');
        assert.deepEqual(body[1].rows, before);
    } finally { lockBusy = false; }
});
await test('expected is checked after native lock callback, preserving a concurrent edit', async () => {
    deferLock = true;
    try {
        const table = (await read()).elements[1], pending = exec([{ op: 'delete_table_column', table: 1, col: 0, expected: table.expected }]);
        body[1].format = 'human changed after read';
        lockCallback(false);
        const reply = await pending; assert.equal(reply.results[0].code, 'CONFLICT'); assert.equal(reply.applied, 0);
        assert.equal(body[1].rows[0].length, 2);
    } finally { deferLock = false; }
});
await test('column operations reject merged structures and final column deletion', async () => {
    body[1].span = 2;
    assert.equal((await tableOp('delete_table_column', { col: 0 })).results[0].code, 'MERGED_TABLE_UNSUPPORTED');
    body[1].span = 1; body[1].rows = [['A'], ['B']]; body[1].Table.Jg = [40];
    assert.equal((await tableOp('delete_table_column', { col: 0 })).results[0].code, 'CANNOT_DELETE_LAST_COLUMN');
});
await test('image identity, bytes, expected, private replacement and delete receipts', async () => {
    const oldSource = 'data:image/png;base64,YQ==', newSource = 'data:image/png;base64,Yg==';
    body[1].images = [imageFixture(oldSource)];
    const imageKeys = { [oldSource]: { hash: 'old', dataUrl: oldSource }, [newSource]: { hash: 'new', dataUrl: newSource } };
    const image = (await invoke({ action: 'read', imageKeys })).images[0];
    assert.equal(image.location.table, 1); assert.equal(image.unit, 'mm'); assert.equal(image.contentHash, 'old');
    prepareLocks();
    let reply = await invoke({ action: 'exec', imageKeys, ops: [{ op: 'replace_image', imageId: image.imageId, expected: image.expected, dataUrl: newSource }] });
    assert.equal(reply.complete, true); assert.equal(reply.results[0].imageId, image.imageId); assert.equal(reply.results[0].contentHash, 'new');
    reply = await invoke({ action: 'exec', imageKeys, ops: [{ op: 'delete_image', imageId: image.imageId, expected: image.expected }] });
    assert.equal(reply.results[0].code, 'CONFLICT');
    const changed = (await invoke({ action: 'read', imageKeys })).images[0];
    reply = await invoke({ action: 'exec', imageKeys, ops: [{ op: 'delete_image', imageId: image.imageId, expected: changed.expected }] });
    assert.equal(reply.complete, true); assert.equal(reply.results[0].deleted, true); assert.equal(body[1].images.length, 0);
});
console.log(JSON.stringify({ mode: 'VM_WITH_PINNED_SDK_CONTRACT_CHECKS', passed: checks, liveSDK: false, portUsed: null }));
