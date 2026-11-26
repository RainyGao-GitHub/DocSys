import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import path from 'node:path';
import { live, python } from './word-handoff-live.mjs';

// A finance reviewer retargets the expense trend, removes an obsolete chart,
// and adds a short budget comparison beside the detail. The live adapter runs on 8100.
const [output, localAdapter] = process.argv.slice(2);
assert.ok(output, 'Usage: node scripts/office/test-spreadsheet-charts-live.mjs OUTPUT [LOCAL_ADAPTER]');
await fs.mkdir(output, { recursive:true });
const run = await live(output, 'xlsx', localAdapter && await fs.readFile(localAdapter, 'utf8'));
const fixture = path.join(run.evidence, 'source.xlsx');
const checks = [];
function pass(check) { checks.push(check); console.log('PASS', check); }

const build = String.raw`
import sys
from openpyxl import Workbook
from openpyxl.chart import BarChart, LineChart, Reference
from openpyxl.chart.data_source import AxDataSource, StrRef
from openpyxl.drawing.spreadsheet_drawing import AnchorMarker, TwoCellAnchor
from openpyxl.styles import Font, PatternFill

book = Workbook()
sheet = book.active
sheet.title = '费用汇总'
sheet.merge_cells('A1:C1')
sheet['A1'] = '运营费用月报'
sheet['A1'].font = Font(name='Arial', size=15, bold=True)
for col, width in zip('ABC', (14,16,16)):
    sheet.column_dimensions[col].width = width
sheet.append([])
for row in [
    ('月份','实际费用','核准预算'), ('6月',12500,13000), ('7月',13600,14000), ('8月',14200,14500),
    ('9月',15100,14500), ('10月',13900,14500), ('合计','=SUM(B4:B8)','=SUM(C4:C8)'),
]:
    sheet.append(row)
for cell in sheet[3]:
    cell.font = Font(bold=True,color='FFFFFFFF')
    cell.fill = PatternFill('solid',fgColor='FF214B61')
reviewed = book.create_sheet('复核 明细')
reviewed.append([None]); reviewed.append([None])
for row in [
    ('月份','实际费用','核准预算'), ('6月',12700,13100), ('7月',13700,14000), ('8月',14400,14500),
    ('9月',14700,14500), ('10月',14150,14500),
]:
    reviewed.append(row)
reviewed['D3'] = '月份序号'
reviewed['E3'] = '实付金额'
for row in range(4,9):
    reviewed.cell(row, 4, row - 3)
    reviewed.cell(row, 5, reviewed.cell(row, 2).value)
for ws in (sheet, reviewed):
    for row in ws.iter_rows(min_row=4, min_col=2, max_col=3):
        for cell in row:
            cell.number_format = '#,##0'

def prepare(chart, title, legend, last_row, last_col, top, bottom):
    chart.title = title
    chart.legend.position = legend
    chart.x_axis.axPos = 'b'
    chart.y_axis.axPos = 'l'
    chart.y_axis.crossBetween = 'between'
    chart.y_axis.numFmt = '#,##0'
    chart.add_data(Reference(sheet, min_col=2, max_col=last_col, min_row=3, max_row=last_row), titles_from_data=True)
    text = StrRef(f=f"'{sheet.title}'!$A$4:$A" + str(last_row))
    for series in chart.series:
        series.cat = AxDataSource(strRef=text)
    chart.anchor = TwoCellAnchor(_from=AnchorMarker(col=4,row=top), to=AnchorMarker(col=12,row=bottom))
    sheet.add_chart(chart)

primary = BarChart(type='col', grouping='clustered')
prepare(primary, '费用与预算（元）', 't', 8, 3, 2, 15)
for series, color in zip(primary.series, ('158079', '899B9D')):
    series.graphicalProperties.solidFill = color
historical = LineChart()
prepare(historical, '旧版季度趋势（元）', 'b', 6, 2, 17, 30)
historical.series[0].graphicalProperties.line.solidFill = '9F6045'
historical.series[0].graphicalProperties.line.prstDash = 'dash'
historical.series[0].graphicalProperties.line.width = 25400
book.save(sys.argv[1])
`;

