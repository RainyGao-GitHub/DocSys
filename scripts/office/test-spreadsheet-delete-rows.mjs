import fs from 'node:fs/promises';
import path from 'node:path';
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { fileURLToPath, pathToFileURL } from 'node:url';

// Runs the pinned native model in a fresh Chromium; never contacts a DocSys server.
// Native mutation is real; transport/view notifications are explicit test doubles.
const runtime = process.argv[2];
assert.ok(runtime, 'Usage: node scripts/office/test-spreadsheet-delete-rows.mjs BROWSER_RUNTIME [OFFICE_EDITOR_ROOT]');
const office = process.argv[3] || fileURLToPath(new URL('../../WebRoot/web/static/office-editor/', import.meta.url));
const sdkBytes = await fs.readFile(path.join(office, 'sdkjs/cell/sdk-all.js'));
const sdkSha256 = createHash('sha256').update(sdkBytes).digest('hex');
assert.ok([
    'c2369882f23f5b35665b092ea45b79f8e98c586c3524a6f937a45d0a57614212',
    '97745a8f3cdd3f625e57f5281bacd95faac58d590e2c4d5afa463afe104ec816',
    '2d0a2d629e128f4f9b8230568c71b214045cf1a71be42c8709c1b129ce6b9d5f'
].includes(sdkSha256), 'Expected OnlyOffice 7.0.1 build 37, with or without the deployment row-history patch');
process.env.PLAYWRIGHT_BROWSERS_PATH = path.join(runtime, 'browsers');
const { chromium } = await import(pathToFileURL(path.join(runtime, 'driver/package/index.mjs')));
const browser = await chromium.launch({ headless: true });
try {
    const page = await browser.newPage();
    const pageErrors = [];
    page.on('pageerror', error => pageErrors.push(error.message));
    await page.goto('about:blank');
    for (const asset of [
        'web-apps/vendor/jquery/jquery.min.js',
        'web-apps/vendor/underscore/underscore-min.js',
        'web-apps/vendor/xregexp/xregexp-all-min.js',
        'sdkjs/common/AllFonts.js',
        'sdkjs/cell/sdk-all-min.js',
        'sdkjs/cell/sdk-all.js'
    ]) await page.addScriptTag({ path: path.join(office, asset) });
    await page.addScriptTag({ path: fileURLToPath(new URL('../../WebRoot/web/static/sdkjs-plugins/docsys-ai/spreadsheet.js', import.meta.url)) });
    assert.deepEqual(pageErrors, [], 'SDK must load completely');
    const report = await page.evaluate(() => {
        const sdk = AscCommonExcel, history = AscCommon.History;
        sdk.Qvi();
        const defaults = new sdk.s0();
        defaults.font = new sdk.an(); defaults.font.fn = 'Arial'; defaults.font.BC = 11;
        sdk.u1b.A7b = Object.fromEntries(['qe', 't', 'r', 'b', 'd', 'nA', 'iv'].map(key => [key, new sdk.FV()]));
        sdk.u1b.oGc = { Lz: null, XI: 0, VS: false, BE: false, angle: 0, uL: null, wrap: false };
        sdk.u1b.NPd = { f: 'General', id: null };
        defaults.fill = new sdk.vb(); defaults.border = new sdk.hp();
        defaults.Mj = new sdk.Sh({ f: 'General' }); defaults.align = new sdk.jf();
        new sdk.WDf().pe(defaults);
        window.NATIVE_EDITOR_ENJINE = true;
        const events = new sdk.Zld({ getSelectionState: () => [{ N2g: 'data' }] });
        const host = Object.create(Asc.spreadsheet_api.prototype), book = new sdk.Eob(events, host);
        host.fk = book;
        history.pe(book);
        sdk.$E = new sdk.x9h(book);
        sdk.Kva = new sdk.N9h(book);
        sdk.Dt = new sdk.M9h(book);
        book.pe([], {}, {});
        const sheets = ['Data', 'Summary', 'Notes'].map((name, index) => {
            const model = new sdk.nPa(book, index, name.toLowerCase());
            model.yA = name;
            book.vi.push(model); book.gdb[model.Cd()] = model;
            model.PKa(book.svc, {}, {});
            return model;
        });
        book.Rpa = 0;
        const [data, summary, notes] = sheets;
        // Native history invokes view notifications during undo; the model and all
        // history/dependency controllers remain the original SDK implementations.
        host.fHi = function () {};
        host.zc = { hra: [], lF: id => ({ model: book.lF(id), YO: { N2b() {} } }), Qf: () => null, SYb() {} };
        Asc.editor = host;
        function transaction(callback) {
            history.kg(); history.Qp();
            try { return callback(); } finally { history.Eo(); }
        }
        function set(model, row, column, value, formula) {
            const content = new sdk.ora();
            content.type = typeof value === 'string' ? AscCommon.eP.String : typeof value === 'boolean' ? AscCommon.eP.uha : AscCommon.eP.Number;
            if (typeof value === 'string') content.text = value;
            else content.Hd = typeof value === 'boolean' ? Number(value) : value;
            model.wZ(row, column).Fca(new sdk.IVa(formula || null, content));
        }
        function cell(model, row, column) {
            const raw = model.wZ(row, column), content = raw.CR();
            let direct;
            model.du(row, column, value => { direct = value?.Rd; });
            return {
                formula: content?.Ll || null,
                value: content?.value.Hd ?? content?.value.text ?? null,
                type: content?.value.type ?? AscCommon.eP.Number,
                style: direct ? { bold: direct.font?.rCa() ?? false, numberFormat: direct.Mj?.yN() ?? null } : null
            };
        }
        function rowProps(model, row) {
            let result;
            model.LHb(row, value => { result = value ? value.tfb() : new sdk.rPe(); });
            return JSON.parse(JSON.stringify(result));
        }
        function snapshot() {
            return sheets.map(model => ({
                id: model.Cd(), name: model.Si(),
                cells: Array.from({ length: 10 }, (_, row) => Array.from({ length: 5 }, (_, col) => cell(model, row, col)))
            }));
        }
        transaction(() => {
            set(data, 0, 0, '订单'); set(data, 0, 1, '金额'); set(data, 0, 2, '已确认');
            for (let row = 1; row <= 6; row++) {
                set(data, row, 0, '订单-' + row);
                set(data, row, 1, row * 12.5);
                set(data, row, 2, row % 2 === 0);
            }
            const style = new sdk.s0();
            style.font = new sdk.an(); style.font.b = true;
            style.Mj = new sdk.Sh({ f: '#,##0.00' });
            data.wZ(4, 1).Pk(style);
            data.oAc(31.5, 4, 4, true);
            set(data, 0, 3, 0, 'SUM(B2:B7)');
            set(data, 0, 4, 0, 'B5');
            set(summary, 0, 0, 0, 'Data!B3');
            set(summary, 1, 0, 0, 'Data!B5');
            set(summary, 2, 0, 0, 'SUM(Data!B2:B7)');
            set(notes, 0, 0, 'Keep this sheet');
            set(notes, 1, 1, false); set(notes, 2, 2, 123.5);
            set(data, 4, 16383, 'Last column marker');
        });
        const before = snapshot(), propsBefore = rowProps(data, 4), farBefore = cell(data, 4, 16383);
        const deleted = transaction(() => data.Fi(2, 0, 3, 16383).Mvd());
        const after = snapshot(), propsAfter = rowProps(data, 2), farAfter = cell(data, 2, 16383);
        const deletionHistory = history.Rl[history.Na].ud.map(item => ({
            type: item.ea, sheetId: item.PX, structural: item.Ba === sdk.Dt && item.ea === AscCH.pod
        }));
        const undone = history.Vl();
        const restored = snapshot(), propsRestored = rowProps(data, 4), farRestored = cell(data, 4, 16383);

        transaction(() => data.Fi(2, 0, 3, 16383).Mvd());
        transaction(() => data.LYg(2, 2));
        const inserted = snapshot();
        history.Vl(); history.Vl();

        transaction(() => data.Fi(2, 0, 3, 16383).Mvd());
        transaction(() => set(notes, 4, 4, 'Later independent edit'));
        const beforeGlobalUndo = snapshot();
        const globalUndone = history.Vl();
        const afterGlobalUndo = snapshot();
        history.Vl();
        window.Api = host; window.Asc.scope = {};
        host.zc.Qf = index => index === undefined ? null : { CVg: () => ({ yDa: null }) };
        const frames = document.querySelectorAll.bind(document);
        document.querySelectorAll = selector => selector === 'iframe' ? [{ src: '/sdkjs-plugins/docsys-ai/', contentWindow: { postMessage: reply => window.adapterReply(reply) } }] : frames(selector);
        host.Rp = () => true;
        host.cj = { YI: false, ija: (type, subType, sheetId, range) => ({ type, subType, sheetId, range }), ryb: () => false,
            lock: (locks, callback) => { window.adapterLocks = locks; if (window.afterAdapterLock) { const hook = window.afterAdapterLock; window.afterAdapterLock = null; hook(); } callback(!window.denyAdapterLock); }, jRg() {}, rdh() {}, M0g() {}, mse() {} };
        host.R0b = () => { history.kg(); history.Qp(); };
        host.hUc = () => {};
        host.fUc = callback => { history.Eo(); callback(); };
        window.adapterCall = request => new Promise(resolve => { window.adapterReply = resolve; Asc.scope.request = encodeURIComponent(JSON.stringify(request)); Asc.scope.requestId = 'test'; window.docsysAI.spreadsheetCommand(); });
        window.nativeFixture = { book, data, summary, notes, set, transaction, snapshot };
        return { before, deleted, after, deletionHistory, undone, restored, propsBefore, propsAfter, propsRestored, farBefore, farAfter, farRestored, inserted, beforeGlobalUndo, globalUndone, afterGlobalUndo, transactionDepth: history.M_d };
    });
    assert.deepEqual(pageErrors, []);
    assert.equal(report.deleted, true);
    assert.equal(report.after[0].cells[2][0].value, '订单-4');
    assert.equal(report.after[0].cells[4][0].value, '订单-6');
    assert.equal(report.after[0].cells[5][0].value, null);
    assert.equal(report.farAfter.value, 'Last column marker');
    assert.deepEqual(report.farAfter, report.farBefore, 'The last worksheet column must shift too');
    assert.deepEqual(report.after[0].cells[2][1], report.before[0].cells[4][1], 'Move typed numeric content and direct format');
    assert.deepEqual(report.after[0].cells[2][2], report.before[0].cells[4][2], 'Move boolean content without string conversion');
    assert.equal(report.after[0].cells[2][1].style.bold, true);
    assert.equal(report.after[0].cells[2][1].style.numberFormat, '#,##0.00');
    assert.equal(report.after[0].cells[0][3].formula, 'SUM(B2:B5)');
    assert.equal(report.after[0].cells[0][3].value, 200);
    assert.equal(report.after[0].cells[0][4].formula, 'B3');
    assert.equal(report.after[1].cells[0][0].formula, '#REF!');
    assert.equal(report.after[1].cells[1][0].formula, 'Data!B3');
    assert.equal(report.after[1].cells[2][0].formula, 'SUM(Data!B2:B5)');
    assert.deepEqual(report.after[2], report.before[2], 'Unrelated worksheet must remain unchanged');
    assert.deepEqual(report.propsAfter, report.propsBefore, 'Custom row height must move with the row');
    assert.equal(report.propsAfter.wb, 31.5);
    assert.ok(report.deletionHistory.some(item => item.structural));
    assert.equal(report.undone, true);
    assert.deepEqual(report.restored, report.before, 'Immediate native history undo restores deleted cells and broken formulas');
    assert.deepEqual(report.propsRestored, report.propsBefore);
    assert.deepEqual(report.farRestored, report.farBefore);
    assert.equal(report.inserted[1].cells[0][0].formula, '#REF!', 'Inserting empty rows is insufficient to undo the deletion');
    assert.equal(report.globalUndone, true);
    assert.equal(report.beforeGlobalUndo[2].cells[4][4].value, 'Later independent edit');
    assert.equal(report.afterGlobalUndo[2].cells[4][4].value, null, 'Global Undo targets the latest local operation, not the requested AI round');
    assert.equal(report.afterGlobalUndo[0].cells[2][0].value, '订单-4', 'Global Undo has not restored the deleted rows');
    assert.equal(report.transactionDepth, 0);
    const adapterRead = await page.evaluate(() => window.adapterCall({ action: 'read', sheet: 'Data', range: 'A3:C4' }));
    assert.ok(adapterRead.result?.deleteRows?.expected, JSON.stringify(adapterRead));
    const adapterOp = { op: 'delete_rows', sheetId: adapterRead.result.sheet.id, ...adapterRead.result.deleteRows };
    const adapterDelete = await page.evaluate(op => window.adapterCall({ action: 'exec', ops: [op] }), adapterOp);
    assert.equal(adapterDelete.result?.complete, true, JSON.stringify(adapterDelete));
    assert.deepEqual(await page.evaluate(() => window.nativeFixture.snapshot()), report.after);
    await page.evaluate(() => AscCommon.History.Vl());
    const invoke = request => page.evaluate(request => window.adapterCall(request), request);
    const read = async (sheet, range) => {
        const reply = await invoke({ action: 'read', sheet, range });
        assert.ok(reply.result, JSON.stringify(reply)); return reply.result;
    };
    const nativeEdit = (sheet, row, col, value) => page.evaluate(({ sheet, row, col, value }) => {
        const fixture = window.nativeFixture;
        fixture.transaction(() => fixture.set(fixture[sheet], row, col, value));
    }, { sheet, row, col, value });
    const current = await read('Data', 'A3:C4');
    assert.ok(current.deleteRows.expected, JSON.stringify(current.deleteRows));
    await nativeEdit('data', 2, 16383, 'Concurrent last-column edit');
    const stale = await invoke({ action: 'exec', ops: [{ ...adapterOp, expected: current.deleteRows.expected }] });
    assert.equal(stale.result?.results[0].code, 'CONFLICT');
    assert.equal(stale.result.applied, 0);
    await page.evaluate(() => AscCommon.History.Vl());
    await page.evaluate(() => { window.denyAdapterLock = true; });
    const denied = await invoke({ action: 'exec', ops: [adapterOp] });
    assert.equal(denied.error, 'CONFLICT_OR_BUSY');
    await page.evaluate(() => { window.denyAdapterLock = false; });
    assert.deepEqual(await page.evaluate(() => window.nativeFixture.snapshot()), report.before);
    await page.evaluate(() => { const f=nativeFixture;window.afterAdapterLock=()=>f.transaction(()=>f.set(f.data,2,0,'Concurrent grant edit')); });
    const fresh = await read('Data','A3:C3');
    const raced = await invoke({action:'exec',ops:[{op:'delete_rows',sheetId:fresh.sheet.id,...fresh.deleteRows}]});
    assert.equal(raced.result?.results[0].code,'CONFLICT');
    assert.equal((await read('Data','A3')).cells[0].value,'Concurrent grant edit');
    await page.evaluate(() => AscCommon.History.Vl());
    await page.evaluate(() => { nativeFixture.data.vC.add(new Asc.Range(0, 0, 1, 0), 1); });
    const unsupported = await read('Data','A1');
    assert.equal(unsupported.cells[0].value,'订单');
    assert.equal(unsupported.deleteRows.code,'UNSUPPORTED_ROW_STRUCTURE');
    await page.evaluate(() => { nativeFixture.data.vC.remove(new Asc.Range(0, 0, 1, 0)); });
    const tooFar = await read('Data','A10001');
    assert.equal(tooFar.deleteRows.code,'ROW_STRUCTURE_TOO_LARGE');
    assert.equal(tooFar.cells[0].value,'');
    console.log(JSON.stringify({
        passed: true, mode: 'pinned-native-model-no-service', sdkSha256,
        adapterImplemented: true, collaborativeEditorVerified: false,
        checks: [
            'two real rows removed across all columns', 'later rows moved', 'numeric and boolean types preserved',
            'direct bold and number format preserved', 'custom row height moved',
            'same-sheet and cross-sheet formula references updated', 'dependency totals recalculated', 'unrelated sheet preserved',
            'immediate native undo restores content formulas and row height',
            'empty row insertion does not restore REF references', 'global Undo targets a later local edit', 'history transaction closed',
            'adapter native row deletion', 'expected covers last worksheet column', 'lock rejection has no mutation',
            'expected checked after lock grant', 'unsupported structure preserves ordinary read', 'distant read stays available'
        ],
        blockers: ['Native structural collaboration lock and save/replay require two-editor acceptance']
    }));
} finally {
    await browser.close();
}
