import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import path from 'node:path';
import { live, python } from './word-handoff-live.mjs';

const adapter = process.argv[3] === 'local'
    ? await fs.readFile(new URL('../../WebRoot/web/static/sdkjs-plugins/docsys-ai/plugin.js', import.meta.url), 'utf8') : undefined;
const run = await live(process.argv[2], 'docx', adapter);
const acceptance = new URL('../acceptance/', import.meta.url).pathname;
const fixture = path.join(run.evidence, 'source.docx');
const replay = process.argv[4];
let session;
async function edit(ops) {
    const result = await session.command({ action:'exec', ops });
    assert.ok(result.complete, JSON.stringify(result.results));
    return result.document;
}
async function inspect(label, original = false) {
    const file = await run.snapshot(label, session);
    const report = JSON.parse(python('import sys,json;sys.path.insert(0,sys.argv[1]);from office_round_checks import verify_annual_report;print(json.dumps(verify_annual_report(*sys.argv[2:4],sys.argv[4]=="true")))',
        acceptance, fixture, file, String(original)));
    await run.save(label + '-checks.json', report);
    assert.ok(Object.values(report[0]).every(Boolean), JSON.stringify(report));
}
async function reopen() {
    await session.page.close();
    await run.waitClosed();
    session = await run.open();
    return session.read();
}
async function replayAnnualReport() {
    const trace = JSON.parse(await fs.readFile(replay, 'utf8'));
    const writes = trace.steps.filter(step => step.name === 'office_edit');
    const sectionIndexes = new Map(writes[0].data.document.sections.map((section, i) => [section.id, i]));
    let state = await session.read();
    const batches = [];
    for (const step of writes) {
        const ops = step.arguments.ops.map(original => {
            const op = { ...original };
            if (op.sectionId) {
                const section = state.sections[sectionIndexes.get(op.sectionId)];
                op.sectionId = section.id;
                op.expected = op.region ? section[op.region + 'Expected'] : section.expected;
            } else if (op.imageId) {
                op.imageId = state.images[0].imageId;
                op.expected = state.images[0].expected;
            } else if (op.op === 'set_watermark') op.expected = state.watermarkExpected;
            return op;
        });
        const result = await session.command({ action:'exec', ops });
        const duplicateClear = batches.length === 7;
        assert.equal(result.complete, !duplicateClear, JSON.stringify(result.results));
        if (duplicateClear) assert.equal(result.results[0].code, 'CONFLICT');
        if (batches.length === 4) assert.equal(result.document.watermarkExpected, state.watermarkExpected, 'Identical watermark must not produce an edit');
        batches.push(result.results);
        state = result.document;
    }
    await run.save('replay-results.json', batches);
    await run.snapshot('replayed', session);
    await reopen();
}
try {
    python('import sys;sys.path.insert(0,sys.argv[1]);from office_round_fixtures import annual_report;annual_report(sys.argv[2])', acceptance, fixture);
    await run.upload(fixture);
    session = await run.open();
    if (replay) await replayAnnualReport();
    else {
        const before = await session.read();
        const chapters = before.elements.filter(p => p.heading === 1);
        const chart = before.images[0];
        const start = (p, breakType) => ({ op:'insert_section_break', paragraph:p.index, expectedText:p.text, breakType });
        const split = await edit([
            ...chapters.map(p => start(p, 'nextPage')),
            start(before.elements[chapters[0].index+1], 'continuous'),
            { op:'set_image_layout', imageId:chart.imageId, expected:chart.expected, width:80, wrap:'square',
                positionH:{ relativeTo:'margin', align:'right' }, positionV:{ relativeTo:'paragraph', offset:0 } }
        ]);
        const [cover, chapterOne, bodyOne, , chapterThree] = split.sections;
        const page = (section, opts) => ({ op:'set_page_layout', sectionId:section.id, expected:section.expected, ...opts });
        assert.equal(chapterOne.startsAt.text, chapters[0].text);
        assert.equal(chapterOne.endsAt.index, chapters[0].index);
        assert.equal(bodyOne.startsAt.index, chapters[0].index + 1);
        const edited = await edit([
            page(cover, { titlePage:true }),
            page(bodyOne, { columnCount:2, columnSpacing:380, columnSeparator:true }),
            page(chapterThree, { orientation:'landscape' }),
            { op:'set_page_numbers', sectionId:chapterOne.id, expected:chapterOne.footerExpected, region:'footer', numberFormat:'pageOfTotal' },
            { op:'set_page_numbers', sectionId:bodyOne.id, expected:bodyOne.footerExpected, region:'footer', numberFormat:'pageOfTotal' },
            { op:'set_watermark', expected:split.watermarkExpected, text:'内部资料' }
        ]);
        assert.equal(edited.sections[4].orientation, 'landscape');
        assert.equal(edited.sections[2].columnCount, 2);
        assert.equal(edited.images[0].positionH.align, 'right');
        assert.equal(edited.sections[0].watermarks[0].text, '内部资料');
        await inspect('saved');
        const reopened = await reopen();
        assert.equal(reopened.sections[4].orientation, 'landscape');
        assert.equal(reopened.sections[2].columnSeparator, true);
        await inspect('reopened');
        const updatedText = '仅供归档';
        const updated = await edit([
            page(reopened.sections[2], { columnSpacing:410 }),
            { op:'set_watermark', expected:reopened.watermarkExpected, text:updatedText }
        ]);
        assert.ok(updated.sections.every(s => s.watermarks.length === 1 && s.watermarks[0].text === updatedText));
        const updatedFile = await run.snapshot('updated-watermark', session);
        python('from docx import Document;import sys;doc=Document(sys.argv[1]);assert all(s.header._element.xpath(".//w:txbxContent//w:t/text()") == [sys.argv[2]] for s in doc.sections);assert doc.sections[0].first_page_header._element.xpath(".//w:txbxContent//w:t/text()") == [sys.argv[2]]', updatedFile, updatedText);
        const removed = await edit([{ op:'remove_watermark', expected:updated.watermarkExpected }]);
        assert.ok(removed.sections.every(s => !s.watermarks.length && !s.firstPageWatermarks.length));
        await run.snapshot('removed-watermark', session);
        await reopen();
    }
} finally { await run.close(); }
