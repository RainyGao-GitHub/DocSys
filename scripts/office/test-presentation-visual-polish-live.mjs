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
    'import json,sys; from pathlib import Path; from office_round_checks import verify; print(json.dumps(verify("pptx-teambuilding-visual-polish", Path(sys.argv[1]), Path(sys.argv[2]), False), ensure_ascii=False))',
    source, file));
const base = process.env.DOCSYS_BASE || 'http://127.0.0.1:8100/DocSystem';
const media = async (name, pixels) => {
    const bytes = await fs.readFile(path.join(run.evidence, name));
    return { dataUrl:'data:image/png;base64,' + bytes.toString('base64'), hash:createHash('sha256').update(bytes).digest('hex'), pixels };
};
let editor;
try {
    python('import sys; from pathlib import Path; from office_round_fixtures import teambuilding; teambuilding(Path(sys.argv[1]))', source);
    const coverImage = await media('活动背景.png', [960, 540]), photo = await media('徒步路线.png', [480, 300]);
    async function command(request, session = editor) {
        const images = { [coverImage.dataUrl]:coverImage, [photo.dataUrl]:photo };
        const { images:sources } = await session.command({ action:'image_sources' });
        for (const { source, url } of sources) {
            if (images[source]) continue;
            const response = await session.page.request.get(new URL(url, base + '/').href);
            assert.ok(response.ok());
            const hash = createHash('sha256').update(await response.body()).digest('hex');
            images[source] = [coverImage, photo].find(image => image.hash === hash);
            assert.ok(images[source]);
        }
        return session.command({ ...request, imageKeys:images });
    }
    const read = () => command({ action:'read' });
    async function reopen() {
        await editor.page.close(); await run.waitClosed(); editor = await run.open();
    }
    const shapeOps = (slide, shape, props) => ({ op:'set_shape_style', slide, shapeId:shape.id, expected:shape.expected, ...props });
    const shadow = { color:'#000000', transparency:50, blur:5, distance:4, angle:45 };
    const stops = [{ position:0, color:'#4F81BD' }, { position:100, color:'#1F3864' }];
    await run.upload(source);
    editor = await run.open();
    const [cover, flow, signup] = (await read()).slides;
    assert.deepEqual(signup.shapes[1].pixels, [480, 300]);
    const operations = [
        { op:'set_slide_background', slideId:cover.id, expected:cover.expected, fill:{ kind:'picture' }, dataUrl:coverImage.dataUrl },
        ...flow.shapes.slice(1, 4).map(box => shapeOps(1, box, { fill:{ kind:'linear', angle:90, stops } })),
        ...flow.shapes.slice(4).map(line => shapeOps(1, line, { lineDash:'dash', endArrow:'triangle', endArrowSize:{ width:'med', length:'med' } })),
        shapeOps(2, signup.shapes[1], { shadow }),
        shapeOps(2, signup.shapes[2], { fill:{ kind:'solid', color:'#F2F2F2', transparency:30 } })
    ];
    const result = await command({ action:'exec', ops:operations });
    assert.equal(result.complete, true, JSON.stringify(result.results));
    const saved = check(await run.snapshot('saved', editor)); await run.save('saved-checks.json', saved);
    await reopen();
    const reopened = check(await run.snapshot('reopened', editor)); await run.save('reopened-checks.json', reopened);
    await editor.page.close(); await run.waitClosed();
    run.target.name = 'adjacent-' + path.basename(run.evidence) + '.pptx';
    await run.upload(source); editor = await run.open();
    const current = await read(), [s, f, r] = current.slides, master = current.masters[0];
    const adjacent = await command({ action:'exec', ops:[
        { op:'set_master_background', masterId:master.id, expected:master.expected, fill:{ kind:'radial', stops } },
        { op:'set_slide_background', slideId:s.id, expected:s.expected, fill:{ kind:'linear', angle:30, stops } },
        { op:'insert_master_image', masterId:master.id, expected:master.expected, x:800, y:440, width:96, height:54, dataUrl:coverImage.dataUrl },
        { op:'insert_slide_image', slideId:r.id, expected:r.expected, x:400, y:350, width:96, height:54, dataUrl:coverImage.dataUrl },
        shapeOps(1, f.shapes[1], { fill:{ kind:'picture', mode:'tile' }, dataUrl:coverImage.dataUrl, shadow }),
        shapeOps(1, f.shapes[2], { fill:{ kind:'pattern', pattern:'pct20', foreground:'#345678', background:'#FFFFFF' } }),
        shapeOps(1, f.shapes[3], { fill:'none' }),
        shapeOps(1, f.shapes[4], { lineDash:'dashDot', lineTransparency:25, startArrow:'diamond',
            startArrowSize:{ width:'sm', length:'lg' } }),
        shapeOps(2, r.shapes[1], { shadow })
    ] });
    assert.equal(adjacent.complete, true, JSON.stringify(adjacent.results));
    assert.deepEqual(adjacent.results.slice(2, 4).map(receipt => receipt.pixels), [[960,540],[960,540]]);
    const inspectAdjacent = file => python(
        'import sys; from pptx import Presentation; from pathlib import Path; from pptx.oxml.ns import _nsmap; from lxml import etree\n'
        + 'p=Presentation(sys.argv[1]); x=lambda o,q: etree.XPath(q,namespaces=_nsmap)(o._element)\n'
        + 'master=p.slide_masters[0]; s,f,r=p.slides\n'
        + 'assert x(master,"p:cSld/p:bg/p:bgPr/a:gradFill/a:path/@path")==["circle"]\n'
        + 'assert x(s,"p:cSld/p:bg/p:bgPr/a:gradFill/a:lin/@ang")==["1800000"]\n'
        + 'b=f.shapes[1]; rid=x(b,"p:spPr/a:blipFill/a:blip/@r:embed")[0]; assert f.part.related_part(rid).blob==Path(sys.argv[2]).read_bytes() and x(b,"p:spPr/a:blipFill/a:tile")\n'
        + 'assert x(f.shapes[2],"p:spPr/a:pattFill/@prst")==["pct20"] and x(f.shapes[2],"p:spPr/a:pattFill/a:fgClr/a:srgbClr/@val")==["345678"]\n'
        + 'assert x(f.shapes[3],"p:spPr/a:noFill") and x(b,"p:spPr/a:effectLst/a:outerShdw/@blurRad")==["63500"]\n'
        + 'line=f.shapes[4]; assert x(line,"p:spPr/a:ln/a:prstDash/@val")==["dashDot"] and x(line,"p:spPr/a:ln/a:solidFill/a:srgbClr/a:alpha/@val")==["75000"]\n'
        + 'assert x(line,"p:spPr/a:ln/a:headEnd/@type")==["diamond"] and x(line,"p:spPr/a:ln/a:headEnd/@w")==["sm"] and x(line,"p:spPr/a:ln/a:headEnd/@len")==["lg"]',
        file, path.join(run.evidence, '活动背景.png'));
    inspectAdjacent(await run.snapshot('adjacent', editor));
    await reopen();
    inspectAdjacent(await run.snapshot('adjacent-reopened', editor));
    const latest = await read(), m = latest.masters[0], registration = latest.slides[2], currentBox = latest.slides[1].shapes[1];
    const logo = m.objects.find(shape => shape.type === 'image');
    assert.deepEqual(logo.pixels, [960,540]);
    const followup = await command({ action:'exec', ops:[
        { op:'set_master_background', masterId:m.id, expected:m.expected, fill:{ kind:'picture' }, dataUrl:coverImage.dataUrl },
        { op:'replace_master_image', masterId:m.id, shapeId:logo.id, expected:m.expected, dataUrl:photo.dataUrl },
        { op:'replace_slide_image', slide:2, shapeId:registration.shapes[3].id, expected:registration.shapes[3].expected, dataUrl:photo.dataUrl },
        shapeOps(1, currentBox, { fill:'none', shadow:'none' }),
        shapeOps(2, registration.shapes[1], { shadow:'none' })
    ] });
    assert.equal(followup.complete, true, JSON.stringify(followup.results));
    assert.deepEqual(followup.results.slice(1, 3).map(receipt => receipt.pixels), [[480,300],[480,300]]);
    const inspectFollowup = file => python('import sys; from pptx import Presentation; from pathlib import Path\n'
        + 'p=Presentation(sys.argv[1]); m=p.slide_masters[0]; rid=m._element.xpath("p:cSld/p:bg/p:bgPr/a:blipFill/a:blip/@r:embed")[0]; assert m.part.related_part(rid).blob==Path(sys.argv[2]).read_bytes()\n'
        + 'assert p.slides[2].shapes[3].image.blob==Path(sys.argv[3]).read_bytes()\n'
        + 'assert next(s for s in m.shapes if s.shape_type==13).image.blob==Path(sys.argv[3]).read_bytes()\n'
        + 'assert all(not p.slides[i].shapes[1]._element.xpath("p:spPr/a:effectLst/a:outerShdw") for i in (1,2))',
        file, path.join(run.evidence, '活动背景.png'), path.join(run.evidence, '徒步路线.png'));
    inspectFollowup(await run.snapshot('followup', editor));
    await reopen();
    inspectFollowup(await run.snapshot('followup-reopened', editor));
    const peer = await run.open(true);
    const before = (await command({ action:'read' }, peer)).slides[1].shapes[4];
    const stale = (await read()).slides[1].shapes[4];
    assert.equal((await command({ action:'exec', ops:[shapeOps(1, before, { lineDash:'dot' })] }, peer)).complete, true);
    await run.snapshot('peer-edited', peer);
    const conflict = await command({ action:'exec', ops:[shapeOps(1, stale, { lineDash:'lgDash' })] });
    assert.equal(conflict.results[0].code, 'CONFLICT');
    await peer.page.close();
    await run.save('adjacent-checks.json', { nativeSaveAndReopen:true, conflict:conflict.results[0].code });
    await run.save('result.json', { saved:saved.checks, reopened:reopened.checks });
    assert.ok([saved,reopened].every(result => result.passed), 'Independent file checks failed');
} catch (error) {
    if (editor && !editor.page.isClosed()) await editor.page.screenshot({ path:path.join(run.evidence, 'failed.png') });
    await run.save('failure.json', { error:error.message });
    throw error;
} finally { await run.close(); }
