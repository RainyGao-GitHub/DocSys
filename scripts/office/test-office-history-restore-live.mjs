import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import path from 'node:path';
import { live, python } from './word-handoff-live.mjs';

const [output] = process.argv.slice(2);
assert.ok(output, 'Usage: node scripts/office/test-office-history-restore-live.mjs OUTPUT');
await fs.mkdir(output, {recursive:true});
const pause = () => new Promise(resolve => setTimeout(resolve, 2600));
const waitForUnlock = async (probe) => {
    const deadline = Date.now() + 30000;
    while (true) {
        try { return await probe(); }
        catch (error) { if (error.code !== 'DOC_LOCKED' || Date.now() >= deadline) throw error; }
        await pause();
    }
};
let repository;
let checks = 0;
for (const format of ['xlsx', 'docx', 'pptx', 'txt']) {
    const run = await live(output, format);
    try {
        await run.login();
        if (!repository) {
            const name = '历史恢复验收-' + Date.now();
            const store = path.join(run.evidence, 'repository'); await fs.mkdir(store);
            await run.api('/Repos/addRepos.do', {name, type:1, path:store + '/', verCtrl:2, verCtrl1:0, isRemote:0, isRemote1:0, encryptType:0});
            repository = (await run.api('/Repos/getReposList.do', {})).find(repo => repo.name === name).id;
        }
        run.target.reposId = repository;
        const files = [1, 2].map(version => path.join(run.evidence, 'v' + version + '.' + format));
        python(`import sys
from pathlib import Path
from docx import Document
from openpyxl import Workbook
from pptx import Presentation
fmt = sys.argv[1]
for file, value in zip(sys.argv[2:], ("开放早班：林悦", "误覆盖：早班缺勤")):
    if fmt == 'xlsx':
        doc = Workbook(); doc.active.title = '排班'; doc.active.append(['岗位', '状态']); doc.active.append(['前台', value]); doc.save(file)
    elif fmt == 'docx':
        doc = Document(); doc.add_heading('运营值班说明'); doc.add_paragraph(value); doc.save(file)
    elif fmt == 'pptx':
        doc = Presentation(); slide = doc.slides.add_slide(doc.slide_layouts[1]); slide.shapes.title.text = '运营值班说明'; slide.placeholders[1].text = value; doc.save(file)
    else:
        Path(file).write_text(value, encoding='utf-8')`, format, ...files);
        await run.upload(files[0], '确认早班'); await pause();
        await run.upload(files[1], '误覆盖早班'); await pause();
        const history = () => run.api('/Doc/getDocHistory.do', run.target);
        const [bad, correct] = await history();
        const restore = (commitId, expectedCurrentCommitId) => run.api('/Doc/revertDocHistory.do', {...run.target, commitId, expectedCurrentCommitId});
        if (format === 'xlsx') {
            const first = await run.open();
            const peer = await run.open(true);
            await assert.rejects(restore(correct.commitId, bad.commitId), {code:'DOC_LOCKED'});
            assert.equal((await history())[0].commitId, bad.commitId);
            await peer.page.close(); await first.page.close(); await run.waitClosed();
            console.log('PASS open collaborators block repository restore'); checks++;
        }
        await assert.rejects(waitForUnlock(() => restore(correct.commitId, correct.commitId)), {code:'HISTORY_CONFLICT'});
        const receipt = await restore(correct.commitId, bad.commitId);
        const historyAfter = await history();
        await run.save('restore.json', {receipt, historyAfter});
        assert.equal(receipt.restoredCommitId, correct.commitId);
        assert.equal(historyAfter[0].commitId, receipt.newCommitId);
        assert.ok(historyAfter.some(entry => entry.commitId === bad.commitId));
        async function checkFile(index) {
            const doc = await run.api('/Doc/getDoc.do', {...run.target, docType:1});
            const actual = await fs.readFile(path.join(doc.localRootPath, doc.path, doc.name));
            assert.deepEqual(actual, await fs.readFile(files[index]));
            await fs.writeFile(path.join(run.evidence, (index ? 'undo' : 'restored') + '.' + format), actual);
            if (format === 'txt') return;
            const editor = await run.open();
            const read = await editor.read();
            await run.save(index ? 'undo-reopened.json' : 'reopened.json', read);
            assert.ok(JSON.stringify(read).includes(index ? '误覆盖：早班缺勤' : '开放早班：林悦'));
            await editor.page.screenshot({path:path.join(run.evidence, index ? 'undo-reopened.png' : 'reopened.png')});
            await editor.page.close();
        }
        await checkFile(0);
        const undo = await waitForUnlock(() => restore(receipt.previousCommitId, receipt.newCommitId));
        await run.save('restore-undone.json', undo);
        await checkFile(1);
        console.log('PASS', format, 'history restore, reopen, and undo through history'); checks++;
    } finally { await run.close(); }
}
console.log(checks + ' passed');
