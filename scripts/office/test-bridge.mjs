import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import vm from 'node:vm';

const source = await fs.readFile(new URL('../../WebRoot/web/static/sdkjs-plugins/docsys-ai/plugin.js', import.meta.url), 'utf8');
let passed = 0;
function bridge() {
    let receive, callback, flags;
    const editor = { Rp: () => true, pl: { Nfb: () => 'ready' } };
    const parent = { editor, Asc: { editor }, AscCommon: { y8b: { K8a: 'ready' } } }, scope = {};
    const window = { parent, location: { origin: 'http://127.0.0.1:8102' },
        addEventListener: (_name, listener) => { receive = listener; } };
    const Asc = { scope, plugin: { info: {}, callCommand: (_command, close, recalculate, done) => {
        callback = done; flags = { close, recalculate, interface: Asc.plugin.info.interface };
    } } };
    vm.runInNewContext(source, { window, Asc, performance: { now: () => Date.now() }, setTimeout });
    window.docsysAI.spreadsheetCommand = () => {};
    window.docsysAI.presentationCommand = () => {};
    return { ai: window.docsysAI, flags: () => flags, acknowledge: () => callback(),
        reply: (value, override = {}) => receive({ source: parent, origin: window.location.origin,
            data: { type: 'docsys-ai-result', id: scope.requestId, ...value }, ...override }) };
}

for (const documentType of ['cell', 'slide']) {
    for (const action of ['read', 'exec', 'image_sources']) {
        const b = bridge();
        let settled = false;
        const result = b.ai.command({ documentType, action, ops: [] }).finally(() => { settled = true; });
        assert.deepEqual(b.flags(), { interface: true, close: false, recalculate: false });
        b.acknowledge();
        await Promise.resolve();
        assert.equal(settled, false, 'Initial SDK callback must not acknowledge asynchronous operations');
        b.reply({ result: { applied: 1 } }, { origin: 'https://untrusted.example' });
        b.reply({ result: { applied: 1 } }, { source: {} });
        await Promise.resolve();
        assert.equal(settled, false, 'Only the bound parent origin may complete a command');
        b.reply({ result: { applied: 1 } });
        assert.equal((await result).applied, 1);
        assert.equal(b.ai.pending, null);
        passed++;
    }
    const early = bridge();
    let settled = false;
    const result = early.ai.command({ documentType, action: 'exec', ops: [] }).finally(() => { settled = true; });
    early.reply({ result: { complete: true } });
    await Promise.resolve();
    assert.equal(settled, false, 'A result must still wait for the initial SDK callback');
    early.acknowledge();
    assert.equal((await result).complete, true);
    passed++;

    const busy = bridge();
    const denied = busy.ai.command({ documentType, action: 'exec', ops: [] });
    await assert.rejects(busy.ai.command({ documentType, action: 'read' }), /COMMAND_BUSY/);
    busy.acknowledge(); busy.reply({ error: 'CONFLICT_OR_BUSY' });
    await assert.rejects(denied, /CONFLICT_OR_BUSY/);
    assert.equal(busy.ai.pending, null);
    passed++;
}
const docx = bridge();
const skipped = docx.ai.command({ documentType: 'word', action: 'exec', ops: [] });
assert.deepEqual(docx.flags(), { interface: false, close: false, recalculate: true });
docx.acknowledge();
await assert.rejects(skipped, /CONFLICT_OR_BUSY/);
passed++;
console.log(JSON.stringify({ passed: true, cases: passed, scope: 'PLUGIN_BRIDGE_PROTOCOL_WITHOUT_EDITOR' }));
