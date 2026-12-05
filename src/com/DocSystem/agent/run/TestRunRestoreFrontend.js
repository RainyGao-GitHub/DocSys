// Execute the shipped restoreRun function with in-memory HTTP and UI dependencies.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');

const html = fs.readFileSync('WebRoot/web/agent/index.html', 'utf8');
const start = html.indexOf('    function sessionHistoryMessages(rows) {');
const end = html.indexOf('\n    function renderSkills()', start);
assert(start >= 0 && end > start);
const source = html.slice(start, end);
let passed = 0;

function environment(messages, run, history) {
    const context = {
        state: { sessionId: 'chat', runId: null, messages, isGenerating: false },
        runPollTimer: null,
        API_BASE: '/agent',
        API: { getSessionMessages: async () => ({ success: true, data: history }) },
        fetch: async () => ({ json: async () => ({ success: true, data: run }) }),
        runIsActive: status => ['running', 'waiting_confirmation', 'cancelling'].includes(status),
        snapshotFocus: () => [], snapshotAttachments: () => [],
        OfficeCollaboration: { snapshot: () => [], consume: () => {}, observeDecision: () => {} },
        parseProcessSteps: content => JSON.parse(content).steps || null,
        escapeHtml: text => text.replace(/</g, '&lt;'),
        formatTime: () => 'now',
        showConfirmModal: () => {}, updateSendButton: () => {}, refreshOfficeUndo: () => {},
        renderMessages: () => {}, clearTimeout: () => {}, setTimeout: () => 1
    };
    vm.createContext(context);
    const metaStart = html.indexOf('    function applyDoneMeta(msg, meta)');
    const metaEnd = html.indexOf('    function continueFromTruncated', metaStart);
    vm.runInContext(html.slice(metaStart, metaEnd), context);
    vm.runInContext(source, context);
    const sendStart = html.indexOf('    var readingOfficeScope = false;');
    const sendEnd = html.indexOf('    // ==================== P1：关注对象', sendStart);
    vm.runInContext(html.slice(sendStart, sendEnd), context);
    const elements = { messageInput: { value: 'Correction' }, runInputMode: { value: 'steer', style: {} },
        sendBtn: { style: {} }, stopBtn: { style: {} }, tip: {} };
    for (const id of ['confirmModal', 'confirmOp', 'confirmMsg', 'confirmWaitHint', 'confirmScope',
        'confirmScopeSelect', 'confirmRememberBtn', 'confirmAutoModeBtn', 'confirmScopeHint', 'resumeConfirmBtn']) {
        const classes = new Set();
        elements[id] = { style: {}, classList: { add: name => classes.add(name), remove: name => classes.delete(name),
            contains: name => classes.has(name) } };
    }
    elements.messageInput.focus = () => { context.focused = true; };
    context.elements = elements;
    context.document = { getElementById: id => elements[id], querySelector: () => elements.tip };
    context.messageSlotText = () => elements.messageInput.value;
    context.FOCUS_MSG_SLOT = '__message__';
    context.setFocusSlotText = (key, text) => { elements.messageInput.value = text; };
    context.showMessage = (text, type) => { context.notice = { text, type }; };
    context.appendProcessStep = (msg, kind, text) => { (msg.processSteps || (msg.processSteps = [])).push({ kind, text }); };
    context.stripToolCallXml = text => text;
    context.scheduleStreamingUpdate = index => { context.updated = index; };
    context.handleAuthError = () => false;
    context.closeFocusNote = () => {};
    context.currentPermMode = () => 'manual';
    const confirmsStart = html.indexOf('    var pendingConfirms = [];');
    const confirmsEnd = html.indexOf('    /** 把选中的作用域', confirmsStart);
    vm.runInContext(html.slice(confirmsStart, confirmsEnd), context);
    return context;
}

