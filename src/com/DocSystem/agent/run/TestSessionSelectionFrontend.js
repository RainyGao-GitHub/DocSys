// Exercise shipped functions and actual UI handlers; never send writes to the server.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const os = require('node:os');
const vm = require('node:vm');
const html = fs.readFileSync(process.env.SESSION_SELECTION_HTML || 'WebRoot/web/agent/index.html', 'utf8');
let passed = 0;
function section(start, end) {
    const a = html.indexOf(start), b = html.indexOf(end, a);
    assert(a >= 0 && b > a, start);
    return html.slice(a, b);
}
function deferred() {
    let resolve;
    const promise = new Promise(r => { resolve = r; });
    return { promise, resolve };
}
function environment() {
    const handlers = {};
    const context = { state: { sessions: [], sessionId: null, currentSession: null,
        sessionSelectionVersion: 0, messages: [], settings: {} },
        API: { getSessionMessages: async () => ({ data: [] }) }, runPollTimer: null,
        API_BASE: '/DocSystem/agent', AbortController, TextDecoder, URLSearchParams, commandHistory: [],
        FOCUS_MSG_SLOT: 'message', sessionStorage: { setItem() {} },
        setTimeout: () => 0, clearTimeout() {}, snapshotFocus: () => [], snapshotAttachments: () => [],
        OfficeCollaboration: { snapshot: () => [], loadDecisions: async () => {} },
        runMaterialSnapshot: () => '', setFocusSlotText() {}, applyFocusSlot() {}, hideAutocomplete() {},
        maybeWarnOperationWithoutMaterials() {}, currentPermMode: () => 'manual', formatTime: () => '',
        renderSessions() {}, renderMessages() {}, renderAttachBar() {}, updateSendButton() {},
        refreshSoulData() {}, resetPendingConfirms() {}, loadPermission() {}, loadPendingConfirms() {}, refreshOfficeUndo() {},
        showMessage() {}, sessionHistoryMessages: rows => rows, restoreRun: async () => {},
        loadAttachmentsForSession() {}, window: { location: { search: '' } }, document: { getElementById: id => ({
            addEventListener: (type, fn) => { handlers[id] = fn; }
        }) } };
    vm.createContext(context);
    vm.runInContext(section('    async function loadSessionsFromServer()', '    /**\n     * S3：'), context);
    vm.runInContext(section('    async function loadSessionMessages(', '    function sessionHistoryMessages('), context);
    vm.runInContext(section('    // New session\n', '    // ==================== 会话下拉'), context);
    vm.runInContext(section('    async function executeWithGeneration(', '    async function stopGeneration('), context);
    vm.runInContext(section('    function ensureSessionForAttachment(', '    /** 拉取当前会话已上传'), context);
    context.handlers = handlers;
    context.select = id => handlers.sessionList({ target: { closest: sel =>
        sel === '.session-item' ? { dataset: { id } } : null } });
    return context;
}
const old = { sessionId: 'old-chat', title: 'Existing chat' };
const fresh = { sessionId: 'new-chat', title: 'New chat' };
async function deterministic() {
    for (const finishCreateFirst of [false, true]) {
        const c = environment(), list = deferred(), create = deferred();
        c.API.listSessions = () => list.promise;
        c.API.createSession = () => create.promise;
        const loading = c.loadSessionsFromServer();
        const creating = c.handlers.newSessionBtn();
        if (finishCreateFirst) { create.resolve({ data: fresh }); await creating; }
        list.resolve({ data: [old] }); await loading;
        if (!finishCreateFirst) {
            assert.equal(c.state.sessionId, null);
            create.resolve({ data: fresh }); await creating;
        }
        assert.equal(c.state.sessionId, fresh.sessionId);
        assert.equal(c.state.sessions[0].sessionId, fresh.sessionId);
        passed++;
    }
    {
        const c = environment(), list = deferred();
        c.API.listSessions = () => list.promise;
        c.API.getSessionMessages = async () => ({ data: [{ content: 'Selected history' }] });
        const loading = c.loadSessionsFromServer();
        await c.select('chosen-chat');
        list.resolve({ data: [old] }); await loading;
        assert.equal(c.state.sessionId, 'chosen-chat');
        assert.equal(c.state.messages[0].content, 'Selected history');
        passed++;
    }
    {
        const c = environment(), create = deferred();
        c.API.createSession = () => create.promise;
        c.API.getSessionMessages = async () => ({ data: [{ content: 'Chosen' }] });
        const creating = c.handlers.newSessionBtn();
        await c.select('chosen-chat');
        create.resolve({ data: fresh }); await creating;
        assert.equal(c.state.sessionId, 'chosen-chat');
        assert.equal(c.state.messages[0].content, 'Chosen');
        assert.equal(c.state.isSessionChanging, false);
        passed++;
    }
    {
        const c = environment(); let calls = 0;
        c.state.isSessionChanging = true;
        c.API.listSessions = async () => { calls++; return { data: [old] }; };
        await c.loadSessionsFromServer();
        assert.equal(calls, 0);
        passed++;
    }
    {
        const c = environment(), first = deferred(), second = deferred(); let calls = 0;
        c.API.listSessions = () => (++calls === 1 ? first : second).promise;
        c.API.getSessionMessages = async () => ({ data: [] });
        const a = c.loadSessionsFromServer(), b = c.loadSessionsFromServer();
        second.resolve({ data: [fresh] }); await b;
        first.resolve({ data: [old] }); await a;
        assert.equal(c.state.sessionId, fresh.sessionId);
        assert.equal(c.state.sessions[0].sessionId, fresh.sessionId);
        passed++;
    }
    {
        const c = environment();
        c.state.sessionId = c.state.currentSession = fresh.sessionId;
        c.state.sessions = [fresh];
        c.API.listSessions = async () => ({ data: [old] });
        await c.loadSessionsFromServer();
        assert.equal(c.state.sessionId, fresh.sessionId);
        assert.equal(c.state.sessions[0].sessionId, fresh.sessionId);
        passed++;
    }
    {
        const c = environment(), first = deferred(); let calls = 0;
        c.API.getSessionMessages = () => ++calls === 1 ? first.promise : Promise.resolve({ data: [{ content: 'Latest' }] });
        const a = c.select('A');
        await c.select('B'); await c.select('A');
        first.resolve({ data: [{ content: 'Obsolete' }] }); await a;
        assert.equal(c.state.messages[0].content, 'Latest');
        assert.equal(c.state.isSessionChanging, false);
        passed++;
    }
    {
        const c = environment(), history = deferred();
        c.state.sessionId = 'A';
        c.API.getSessionMessages = () => history.promise;
        const loading = c.loadSessionMessages('A');
        c.fetch = async (url, options) => {
            assert.equal(JSON.parse(options.body).sessionId, 'A');
            return { ok: true, body: { getReader: () => ({ read: async () => ({ done: true }) }) } };
        };
        await c.executeWithGeneration('New request', {});
        history.resolve({ data: [{ content: 'Obsolete' }] }); await loading;
        assert.equal(c.state.messages[0].content, 'New request');
        passed++;
    }
    {
        const c = environment(), list = deferred(), create = deferred(); let payload;
        c.API.listSessions = () => list.promise;
        c.API.createSession = () => create.promise;
        c.fetch = async (url, options) => { payload = JSON.parse(options.body);
            return { ok: true, body: { getReader: () => ({ read: async () => ({ done: true }) }) } }; };
        const loading = c.loadSessionsFromServer();
        const sending = c.executeWithGeneration('New request', {});
        list.resolve({ data: [old] }); await loading;
        assert.equal(c.state.sessionId, null);
        create.resolve({ data: fresh }); await sending;
        assert.equal(payload.sessionId, fresh.sessionId);
        assert.equal(c.state.messages[0].content, 'New request');
        passed++;
    }
    {
        const c = environment(), create = deferred(); let writes = 0;
        c.API.createSession = () => create.promise;
        c.API.getSessionMessages = async () => ({ data: [] });
        c.fetch = async () => { writes++; throw Error('Unexpected stream'); };
        const sending = c.executeWithGeneration('Cancelled navigation', {});
        await c.select('chosen-chat');
        create.resolve({ data: fresh }); await sending;
        assert.equal(c.state.sessionId, 'chosen-chat'); assert.equal(writes, 0);
        passed++;
    }
    {
        const c = environment(), create = deferred(); let attached;
        c.API.createSession = () => create.promise;
        c.API.getSessionMessages = async () => ({ data: [] });
        c.ensureSessionForAttachment(id => { attached = id; });
        await c.select('chosen-chat'); create.resolve({ data: fresh });
        await new Promise(resolve => setImmediate(resolve));
        assert.equal(c.state.sessionId, 'chosen-chat'); assert.equal(attached, null);
        passed++;
    }
    for (const script of html.matchAll(/<script\b[^>]*>([\s\S]*?)<\/script>/gi)) new vm.Script(script[1]);
    console.log('TestSessionSelectionFrontend: ' + passed + ' deterministic scenarios passed');
}

