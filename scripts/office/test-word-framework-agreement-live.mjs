import assert from 'node:assert/strict';
import path from 'node:path';
import { live, python } from './word-handoff-live.mjs';

const probe = process.argv[3] === 'tracked';
const variants = process.argv[3] === 'variants';
const partial = process.argv[3];
const run = await live(process.argv[2], 'docx');
const source = path.join(run.evidence, 'source.docx');
const acceptance = new URL('../acceptance/', import.meta.url).pathname;
const old = '青禾科技有限公司', replacement = '青禾数智科技有限公司';
let session;
async function reopen() {
    await session.page.close(); await run.waitClosed(); session = await run.open();
}
async function inspect(label, original) {
    const file = await run.snapshot(label, session);
    const report = JSON.parse(python('import sys,json;sys.path.insert(0,sys.argv[1]);from office_round_checks import verify_framework_agreement;print(json.dumps(verify_framework_agreement(*sys.argv[2:4],sys.argv[4]=="true")))',
        acceptance, source, file, String(original)));
    await run.save(label + '-checks.json', report);
    assert.ok(Object.values(report[0]).every(Boolean), JSON.stringify(report));
}
try {
    python('import sys;sys.path.insert(0,sys.argv[1]);from office_round_fixtures import framework_agreement;framework_agreement(sys.argv[2],sys.argv[3]=="true",sys.argv[4]=="true")', acceptance, source, String(probe), String(variants));
    await run.upload(source); session = await run.open();
    const before = await session.read();
    const find = {text:old, matchCase:true};
    const matches = await session.command({action:'read',find});
    assert.equal(matches.totalMatches, 7);
    assert.equal(matches.matches.filter(m => m.location.region === 'body' && m.location.path.length > 1).length, 2);
    const short = {text:'青禾科技'};
    const shortMatches = await session.command({action:'read',find:short});
    const header = before.sections[1];
    const matching = {op:'replace_matches', find, expected:matches.expected, replacement};
    const trim = {op:'set_header', sectionId:header.id, variant:'default', regionParagraph:0,
        expectedText:header.headerVariants.default.paragraphs[0].text, text:'青禾数智 · 采购框架协议'};
    const deletes = before.comments.map(c => ({op:'delete_comment', commentId:c.id, commentText:c.text, expected:c.expected}));
    if (partial === 'partial-comment' || partial === 'partial-header') {
        async function batch(ops, statuses) {
            const result = await session.command({action:'exec',ops});
            assert.deepEqual(result.results.map(item => item.code || item.status), statuses);
            return result.document;
        }
        if (partial === 'partial-comment') {
            await batch([matching], ['applied']);
            const currentShort = await session.command({action:'read',find:short});
            assert.equal(currentShort.totalMatches,1);
            await batch([{op:'replace_matches',find:short,expected:currentShort.expected,replacement:'青禾数智'},
                {...deletes[0],commentText:'请法务必确认'}], ['applied','CONFLICT']);
        } else {
            await batch([matching,{...trim,expectedText:'青禾科技 · 旧页眉'}], ['applied','CONFLICT']);
            await batch([trim], ['applied']);
        }
        const current = (await session.read()).comments.find(c => c.text === '请法务确认');
        await batch([{op:'delete_comment',commentId:current.id,commentText:current.text,expected:current.expected}], ['applied']);
        await inspect('saved',false); await reopen(); await inspect('reopened',false);
        await session.page.screenshot({path:path.join(run.evidence,'reopened.png')});
    } else if (variants) {
        const term = {text:'SKU',wholeWord:true};
        const choose = await session.command({action:'read',find:term});
        assert.equal(choose.totalMatches, 2);
        assert.equal((await session.command({action:'read',find:{...term, matchCase:true}})).totalMatches, 1);
        const edits = await session.command({action:'exec',ops:[
            {op:'replace_matches',find:term,expected:choose.expected,matchIds:[choose.matches[0].id],replacement:'货号'},
            trim,
            {op:'set_header',sectionId:before.sections[0].id,variant:'title',expectedText:'',text:'合同归档'},
            {op:'set_header',sectionId:header.id,variant:'even',expectedText:'保密',text:'内部保密'},
            {op:'set_footer',sectionId:header.id,variant:'even',expectedText:'',text:'采购部留存'},
            {op:'set_footer',sectionId:header.id,expectedText:'第  页',text:'页次  页'},
        ]});
        assert.ok(edits.complete, JSON.stringify(edits.results));
        assert.equal(edits.results[0].replacedCount, 1);
        async function checkVariants(label, restored) {
            const file = await run.snapshot(label, session);
            python('from docx import Document\nimport sys\nd=Document(sys.argv[1]); restored=sys.argv[2]=="true"\nassert d.sections[0].first_page_header.paragraphs[0].text==("" if restored else "合同归档")\nassert d.sections[1].header.paragraphs[0].text==("青禾科技" if restored else "青禾数智")+" · 采购框架协议"\nassert d.sections[1].even_page_header.paragraphs[0].text==("保密" if restored else "内部保密")\nassert d.sections[1].even_page_footer.paragraphs[0].text==("" if restored else "采购部留存")\np=d.sections[1].footer.paragraphs[0]\nassert [v.strip() for v in p._p.xpath(".//w:instrText/text() | .//w:fldSimple/@w:instr")]==["PAGE"]\nassert p.text.startswith("第 " if restored else "页次 ")\nassert d.paragraphs[-1].text.startswith(("SKU" if restored else "货号")+" / sku / SKUs")', file, String(restored));
        }
        await checkVariants('saved',false); await reopen(); await checkVariants('reopened',false);
        await session.page.setViewportSize({width:1440,height:1600});
        await session.editor.evaluate(() => { window.editor.zoomFitToPage(); window.editor.goToPage(2); });
        await session.editor.waitForFunction(() => window.editor.getCurrentPage() === 2 && !window.editor.Ea.$Wb);
        await session.page.screenshot({path:path.join(run.evidence,'odd-page-reopened.png')});
    } else {
        const stale = await session.command({action:'exec',ops:[{...matching, expected:'stale'}]});
        assert.equal(stale.results[0].code, 'CONFLICT');
        const edit = await session.command({action:'exec',ops:[...(probe ? [{op:'set_track_changes',enabled:true,expected:before.trackChanges.expected}] : []),matching,
            ...(probe ? [] : [trim]), ...deletes]});
        assert.ok(edit.complete, JSON.stringify(edit.results));
        assert.equal(edit.results.find(r => r.op === 'replace_matches').replacedCount, 7);
        assert.equal(shortMatches.totalMatches, 8);
        if (probe) {
            async function tracked(label, original) {
                const file = await run.snapshot(label,session);
                python('import sys,re;from zipfile import ZipFile;from lxml import etree as E\nwith ZipFile(sys.argv[1]) as z:\n ns={"w":"http://schemas.openxmlformats.org/wordprocessingml/2006/main"}\n roots=[E.fromstring(z.read(n)) for n in z.namelist() if re.fullmatch(r"word/(document|header[0-9]+|footnotes)[.]xml",n)]\n for key,text in [("ins",sys.argv[3]),("del",sys.argv[2])]:\n  nodes=[n for root in roots for n in root.xpath(".//w:"+key,namespaces=ns)]\n  assert len(nodes)==(0 if sys.argv[4]=="true" else 7), (key,len(nodes))\n  assert all(text=="".join(n.xpath(".//w:t/text() | .//w:delText/text()",namespaces=ns)) for n in nodes)\n markers=[n for root in roots for n in root.xpath(".//w:commentRangeStart | .//w:commentRangeEnd",namespaces=ns)]\n assert len(markers)==(6 if sys.argv[4]=="true" else 0),len(markers)',file,old,replacement,String(original));
            }
            await tracked('tracked',false); await reopen(); await tracked('tracked-reopened',false);
        } else {
            await inspect('saved',false); await reopen(); await inspect('reopened',false);
            await session.page.screenshot({path:path.join(run.evidence,'reopened.png')});
        }
    }
} finally { await run.close(); }
