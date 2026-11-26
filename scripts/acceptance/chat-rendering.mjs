import fs from 'node:fs/promises';
import path from 'node:path';
import os from 'node:os';
import assert from 'node:assert/strict';
import { pathToFileURL } from 'node:url';

// Exercise the actual page renderer with unchanged polling and streaming updates.
const output = path.resolve(process.argv[2]);
await fs.mkdir(output, { recursive: true });
const runtime = path.join(os.homedir(), '.local/share/docsys-dev/browser-runtime');
process.env.PLAYWRIGHT_BROWSERS_PATH = path.join(runtime, 'browsers');
const { chromium } = await import(pathToFileURL(path.join(runtime, 'node_modules/playwright-core/index.mjs')));
const browser = await chromium.launch({ headless: true });
try {
    const page = await browser.newPage({ viewport: { width: 1200, height: 800 } });
    let run = { id: 'render-check', version: 1, status: 'running', answer: '正在核对交接单', inputs: [], steps: [] };
    let undoReads = 0;
    await page.route('**/*', async route => {
        const url = new URL(route.request().url());
        if (url.pathname.endsWith('/web/agent/index.html') && process.argv[3] !== '--deployed') return route.fulfill({ contentType: 'text/html',
            body: await fs.readFile(new URL('../../WebRoot/web/agent/index.html', import.meta.url)) });
        if (url.pathname.endsWith('/web/agent/index.html')) return route.continue();
        if (url.pathname.endsWith('/run')) return route.fulfill({ json: { success: true, data: run } });
        if (url.pathname.endsWith('/office/undo')) { undoReads++; return route.fulfill({ json: { success: true, data: [] } }); }
        if (url.pathname.includes('/web/static/')) return route.continue();
        return route.fulfill({ json: { success: true, data: [] } });
    });
    await page.goto('http://127.0.0.1:8100/DocSystem/web/agent/index.html');
    await page.evaluate(() => {
        document.getElementById('appContainer').classList.add('active');
        document.getElementById('loginScreen').style.display = 'none';
        state.sessionId = 'render-session'; state.runId = 'render-check'; state.runMaterials = '{}';
        state.messages = [
            { role: 'user', content: '请汇总交接记录', time: '10:00' },
            { role: 'assistant', runId: 'render-check', content: '', isGenerating: true, time: '10:00',
              hasPersistedProcess: true, processSteps: Array.from({ length: 30 }, (_, i) =>
                ({ kind: 'tool', tc: { name: 'read_doc', args: { name: '交接单' + i }, status: 'success', summary: '已读取记录' } })) }
        ];
        renderMessages();
    });
    await page.evaluate(async () => { await restoreRun(state.sessionId); clearTimeout(runPollTimer); });
    const initial = await page.evaluate(() => {
        const area = document.getElementById('messagesArea');
        const process = document.querySelector('.process-container');
        process.open = false;
        window.savedMessage = document.querySelector('.message.assistant');
        window.savedProcess = process;
        window.savedBody = savedMessage.querySelector('.message-body');
        window.savedCursor = savedBody.querySelector('.typing-cursor');
        window.mutations = 0;
        window.observer = new MutationObserver(records => window.mutations += records.length);
        observer.observe(document.getElementById('messagesList'), { childList: true, attributes: true, characterData: true, subtree: true });
        area.scrollTop = 0;
        return { scroll: area.scrollTop };
    });
    for (let i = 0; i < 4; i++) await page.evaluate(async () => { await restoreRun(state.sessionId); clearTimeout(runPollTimer); });
    const unchanged = await page.evaluate(() => ({ mutations, sameMessage: savedMessage === document.querySelector('.message.assistant'),
        sameProcess: savedProcess === document.querySelector('.process-container'), collapsed: !savedProcess.open,
        scroll: document.getElementById('messagesArea').scrollTop }));
    await fs.writeFile(path.join(output, 'unchanged.json'), JSON.stringify(unchanged, null, 2));
    assert.equal(unchanged.mutations, 0); assert.ok(unchanged.sameMessage && unchanged.sameProcess && unchanged.collapsed);
    assert.equal(unchanged.scroll, initial.scroll); assert.equal(undoReads, 0);
    run = { ...run, version: 2, answer: '已核对交接单，正在汇总数量。' };
    await page.evaluate(async () => { await restoreRun(state.sessionId); clearTimeout(runPollTimer); });
    const changed = await page.evaluate(() => ({ sameMessage: savedMessage === document.querySelector('.message.assistant'),
        sameBody: savedBody === savedMessage.querySelector('.message-body'), sameCursor: savedCursor === savedBody.querySelector('.typing-cursor'),
        collapsed: !savedProcess.open, text: savedBody.textContent, scroll: document.getElementById('messagesArea').scrollTop }));
    assert.ok(changed.sameMessage && changed.sameBody && changed.sameCursor && changed.collapsed);
    assert.equal(changed.text, run.answer); assert.equal(changed.scroll, initial.scroll);
    const streaming = await page.evaluate(() => {
        state.messages[1].content = ''; state.messages[1].liveText = '汇总'; updateStreamingMessage(1);
        state.messages[1].liveText += '完成'; updateStreamingMessage(1);
        return { collapsed: !savedProcess.open, sameMessage: savedMessage === document.querySelector('.message.assistant'),
            sameCursor: savedCursor === savedBody.querySelector('.typing-cursor'), text: savedBody.textContent };
    });
    assert.ok(streaming.collapsed && streaming.sameMessage && streaming.sameCursor); assert.equal(streaming.text, '汇总完成');
    const reading = await page.evaluate(() => {
        savedProcess.open = true;
        const card = savedProcess.querySelector('.tool-card'); card.open = true;
        const area = document.getElementById('messagesArea');
        area.scrollTo({ top: 100, behavior: 'instant' }); const scroll = area.scrollTop;
        state.messages[1].liveText += '，继续复核'; updateStreamingMessage(1);
        return { scroll, after: area.scrollTop, sameCard: card === savedProcess.querySelector('.tool-card'), open: card.open };
    });
    assert.ok(reading.scroll > 0 && reading.open && reading.sameCard, JSON.stringify(reading)); assert.equal(reading.scroll, reading.after);
    await page.evaluate(() => savedProcess.open = false);
    run = { ...run, version: 3, status: 'completed', answer: '汇总完成：32 批次。' };
    await page.evaluate(async () => { await restoreRun(state.sessionId); clearTimeout(runPollTimer); });
    await page.waitForFunction(() => !document.querySelector('.message.assistant .typing-cursor'));
    const completed = await page.evaluate(() => ({ text: savedBody.textContent, collapsed: !savedProcess.open,
        sameMessage: savedMessage === document.querySelector('.message.assistant') }));
    assert.ok(completed.sameMessage && completed.collapsed); assert.ok(completed.text.includes('32 批次'));
    const history = await page.evaluate(() => {
        const original = renderContent; let calls = 0;
        renderContent = function(...args) { calls++; return original.apply(this, args); };
        renderMessages(); renderMessages();
        renderContent = original;
        return { calls };
    });
    assert.equal(history.calls, 0, 'Unchanged completed content must not rerun Markdown or Mermaid rendering');
    await page.screenshot({ path: path.join(output, 'chat.png'), animations: 'disabled' });
    await fs.writeFile(path.join(output, 'report.json'), JSON.stringify({ passed: true, unchanged, changed, streaming, reading, completed, history, undoReads }, null, 2));
    console.log(JSON.stringify({ passed: true, output }));
} finally { await browser.close(); }
