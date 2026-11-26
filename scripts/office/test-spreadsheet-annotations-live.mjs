import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import path from 'node:path';
import { live, python } from './word-handoff-live.mjs';

const output = process.argv[2];
assert.ok(output, 'Usage: node scripts/office/test-spreadsheet-annotations-live.mjs OUTPUT');
const adapterPath = process.env.DOCSYS_ANNOTATIONS_ADAPTER;
const adapter = adapterPath && await fs.readFile(adapterPath, 'utf8');
await fs.mkdir(output, { recursive:true });
const detail = '报销明细', policy = '报销 政策';
const originalReceipt = 'https://example.com/receipts/EXP-028';
const external = { url:'https://example.com/receipts/EXP-026', location:null,
    displayText:'查看出租车电子凭证', tooltip:'待复核的行程和发票' };
const internal = { url:null, location:"'报销 政策'!A2:B2", displayText:'查看餐费规定', tooltip:'报销政策中的餐费一栏' };
const existing = { url:originalReceipt, location:null, tooltip:'十一月快递付款凭证', displayText:'原快递凭证' };

function build(file, legacy = false) {
    python(String.raw`
from openpyxl import Workbook
from openpyxl.comments import Comment
from openpyxl.styles import Font, PatternFill
from openpyxl.worksheet.hyperlink import Hyperlink
import sys

file, detail, policy, old_url, legacy = sys.argv[1:]
book = Workbook(); page = book.active; page.title = detail
for row in [
    ['报销单号', '项目', '金额（元）', '状态', '凭证'],
    ['EXP-026', '客户拜访车费', 86.5, '待复核', '原始行程'],
    ['EXP-027', '项目组午餐', 365, '待复核', '原始制度'],
    ['EXP-028', '快递费', 18, '已入账', '原快递凭证'],
    [None, '合计', '=SUM(C2:C4)'],
]: page.append(row)
for cell in page['C'][1:5]: cell.number_format = '#,##0.00'
page['E2'].font = Font(name='Arial', size=12, bold=True, italic=True, color='305080')
page['E4'].hyperlink = Hyperlink(ref='E4', target=old_url, tooltip='十一月快递付款凭证')
page['E4'].font = Font(bold=True, color='305080')
rules = book.create_sheet(policy)
rules.append(['报销类别', '提交要求']); rules.append(['餐费', '上传参加人员清单及凭证'])
for sheet, widths in [(page, [17, 22, 16, 15, 26]), (rules, [19, 31])]:
    for i, width in enumerate(widths): sheet.column_dimensions[chr(65+i)].width = width
    for cell in sheet[1]:
        cell.font = Font(bold=True, color='FFFFFF')
        cell.fill = PatternFill('solid', fgColor='244269')
if legacy == 'true':
    page['D2'].comment = Comment('请补交出租车发票', '财务主管')
    page['D3'].comment = Comment('请补交餐费清单', '财务主管')
book.save(file)
`, file, detail, policy, originalReceipt, String(legacy));
}

function inspect(file) {
    // Read the saved values and styles with openpyxl, and the native link elements and relationships with lxml.
    return JSON.parse(python(String.raw`
from zipfile import ZipFile
from lxml import etree
from openpyxl import load_workbook
from openpyxl.utils.cell import range_boundaries
import json, sys

ns = dict(s='http://schemas.openxmlformats.org/spreadsheetml/2006/main',
          r='http://schemas.openxmlformats.org/officeDocument/2006/relationships')
book = load_workbook(sys.argv[1]); pages = {}
def rgb(color):
    return [color.type, color.value, color.tint] if color is not None else None
with ZipFile(sys.argv[1]) as archive:
    names = archive.namelist()
    for sheet in book:
        cells, links, notes = {}, {}, {}
        i = book.sheetnames.index(sheet.title) + 1
        part = f'xl/worksheets/sheet{i}.xml'
        rel_part = f'xl/worksheets/_rels/sheet{i}.xml.rels'
        rels = {node.get('Id'): node.get('Target') for node in etree.fromstring(archive.read(rel_part))} if rel_part in names else {}
        xml = etree.fromstring(archive.read(part))
        for link in xml.xpath('./s:hyperlinks/s:hyperlink', namespaces=ns):
            ref = link.get('ref')
            assert ref not in links
            first_col, first_row, last_col, last_row = range_boundaries(ref)
            assert (first_col, first_row) == (last_col, last_row)
            rel = link.get(f'{{{ns["r"]}}}id')
            links[ref] = dict(url=rels[rel] if rel else None, location=link.get('location'),
                              displayText=sheet[ref].value, tooltip=link.get('tooltip') or None)
        for row in sheet.iter_rows():
            for cell in row:
                if cell.value is None and not cell.has_style and not cell.comment: continue
                f = cell.font
                cells[cell.coordinate] = dict(value=cell.value, type=cell.data_type,
                    numberFormat=cell.number_format, font=[f.name, f.sz, f.b, f.i, f.u, rgb(f.color)],
                    fill=rgb(cell.fill.fgColor) if cell.fill.patternType else None)
                if cell.comment: notes[cell.coordinate] = dict(text=cell.comment.text, author=cell.comment.author)
        pages[sheet.title] = dict(cells=cells, links=links, notes=notes, widths={k:d.width for k,d in sheet.column_dimensions.items()})
print(json.dumps(pages, ensure_ascii=False))
`, file));
}

