import assert from 'node:assert/strict';
import path from 'node:path';
import fs from 'node:fs/promises';
import { live, python } from './word-handoff-live.mjs';

const run = await live(process.argv[2], 'docx', process.argv[3] === 'local' ? await fs.readFile(new URL('../../WebRoot/web/static/sdkjs-plugins/docsys-ai/plugin.js', import.meta.url), 'utf8') : undefined);
const fixture = path.join(run.evidence, 'source.docx');
let session;
async function edit(ops) {
    const result = await session.command({ action:'exec', ops });
    assert.ok(result.complete, JSON.stringify(result.results));
    return result.document;
}
async function reopen() {
    await session.page.close(); await run.waitClosed(); session = await run.open();
    return session.read();
}
async function inspect(label, phase) {
    const file = await run.snapshot(label, session);
    python(
        'import sys;from zipfile import ZipFile;from lxml import etree as E\n'
        + 'def inspect(f):\n with ZipFile(f) as z:\n  return E.fromstring(z.read("word/document.xml")),[z.read(n) for n in z.namelist() if n.startswith("word/media/")]\n'
        + 'root,media=inspect(sys.argv[1]);original,source=inspect(sys.argv[2]);ns=dict(root.nsmap,pic="http://schemas.openxmlformats.org/drawingml/2006/picture")\n'
        + 'assert media==source\n'
        + 'assert root.xpath("w:body/w:p/w:r/w:t/text()",namespaces=ns)==original.xpath("w:body/w:p/w:r/w:t/text()",namespaces=original.nsmap)\n'
        + 'boxes=root.xpath(".//wps:wsp",namespaces=ns);phase=sys.argv[3]\n'
        + 'if phase=="original":\n assert not boxes and len(root.xpath(".//wp:inline",namespaces=ns))==1\n'
        + 'else:\n assert len(boxes)==2\n assert boxes[0].xpath(".//w:t/text()",namespaces=ns)==["请在月底前复核"]\n assert boxes[1].xpath(".//w:t/text()",namespaces=ns)==["已核对"]\n assert boxes[1].xpath(".//a:prstGeom/@prst",namespaces=ns)==["ellipse"]\n assert all([v.upper() for v in box.xpath(".//w:r[w:t]/w:rPr/w:color/@w:val",namespaces=ns)]==["1F2937"] for box in boxes)\n'
        + ' crop=root.xpath(".//a:srcRect",namespaces=ns)[0];assert int(crop.get("l"))==10000 and int(crop.get("b"))==5000,dict(crop.attrib)\n'
        + ' wraps=root.xpath(".//wp:anchor[a:graphic/a:graphicData/pic:pic]",namespaces=ns);assert len(wraps)==1\n'
        + ' assert wraps[0].find("wp:wrapTopAndBottom",ns) is not None\n'
        + ' if phase=="moved":\n  anchor=next(n for n in boxes[0].iterancestors() if E.QName(n).localname=="anchor")\n  assert anchor.findtext("wp:positionH/wp:posOffset",namespaces=ns)=="900000"\n  assert anchor.find("wp:extent",ns).get("cx")=="1980000"',
        file, fixture, phase);
    await session.page.screenshot({ path:path.join(run.evidence, label + '.png') });
}
try {
    python('from docx import Document\nfrom docx.shared import Cm\nfrom PIL import Image\nfrom io import BytesIO\nimport sys\nd=Document();d.add_heading("会务服务月报",0);d.add_paragraph("每月复核现场记录及签到人数。");d.add_paragraph("本月累计保障 25 场会议，核对工作已安排。");im=BytesIO();Image.new("RGB",(220,110),"#217786").save(im,"PNG");d.add_paragraph().add_run().add_picture(im,width=Cm(5));d.save(sys.argv[1])',fixture);
    await run.upload(fixture); session = await run.open();
    const before = await session.read();
    const pic = (state, opts) => ({ op:'set_image_layout', imageId:state.images[0].imageId, expected:state.images[0].expected, ...opts });
    const shape = (p,type,text) => ({ op:'insert_word_shape', paragraph:p.index, expectedText:p.text, wordShape:type, text, x:70,y:4,width:45,height:12 });
    await edit([shape(before.elements[1],'textBox','请在月底前复核'), shape(before.elements[2],'ellipse','已核对'),
        pic(before,{ wrap:'topBottom', positionH:{relativeTo:'page',offset:80}, positionV:{relativeTo:'paragraph',offset:5}, crop:{left:10,bottom:5} })]);
    await inspect('inserted', 'inserted');
    const reopened = await reopen();
    assert.deepEqual(reopened.shapes.map(s => s.text), ['请在月底前复核','已核对']);
    await edit([
        {op:'set_word_shape',shapeId:reopened.shapes[0].id,expected:reopened.shapes[0].expected,positionH:{relativeTo:'page',offset:25},width:55},
        {op:'set_word_shape',shapeId:reopened.shapes[1].id,expected:reopened.shapes[1].expected,height:16}
    ]);
    await inspect('moved', 'moved');
    const state = await reopen(); await inspect('moved-reopened','moved');
    const stale = await session.command({action:'exec',ops:[{op:'set_word_shape',shapeId:state.shapes[0].id,expected:reopened.shapes[0].expected,width:10}]});
    assert.equal(stale.results[0].code,'CONFLICT');
    await edit([...state.shapes.map(s => ({op:'delete_word_shape',shapeId:s.id,expected:s.expected})), pic(state,{wrap:'inline',crop:{left:0,bottom:0}})]);
    await inspect('deleted','original'); await reopen(); await inspect('deleted-reopened','original');
} finally { await run.close(); }
