import assert from 'node:assert/strict';
import path from 'node:path';
import { createHash } from 'node:crypto';
import { live, python } from './word-handoff-live.mjs';

const run = await live(process.argv[2], 'pptx');
const source = path.join(run.evidence, 'source.pptx');
python('from pathlib import Path; import sys; sys.path.insert(0,"scripts/acceptance"); from office_round_fixtures import sales_review; sales_review(Path(sys.argv[1]))', source);
function check(file) {
    python('from pathlib import Path; import sys; sys.path.insert(0,"scripts/acceptance"); from office_round_checks import verify_deck; a,b=map(Path,sys.argv[1:3]); checks,details=verify_deck("pptx-sales-review-chart-links",a,b, False); assert all(checks.values()), (checks,details)', source, file);
}
async function command(session, request = { action:'read' }) {
    const imageKeys = {};
    const { images } = await session.command({ action:'image_sources' });
    for (const { source, url } of images) {
        const response = await session.page.request.get(new URL(url, (process.env.DOCSYS_BASE || 'http://127.0.0.1:8100/DocSystem') + '/').href);
        assert.ok(response.ok());
        const bytes = await response.body();
        imageKeys[source] = { dataUrl:'data:image/png;base64,' + bytes.toString('base64'), hash:createHash('sha256').update(bytes).digest('hex'), pixels:[200,80] };
    }
    return session.command({ ...request, imageKeys });
}
try {
    await run.upload(source);
    let author = await run.open();
    const peer = await run.open(true);
    const { slides } = await command(author);
    const chart = slides[1].shapes.find(shape => shape.chart);
    const target = (slide, shape) => ({ slide, shapeId:shape.id, expected:shape.expected });
    const textLink = (slide, shape, text, link) => ({ op:'set_slide_hyperlink', ...target(slide, shape), textRange:{ exactText:text }, ...link });
    const ops = [{ op:'set_slide_chart', ...target(1, chart), chartType:'line', categories:[...chart.chart.categories,'西北'],
        series:[{ name:'10月', values:[...chart.chart.series[0].values,41] }, { name:'11月', values:[128,96,87,64,45] }], dataLabels:true },
        textLink(2, slides[2].shapes[2], '详细数据见附录', { targetSlideId:slides[3].id }),
        textLink(0, slides[0].shapes[2], '公司官网', { url:'https://www.example.com' })];
    const edit = await command(author, { action:'exec', ops });
    assert.ok(edit.complete, JSON.stringify(edit.results));
    const saved = await run.snapshot('changed', author);
    check(saved);
    let observed;
    for (let attempt = 0; attempt < 20; attempt++) {
        observed = await command(peer);
        if (observed.slides[2].shapes[2].paragraphs[0].hyperlinks.length && observed.slides[1].shapes[1].chart.chartType === 'line') break;
        await peer.page.waitForTimeout(150);
    }
    assert.equal(observed.slides[1].shapes[1].chart.chartType, 'line');
    assert.equal(observed.slides[2].shapes[2].paragraphs[0].hyperlinks[0].targetSlide, 3);
    const stale = await command(author, { action:'exec', ops:[{ ...ops[0], title:'过期写入' }] });
    assert.equal(stale.results[0].code, 'CONFLICT');
    await peer.page.close(); await author.page.close(); await run.waitClosed(); author = await run.open();
    check(await run.snapshot('reopened', author));
    const reopened = (await command(author)).slides;
    const table = reopened[3].shapes[2], logo = reopened[2].shapes[3], editedChart = reopened[1].shapes[1];
    const test = await command(author, { action:'exec', ops:[
        { op:'set_slide_chart', ...target(1, editedChart), chartType:'pie', categories:chart.chart.categories,
            series:[{name:'11月',values:[128,96,87,64]}], title:'最终销售额', legend:'right', dataLabels:false, seriesColors:[{seriesIndex:0,color:'#196B72'}] },
        { op:'set_slide_hyperlink', ...target(2, logo), objectClick:true, targetSlideId:reopened[3].id },
        textLink(3, table, '计入当月', { tableRange:'B2', expected:table.table.expected, url:'https://www.example.com/rules' }),
        textLink(0, reopened[0].shapes[2], '公司官网', { text:'青禾官网', url:'https://www.example.com/about' }),
        textLink(2, reopened[2].shapes[2], '详细数据见附录', { remove:true })] });
    assert.ok(test.complete, JSON.stringify(test.results));
    const variant = await run.snapshot('variant', author);
    await author.page.close(); await run.waitClosed(); author = await run.open();
    const variantReopened = await run.snapshot('variant-reopened', author);
    for (const file of [variant, variantReopened]) python(
        'from pptx import Presentation; from pptx.enum.chart import XL_CHART_TYPE, XL_LEGEND_POSITION; import sys\n' +
        'd=Presentation(sys.argv[1]); c=d.slides[1].shapes[1].chart\n' +
        'assert c.chart_type==XL_CHART_TYPE.PIE and c.legend.position==XL_LEGEND_POSITION.RIGHT and not c.plots[0].has_data_labels\n' +
        'assert c.chart_title.text_frame.text=="最终销售额" and c.series[0].name=="11月" and list(c.series[0].values)==[128,96,87,64]\n' +
        'assert str(c.series[0].format.fill.fore_color.rgb)=="196B72"\n' +
        'detail=d.slides[2]; assert detail.shapes[3].click_action.target_slide==d.slides[3]\n' +
        'assert detail.shapes[2].text=="详细数据见附录" and not detail.shapes[2]._element.xpath(".//a:hlinkClick")\n' +
        'run=d.slides[3].shapes[2].table.cell(1,1).text_frame.paragraphs[0].runs[0]; assert run.text=="计入当月" and run.hyperlink.address=="https://www.example.com/rules"\n' +
        'run=d.slides[0].shapes[2].text_frame.paragraphs[0].runs[0]; assert run.text=="青禾官网" and run.hyperlink.address=="https://www.example.com/about"', file);
    await run.save('result.json', { passed:true });
} catch (error) {
    await run.save('result.json', { passed:false, error:error.message });
    throw error;
} finally { await run.close(); }