const run = await live(output, 'xlsx', adapter);
const source = path.join(run.evidence, 'source.xlsx');
const passed = [];
function check(name) { passed.push(name); console.log('PASS', name); }
const cell = (read, address) => read.cells.find(item => item.address === address);
let editor, peer;
async function edit(session, state, address, fields) {
    const result = await session.command({ action:'exec', ops:[{ op:'set_cell_hyperlink', sheetId:state.sheet.id,
        cell:address, expected:cell(state, address).expected, ...fields }] });
    assert.equal(result.complete, true, JSON.stringify(result.results));
    return result;
}
async function readUntil(session, address, predicate) {
    for (let attempt = 0; attempt < 24; attempt++) {
        const state = await session.read(detail, address);
        if (predicate(cell(state, address))) return state;
        await session.page.waitForTimeout(150);
    }
    assert.fail('Peer edit did not reach ' + address);
}
async function snapshot(label) {
    const facts = inspect(await run.snapshot(label, editor));
    await run.save(label + '-facts.json', facts);
    return facts;
}
try {
    build(source);
    const original = inspect(source);
    await run.save('source-facts.json', original);
    await run.upload(source);
    editor = await run.open();
    const before = await editor.read(detail, 'A1:E5');
    assert.deepEqual(before.comments, []);
    assert.equal(cell(before, 'E2').hyperlink, null);
    assert.deepEqual(cell(before, 'E4').hyperlink, existing);
    assert.equal((await editor.read(detail, 'E3')).cells[0].hyperlink, null);
    const bad = await editor.command({ action:'exec', ops:[{ op:'set_cell_hyperlink', sheetId:before.sheet.id, cell:'E2',
        expected:cell(before, 'E2').expected, url:'javascript:void(0)' }] });
    assert.equal(bad.applied, 0);
    assert.equal(bad.results[0].code, 'INVALID_HYPERLINK_URL');
    check('existing link is readable and an invalid scheme is rejected');

    peer = await run.open(true);
    const updates = [
        { cell:'E2', url:external.url, displayText:external.displayText, tooltip:external.tooltip },
        { cell:'E3', location:internal.location, displayText:internal.displayText, tooltip:internal.tooltip },
        { cell:'E4', remove:true },
        { cell:'C5', url:external.url, tooltip:'复核本月费用合计' },
    ];
    const added = await editor.command({ action:'exec', ops:updates.map(update => ({ op:'set_cell_hyperlink', sheetId:before.sheet.id,
        expected:cell(before, update.cell).expected, ...update })) });
    assert.equal(added.complete, true, JSON.stringify(added.results));
    assert.equal(added.document.cells[0].formula, '=SUM(C2:C4)');
    assert.deepEqual(added.results.map(result => result.hyperlink?.tooltip ?? null),
        [external.tooltip, internal.tooltip, null, '复核本月费用合计']);
    assert.equal(added.results[2].displayText, existing.displayText);
    const observed = await editor.read(detail, 'E2:E4');
    assert.deepEqual(observed.cells.map(item => item.hyperlink), [external, internal, null]);
    assert.equal(cell(observed, 'E4').value, existing.displayText);
    await run.snapshot('first-save', editor);
    await readUntil(peer, 'E3', seen => seen.hyperlink?.location === internal.location);
    await readUntil(peer, 'E4', seen => seen.hyperlink === null);
    check('external and internal links carry display text and tip, removal preserves text, and peers receive changes');

    const revised = { ...external, tooltip:'附件已收到，等主管确认' };
    const retargeted = await edit(editor, observed, 'E2', { url:revised.url, tooltip:revised.tooltip });
    assert.deepEqual(retargeted.document.cells[0].hyperlink, revised);
    const stale = await editor.command({ action:'exec', ops:[{ op:'set_cell_hyperlink', sheetId:before.sheet.id,
        cell:'E2', expected:cell(observed, 'E2').expected, remove:true }] });
    assert.equal(stale.applied, 0);
    assert.equal(stale.results[0].code, 'CONFLICT');
    const text = await editor.command({ action:'exec', ops:[{ op:'set_cell_value', sheet:detail, cell:'E3',
        expected:cell(observed, 'E3').expected, value:'复核餐费规定' }] });
    assert.equal(text.complete, true, JSON.stringify(text.results));
    check('a tooltip-only edit invalidates an old expected and an ordinary edit retains the link');

    const edited = await snapshot('edited');
    assert.deepEqual(edited[detail].links, { E2:revised, E3:{ ...internal, displayText:'复核餐费规定' },
        C5:{ url:external.url, location:null, displayText:'=SUM(C2:C4)', tooltip:'复核本月费用合计' } });
    assert.deepEqual(edited[policy], original[policy]);
    assert.deepEqual(edited[detail].widths, original[detail].widths);
    assert.deepEqual(edited[detail].notes, original[detail].notes);
    assert.deepEqual(Object.keys(edited[detail].cells), Object.keys(original[detail].cells));
    for (const [address, sourceCell] of Object.entries(original[detail].cells)) {
        const got = edited[detail].cells[address];
        if (['C5','E2','E3'].includes(address)) {
            assert.deepEqual(got, { ...sourceCell, value:edited[detail].links[address].displayText }, address);
        } else assert.deepEqual(got, sourceCell, address);
    }
    await editor.page.screenshot({ path:path.join(run.evidence, 'edited.png') });
    await peer.page.close(); await editor.page.close(); await run.waitClosed();
    editor = await run.open();
    const reopened = await editor.read(detail, 'C2:E5');
    assert.deepEqual(cell(reopened, 'E2').hyperlink, revised);
    assert.deepEqual(cell(reopened, 'E3').hyperlink, { ...internal, displayText:'复核餐费规定' });
    assert.equal(cell(reopened, 'C5').formula, '=SUM(C2:C4)');
    assert.deepEqual(await snapshot('reopened'), edited);
    check('saved workbook and reopened editor retain both links, removal, formula and unrelated contents');

} catch (error) {
    if (editor && !editor.page.isClosed()) await editor.page.screenshot({ path:path.join(run.evidence, 'failed.png') }).catch(() => {});
    await run.save('result.json', { passed:false, adapter:adapterPath ?? 'deployed', checks:passed, error:error.message });
    throw error;
} finally { await run.close(); }