const parse = String.raw`
from copy import copy
import json, posixpath, sys
from openpyxl import load_workbook
from openpyxl.styles import Color
from openpyxl.utils.cell import range_boundaries
from zipfile import ZipFile
from lxml import etree as E

NS = {'c': 'http://schemas.openxmlformats.org/drawingml/2006/chart',
      'a': 'http://schemas.openxmlformats.org/drawingml/2006/main',
      'xdr': 'http://schemas.openxmlformats.org/drawingml/2006/spreadsheetDrawing'}
REL = '{http://schemas.openxmlformats.org/officeDocument/2006/relationships}id'
def xpath(node, query):
    return node.xpath(query, namespaces=NS)
def local(node):
    return E.QName(node).localname
def canonical(formula):
    sheet, address = formula.lstrip('=').rsplit('!', 1)
    if sheet.startswith("'") and sheet.endswith("'"):
        sheet = sheet[1:-1].replace("''", "'")
    return sheet, address.replace('$','')
def xml(zip, file):
    return E.fromstring(zip.read(file))
def style(cell):
    font, fill = copy(cell.font), copy(cell.fill)
    # Excel materializes the default text color on save. Cell-style RGB alpha is unused.
    if font.color is None:
        font.color = Color(theme=1)
    for color in (font.color, fill.fgColor, fill.bgColor):
        if color.type == 'rgb':
            color.rgb = 'FF' + color.rgb[-6:]
    if fill.patternType == 'solid':
        fill.bgColor = Color(rgb='FF000000')
    return [str(prop) for prop in (font, fill, cell.alignment, cell.border, cell.protection, cell.number_format)]
book = load_workbook(sys.argv[1]); cached = load_workbook(sys.argv[1], data_only=True)
result = {'sheets': {}, 'charts': []}
for sheet, saved in zip(book, cached):
    result['sheets'][sheet.title] = dict(values=list(sheet.values), merges=sorted(map(str,sheet.merged_cells.ranges)),
        formats={cell.coordinate:style(cell) for row in sheet for cell in row if cell.value is not None},
        widths={col:(d.width,d.hidden) for d in sheet.column_dimensions.values() for col in range(d.min,d.max+1)})
with ZipFile(sys.argv[1]) as z:
    for drawing_file in sorted(n for n in z.namelist() if n.startswith('xl/drawings/drawing') and n.endswith('.xml')):
        folder, name = posixpath.split(drawing_file)
        relations = {rel.get('Id'):rel.get('Target') for rel in xml(z, posixpath.join(folder,'_rels', name + '.rels'))}
        for anchor in xml(z, drawing_file):
            linked = xpath(anchor, './/c:chart')
            if not linked:
                continue
            rel = relations[linked[0].get(REL)]
            chart = xml(z, rel.lstrip('/') if rel.startswith('/') else posixpath.normpath(posixpath.join(folder,rel)))
            plot = xpath(chart, './c:chart/c:plotArea')[0]
            series = []
            for entry in xpath(plot,'.//c:ser'):
                formulas = {local(n):[canonical(f) for f in xpath(n,'.//c:f/text()')] for n in entry if xpath(n,'.//c:f')}
                values = xpath(entry,'./c:val//c:pt/c:v/text() | ./c:yVal//c:pt/c:v/text()')
                if 'val' in formulas:
                    sheet, address = formulas['val'][0]
                    col, row, last_col, last_row = range_boundaries(address)
                    bound = [cached[sheet].cell(r,c).value for r in range(row,last_row+1) for c in range(col,last_col+1)]
                    if values:
                        assert [float(v) for v in values] == [float(v) for v in bound], (values,bound)
                series.append(dict(formulas=formulas, colors=xpath(entry,'./c:spPr//a:srgbClr/@val'),
                                   dash=xpath(entry,'./c:spPr//a:prstDash/@val'),
                                   lineWidth=xpath(entry,'./c:spPr/a:ln/@w'), marker=xpath(entry,'./c:marker/c:symbol/@val')))
            start = xpath(anchor,'./xdr:from/*/text()')
            end = xpath(anchor,'./xdr:to/*/text()')
            ext = xpath(anchor,'./xdr:ext/@cx | ./xdr:ext/@cy')
            result['charts'].append(dict(title=''.join(xpath(chart,'./c:chart/c:title//a:t/text()')),
                type=[local(n) for n in plot if local(n).endswith('Chart')], legend=xpath(chart,'./c:chart/c:legend/c:legendPos/@val'),
                direction=xpath(plot,'./c:barChart/c:barDir/@val'), grouping=xpath(plot,'./*/c:grouping/@val'),
                formats=xpath(plot,'./c:valAx/c:numFmt/@formatCode'),
                maximums=list(map(float, xpath(plot,'./c:valAx/c:scaling/c:max/@val'))),
                series=series, geometry=dict(kind=local(anchor), start=list(map(int,start)), end=list(map(int,end)), ext=list(map(int,ext))),
                id=xpath(anchor,'.//xdr:cNvPr/@id')[0], name=xpath(anchor,'.//xdr:cNvPr/@name')[0]))
print(json.dumps(result, ensure_ascii=False))
`;

