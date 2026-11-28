import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import path from 'node:path';
import { live, python } from './word-handoff-live.mjs';

// A purchasing clerk updates the review queue and archives the register. Supplier links, notes,
// quantity restrictions and cost highlights must follow their records without changing untouched entries.
const output = process.argv[2];
assert.ok(output, 'Usage: node scripts/office/test-xlsx-lifted-refusals-live.mjs OUTPUT');
const adapter = await fs.readFile(new URL('../../WebRoot/web/static/sdkjs-plugins/docsys-ai/spreadsheet.js', import.meta.url), 'utf8');
await fs.mkdir(output, {recursive:true});
const run = await live(output, 'xlsx', adapter);
const root = run.evidence;
const build = String.raw`
import sys
from pathlib import Path
from PIL import Image, ImageDraw
from xlsxwriter import Workbook
from zipfile import ZipFile
from lxml import etree as E
root = Path(sys.argv[1])
logo = Image.new("RGB", (32, 24), "#7ABAB3")
ImageDraw.Draw(logo).rectangle((5, 4, 26, 18), fill="#203E57")
logo.save(root / "logo.png")
for case in ("rows", "columns", "table-tail", "ranges", "range-fill", "sheet", "large-sheet", "chart", "sparkline", "protected", "cross-chart", "row-note", "column-note", "row-chart", "sparkline-copy"):
    file = root / (case + "-source.xlsx")
    with Workbook(file) as book:
        s = book.add_worksheet("Orders")
        review = book.add_worksheet("Review")
        review.write("A1", "Purchasing review")
        review.insert_image("D5", str(root / "logo.png"))
        cost = book.add_format({"num_format":"0.00", "bold":True, "bg_color":"#D7EEE9"})
        s.write_row("A1", ["Supplier", "Legacy", "Cost"])
        s.write_row("A2", ["Cancelled", "OLD", 26])
        s.write_row("A3", ["Maple", "CORE", 13])
        s.write("C3", 13, cost)
        if case not in ("rows", "columns", "table-tail", "row-chart"):
            s.write_url("A3", "https://example.com/maple", string="Maple", tip="Supplier file")
            s.write_url("B2", "https://example.com/retired", string="OLD", tip="Retired file")
            s.write_comment("B2", "Retired record", {"author":"Buyer"})
            s.write_comment("C3", "Amount confirmed", {"author":"Buyer"})
        if case in ("ranges", "range-fill"):
            s.write("I2", "Pending")
            s.write("I3", "Booked")
            s.write_comment("I3", "Delivery booked", {"author":"Buyer"})
        if case == "ranges":
            s.write_url("H3", "https://example.com/booking", string="Booking", tip="Booking file")
            s.write("D8", 17)
            s.conditional_format("D8", {"type":"cell", "criteria":">", "value":10, "format":cost})
            s.write("K10", 20)
            s.data_validation("K10", {"validate":"integer", "criteria":">", "value":0})
        if case == "range-fill":
            s.write_url("G12", "https://example.com/cedar", string="Cedar", tip="Supplier file")
            s.write_row("H12", [2, 18])
            s.data_validation("H12", {"validate":"integer", "criteria":">", "value":0})
            s.conditional_format("I12", {"type":"cell", "criteria":">", "value":10, "format":cost})
        if case in ("rows", "columns", "ranges", "sheet", "chart", "cross-chart", "row-chart"):
            owner = review if case == "cross-chart" else s
            chart = book.add_chart({"type":"column"})
            chart.add_series({"name":"Cost", "values":"=Review!$B$1:$B$1"}
                if case in ("rows", "columns") else {"name":"Cost", "categories":"=Orders!$A$3:$A$3", "values":"=Orders!$C$3:$C$3"})
            if case in ("rows", "columns"):
                review.write("B1", 13)
            chart.set_title({"name":"Supplier cost"})
            owner.insert_chart("E6", chart)
        if case == "table-tail":
            s.add_table("A1:C3", {"name":"PurchaseRegister", "columns":[{"header":x} for x in ("Supplier","Legacy","Cost")]})
        if case in ("ranges", "sheet"):
            s.data_validation("C3", {"validate":"integer", "criteria":">", "value":0})
            if case == "sheet":
                s.conditional_format("C3", {"type":"cell", "criteria":">", "value":10, "format":cost})
            s.insert_image("Q4", str(root / "logo.png"))
        if case == "sheet":
            book.define_name("ReviewSelection", "=(Review!$A$1,Review!$B$1)")
            s.protect("review")
        if case == "large-sheet":
            s.write("A10004", "Year-end control")
        if case in ("sparkline", "sparkline-copy"):
            s.write_row("F2", [12, 13, 15])
            s.add_sparkline("D3", {"range":"F2:H2"})
        if case == "protected":
            book.define_name("ReviewSelection", "=Review!$A$1")
    with ZipFile(file) as package:
        parts = {name:package.read(name) for name in package.namelist()}
    if case == "protected":
        tree = E.fromstring(parts["xl/workbook.xml"])
        tree.insert(tree.index(tree.find("{*}bookViews")), E.Element("{" + tree.nsmap[None] + "}workbookProtection", lockStructure="1"))
        parts["xl/workbook.xml"] = E.tostring(tree)
    if case == "rows":
        tree = E.fromstring(parts["xl/workbook.xml"])
        names = E.Element("{" + tree.nsmap[None] + "}definedNames")
        E.SubElement(names, "{" + tree.nsmap[None] + "}definedName", name="ApprovedCost", hidden="1").text = "Orders!$C$3"
        tree.insert(tree.index(tree.find("{*}sheets")) + 1, names)
        parts["xl/workbook.xml"] = E.tostring(tree)
    if case == "chart":
        # A click action on the native chart frame exercises the old nonvisual-property guard.
        drawing = E.fromstring(parts["xl/drawings/drawing1.xml"])
        nv = drawing.find(".//{*}graphicFrame/{*}nvGraphicFramePr/{*}cNvPr")
        E.SubElement(nv, "{http://schemas.openxmlformats.org/drawingml/2006/main}hlinkClick",
            {"{http://schemas.openxmlformats.org/officeDocument/2006/relationships}id":"rId9", "tooltip":"Open supplier report"})
        parts["xl/drawings/drawing1.xml"] = E.tostring(drawing)
        rel = "xl/drawings/_rels/drawing1.xml.rels"
        relationships = E.fromstring(parts[rel])
        E.SubElement(relationships, "{" + relationships.nsmap[None] + "}Relationship", Id="rId9",
            Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/hyperlink", Target="https://example.com/report", TargetMode="External")
        parts[rel] = E.tostring(relationships)
    with ZipFile(file, "w") as package:
        for name, content in parts.items(): package.writestr(name, content)
`;
const inspect = String.raw`
from openpyxl import load_workbook
from openpyxl.worksheet.cell_range import MultiCellRange
from openpyxl.utils import get_column_letter
from zipfile import ZipFile
from lxml import etree as E
from pathlib import Path
from hashlib import sha256
from sys import argv
import json, warnings
warnings.filterwarnings("ignore", category=UserWarning, module="openpyxl")
w = load_workbook(argv[1], rich_text=True)
sys_path = str(Path("scripts/acceptance").resolve())
import sys
sys.path.insert(0, sys_path)
from office_round_checks import expense_sheet_parts, expense_annotations, relationships

def ref(value, sheet):
    return value.replace("'", "").replace("$", "").replace(sheet + "!", "@!")

def addresses(refs):
    return sorted({get_column_letter(col) + str(row)
        for area in MultiCellRange(refs).ranges for row, col in area.cells})

def conditional_rules(tree, dxfs):
    for node in tree.xpath('//*[local-name()="conditionalFormatting"]'):
        refs = addresses(node.get("sqref") or node.findtext("{*}sqref"))
        for rule in node.findall("{*}cfRule"):
            dxf = rule.find("{*}dxf") if rule.get("dxfId") is None else dxfs[int(rule.get("dxfId"))]
            # xlsxwriter uses a background color for a conditional solid fill; x14 writes foreground too.
            colors = {c.get("rgb")[-6:] for c in dxf.findall("{*}fill/{*}patternFill/*") if c.get("rgb")}
            yield [refs, int(rule.get("priority")), rule.get("type"), rule.get("operator"),
                   [f.text for f in rule.xpath('./*[local-name()="f" or local-name()="formula"]')], sorted(colors)]

facts = {"sheets":{}, "defined":{k:[v.attr_text, bool(v.hidden)] for k,v in w.defined_names.items()}, "protected": bool(w.security and w.security.lockStructure)}
with ZipFile(argv[1]) as z:
    parts = expense_sheet_parts(z)
    dxfs = E.fromstring(z.read("xl/styles.xml")).findall("{*}dxfs/{*}dxf")
    for s in w:
        part = parts[s.title]
        tree = E.fromstring(z.read(part))
        annotations = expense_annotations(z, part, tree)
        notes = {n["cell"]:[n["text"], n["author"]] for n in annotations["notes"]}
        cells = {}
        for c in s._cells.values():
            if c.value is None and not c.comment and not c.hyperlink: continue
            assert c.data_type != "f", c.coordinate
            strike = bool(c.font.strike)
            fill = c.fill.fgColor.rgb[-6:] if c.fill.patternType == "solid" and c.fill.fgColor.type == "rgb" else None
            cells[c.coordinate] = [c.value, c.data_type, bool(c.font.bold), strike, fill, c.number_format,
                notes.get(c.coordinate),
                [c.hyperlink.target, c.hyperlink.tooltip] if c.hyperlink else None]
        chart = []
        for c in s._charts:
            title = [] if c.title is None else [r.t for p in c.title.tx.rich.p for r in p.r]
            series = [[ref(x.cat.strRef.f, s.title) if x.cat and x.cat.strRef else None, ref(x.val.numRef.f, s.title)] for x in c.series]
            chart.append(["".join(title), c.anchor._from.col, c.anchor._from.row, series])
        drawing_links = []
        for kind, child, _ in relationships(z, part).values():
            if kind != "drawing": continue
            drawing = E.fromstring(z.read(child))
            rels = relationships(z, child)
            for node in drawing.xpath('//*[local-name()="graphicFrame"]//*[local-name()="hlinkClick"]'):
                rid = node.get("{http://schemas.openxmlformats.org/officeDocument/2006/relationships}id")
                drawing_links.append([rels.get(rid, [None,None])[1], node.get("tooltip")])
        facts["sheets"][s.title] = {"cells":cells, "charts":chart, "chartLinks":drawing_links,
           "images":[[sha256(i._data()).hexdigest(),i.anchor._from.col,i.anchor._from.row] for i in s._images],
           "validations":sorted([cell,v.type,v.operator,v.formula1] for v in s.data_validations.dataValidation for cell in addresses(str(v.sqref))),
           "conditional":sorted(conditional_rules(tree, dxfs), key=lambda r: r[1]),
           "tables":[[t.ref,[c.name for c in t.tableColumns]] for t in s.tables.values()], "protected":bool(s.protection.sheet),
           "sparklines":[[ref(v[0].text,s.title),v[1].text] for v in tree.xpath('//*[local-name()="sparkline"]')]}
print(json.dumps(facts,sort_keys=True))
`;
const facts = file => JSON.parse(python(inspect, file));
const refused = 'RANGE_EDIT_OBJECT';
const steps = {
    rows: [['delete_rows',{row:2,count:1}]],
    columns: [['delete_columns',{column:2,count:1}]],
    'table-tail': [['delete_rows',{row:3,count:1}]],
    ranges: [
        ['copy_range',{range:'A3:C3',destination:'A8',pasteMode:'all'},null,'link-note-validation'],
        ['copy_range',{range:'D8',destination:'D9',pasteMode:'all'},refused,'conditional'],
        ...[['insert_cells','down'],['delete_cells','up']].flatMap(([op,shift]) => [
            ...[['H2','link'],['I2','note'],['D7','conditional']].map(([range,object]) => [op,{range,shift},refused,object]),
            [op,{range:'K2:L2',shift},null,'validation'],
        ]),
        ['cut_range',{range:'A8:C8',destination:'A10'},refused,'link'],
        ['cut_range',{range:'B8:D8',destination:'B10'},null,'note-validation-conditional'],
    ],
    'range-fill': [
        ['fill_series',{range:'I3:I4',seedRange:'I3',fillMode:'repeat'},refused,'seed-note'],
        ['fill_series',{range:'I2:I3',seedRange:'I2',fillMode:'repeat'},refused,'destination-note'],
        ['fill_series',{range:'G12:I14',seedRange:'G12:I12',fillMode:'repeat'},null,'link-validation-conditional'],
    ],
    sheet: [['copy_sheet',{name:'Archive',toIndex:2}], ['delete_sheet',{}]],
    'large-sheet': [['copy_sheet',{name:'Archive',toIndex:2}]],
    chart: [['set_chart',{title:'Approved supplier cost'}], ['delete_chart',{}]],
    sparkline: [['delete_sheet',{}]],
    'sparkline-copy': [['copy_sheet',{name:'Archive',toIndex:2},'UNSUPPORTED_SHEET_CONTENT']],
    'row-note': [['delete_rows',{row:2,count:1},'ROW_ANNOTATION_SHIFT']],
    'column-note': [['delete_columns',{column:2,count:1},'COLUMN_ANNOTATION_SHIFT']],
    'row-chart': [['delete_rows',{row:2,count:1},'ROW_STRUCTURE_CHART_SOURCE']],
    protected: [['copy_sheet',{name:'Archive',toIndex:2},'WORKBOOK_PROTECTED'], ['delete_sheet',{},'WORKBOOK_PROTECTED']],
    'cross-chart': [['delete_sheet',{},'UNSUPPORTED_SHEET_REFERENCES']],
};
function expectedChange(expected, op) {
    const s = expected.sheets.Orders;
    const cells = s.cells;
    function move(from, to) { cells[to] = cells[from]; delete cells[from]; }
    function moveValidation(from, to) { s.validations.find(rule => rule[0] === from)[0] = to; }
    switch (op.op) {
        case 'delete_rows':
            if (op.row === 2) {
                move('A3','A2'); move('B3','B2'); move('C3','C2');
                s.charts[0][2]--; expected.defined.ApprovedCost[0] = 'Orders!$C$2';
            } else {
                delete cells.A3; delete cells.B3; delete cells.C3; s.tables[0][0] = 'A1:C2';
            }
            break;
        case 'delete_columns':
            for (const row of [1,2,3]) move('C'+row,'B'+row);
            s.charts[0][1]--;
            break;
        case 'copy_sheet': expected.sheets.Archive = structuredClone(s); break;
        case 'delete_sheet': delete expected.sheets.Orders; break;
        case 'set_chart': s.charts[0][0] = op.title; break;
        case 'delete_chart': s.charts = []; s.chartLinks = []; break;
        case 'copy_range':
            for (const col of 'ABC') cells[col+'8'] = structuredClone(cells[col+'3']);
            s.validations.push(['C8', ...s.validations[0].slice(1)]);
            break;
        case 'insert_cells': move('L2','L3'); move('K10','K11'); moveValidation('K10','K11'); break;
        case 'delete_cells': move('L3','L2'); move('K11','K10'); moveValidation('K11','K10'); break;
        case 'cut_range':
            for (const col of 'BCD') move(col+'8',col+'10');
            moveValidation('C8','C10');
            s.conditional.find(rule => rule[0].includes('D8'))[0] = ['D10'];
            break;
        case 'fill_series':
            for (const row of [13,14]) {
                for (const col of 'GHI') cells[col+row] = structuredClone(cells[col+'12']);
                s.validations.push(['H'+row, ...s.validations.find(rule => rule[0] === 'H12').slice(1)]);
                s.conditional.find(rule => rule[0].includes('I12'))[0].push('I'+row);
            }
            break;
    }
    s.validations.sort((a,b) => a[0] < b[0] ? -1 : a[0] > b[0] ? 1 : 0);
}
const statuses = {};
try {
    python(build, root);
    for (const [label, operations] of Object.entries(steps)) {
        try {
            let editor;
            run.target.name = path.basename(root) + '-' + label + '.xlsx';
            const source = path.join(root,label+'-source.xlsx');
            const expected = facts(source);
            await run.upload(source);
            try {
                editor = await run.open();
                if (label === 'chart') {
                    const flags = await editor.editor.evaluate(() => Asc.editor.fk.vi[0].Ug.map(({Mc:c}) => [!!c.p4.sY.gfa, !!c.p4.sY.sAb]));
                    assert.ok(flags[0].some(Boolean), 'Fixture must exercise the old chart media/property refusal');
                }
                for (const [kind, args, denied, objects] of operations) {
                    const sample = [label,kind,objects].filter(Boolean).join('-');
                    const document = await editor.read('Orders', 'A1:M12');
                    const chart = document.structure.charts[0];
                    const op = {op:kind,sheetId:document.sheet.id,...args};
                    if (kind.endsWith('_chart')) Object.assign(op,{chartId:chart.id,chartExpected:chart.chartExpected});
                    else if (kind.endsWith('_sheet')) op.expected = document.sheet.expected;
                    else if (kind === 'delete_rows') op.expected = document.rowReadExpected;
                    else if (kind === 'delete_columns') op.expected = document.structure.expected;
                    else {
                        op.expected = document.rangeEditExpected;
                        if (op.destination) op.destinationSheetId = document.sheet.id;
                    }
                    const neighbor = {op:'set_cell_value',sheetId:document.sheet.id,cell:'L2',value:'Reviewed',
                        expected:document.cells.find(c => c.address === 'L2').expected};
                    const addNeighbor = label === 'ranges' && kind === 'copy_range' && !denied;
                    const result = await editor.command({action:'exec',ops:addNeighbor ? [neighbor,op] : [op]});
                    if (denied) {
                        assert.equal(result.applied,0,JSON.stringify(result.results));
                        assert.equal(result.results[0].code,denied,JSON.stringify(result.results));
                    }
                    else {
                        assert.equal(result.complete,true,JSON.stringify(result.results));
                        if (addNeighbor) expected.sheets.Orders.cells.L2 = ['Reviewed','s',false,false,null,'General',null,null];
                        expectedChange(expected,op);
                        const saved = await run.snapshot(sample, editor);
                        await editor.page.screenshot({path:path.join(root,sample+'.png')});
                        await editor.page.close();
                        await run.waitClosed();
                        editor = await run.open();
                        const reopened = await run.snapshot(sample+'-reopened', editor);
                        await run.save(sample+'-expected.json',expected);
                        const actual = facts(saved), afterReopen = facts(reopened);
                        await run.save(sample+'-actual.json',actual);
                        assert.deepEqual(actual,expected,sample+' saved');
                        assert.deepEqual(afterReopen,expected,sample+' reopened');
                    }
                    console.log('PASS', sample, denied || 'saved / reopened');
                }
                statuses[label] = 'PASS';
            } finally { if (editor) await editor.page.close(); }
        } catch (error) {
            statuses[label] = error.stack;
            console.log('FAIL', label, error.message.split('\n')[0]);
        }
    }
} finally {
    await run.save('results.json',statuses);
    await run.close();
}
const passed = Object.values(statuses).filter(status => status === 'PASS').length;
console.log('Live:',passed,'PASS /',Object.keys(statuses).length-passed,'FAIL');
process.exitCode = Object.keys(statuses).length === passed ? 0 : 1;