async function main() {
    for (const status of ['failed', 'cancelled', 'interrupted']) {
        const messages = [{ role: 'user', content: 'Old request' },
            { role: 'assistant', content: 'OLD_ANSWER', processSteps: [{ kind: 'text', text: 'old steps' }] }];
        const before = JSON.stringify(messages);
        const context = environment(messages, { id: 'new-run', version: 2, status, answer: '', message: 'New task stopped', steps: [] },
            [{ role: 'user', content: 'Old request' }, { role: 'assistant', content: 'OLD_ANSWER' }]);
        await context.restoreRun('chat');
        assert.equal(JSON.stringify(messages.slice(0, 2)), before);
        assert.equal(messages.length, 3);
        assert.equal(messages[2].runId, 'new-run');
        assert.equal(messages[2].content, 'New task stopped');
        await context.restoreRun('chat');
        assert.equal(messages.length, 3);
        passed++;
    }

    const messages = [{ role: 'user', content: 'Old request' }, { role: 'assistant', content: 'SAME_ANSWER' },
        { role: 'user', content: 'New request' }, { role: 'assistant', content: 'SAME_ANSWER' }];
    const history = [{ role: 'user', content: 'Old request' }, { role: 'assistant', content: 'SAME_ANSWER', runId: 'old-run' },
        { role: 'user', content: 'New request' }, { role: 'process', content: '{"runId":"new-run"}' },
        { role: 'assistant', content: 'SAME_ANSWER', runId: 'new-run' }];
    const context = environment(messages, { id: 'new-run', version: 9, status: 'completed', answer: 'SAME_ANSWER',
        completionWarning: 'Learning was not confirmed', steps: [] }, history);
    await context.restoreRun('chat');
    assert.equal(messages.length, 4);
    assert.equal(messages[1].runId, 'old-run');
    assert.equal(messages[1].content, 'SAME_ANSWER');
    assert.equal(messages[3].runId, 'new-run');
    assert.match(messages[3].content, /SAME_ANSWER[\s\S]*Learning was not confirmed/);
    assert.equal(messages[3].runVersion, 9);
    passed++;

    const oldReply = { role: 'assistant', content: 'OLD_ANSWER', runId: 'old-run' };
    const mismatch = environment([oldReply], { id: 'new-run', version: 2, status: 'failed', message: 'New failure', steps: [] },
        [{ role: 'assistant', content: 'DIFFERENT_HISTORY', runId: 'new-run' }]);
    await mismatch.restoreRun('chat');
    assert.equal(oldReply.content, 'OLD_ANSWER');
    assert.equal(oldReply.runId, 'old-run');
    assert.equal(mismatch.state.messages.length, 2);
    passed++;

    let releaseOld;
    const concurrent = environment([{ role: 'assistant', content: '', runId: 'same-run' }], null, []);
    concurrent.state.runId = 'same-run';
    concurrent.fetch = () => new Promise(resolve => { releaseOld = resolve; });
    const earlier = concurrent.restoreRun('chat');
    concurrent.fetch = async () => ({ json: async () => ({ success: true,
        data: { id: 'same-run', version: 5, status: 'completed', answer: 'FINAL', steps: [] } }) });
    await concurrent.restoreRun('chat');
    releaseOld({ json: async () => ({ success: true,
        data: { id: 'same-run', version: 4, status: 'running', answer: 'OLD', steps: [] } }) });
    await earlier;
    assert.equal(concurrent.state.messages[0].content, 'FINAL');
    assert.equal(concurrent.state.isGenerating, false);
    passed++;

    concurrent.fetch = async () => ({ json: async () => ({ success: true,
        data: { id: 'same-run', version: 3, status: 'running', answer: 'STALE', steps: [] } }) });
    await concurrent.restoreRun('chat');
    assert.equal(concurrent.state.messages[0].content, 'FINAL');
    assert.equal(concurrent.state.isGenerating, false);
    passed++;

    let releaseHistory;
    const switching = environment([], { id: 'old-run', version: 1, status: 'running', steps: [] }, []);
    switching.API.getSessionMessages = () => new Promise(resolve => { releaseHistory = resolve; });
    const restoring = switching.restoreRun('chat');
    await new Promise(resolve => setImmediate(resolve));
    switching.state.sessionId = 'another-chat';
    releaseHistory({ data: [] });
    await restoring;
    assert.equal(switching.state.messages.length, 0);
    assert.equal(switching.state.runId, null);
    passed++;

    const rendering = { renderToolCard: () => '<div>tool result</div>', escapeHtml: text => text };
    vm.createContext(rendering);
    const footerStart = html.indexOf('    function buildTruncatedFooterHtml(msg)');
    const footerEnd = html.indexOf('    function continueFromTruncated', footerStart);
    const processStart = html.indexOf('    function buildProcessContainerHtml(msg)');
    const processEnd = html.indexOf('    function renderStreamingText', processStart);
    vm.runInContext(html.slice(footerStart, footerEnd) + '\n' + html.slice(processStart, processEnd), rendering);
    for (const [status, label] of [['failed', '失败'], ['partial', '部分完成'], ['rejected', '已拒绝'], ['undone', '已撤销']]) {
        const message = { role: 'assistant', processSteps: [{ kind: 'tool', tc: { status: 'failed' } }] };
        rendering.applyDoneMeta(message, { status });
        const markup = rendering.buildProcessContainerHtml(message);
        assert.ok(markup.includes(label));
        assert.ok(!markup.includes('已完成'));
        if (status === 'failed' || status === 'partial') {
            assert.ok(!rendering.buildTruncatedFooterHtml(message).includes('预算到顶'));
            assert.ok(rendering.buildTruncatedFooterHtml(message).includes(label));
        }
        passed++;
    }

    // completed_with_warnings：目标已达成、过程有告警 —— 不给「继续」，只陈述事实。
    const warned = { role: 'assistant', processSteps: [{ kind: 'tool', tc: { status: 'failed' } },
        { kind: 'tool', tc: { status: 'success' } }] };
    rendering.applyDoneMeta(warned, { status: 'completed_with_warnings' });
    assert.ok(rendering.buildProcessContainerHtml(warned).includes('已完成（有告警）'));
    const warnedFooter = rendering.buildTruncatedFooterHtml(warned);
    assert.ok(warnedFooter.includes('已完成（过程有告警）'));
    assert.ok(!warnedFooter.includes('continue-btn'));
    assert.ok(!warnedFooter.includes('部分完成'));
    assert.equal(warned.truncated, false);
    passed++;

    const settledMessage = { role: 'assistant', runId: 'settled', runVersion: 1, runStatus: 'partial',
        truncated: true, truncatedReason: 'partial' };
    const settledRun = { id: 'settled', version: 2, status: 'completed', answer: 'Done',
        meta: { status: 'completed' }, steps: [{ name: 'office_read', status: 'failed' },
            { name: 'office_read', status: 'success' }, { name: 'office_edit', status: 'success' }] };
    const settled = environment([settledMessage], settledRun, []);
    await settled.restoreRun('chat');
    assert.equal(settledMessage.runStatus, 'completed');
    assert.equal(settledMessage.processSteps[0].tc.status, 'failed');
    assert.equal(rendering.buildTruncatedFooterHtml(settledMessage), '');
    passed++;
    settledRun.status = 'undone'; settledRun.meta.status = 'undone'; settledRun.version++;
    settledRun.steps[2].status = 'undone';
    await settled.restoreRun('chat');
    assert.equal(settledMessage.runStatus, 'undone');
    assert.equal(settledMessage.processSteps[2].tc.status, 'undone');
    assert.equal(rendering.buildTruncatedFooterHtml(settledMessage), '');
    assert.ok(rendering.buildProcessContainerHtml(settledMessage).includes('已撤销'));
    passed++;

    const toolStart = html.indexOf('    function renderToolCard(tc, stepIndex)');
    const toolEnd = html.indexOf('    function buildOfficeUndoFooterHtml', toolStart);
    vm.runInContext(html.slice(toolStart, toolEnd), rendering);
    assert.ok(rendering.renderToolCard({ status: 'undone', summary: 'User undid this edit' }).includes('已撤销'));
    passed++;

    const undoContext = { state: { sessionId: 'chat', messages: [{ runId: 'undo' }],
        officeUndo: { undo: { status: 'ready' } } }, API_BASE: '/agent',
        fetch: async () => ({ json: async () => ({ success: true, data: { message: 'Undone' } }) }),
        renderMessages: () => {}, refreshOfficeUndo: async () => {},
        restoreRun: async id => { assert.equal(id, 'chat'); undoContext.restored = true; } };
    vm.createContext(undoContext);
    const undoStart = html.indexOf('    async function undoOfficeRound(index)');
    const undoEnd = html.indexOf('    function renderMessages()', undoStart);
    vm.runInContext(html.slice(undoStart, undoEnd), undoContext);
    await undoContext.undoOfficeRound(0);
    assert.equal(undoContext.restored, true);
    passed++;

    const live = environment([], null, []);
    live.state.abortController = {};
    const stream = { sessionId: 'chat', controller: live.state.abortController };
    const event = (type, data = {}, runId = 'first') => live.handleRunEvent({ type, runId, ...data }, stream);
    event('start', { query: 'Initial', steerable: false, inputs: [] });
    const first = live.state.messages[1];
    const dirs = [{ key: 'srcPath', path: '/source' }, { key: 'dstPath', path: '/target' }];
    let confirmation;
    live.showConfirmModal = (...args) => { confirmation = args; };
    event('confirm', { operation: 'move', confirmToken: 'token', message: 'Confirm move',
        dirs, vid: 1, path: '/source', risk: 'write' });
    assert.equal(confirmation[0], 'move');
    assert.equal(confirmation[3].dirs, dirs);
    assert.equal(confirmation[3].vid, 1);
    assert.equal(confirmation[3].risk, 'write');
    passed++;
    live.updateSendButton();
    assert.equal(live.elements.sendBtn.style.display, 'block');
    assert.equal(live.elements.stopBtn.style.display, 'block');
    assert.equal(live.elements.runInputMode.value, 'steer');
    assert.equal(live.elements.sendBtn.disabled, true);
    event('ready', { steerable: true });
    assert.equal(live.elements.sendBtn.disabled, false);
    event('ready', { steerable: false });
    assert.equal(live.elements.sendBtn.disabled, true);
    live.elements.runInputMode.value = 'queue';
    live.updateSendButton();
    assert.equal(live.elements.sendBtn.disabled, false);
    passed++;

    event('ready', { steerable: true });
    event('text', { content: 'Before tool' });
    event('tool_call', { name: 'edit', arguments: { path: 'a' } });
    event('tool_result', { name: 'edit', success: true, summary: 'Saved' });
    event('text', { content: 'Partial before steering' });
    const correction = { id: 's1', mode: 'steer', text: 'Use Chinese', status: 'applied' };
    event('steering', { inputs: [correction] });
    const beforeRepeat = JSON.stringify(first.processSteps);
    event('steering', { inputs: [correction] });
    assert.equal(JSON.stringify(first.processSteps), beforeRepeat);
    assert.equal(first.inputs.length, 1);
    assert.equal(first.processSteps.filter(step => step.kind === 'tool').length, 1);
    assert.equal(first.processSteps.find(step => step.kind === 'tool').tc.status, 'success');
    event('text', { content: 'Correct answer' });
    event('steering', { inputs: [correction] });
    assert.equal(first.liveText, 'Correct answer');
    assert.equal(JSON.stringify(first.processSteps), beforeRepeat);
    event('done', { fullContent: 'Correct answer', inputs: [correction,
        { id: 'q1', mode: 'queue', text: 'Next', status: 'pending' }] });
    assert.equal(first.content, 'Correct answer');
    assert.equal(first.isGenerating, false);
    assert.equal(live.state.isGenerating, true);
    passed++;

    event('start', { query: 'Next', inputs: [], steerable: false }, 'second');
    const second = live.state.messages[3];
    assert.equal(live.state.messages.length, 4);
    assert.equal(live.state.messages[2].content, 'Next');
    assert.equal(first.inputs[1].status, 'started');
    assert.equal(first.inputs[1].startedRunId, 'second');
    event('text', { content: 'STALE' });
    event('start', { query: 'Initial' });
    assert.equal(live.state.runId, 'second');
    assert.equal(first.content, 'Correct answer');
    event('text', { content: 'New answer' }, 'second');
    assert.equal(second.liveText, 'New answer');
    assert.equal(live.updated, 3);
    assert.equal(live.state.messages.length, 4);
    passed++;

    live.state.sessionId = 'other';
    event('done', { fullContent: 'WRONG' }, 'second');
    assert.equal(second.liveText, 'New answer');
    live.state.sessionId = 'chat';
    live.state.abortController = {};
    event('text', { content: 'WRONG' }, 'second');
    assert.equal(second.liveText, 'New answer');
    passed++;

    const send = environment([{ role: 'assistant', runId: 'running', isGenerating: true, steerable: true }], null, []);
    send.state.isGenerating = true; send.state.runId = 'running'; send.state.abortController = {};
    send.state.runMaterials = send.runMaterialSnapshot();
    let sent;
    send.fetch = async (url, options) => {
        sent = { url, payload: JSON.parse(options.body) };
        return { ok: true, json: async () => ({ success: true, data: { id: 'running', inputs: [
            { id: sent.payload.inputId, mode: sent.payload.mode, text: sent.payload.text, status: 'pending' }
        ] } }) };
    };
    await send.sendMessage();
    assert.equal(sent.url, '/agent/sessions/chat/run/input');
    assert.deepEqual(Object.keys(sent.payload).sort(), ['inputId', 'mode', 'runId', 'text']);
    assert.equal(sent.payload.mode, 'steer');
    assert.equal(send.elements.messageInput.value, '');
    assert.equal(send.state.messages[0].inputs.length, 1);
    assert.equal(send.state.messages.length, 1);
    send.elements.runInputMode.value = 'queue'; send.elements.messageInput.value = 'Later';
    await send.sendMessage();
    assert.equal(sent.payload.mode, 'queue');
    assert.equal(sent.payload.text, 'Later');
    passed++;

    for (const changed of ['model', 'focus', 'attachments', 'operation', 'upload']) {
        const blocked = environment([{ role: 'assistant', runId: 'r', steerable: true }], null, []);
        blocked.state.isGenerating = true; blocked.state.runId = 'r';
        blocked.state.runMaterials = blocked.runMaterialSnapshot();
        if (changed === 'model') blocked.state.selectedModelId = 'different';
        if (changed === 'focus') blocked.snapshotFocus = () => [{ name: 'new.pdf' }];
        if (changed === 'attachments') blocked.snapshotAttachments = () => [{ id: 'new' }];
        if (changed === 'operation') blocked.state.operation = { id: 'compare' };
        if (changed === 'upload') blocked.state.attachUploading = { name: 'new.pdf' };
        blocked.fetch = () => { throw new Error('must not submit'); };
        await blocked.sendMessage();
        assert.match(blocked.notice.text, /运行中只支持文本/);
        assert.equal(blocked.elements.messageInput.value, 'Correction');
        passed++;
    }

    let attempts = [];
    send.elements.messageInput.value = 'Retry';
    send.fetch = async (url, options) => { attempts.push(JSON.parse(options.body)); throw new Error('offline'); };
    await send.sendMessage(); await send.sendMessage();
    assert.equal(attempts[0].inputId, attempts[1].inputId);
    assert.equal(send.elements.messageInput.value, 'Retry');
    assert.equal(send.state.inputSubmitting, false);
    assert.equal(send.state.messages[0].inputs.length, 2);
    passed++;

    let releaseSend;
    send.fetch = (url, options) => { attempts.push(JSON.parse(options.body)); return new Promise(resolve => { releaseSend = resolve; }); };
    const pendingSend = send.sendMessage();
    const count = attempts.length;
    await send.sendMessage();
    assert.equal(attempts.length, count);
    send.elements.messageInput.value = 'New draft';
    releaseSend({ ok: true, json: async () => ({ success: true, data: { inputs: [] } }) });
    await pendingSend;
    assert.equal(send.elements.messageInput.value, 'New draft');
    passed++;

    const stopping = environment([{ role: 'assistant', runId: 'r', steerable: true }], null, []);
    stopping.state.isGenerating = true; stopping.state.runId = 'r';
    stopping.restoreRun = async () => {};
    let cancellation;
    stopping.fetch = async (url, options) => { cancellation = { url, payload: JSON.parse(options.body) };
        return { ok: true, json: async () => ({ success: true }) }; };
    await stopping.stopGeneration();
    assert.equal(cancellation.url, '/agent/sessions/chat/run/cancel');
    assert.equal(cancellation.payload.runId, 'r');
    assert.equal(stopping.state.stopRequested, true);
    assert.equal(stopping.elements.sendBtn.disabled, true);
    stopping.fetch = async () => { throw new Error('offline'); };
    await stopping.stopGeneration();
    assert.equal(stopping.state.stopRequested, false);
    assert.match(stopping.notice.text, /停止失败/);
    passed++;

    const previous = [{ role: 'user', content: 'Initial' }, { role: 'assistant', runId: 'old', content: 'Partial', isGenerating: true }];
    const completedHistory = [{ role: 'user', content: 'Initial' }, { role: 'user', content: 'Correction' },
        { role: 'process', content: JSON.stringify({ steps: [{ kind: 'text', text: 'Historical partial' }] }) },
        { role: 'assistant', content: 'First final', runId: 'old' }];
    const followupRun = { id: 'next', version: 2, status: 'running', originalQuery: 'Next', query: 'Next plus steering',
        steerable: true, inputs: [{ id: 'remaining', mode: 'queue', text: 'Third', status: 'pending' }], steps: [] };
    const recovered = environment(previous, followupRun, completedHistory);
    recovered.state.runId = 'old';
    await recovered.restoreRun('chat');
    assert.equal(recovered.state.messages.length, 5);
    assert.equal(recovered.state.messages[2].content, 'First final');
    assert.equal(recovered.state.messages[2].processSteps[0].text, 'Historical partial');
    assert.equal(recovered.state.messages[3].content, 'Next');
    assert.equal(recovered.state.messages[4].runId, 'next');
    assert.equal(recovered.state.messages[4].inputs[0].text, 'Third');
    assert.equal(recovered.state.messages[4].steerable, true);
    await recovered.restoreRun('chat');
    assert.equal(recovered.state.messages.length, 5);
    passed++;

    const refreshing = environment([], followupRun, completedHistory);
    await refreshing.restoreRun('chat');
    assert.equal(refreshing.state.messages.length, 5);
    assert.equal(refreshing.state.messages[1].content, 'Correction');
    assert.equal(refreshing.state.messages[3].content, 'Next');
    passed++;

    const withRequest = environment([], followupRun, completedHistory.concat([{ role: 'user', content: 'Next' }]));
    await withRequest.restoreRun('chat');
    assert.equal(withRequest.state.messages.filter(item => item.role === 'user' && item.content === 'Next').length, 1);
    assert.equal(withRequest.state.messages[withRequest.state.messages.length - 1].runId, 'next');
    passed++;

    const waiting = environment([{ role: 'assistant', runId: 'waiting' }], { id: 'waiting', version: 1, status: 'completed',
        inputs: [{ id: 'queue', mode: 'queue', status: 'pending', text: 'Next' }], steps: [] }, []);
    await waiting.restoreRun('chat');
    assert.equal(waiting.state.isGenerating, true);
    assert.equal(waiting.state.messages[0].isGenerating, false);
    assert.equal(waiting.elements.stopBtn.style.display, 'block');
    assert.match(waiting.buildRunInputsHtml(waiting.state.messages[0]), /排队 · 等待处理/);
    passed++;

    const raced = environment([{ role: 'assistant', runId: 'r', isGenerating: true, liveText: 'Partial', processSteps: [] }], null, []);
    raced.state.runId = 'r'; raced.state.isGenerating = true; raced.state.abortController = {};
    raced.syncRunInputs(raced.state.messages[0], [{ id: 's', mode: 'steer', status: 'applied', text: 'New direction' }]);
    const racedStream = { sessionId: 'chat', controller: raced.state.abortController, message: raced.state.messages[0] };
    raced.handleRunEvent({ type: 'steering', runId: 'r', inputs: [{ id: 's', mode: 'steer', status: 'applied', text: 'New direction' }] }, racedStream);
    assert.equal(raced.state.messages[0].liveText, '');
    assert.equal(raced.state.messages[0].processSteps[0].text, 'Partial');
    raced.syncRunInputs(raced.state.messages[0], [{ id: 's', mode: 'steer', status: 'pending', text: 'New direction' }]);
    assert.equal(raced.state.messages[0].inputs[0].status, 'applied');
    passed++;

    let resolvePoll;
    raced.fetch = () => new Promise(resolve => { resolvePoll = resolve; });
    const stalePoll = raced.restoreRun('chat');
    raced.handleRunEvent({ type: 'ready', runId: 'r', steerable: false }, racedStream);
    resolvePoll({ json: async () => ({ success: true, data: { id: 'r', version: 9, status: 'running', steerable: true } }) });
    await stalePoll;
    assert.equal(raced.state.messages[0].steerable, false);
    passed++;

    const cancelledInput = environment([{ role: 'assistant', runId: 'cancel' }], { id: 'cancel', version: 3, status: 'cancelled',
        inputs: [{ id: 'q', mode: 'queue', text: '<script>', status: 'cancelled' }], steps: [] }, []);
    cancelledInput.state.stopRequested = true;
    await cancelledInput.restoreRun('chat');
    assert.equal(cancelledInput.state.isGenerating, false);
    assert.equal(cancelledInput.state.stopRequested, false);
    assert.match(cancelledInput.buildRunInputsHtml(cancelledInput.state.messages[0]), /已取消/);
    assert.ok(!cancelledInput.buildRunInputsHtml(cancelledInput.state.messages[0]).includes('<script>'));
    passed++;

    const streaming = environment([], { id: 'two', version: 3, status: 'completed', answer: 'Second final', inputs: [], steps: [] }, []);
    streaming.state.settings = {}; streaming.state.sessions = [];
    Object.assign(streaming, { commandHistory: [], historyIndex: -1, currentPermMode: () => 'manual',
        applyFocusSlot: () => {}, hideAutocomplete: () => {}, maybeWarnOperationWithoutMaterials: () => {},
        AbortController, TextDecoder, loadPermission: () => {}, refreshSoulData: () => {} });
    const chunks = [
        { type: 'start', runId: 'one', query: 'Initial', inputs: [] },
        { type: 'ready', runId: 'one', steerable: true },
        { type: 'text', runId: 'one', content: 'First partial' },
        { type: 'done', runId: 'one', fullContent: 'First final', inputs: [] },
        { type: 'start', runId: 'two', query: 'Next', inputs: [] },
        { type: 'text', runId: 'one', content: 'STALE' },
        { type: 'text', runId: 'two', content: 'Second partial' },
        { type: 'done', runId: 'two', fullContent: 'Second final', inputs: [] }
    ].map((event, index) => 'data: ' + JSON.stringify(event) + (index === 7 ? '' : '\n\n'));
    const getRun = streaming.fetch;
    let streamPayload;
    streaming.fetch = async (url, options) => {
        if (url !== '/agent/stream') return getRun(url, options);
        streamPayload = JSON.parse(options.body);
        let position = 0;
        return { ok: true, body: { getReader: () => ({ read: async () => position < chunks.length
            ? { value: Buffer.from(chunks[position++]), done: false } : { done: true } }) } };
    };
    await streaming.executeWithGeneration('Initial', streaming.elements.messageInput);
    assert.equal(streamPayload.command, 'Initial');
    assert.equal(streaming.state.messages.length, 4);
    assert.equal(streaming.state.messages[1].content, 'First final');
    assert.equal(streaming.state.messages[3].content, 'Second final');
    assert.equal(streaming.state.runId, 'two');
    assert.equal(streaming.state.isGenerating, false);
    assert.equal(streaming.state.abortController, null);
    passed++;

    const approval = environment([{ role: 'assistant', runId: 'approval', isGenerating: true, steerable: true, processSteps: [] }], null, []);
    approval.state.runId = 'approval'; approval.state.isGenerating = true; approval.state.abortController = {};
    let approvalRequests = 0;
    approval.fetch = () => { approvalRequests++; throw new Error('No approval request expected'); };
    approval.showConfirmModal('edit', 'old-token', 'Please approve', { operation: 'edit', dirs: [] });
    approval.showConfirmModal('edit', 'queued-token', 'Another approval', { operation: 'edit' });
    assert.equal(approval.elements.confirmModal.classList.contains('show'), true);
    approval.editConfirmRequirements();
    assert.equal(approval.elements.confirmModal.classList.contains('show'), false);
    assert.equal(approval.elements.resumeConfirmBtn.style.display, 'inline-block');
    assert.equal(approval.focused, true);
    assert.equal(approval.elements.runInputMode.value, 'steer');
    assert.equal(approval.elements.sendBtn.disabled, false);
    assert.equal(approval.currentConfirm.token, 'old-token');
    assert.equal(approval.pendingConfirms.length, 1);
    assert.equal(approvalRequests, 0);
    approval.resumeConfirm();
    assert.equal(approval.elements.confirmModal.classList.contains('show'), true);
    assert.equal(approval.currentConfirm.token, 'old-token');
    assert.equal(approvalRequests, 0);
    passed++;

    approval.state.runMaterials = approval.runMaterialSnapshot();
    approval.elements.messageInput.value = 'Change the requested edit';
    approval.fetch = async (url, options) => {
        assert.equal(url, '/agent/sessions/chat/run/input');
        assert.equal(JSON.parse(options.body).mode, 'steer');
        approvalRequests++;
        return { ok: true, json: async () => ({ success: true, data: { inputs: [] } }) };
    };
    approval.editConfirmRequirements();
    await approval.sendMessage();
    assert.equal(approvalRequests, 1);
    assert.equal(approval.currentConfirm.token, 'old-token');
    assert.equal(approval.elements.confirmModal.classList.contains('show'), false);
    approvalRequests = 0;
    passed++;

    approval.editConfirmRequirements();
    approval.showConfirmModal('edit', 'new-queued-token', 'Queued while editing', { operation: 'edit' });
    assert.equal(approval.elements.confirmModal.classList.contains('show'), false);
    const approvalStream = { sessionId: 'chat', controller: approval.state.abortController, message: approval.state.messages[0] };
    approval.handleRunEvent({ type: 'steering', runId: 'approval', inputs: [{ id: 'steer', status: 'applied', mode: 'steer', text: 'Change it' }] }, approvalStream);
    assert.equal(approval.currentConfirm, null);
    assert.equal(approval.pendingConfirms.length, 0);
    assert.equal(approval.elements.resumeConfirmBtn.style.display, 'none');
    approval.resumeConfirm();
    approval.showConfirmModal('edit', 'old-token', 'Stale', {});
    approval.showConfirmModal('edit', 'queued-token', 'Stale', {});
    approval.showConfirmModal('edit', 'new-queued-token', 'Stale', {});
    assert.equal(approval.elements.confirmModal.classList.contains('show'), false);
    assert.equal(approval.pendingConfirms.length, 0);
    assert.equal(approvalRequests, 0);
    passed++;

    let recoverApproval;
    approval.fetch = () => new Promise(resolve => { recoverApproval = resolve; });
    const recoveringApproval = approval.loadPendingConfirms(true);
    approval.resetPendingConfirms(true);
    recoverApproval({ json: async () => ({ success: true, data: { items: [{ confirmToken: 'late-token', operation: 'edit' }] } }) });
    await recoveringApproval;
    assert.equal(approval.currentConfirm, null);
    assert.equal(approval.elements.confirmModal.classList.contains('show'), false);
    approval.showConfirmModal('edit', 'fresh-token', 'Fresh approval', {});
    assert.equal(approval.currentConfirm.token, 'fresh-token');
    assert.equal(approval.elements.confirmModal.classList.contains('show'), true);
    approval.resetPendingConfirms();
    assert.equal(approval.elements.resumeConfirmBtn.style.display, 'none');
    passed++;

    const queued = environment([], null, []);
    queued.state.abortController = {};
    const queueStream = { sessionId: 'chat', controller: queued.state.abortController };
    queued.handleRunEvent({ type: 'start', runId: 'q-old', query: 'Initial', inputs: [
        { id: 'a', mode: 'queue', text: 'Same', status: 'pending' },
        { id: 'b', mode: 'queue', text: 'Same', status: 'pending' }
    ] }, queueStream);
    const oldQueue = queueStream.message;
    queued.handleRunEvent({ type: 'start', runId: 'q-new', sourceInputId: 'b', query: 'Same', inputs: [
        { id: 'a', mode: 'queue', text: 'Same', status: 'pending' }
    ] }, queueStream);
    assert.equal(oldQueue.inputs.length, 1);
    assert.equal(oldQueue.inputs[0].id, 'b');
    assert.equal(oldQueue.inputs[0].status, 'started');
    assert.equal(queueStream.message.inputs.length, 1);
    assert.equal(queueStream.message.inputs[0].id, 'a');
    passed++;

    queued.handleRunEvent({ type: 'ready', runId: 'q-new', steerable: true }, queueStream);
    queued.state.runMaterials = queued.runMaterialSnapshot();
    let lateInputResponse;
    queued.fetch = () => new Promise(resolve => { lateInputResponse = resolve; });
    queued.elements.runInputMode.value = 'queue';
    const lateInput = queued.sendMessage();
    queued.handleRunEvent({ type: 'start', runId: 'q-third', sourceInputId: 'a', query: 'Same', inputs: [] }, queueStream);
    lateInputResponse({ ok: true, json: async () => ({ success: true, data: { inputs: [
        { id: 'a', mode: 'queue', text: 'Same', status: 'pending' },
        { id: 'late', mode: 'queue', text: 'Correction', status: 'pending' }
    ] } }) });
    await lateInput;
    const priorQueue = queued.state.messages.find(item => item.role === 'assistant' && item.runId === 'q-new');
    assert.equal(priorQueue.inputs.length, 1);
    assert.equal(priorQueue.inputs[0].status, 'started');
    passed++;

    const toolMsg = approval.state.messages[0];
    approval.handleRunEvent({ type: 'tool_call', runId: 'approval', name: 'edit' }, approvalStream);
    approval.handleRunEvent({ type: 'tool_result', runId: 'approval', name: 'edit', success: false,
        data: { steered: true }, summary: 'Cancelled by steering' }, approvalStream);
    assert.equal(toolMsg.processSteps[0].tc.status, 'not_executed');
    assert.match(rendering.renderToolCard(toolMsg.processSteps[0].tc), /未执行/);
    assert.ok(!rendering.renderToolCard(toolMsg.processSteps[0].tc).includes('失败'));
    const snapshotTools = environment([{ role: 'assistant', runId: 'snapshot' }], { id: 'snapshot', version: 1, status: 'running',
        steps: [{ name: 'edit', status: 'not_executed', data: { steered: true } }] }, []);
    await snapshotTools.restoreRun('chat');
    assert.equal(snapshotTools.state.messages[0].processSteps[0].tc.status, 'not_executed');
    const question = { decisionId: 'question', runId: 'ask', status: 'pending', question: 'Which approval applies?' };
    const askMsg = { role: 'assistant', runId: 'ask', isGenerating: true, processSteps: [] };
    const ask = environment([askMsg], { id: 'ask', version: 1, status: 'running',
        steps: [{ name: 'ask_business_decision', status: 'success', data: question }] }, []);
    let observed, rendered = 0;
    ask.OfficeCollaboration.observeDecision = (session, card) => { assert.equal(session, 'chat'); observed = card; };
    ask.renderMessages = () => { rendered++; };
    await ask.restoreRun('chat');
    assert.equal(observed, question, 'A decision created after reconnect is recovered from the run');
    assert.equal(ask.state.isGenerating, true);
    const askStream = { sessionId: 'chat', message: askMsg, controller: {} };
    ask.state.abortController = askStream.controller;
    ask.handleRunEvent({ type: 'tool_call', runId: 'ask', name: 'ask_business_decision' }, askStream);
    const beforeDecision = rendered;
    const nextQuestion = { ...question, decisionId: 'question-2' };
    ask.handleRunEvent({ type: 'tool_result', runId: 'ask', name: 'ask_business_decision', success: true, data: nextQuestion }, askStream);
    assert.equal(observed, nextQuestion);
    assert.equal(rendered, beforeDecision + 1, 'The user can answer before the independent work finishes');
    assert.equal(ask.state.isGenerating, true);
    passed++;
    const parseStart = html.indexOf('    function parseProcessSteps(');
    const parseEnd = html.indexOf('    /** 加载指定会话', parseStart);
    vm.runInContext(html.slice(parseStart, parseEnd), rendering);
    assert.equal(rendering.parseProcessSteps(JSON.stringify({ steps: [{ kind: 'tool', tc: { status: 'not_executed' } }] }))[0].tc.status, 'not_executed');
    passed++;

    const outputRun = { id: 'outputs', version: 1, status: 'running', answer: 'Current', reasoning: 'Current thinking',
        interruptedOutputs: [{ answer: 'Old partial', reasoning: 'Old thinking' }], steps: [] };
    const outputs = environment([{ role: 'assistant', runId: 'outputs' }], outputRun, []);
    await outputs.restoreRun('chat'); await outputs.restoreRun('chat');
    assert.equal(outputs.state.messages[0].processSteps.length, 3);
    assert.equal(outputs.state.messages[0].processSteps[0].text, 'Old thinking');
    assert.equal(outputs.state.messages[0].processSteps[1].text, 'Old partial');
    assert.equal(outputs.state.messages[0].content, 'Current');
    const persisted = environment([{ role: 'assistant', runId: 'outputs', hasPersistedProcess: true,
        processSteps: [{ kind: 'text', text: 'Persisted process' }] }], outputRun, []);
    await persisted.restoreRun('chat');
    assert.equal(persisted.state.messages[0].processSteps.length, 1);
    assert.equal(persisted.state.messages[0].processSteps[0].text, 'Persisted process');
    passed++;

    // 积分不足/未登录等 start 之前的 error 事件：必须写入气泡并解除"AI 正在思考"——
    // 旧实现里这类无 runId 的事件被 runId 守卫吞掉，占位气泡永远转
    const quota = environment([], null, []);
    quota.state.abortController = {};
    const quotaStream = { sessionId: 'chat', controller: quota.state.abortController };
    quota.state.messages.push({ role: 'user', content: '整理文件' });
    quota.state.messages.push({ role: 'assistant', content: '', liveText: '', processSteps: [], isGenerating: true });
    quotaStream.message = quota.state.messages[1];
    quota.handleRunEvent({ type: 'error', message: '积分余额不足，请充值后使用（模型下拉 → 积分 → 充值）' }, quotaStream);
    const quotaMsg = quota.state.messages[1];
    assert.equal(quotaMsg.isGenerating, false, 'error event stops the thinking placeholder');
    assert.ok(quotaMsg.content.includes('积分余额不足'));
    assert.equal(quotaMsg.runStatus, 'failed');
    passed++;

    // 已流出部分正文的 error：保留正文，错误追加其后
    const partial = environment([], null, []);
    partial.state.abortController = {};
    const partialStream = { sessionId: 'chat', controller: partial.state.abortController };
    partial.state.messages.push({ role: 'assistant', content: '', liveText: 'Half of an answer', processSteps: [], isGenerating: true });
    partialStream.message = partial.state.messages[0];
    partial.handleRunEvent({ type: 'error', message: '大模型认证失败：API Key 无效' }, partialStream);
    const partialMsg = partial.state.messages[0];
    assert.equal(partialMsg.isGenerating, false);
    assert.ok(partialMsg.content.startsWith('Half of an answer'));
    assert.ok(partialMsg.content.includes('API Key 无效'));
    passed++;

    for (const script of html.matchAll(/<script\b[^>]*>([\s\S]*?)<\/script>/gi)) {
        new vm.Script(script[1]);
    }
    passed++;

    console.log('TestRunRestoreFrontend: ' + passed + ' scenarios passed');
}

main().catch(error => { console.error(error); process.exitCode = 1; });