async function snapshot(label, session) {
    const file = await run.snapshot(label, session);
    const state = JSON.parse(python(parse, file));
    await run.save(label + '-observed.json', state);
    if (label !== 'before') {
        const totals = JSON.parse(python("import json,sys;from openpyxl import load_workbook;w=load_workbook(sys.argv[1],data_only=True).worksheets[0];print(json.dumps([w['B9'].value,w['C9'].value]))", file));
        assert.deepEqual(totals, [69300,70500]);
    }
    return state;
}
function chart(state, title) {
    const found = state.structure.charts.find(item => item.title === title);
    assert.ok(found, 'Chart readback missed ' + title);
    return found;
}
function valuesReference(entry) { return entry.formulas.val[0]; }
async function capture(session, label) { await session.page.screenshot({ path:path.join(run.evidence, label + '.png') }); }

const originalTitle = '费用与预算（元）';
const oldTitle = '旧版季度趋势（元）';
const revisedTitle = '复核后费用走势（元）';
const insertedTitle = '核准预算（元）';
const owner = '费用汇总', source = '复核 明细';
const area = 'A1:C9';
try {
    python(build, fixture);
    await run.upload(fixture);
    let author = await run.open();
    const original = await snapshot('before', author);
    const initial = await author.read(owner, area);
    assert.equal(initial.structure.charts.length, 2);
    const primary = chart(initial, originalTitle), obsolete = chart(initial, oldTitle);
    assert.ok(primary.id && primary.chartExpected && primary.id !== obsolete.id);
    assert.equal(primary.chartType, 'column');
    assert.equal(primary.legend, 'top');
    assert.equal(primary.anchor, 'E3');
    assert.ok(primary.width > 100 && primary.height > 50);
    assert.deepEqual(primary.series.map(s => s.valuesFormula.replaceAll('$', '').split('!')[1]), ['B4:B8', 'C4:C8']);
    await capture(author, 'before');
    pass('reads two native charts with identity, series, legend and geometry');

    const sheetId = initial.sheet.id, dataSheetId = initial.sheets.find(s => s.name === source).id;
    const edit = { op:'set_chart', sheetId, chartId:primary.id, chartExpected:primary.chartExpected };
    const invalid = await author.command({ action:'exec', ops:[{ ...edit, chartExpected:'stale', title:'未保存的标题' }] });
    assert.equal(invalid.applied, 0);
    assert.equal(invalid.results[0].code, 'CONFLICT');
    assert.equal(chart(await author.read(owner, area), originalTitle).chartExpected, primary.chartExpected);
    pass('stale chart signature rejects without writing');

    const peer = await run.open(true);
    async function write(ops) {
        const result = await author.command({ action:'exec', ops });
        assert.ok(result.complete, JSON.stringify(result.results));
        return result;
    }
    const retargeted = await write([{ ...edit, dataSheetId, dataRange:'A3:B7', chartType:'line', title:revisedTitle, legend:'right', anchor:'E5', width:160, height:70 },
        { op:'delete_chart', sheetId, chartId:obsolete.id, chartExpected:obsolete.chartExpected }]);
    const updated = chart(retargeted.document, revisedTitle);
    assert.equal(updated.id, primary.id);
    assert.equal(updated.legend, 'right');
    assert.equal(updated.dataRange, 'A3:B7');
    assert.equal(updated.dataSheetId, dataSheetId);
    assert.equal(updated.anchor, 'E5');
    assert.deepEqual(retargeted.results[0].chart, updated);
    const followup = await write([{ ...edit, chartExpected:updated.chartExpected, legend:'bottom' }]);
    const inserted = await write([{ op:'insert_chart', sheetId, expected:followup.document.structure.expected, chartType:'column',
        dataRange:'A3:C8', anchor:'E21', title:insertedTitle, width:140, height:55 }]);
    const insertedChart = chart(inserted.document, insertedTitle);
    assert.deepEqual(inserted.results[0].chart, insertedChart);
    assert.equal(inserted.results[0].chartId, insertedChart.id);
    let peerState;
    for (let attempt = 0; attempt < 40; attempt++) {
        peerState = await peer.read(owner, area);
        if (peerState.structure.charts.some(c => c.title === insertedTitle && c.anchor === 'E21')) break;
        await peer.page.waitForTimeout(100);
    }
    assert.equal(chart(peerState, revisedTitle).legend, 'bottom');
    assert.equal(chart(peerState, insertedTitle).anchor, 'E21');
    assert.equal(peerState.structure.charts.length, 2);
    await peer.page.close();
    pass('applies update, deletion, second update and insertion with receipts and peer readback');

    const changed = await snapshot('changed', author);
    assert.deepEqual(changed.sheets, original.sheets);
    const main = changed.charts.find(c => c.title === revisedTitle), budget = changed.charts.find(c => c.title === insertedTitle);
    assert.equal(changed.charts.length, 2);
    assert.ok(main && budget);
    assert.deepEqual(main.type, ['lineChart']);
    assert.deepEqual(main.legend, ['b']);
    assert.deepEqual(main.geometry.start, [4,0,4,0]);
    assert.deepEqual(main.series.map(valuesReference), [[source,'B4:B7']]);
    assert.deepEqual(main.series[0].formulas.cat, [[source,'A4:A7']]);
    assert.deepEqual(main.series[0].formulas.tx, [[source,'B3']]);
    assert.deepEqual(main.series[0].colors, ['158079']);
    assert.deepEqual(main.formats, ['#,##0']);
    assert.deepEqual(budget.geometry.start, [4,0,20,0]);
    assert.deepEqual(budget.series.map(valuesReference), [[owner,'B4:B8'],[owner,'C4:C8']]);
    await author.page.close(); await run.waitClosed(); author = await run.open();
    assert.deepEqual(await snapshot('reopened', author), changed);
    const reopenedChart = chart(await author.read(owner, area), revisedTitle);
    assert.equal(reopenedChart.anchor, 'E5');
    assert.equal(reopenedChart.width, 160);
    assert.equal(reopenedChart.height, 70);
    await capture(author, 'reopened');
    pass('independent file parse verifies type, binding, title, legend, geometry, styles and original cells after reopen');

    // The converter used to reopen stacked charts as standard and add scatter defaults
    await author.page.close(); await run.waitClosed();
    run.target.name = 'chart-types-' + Date.now() + '.xlsx';
    await run.upload(fixture); author = await run.open();
    const typeFixture = await author.read(owner, area);
    const chartEdit = await author.command({ action:'exec', ops:[
        { op:'set_chart', sheetId:typeFixture.sheet.id, chartId:chart(typeFixture, originalTitle).id,
            chartExpected:chart(typeFixture, originalTitle).chartExpected, chartType:'stackedLine', seriesStyles:[
                { seriesIndex:0, lineColor:'#24637D', lineWidth:3, dash:'dashDot', marker:true },
                { seriesIndex:1, marker:false }
            ], axisStyles:[{ axisIndex:chart(typeFixture, originalTitle).axes.find(axis => axis.type === 'value').axisIndex, max:35000 }] },
        { op:'set_chart', sheetId:typeFixture.sheet.id, chartId:chart(typeFixture, oldTitle).id,
            chartExpected:chart(typeFixture, oldTitle).chartExpected, chartType:'stackedArea' }
    ] });
    assert.ok(chartEdit.complete, JSON.stringify(chartEdit.results));
    const scatterInsert = await author.command({ action:'exec', ops:[{ op:'insert_chart', sheetId:typeFixture.sheet.id,
        expected:chartEdit.document.structure.expected, chartType:'column', dataRange:'A3:B8', anchor:'E34', title:'月份与实付金额' }] });
    assert.ok(scatterInsert.complete, JSON.stringify(scatterInsert.results));
    const scatter = chart(scatterInsert.document, '月份与实付金额');
    const reopenedSourceId = typeFixture.sheets.find(s => s.name === source).id;
    const scatterEdit = await author.command({ action:'exec', ops:[{ op:'set_chart', sheetId:typeFixture.sheet.id, chartId:scatter.id,
        chartExpected:scatter.chartExpected, chartType:'scatter', dataSheetId:reopenedSourceId, dataRange:'D3:E8' }] });
    assert.ok(scatterEdit.complete, JSON.stringify(scatterEdit.results));
    const extended = await snapshot('types-changed', author);
    for (const [title, type] of [[originalTitle, 'lineChart'], [oldTitle, 'areaChart']]) {
        const item = extended.charts.find(c => c.title === title);
        assert.deepEqual(item.type, [type]);
        assert.deepEqual(item.grouping, ['stacked']);
    }
    const styled = extended.charts.find(c => c.title === originalTitle).series;
    assert.ok(styled[0].colors.includes('24637D'));
    assert.deepEqual(styled[0].lineWidth, ['38100']);
    assert.deepEqual(styled[0].dash, ['dashDot']);
    assert.equal(styled[0].marker.length, 1);
    assert.notEqual(styled[0].marker[0], 'none');
    assert.deepEqual(styled[1].marker, ['none']);
    assert.deepEqual(extended.charts.find(c => c.title === originalTitle).maximums, [35000]);
    const scatterFile = extended.charts.find(c => c.title === '月份与实付金额');
    assert.deepEqual(scatterFile.type, ['scatterChart']);
    assert.deepEqual(scatterFile.series[0].formulas.xVal, [[source, 'D4:D8']]);
    assert.deepEqual(scatterFile.series[0].formulas.yVal, [[source, 'E4:E8']]);
    await author.page.close(); await run.waitClosed(); author = await run.open();
    assert.deepEqual(await snapshot('types-reopened', author), extended);
    const reopenedTypes = await author.read(owner, area);
    const lineChart = chart(reopenedTypes, originalTitle);
    assert.equal(lineChart.chartType, 'stackedLine');
    assert.equal(lineChart.axes.find(axis => axis.type === 'value').max, 35000);
    assert.deepEqual(lineChart.series.map(s => s.marker), [true, false]);
    assert.deepEqual([lineChart.series[0].lineColor, lineChart.series[0].lineWidth, lineChart.series[0].dash],
        ['#24637D', 3, 'dashDot']);
    assert.equal(chart(reopenedTypes, oldTitle).chartType, 'stackedArea');
    assert.equal(chart(reopenedTypes, '月份与实付金额').chartType, 'scatter');
    pass('line styling, markers and chart types survive export and reopening');
    await run.save('result.json', { passed:true, checks, adapter:localAdapter || 'deployed' });
} catch (error) {
    await run.save('result.json', { passed:false, checks, adapter:localAdapter || 'deployed', error:error.stack });
    throw error;
} finally { await run.close(); }