async function browserTest() {
    const runtime = path.join(os.homedir(), '.local/share/docsys-dev/browser-runtime');
    process.env.PLAYWRIGHT_BROWSERS_PATH = path.join(runtime, 'browsers');
    const { chromium } = require(path.join(runtime, 'node_modules/playwright-core'));
    const evidence = process.argv[3] || fs.mkdtempSync(path.join(os.tmpdir(), 'docsys-session-selection-'));
    fs.mkdirSync(evidence, { recursive: true });
    const browser = await chromium.launch({ headless: true });
    const results = [];
    try {
        for (const order of ['list-after-create', 'list-during-create', 'create-after-switch']) {
            const context = await browser.newContext({ viewport: { width: 1440, height: 1000 } });
            const page = await context.newPage();
            const listSeen = deferred(), createSeen = deferred(), listGate = deferred(), createGate = deferred();
            const interceptedStreams = [], blockedWrites = [], pageErrors = [];
            page.on('pageerror', error => pageErrors.push(error.message));
            await context.route('**/*', async route => {
                const req = route.request(), url = new URL(req.url()), endpoint = url.pathname;
                const json = data => route.fulfill({ json: data });
                if (endpoint === '/DocSystem/web/agent/index.html') {
                    // Read the real page; load only the local product revision into this isolated tab.
                    const response = await route.fetch();
                    assert.equal(response.status(), 200);
                    return route.fulfill({ response, body: html });
                }
                if (endpoint === '/DocSystem/User/getLoginUser.do') return json({ status: 'ok', data: { name: 'Isolated UI test' } });
                if (endpoint === '/DocSystem/agent/sessions') {
                    if (req.method() === 'GET') {
                        listSeen.resolve(); await listGate.promise;
                        return json({ success: true, data: [old] });
                    }
                    assert.equal(req.method(), 'POST');
                    createSeen.resolve(); await createGate.promise;
                    return json({ success: true, data: fresh });
                }
                if (endpoint === '/DocSystem/agent/stream') {
                    interceptedStreams.push(req.postDataJSON());
                    return route.fulfill({ status: 200, contentType: 'text/event-stream', body: '\n' });
                }
                if (req.method() !== 'GET') {
                    blockedWrites.push({ endpoint, method: req.method() });
                    return json({ success: false, message: 'Blocked by isolated test' });
                }
                if (endpoint.endsWith('/messages')) return json({ success: true, data: [] });
                if (endpoint.endsWith('/run')) return json({ success: true, data: null });
                if (endpoint.endsWith('/office/undo')) return json({ success: true, data: [] });
                if (endpoint === '/DocSystem/agent/models/list') return json({ success: true, data: {
                    systemModels: [{ selector: 'test-model', name: 'Intercepted test model' }], userModels: [], defaultSelector: 'test-model' } });
                if (endpoint === '/DocSystem/agent/permission') return json({ success: true, data: { mode: 'manual', rules: [] } });
                if (endpoint.startsWith('/DocSystem/agent/') && !/\.(js|css|png|svg|woff2?)$/.test(endpoint)) {
                    return json({ success: true, data: [] });
                }
                return route.continue();
            });
            await page.goto('http://127.0.0.1:8100/DocSystem/web/agent/index.html');
            await listSeen.promise;
            if (order === 'create-after-switch') {
                listGate.resolve();
                await page.waitForFunction(() => document.querySelector('.session-item.active')?.dataset.id === 'old-chat');
            }
            await page.locator('#newSessionBtn').click(); await createSeen.promise;
            if (order === 'list-during-create') {
                listGate.resolve();
                await page.waitForFunction(() => performance.getEntriesByType('resource').some(e => e.name.endsWith('/agent/sessions')));
                assert.equal(await page.locator('#sendBtn').isDisabled(), true);
            }
            if (order === 'create-after-switch') {
                await page.locator('#sessionToggleBtn').click();
                await page.locator('.session-item[data-id="old-chat"] .session-title').click();
                await page.waitForFunction(() => !document.getElementById('sendBtn').disabled);
            }
            createGate.resolve();
            const expected = order === 'create-after-switch' ? 'old-chat' : fresh.sessionId;
            if (order !== 'create-after-switch') {
                await page.waitForFunction(id => document.querySelector('.session-item.active')?.dataset.id === id, expected);
            }
            listGate.resolve();
            // Await actual fetch completion and a browser task, rather than racing a wall-clock delay.
            await page.waitForFunction(() => performance.getEntriesByType('resource').filter(e => e.name.endsWith('/agent/sessions')).length === 2);
            await page.evaluate(() => new Promise(resolve => setTimeout(resolve, 0)));
            assert.equal(await page.locator('.session-item.active').getAttribute('data-id'), expected);
            await page.locator('#messageInput').fill('请整理这份项目周会资料。');
            await Promise.all([
                page.waitForResponse(r => new URL(r.url()).pathname === '/DocSystem/agent/stream'),
                page.locator('#sendBtn').click()
            ]);
            assert.equal(interceptedStreams.length, 1);
            assert.equal(interceptedStreams[0].sessionId, expected);
            assert.deepEqual(blockedWrites, []);
            assert.deepEqual(pageErrors, []);
            await page.screenshot({ path: path.join(evidence, order + '.png') });
            results.push({ order, expected, streamSessionId: interceptedStreams[0].sessionId,
                realChatWrites: 0, blockedWrites, pageErrors, passed: true });
            await context.close();
        }
    } finally {
        fs.writeFileSync(path.join(evidence, 'result.json'), JSON.stringify({ results }, null, 2) + '\n');
        await browser.close();
    }
    console.log('Browser UI: ' + results.length + ' delayed-response scenarios passed; evidence: ' + evidence);
}
(async () => {
    await deterministic();
    if (process.argv[2] === '--browser') await browserTest();
})().catch(error => { console.error(error); process.exitCode = 1; });
