import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import path from 'node:path';
import { createHash } from 'node:crypto';
import { fileURLToPath } from 'node:url';
import { live, python } from './word-handoff-live.mjs';

const output = process.argv[2];
await fs.mkdir(output, { recursive:true });
const run = await live(output, 'pptx');
const source = path.join(run.evidence, 'source.pptx');
process.env.PYTHONPATH = fileURLToPath(new URL('../acceptance', import.meta.url));
const check = (file) => JSON.parse(python(
    'import json,sys; from pathlib import Path; from office_round_checks import verify; print(json.dumps(verify("pptx-qbr-rebrand-master", Path(sys.argv[1]), Path(sys.argv[2]), False), ensure_ascii=False))',
    source, file));
let editor;
try {
    python('import sys; from pathlib import Path; from office_round_fixtures import qbr_rebrand; qbr_rebrand(Path(sys.argv[1]))', source);
    const dataUrl = 'data:image/png;base64,' + (await fs.readFile(path.join(run.evidence, '青禾新标志.png'))).toString('base64');
    await run.upload(source); editor = await run.open();
    await editor.editor.waitForFunction(() => window.editor.Ea.Ua.Le.length === 4);
    const initial = await editor.read(), master = initial.masters[0];
    function checkTitleFonts(document, eastAsia, complexScript) {
        const run = document.slides[3].shapes[0].paragraphs[0].runs[0].format;
        assert.deepEqual([run.font, run.fontEastAsia, run.fontComplexScript], ['Arial', eastAsia, complexScript]);
        assert.deepEqual(run.fontSource, { fontEastAsia:'+mj-ea', fontComplexScript:'+mj-cs' });
    }
    checkTitleFonts(initial, 'Calibri', 'Calibri');
    const old = master.objects.find(shape => shape.text === '草稿');
    assert.equal((await editor.command({ action:'read', slide:2 })).masters[0].expected, master.expected);
    const at = { masterId:master.id, expected:master.expected };
    const result = await editor.command({ action:'exec', ops:[
        { op:'set_theme_fonts', expected:initial.themeFonts.expected, majorLatin:'Arial', majorEastAsia:'思源黑体', minorLatin:'Arial', minorEastAsia:'思源宋体' },
        { op:'set_shape_text_format', slide:3, shapeId:initial.slides[3].shapes[0].id,
            expected:initial.slides[3].shapes[0].expected, fontEastAsia:'思源黑体' },
        { op:'set_master_text_style', ...at, style:'title', color:'#1F3864', bold:true },
        { op:'insert_master_image', ...at, x:initial.width - 90, y:initial.height - 40, width:70.866, height:23.622, dataUrl },
        { op:'delete_master_object', ...at, shapeId:old.id },
    ] });
    await run.save('inherited.json', result.document.slides.map(s => s.shapes[0].paragraphs[0].runs[0].format));
    assert.equal(result.complete, true, JSON.stringify(result.results));
    for (const receipt of result.results.slice(0, 2)) {
        assert.match(receipt.fontNotice, /按名称保存.*装有该字体的设备/);
    }
    checkTitleFonts(result.document, '思源黑体', 'Arial');
    const counts = result.results[0].inheritedFontRuns;
    assert.deepEqual(Object.keys(counts).sort(), ['majorEastAsia','majorLatin','minorEastAsia','minorLatin']);
    assert.ok(counts.majorEastAsia >= 4);
    assert.equal(counts.majorEastAsia - counts.majorLatin, 1, 'The fourth slide inherits only the East Asian title slot');
    await editor.page.screenshot({ path:path.join(run.evidence, 'edited.png') });
    const saved = check(await run.snapshot('saved', editor)); await run.save('saved-checks.json', saved);
    await editor.page.close(); await run.waitClosed(); editor = await run.open();
    await editor.editor.waitForFunction(() => window.editor.Ea.Ua.Le.length === 4);
    const reopened = check(await run.snapshot('reopened', editor)); await run.save('reopened-checks.json', reopened);
    const { images } = await editor.command({ action:'image_sources' });
    const imageKeys = Object.fromEntries(images.map(({ source }) => [source, { dataUrl, hash:createHash('sha256').update(Buffer.from(dataUrl.split(',')[1], 'base64')).digest('hex') }]));
    const reopenedDocument = await editor.command({ action:'read', imageKeys });
    checkTitleFonts(reopenedDocument, '思源黑体', 'Arial');
    const rebrandMaster = reopenedDocument.masters[0];
    const removed = await editor.command({ action:'exec', imageKeys, ops:[{ op:'delete_master_object',
        masterId:rebrandMaster.id, expected:rebrandMaster.expected, shapeId:rebrandMaster.objects.find(s => s.type === 'image').id }] });
    assert.equal(removed.complete, true, JSON.stringify(removed.results));
    await run.snapshot('logo-removed', editor);
    await editor.page.close(); await run.waitClosed(); editor = await run.open();
    assert.ok(!(await editor.read()).masters[0].objects.some(shape => shape.type === 'image'));
    assert.ok([saved,reopened].every(result => result.passed));

    const baseline = (await editor.read()).masters[0];
    const target = { masterId:baseline.id, expected:baseline.expected };
    const extra = await editor.command({ action:'exec', ops:[
        { op:'set_master_text_style', ...target, style:'body', size:28, color:'#163F3A', bold:true },
        { op:'set_master_background', ...target, fill:'#EFF8F4' },
        { op:'insert_master_text_box', ...target, x:50, y:480, width:180, height:30, text:'Internal quarterly review' },
    ] });
    assert.equal(extra.complete, true, JSON.stringify(extra.results));
    const stale = await editor.command({ action:'exec', ops:[{ op:'move_master_object', ...target, shapeId:extra.results[2].shapeId, x:75, y:480 }] });
    assert.equal(stale.results[0].code, 'CONFLICT');
    const moved = await editor.command({ action:'exec', ops:[{ op:'move_master_object', ...target,
        expected:extra.document.masters[0].expected, shapeId:extra.results[2].shapeId, x:75, y:480 }] });
    assert.equal(moved.complete, true, JSON.stringify(moved.results));
    const adjacent = await run.snapshot('adjacent', editor);
    python(
        'from pptx import Presentation; import sys; master=Presentation(sys.argv[1]).slide_masters[0]; '
        + 'assert master._element.xpath("p:cSld/p:bg/p:bgPr/a:solidFill/a:srgbClr/@val")==["EFF8F4"]; '
        + 'assert master._element.xpath("p:txStyles/p:bodyStyle/a:lvl1pPr/a:defRPr/@sz")==["2800"]; '
        + 'assert master._element.xpath("p:txStyles/p:bodyStyle/a:lvl1pPr/a:defRPr/@b")==["1"]; '
        + 'shape=next(s for s in master.shapes if s.has_text_frame and s.text=="Internal quarterly review"); '
        + 'assert shape._element.nvSpPr.cNvSpPr.get("txBox")=="1" and abs(shape.left.pt-75)<.001', adjacent);
    const batchStart = await editor.read();
    const formatTitle = (slide, properties) => ({ op:'set_shape_text_format', slide, shapeId:batchStart.slides[slide].shapes[0].id,
        expected:batchStart.slides[slide].shapes[0].expected, ...properties });
    const mixed = await editor.command({ action:'exec', ops:[
        { op:'set_master_text_style', masterId:batchStart.masters[0].id, expected:batchStart.masters[0].expected,
            style:'title', color:'#1F3864', bold:true },
        formatTitle(0, { italic:true }),
        formatTitle(1, { size:36 }),
    ] });
    assert.equal(mixed.complete, true, JSON.stringify(mixed.results));
    const checkMixed = file => python(
        'from pptx import Presentation; import sys; deck=Presentation(sys.argv[1]); '
        + 'assert deck.slide_masters[0]._element.xpath("p:txStyles/p:titleStyle/a:lvl1pPr/a:defRPr/a:solidFill/a:srgbClr/@val")==["1F3864"]; '
        + 'assert deck.slides[0].shapes.title.text_frame.paragraphs[0].runs[0].font.italic is True; '
        + 'assert deck.slides[1].shapes.title.text_frame.paragraphs[0].runs[0].font.size.pt==36', file);
    checkMixed(await run.snapshot('mixed-saved', editor));
    await editor.page.close(); await run.waitClosed(); editor = await run.open();
    checkMixed(await run.snapshot('mixed-reopened', editor));
    const beforePeer = await editor.read();
    const peer = await run.open(true);
    const peerTitle = (await peer.read()).slides[0].shapes[0];
    const peerEdit = await peer.command({ action:'exec', ops:[{ op:'set_shape_text_format', slide:0, shapeId:peerTitle.id,
        expected:peerTitle.expected, size:32 }] });
    assert.equal(peerEdit.complete, true, JSON.stringify(peerEdit.results));
    await run.snapshot('peer-edited', peer);
    await peer.page.close();
    const staleBatch = await editor.command({ action:'exec', ops:[
        { op:'set_master_text_style', masterId:beforePeer.masters[0].id, expected:beforePeer.masters[0].expected,
            style:'title', color:'#1F3864' },
        { op:'set_shape_text_format', slide:0, shapeId:beforePeer.slides[0].shapes[0].id,
            expected:beforePeer.slides[0].shapes[0].expected, size:36 },
    ] });
    assert.deepEqual(staleBatch.results.map(item => [item.status, item.code]), [['applied', undefined], ['failed', 'CONFLICT']]);
    python('from pptx import Presentation; import sys; assert Presentation(sys.argv[1]).slides[0].shapes.title.text_frame.paragraphs[0].runs[0].font.size.pt==32',
        await run.snapshot('peer-edit-preserved', editor));
    await run.save('result.json', { passed:true });
} catch (error) {
    if (editor && !editor.page.isClosed()) await editor.page.screenshot({ path:path.join(run.evidence, 'failed.png') });
    await run.save('failure.json', { error:error.message });
    throw error;
} finally { await run.close(); }