const readOnly = await live(output, 'xlsx', adapter);
let noteEditor;
try {
    const noteFile = path.join(readOnly.evidence, 'source.xlsx');
    build(noteFile, true);
    const expectedNotes = inspect(noteFile)[detail].notes;
    await readOnly.save('source-notes.json', expectedNotes);
    await readOnly.upload(noteFile);
    noteEditor = await readOnly.open();
    const observed = await noteEditor.read(detail, 'D2');
    assert.deepEqual(observed.comments.map(({ cell, text, author }) => ({ cell, text, author })), [
        { cell:'D2', ...expectedNotes.D2 },
    ]);
    assert.ok(observed.comments[0].id);
    assert.deepEqual((await noteEditor.read(detail, 'C2:C3')).comments, []);
    check('existing non-threaded notes are visible only inside the requested range');
    await readOnly.save('result.json', { passed:true, scope:'legacy note read only' });
    await run.save('result.json', { passed:true, adapter:adapterPath ?? 'deployed', checks:passed, noteReadEvidence:readOnly.evidence });
} catch (error) {
    if (noteEditor && !noteEditor.page.isClosed()) await noteEditor.page.screenshot({ path:path.join(readOnly.evidence, 'failed.png') }).catch(() => {});
    await readOnly.save('result.json', { passed:false, error:error.message });
    await run.save('result.json', { passed:false, adapter:adapterPath ?? 'deployed', checks:passed, error:error.message });
    throw error;
} finally { await readOnly.close(); }
