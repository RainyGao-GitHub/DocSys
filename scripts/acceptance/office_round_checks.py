"""Independent business checks for saved Office journey snapshots."""
from collections import Counter, defaultdict
from copy import copy
from datetime import datetime
import math
import re
import warnings
from zipfile import ZipFile

from docx import Document
from docx.oxml.ns import qn
from lxml import etree
from openpyxl import load_workbook
from openpyxl.cell import Cell
from openpyxl.chart import BarChart
from openpyxl.formula import Tokenizer
from openpyxl.styles import Color
from openpyxl.utils.cell import range_boundaries
from pptx import Presentation
from pptx.enum.chart import XL_CHART_TYPE

from office_journey_checks import evaluate, formula_identity, relationships
from office_round_ppt_semantics import A, NS, P, pptx_restoration_differences


def read_book(path, values=False):
    with warnings.catch_warnings():
        # Conditional formatting in x14 is checked from the saved package below.
        warnings.filterwarnings('ignore', message='Conditional Formatting extension is not supported.*')
        return load_workbook(path, data_only=values, rich_text=True)


def cell_style(cell):
    font, fill = copy(cell.font), copy(cell.fill)
    # In the fixture, an unspecified typeface/size follows the workbook defaults.
    default = cell.parent.parent._fonts[0]
    for attr in ('name', 'family', 'sz', 'scheme'):
        if getattr(font, attr) is None:
            setattr(font, attr, getattr(default, attr))
    if fill.patternType == 'solid':
        # A solid pattern paints the foreground only.
        fill.bgColor = '00000000'
    # SpreadsheetML ignores the ARGB alpha byte; the converter writes 00 where Excel writes FF.
    for owner, attr in ((font, 'color'), (fill, 'fgColor'), (fill, 'bgColor')):
        color = getattr(owner, attr)
        if color is not None and color.type == 'rgb':
            setattr(owner, attr, Color(rgb='00' + color.rgb[-6:].upper(), tint=color.tint))
    return (font, fill, copy(cell.alignment), copy(cell.border), copy(cell.protection), cell.number_format)


def widths(sheet):
    return {c: dim.width for dim in sheet.column_dimensions.values() for c in range(dim.min, dim.max + 1)}


def row_layout(sheet):
    defaults = sheet.sheet_format
    authored = {index: (row.height, bool(row.hidden), row.outlineLevel, bool(row.collapsed))
                for index, row in sheet.row_dimensions.items()
                if row.height is not None or row.hidden or row.outlineLevel or row.collapsed}
    return (defaults.defaultRowHeight, bool(defaults.customHeight), bool(defaults.zeroHeight), authored)


def conditional_rules(path):
    with ZipFile(path) as package:
        root = etree.fromstring(package.read('xl/worksheets/sheet1.xml'))
        styles = etree.fromstring(package.read('xl/styles.xml'))
    rules = []
    for region in root.xpath('//*[local-name()="conditionalFormatting"]'):
        ref = region.get('sqref') or ''.join(region.xpath('./*[local-name()="sqref"]/text()'))
        for rule in region.xpath('./*[local-name()="cfRule"]'):
            formula = rule.xpath('./*[local-name()="f" or local-name()="formula"]/text()')
            dxf = rule.xpath('./*[local-name()="dxf"]')
            if not dxf and rule.get('dxfId') is not None:
                dxf = [styles.xpath('./*[local-name()="dxfs"]/*')[int(rule.get('dxfId'))]]
            foreground = dxf[0].xpath('.//*[local-name()="fgColor"]/@rgb') if dxf else []
            rules.append((ref, rule.get('type'), formula, [c[-6:].upper() for c in foreground]))
    return rules


def close(actual, expected):
    return type(actual) in (int, float) and math.isclose(actual, expected, abs_tol=1e-8)


def normalize(formula):
    return str(formula).upper().replace('$', '').replace(' ', '').replace(';', ',')


def rate_formula(formula, current, prior):
    calculation = rf'(?:\({current}-{prior}\)/{prior}|{current}/{prior}-1)'
    return bool(re.fullmatch(rf'=(?:{calculation}|IF\({prior}=0,(?:""|0),{calculation}\)|IFERROR\({calculation},(?:""|0)\))', normalize(formula)))


def sum_by_region(formula, amount, row):
    def column(letter):
        return rf"(?:'销售明细'|销售明细)!(?:{letter}2:{letter}49|{letter}:{letter})"
    return bool(re.fullmatch(rf'=(?:SUMIF\({column("B")},A{row},{column(amount)}\)'
                             rf'|SUMIFS\({column(amount)},{column("B")},A{row}\))', normalize(formula)))


def verify_sales(scenario, before, after, original):
    source_book, final_book = read_book(before), read_book(after)
    source, final = source_book.worksheets[0], final_book.worksheets[0]
    inserted = scenario == 'xlsx-ops' and not original
    mapped = (1, 2, 3, 4, 5, 7 if inserted else 6)
    def rows(sheet, columns):
        return [tuple((sheet.cell(i, c).value, sheet.cell(i, c).data_type) for c in columns)
                for i in range(1, sheet.max_row + 1)]
    reference, actual = rows(source, range(1, 7)), rows(final, mapped)
    expected = reference if not inserted else [reference[0], *sorted(reference[1:], key=lambda row: -row[3][0])]
    row_index = {row: i for i, row in enumerate(reference, 1)}
    rules = conditional_rules(after)
    cf_matches = any(ref == 'A2:F49' and kind == 'expression' and any(normalize(f).lstrip('=') == 'D2<E2' for f in fs)
                     and any(int(c[:2], 16) >= 240 and all(150 <= int(c[i:i + 2], 16) < 230 for i in (2, 4)) for c in colors)
                     for ref, kind, fs, colors in rules)
    decline_rows = {row for row in range(2, 50) if source.cell(row, 4).value < source.cell(row, 5).value}
    pink_cells = {(row, column) for row in range(2, 50) for column in range(1, 7)
                  if final.cell(row, column).fill.patternType == 'solid'
                  and final.cell(row, column).fill.fgColor.type == 'rgb'
                  and int(final.cell(row, column).fill.fgColor.rgb[-6:-4], 16) >= 240
                  and all(150 <= int(final.cell(row, column).fill.fgColor.rgb[-6:][i:i + 2], 16) < 230 for i in (2, 4))}
    expected_pink_cells = {(row, column) for row in decline_rows for column in range(1, 7)}
    static_matches = not original and not inserted and pink_cells == expected_pink_cells
    static_style_cells = expected_pink_cells if static_matches and not cf_matches else set()
    def matches_style(source_cell, final_cell):
        if (final_cell.row, final_cell.column) in static_style_cells:
            return (cell_style(source_cell)[0], cell_style(source_cell)[2:]) == (cell_style(final_cell)[0], cell_style(final_cell)[2:])
        return cell_style(source_cell) == cell_style(final_cell)
    styled = all(row in row_index and all(matches_style(source.cell(row_index[row], orig), final.cell(i, dest))
                 for orig, dest in enumerate(mapped, 1)) for i, row in enumerate(actual, 1))
    expected_sheets = source_book.sheetnames + ([] if original or inserted else ['地区汇总'])
    checks = dict(sheets=expected_sheets == final_book.sheetnames, valuesAndTypes=actual == expected,
                  originalCellStyle=styled, columns=final.max_column == (7 if inserted else 6),
                  columnWidths=widths(source) == {i: widths(final).get(c) for i, c in enumerate(mapped, 1)},
                  freeze=final.freeze_panes == ('A2' if inserted else None),
                  filter=final.auto_filter.ref == ('A1:G49' if inserted else None),
                  noUnexpectedDetailStructures=not final._charts and not final._images and not final.merged_cells.ranges)
    facts = dict(sheets=final_book.sheetnames, widths=widths(final), conditional=rules)
    if original:
        checks['conditionalRestored'] = not rules
        checks['rowLayoutRestored'] = row_layout(source) == row_layout(final)
        facts['rowLayout'] = row_layout(final)
        return checks, facts
    cached = read_book(after, values=True)
    if inserted:
        ratios = [(row[3][0] - row[4][0]) / row[4][0] for row in expected[1:]]
        formulas = [final.cell(i, 6).value for i in range(2, 50)]
        values = [cached[final.title].cell(i, 6).value for i in range(2, 50)]
        checks.update(header=final['F1'].value == '同比增长率',
                      formulas=all(rate_formula(f, f'D{i}', f'E{i}') for i, f in enumerate(formulas, 2)),
                      cachedRates=all(close(v, r) for v, r in zip(values, ratios)),
                      displayedPercent=all('%' in final.cell(i, 6).number_format for i in range(2, 50)))
        facts.update(negativeCount=sum(v < 0 for v in ratios), formulas=formulas, rates=values)
        return checks, facts
    checks['declinesInPink'] = cf_matches or static_matches
    if '地区汇总' not in final_book.sheetnames:
        return checks, facts
    summary = final_book['地区汇总']
    regions = defaultdict(lambda: [0, 0])
    for row in reference[1:]:
        values = regions[row[1][0]]
        values[0] += row[3][0]
        values[1] += row[4][0]
    names = [summary.cell(i, 1).value for i in range(2, 6)]
    checks['allRegions'] = Counter(names) == Counter(regions.keys())
    facts['summary'] = []
    for i, region in enumerate(names, 2):
        formulas = [summary.cell(i, c).value for c in (2, 3, 4)]
        values = [cached[summary.title].cell(i, c).value for c in (2, 3, 4)]
        facts['summary'].append(dict(region=region, formulas=formulas, values=values))
        cur, prior = regions.get(region, (0, 0))
        checks[f'valuesAt{i}'] = bool(prior and all(close(a, b) for a, b in zip(values, (cur, prior, (cur - prior) / prior))))
        checks[f'formulasAt{i}'] = (sum_by_region(formulas[0], 'D', i) and sum_by_region(formulas[1], 'E', i)
                                   and rate_formula(formulas[2], f'B{i}', f'C{i}') and '%' in summary.cell(i, 4).number_format)
    def ref_matches(ref, bounds):
        sheet, _, cells = ref.rpartition('!')
        return sheet.strip("'") == summary.title and range_boundaries(cells) == bounds
    checks['editableColumnChart'] = False
    for chart in summary._charts:
        if not isinstance(chart, BarChart) or chart.type != 'col':
            continue
        for series in chart.series:
            category = (series.cat.strRef or series.cat.numRef) if series.cat is not None else None
            value = series.val.numRef if series.val is not None else None
            checks['editableColumnChart'] |= bool(category and value and ref_matches(category.f, (1, 2, 1, 5))
                                                  and ref_matches(value.f, (2, 2, 2, 5)))
    return checks, facts


EXPENSE_DETAIL = '十一月费用明细'
EXPENSE_SUMMARY = '十一月费用汇总'
EXPENSE_HELPER = '费用核算参数'
EXPENSE_DRAFT = '十月废弃草稿'
EXPENSE_SHEETS = (EXPENSE_DETAIL, EXPENSE_SUMMARY, EXPENSE_HELPER, EXPENSE_DRAFT)
EXPENSE_STATUS = '"待复核,已复核,待补件"'
EXPENSE_NOTES = {'E4': '请补交十一月班车月结单', 'E5': '请复核签收数量'}
EXPENSE_LINK = 'https://example.com/finance/shuttle/november'
EXPENSE_TOTALS = {
    EXPENSE_DETAIL: dict(zip(('E3', 'E4', 'E5', 'E6', 'E7', 'E8', 'E9'), (142, 270, 150, 64, 73, 194, 893))),
    EXPENSE_SUMMARY: dict(B3=206, B4=343, B5=344, B6=893, C3=300, C4=450, C5=400, C6=1150),
    EXPENSE_DRAFT: dict(B5=515.5),
}
XLSX_NS = {
    's': 'http://schemas.openxmlformats.org/spreadsheetml/2006/main',
    'r': 'http://schemas.openxmlformats.org/officeDocument/2006/relationships',
    'c': 'http://schemas.openxmlformats.org/drawingml/2006/chart',
    'a': 'http://schemas.openxmlformats.org/drawingml/2006/main',
    'd': 'http://schemas.openxmlformats.org/drawingml/2006/spreadsheetDrawing',
    'x14': 'http://schemas.microsoft.com/office/spreadsheetml/2009/9/main',
    'xm': 'http://schemas.microsoft.com/office/excel/2006/main',
    'tc': 'http://schemas.microsoft.com/office/spreadsheetml/2018/threadedcomments',
}
REL_ID = f'{{{XLSX_NS["r"]}}}id'


def sheet_ref(reference):
    sheet, _, cells = reference.rpartition('!')
    if sheet.startswith("'") and sheet.endswith("'"):
        sheet = sheet[1:-1].replace("''", "'")
    return sheet, cells


def expense_cell_content(cell):
    value = cell.value
    if cell.data_type == 'f':
        tokens = Tokenizer(formula_identity(value)).items
        value = '=' + ''.join('!'.join(sheet_ref(token.value)) if token.subtype == 'RANGE' and '!' in token.value
                              else token.value for token in tokens)
    return cell.data_type, value


def expense_sheet_layout(sheet):
    tab_color = sheet.sheet_properties.tabColor
    rgb = tab_color.value[-6:].upper() if tab_color is not None and tab_color.type == 'rgb' else None
    return {
        'tabColor': (tab_color.type, rgb or tab_color.value, tab_color.tint) if tab_color is not None else None,
        'merges': sorted(str(region) for region in sheet.merged_cells.ranges),
        'columns': {column: (dim.width, bool(dim.hidden), dim.outlineLevel, bool(dim.collapsed))
                    for dim in sheet.column_dimensions.values() for column in range(dim.min, dim.max + 1)},
        'rows': row_layout(sheet),
        'freeze': sheet.freeze_panes,
        'filter': sheet.auto_filter.ref,
        'print': (sheet.print_area, sheet.print_title_cols, sheet.print_title_rows, sheet.page_margins),
        'extraObjects': (len(sheet.tables), len(sheet._images), len(sheet.conditional_formatting), sorted(sheet.defined_names)),
    }


def expense_style_matches(before, after, link_cell):
    original, edited = cell_style(before), cell_style(after)
    font = edited[0]
    # A native hyperlink may add its standard theme color and underline.
    if link_cell and font.u == 'single' and font.color is not None and (
            font.color.type == 'theme' and font.color.theme == 10 and font.color.tint == 0):
        font.color, font.u = original[0].color, original[0].u
    return original == edited


def open_xml(package, part):
    return etree.fromstring(package.read(part))


def expense_sheet_parts(package):
    workbook = 'xl/workbook.xml'
    rels = relationships(package, workbook)
    return {node.get('name'): rels[node.get(REL_ID)][1]
            for node in open_xml(package, workbook).findall('s:sheets/s:sheet', XLSX_NS)}


def expense_annotations(package, part, sheet):
    rels = relationships(package, part)
    rules = []
    for rule in sheet.xpath('./s:dataValidations/s:dataValidation | ./s:extLst/s:ext/x14:dataValidations/x14:dataValidation', namespaces=XLSX_NS):
        enabled = lambda name: rule.get(name, '0') in ('1', 'true')
        rules.append(dict(range=rule.get('sqref') or rule.findtext('xm:sqref', namespaces=XLSX_NS),
                          kind=rule.get('type'), formula=(rule.findtext('s:formula1', namespaces=XLSX_NS)
                              or rule.findtext('x14:formula1/xm:f', namespaces=XLSX_NS)),
                          allowBlank=enabled('allowBlank'), dropdown=not enabled('showDropDown'),
                          stop=enabled('showErrorMessage') and rule.get('errorStyle', 'stop') == 'stop'))
    notes = []
    threaded = [target for kind, target, _ in rels.values() if kind == 'threadedComment']
    if threaded:
        people = {person.get('id'): person.get('displayName', '')
                  for kind, target, _ in relationships(package, 'xl/workbook.xml').values() if kind == 'person'
                  for person in open_xml(package, target).findall('tc:person', XLSX_NS)}
        for target in threaded:
            for note in open_xml(package, target).findall('tc:threadedComment', XLSX_NS):
                if note.get('parentId') is None:
                    notes.append(dict(cell=note.get('ref'), author=people.get(note.get('personId'), ''),
                                      text=note.findtext('tc:text', namespaces=XLSX_NS)))
    for kind, target, _ in rels.values():
        if kind != 'comments':
            continue
        comments = open_xml(package, target)
        authors = comments.xpath('./s:authors/s:author/text()', namespaces=XLSX_NS)
        for note in comments.findall('s:commentList/s:comment', XLSX_NS):
            author = authors[int(note.get('authorId'))]
            if threaded and author.startswith('tc='):
                continue
            notes.append(dict(cell=note.get('ref'), author=author,
                              text=''.join(note.xpath('s:text/s:t/text() | s:text/s:r/s:t/text()', namespaces=XLSX_NS))))
    links = [dict(cell=link.get('ref'), location=link.get('location') or None, rel=rels.get(link.get(REL_ID)),
                  tooltip=link.get('tooltip') or None, display=link.get('display') or None)
             for link in sheet.findall('s:hyperlinks/s:hyperlink', XLSX_NS)]
    return dict(validations=rules, notes=notes, links=links)


def expense_series_ref(node):
    ref = node.findtext('c:f', namespaces=XLSX_NS) if node is not None else None
    if ref is None:
        return None
    sheet, cells = sheet_ref(ref.lstrip('='))
    return f'{sheet}!{cells.replace("$", "").upper()}'


def expense_chart_facts(anchor, body):
    groups = [group for group in body.find('c:plotArea', XLSX_NS) if etree.QName(group).localname.endswith('Chart')]
    series = [series for group in groups for series in group.findall('c:ser', XLSX_NS)]
    kind = etree.QName(anchor).localname
    return dict(title=''.join(body.xpath('./c:title//a:t/text()', namespaces=XLSX_NS)),
                legend=body.xpath('./c:legend/c:legendPos/@val', namespaces=XLSX_NS),
                geometry=dict(kind=kind, editAs=anchor.get('editAs') or kind.removesuffix('Anchor'),
                              markers=[tuple(int(marker.findtext('d:' + key, namespaces=XLSX_NS))
                                             for key in ('col', 'row', 'colOff', 'rowOff'))
                                       for marker in anchor.xpath('./d:from | ./d:to', namespaces=XLSX_NS)]),
                plots=[(etree.QName(group).localname, group.xpath('string(c:barDir/@val)', namespaces=XLSX_NS),
                        group.xpath('string(c:grouping/@val)', namespaces=XLSX_NS)) for group in groups],
                series=[tuple(expense_series_ref(line.find(path, XLSX_NS)) for path in (
                    'c:tx/c:strRef', 'c:cat/c:strRef', 'c:val/c:numRef')) for line in series],
                seriesColors=[[color.upper() for color in line.xpath('c:spPr/a:solidFill/a:srgbClr/@val', namespaces=XLSX_NS)]
                              for line in series],
                seriesCaches=[[[(int(point.get('idx')), point.findtext('c:v', namespaces=XLSX_NS))
                                 for point in line.findall(path, XLSX_NS)] for path in (
                    'c:tx/c:strRef/c:strCache/c:pt', 'c:cat/c:strRef/c:strCache/c:pt', 'c:val/c:numRef/c:numCache/c:pt')]
                              for line in series])


def expense_charts(package, part, sheet, chart_facts=expense_chart_facts):
    charts = []
    sheet_rels = relationships(package, part)
    for drawing in sheet.findall('s:drawing', XLSX_NS):
        drawing_type, drawing_path, _ = sheet_rels[drawing.get(REL_ID)]
        if drawing_type != 'drawing':
            raise ValueError('Worksheet drawing is not linked to a drawing part')
        drawing_rels = relationships(package, drawing_path)
        for anchor in open_xml(package, drawing_path):
            for chart in anchor.findall('.//c:chart', XLSX_NS):
                chart_type, chart_path, _ = drawing_rels[chart.get(REL_ID)]
                if chart_type != 'chart':
                    raise ValueError('Drawing chart is not linked to a chart part')
                charts.append(chart_facts(anchor, open_xml(package, chart_path).find('c:chart', XLSX_NS)))
    return charts


def expense_objects(file):
    with ZipFile(file) as package:
        facts = {}
        for name, part in expense_sheet_parts(package).items():
            sheet = open_xml(package, part)
            facts[name] = expense_annotations(package, part, sheet) | dict(charts=expense_charts(package, part, sheet))
        return facts


def expense_status_valid(rules):
    rows = []
    for rule in rules:
        if rule['kind'] != 'list' or (rule['formula'] or '').removeprefix('=') != EXPENSE_STATUS or not all(
                rule[key] for key in ('allowBlank', 'dropdown', 'stop')):
            return False
        for area in (rule['range'] or '').split():
            left, top, right, bottom = range_boundaries(area)
            if left != 6 or right != 6 or top is None or not 3 <= top <= bottom <= 8:
                return False
            rows.extend(range(top, bottom + 1))
    return sorted(rows) == list(range(3, 9))


def expense_formula_results(book, cached, expected_sheets):
    grid = {sheet.title: {'cells': {cell.coordinate: {
        'type': cell.data_type, 'value': cell.value, 'formula': expense_cell_content(cell)[1] if cell.data_type == 'f' else None,
    } for cell in sheet._cells.values() if cell.value is not None}} for sheet in book}
    values = {}
    for name, expected in EXPENSE_TOTALS.items():
        if name not in book or name not in expected_sheets:
            continue
        values[name] = {}
        for address, total in expected.items():
            try:
                actual = evaluate(grid, name, address)[0] if grid[name]['cells'][address]['formula'] is not None else None
            except (KeyError, ValueError, TypeError, ZeroDivisionError, SyntaxError):
                actual = None
            saved_value = cached[name][address].value
            values[name][address] = dict(calculated=actual, cache=saved_value,
                                         correct=close(actual, total) and (saved_value is None or close(saved_value, total)))
    return values


def expense_chart_caches_match(chart, book, calculated):
    for references, caches in zip(chart['series'], chart['seriesCaches']):
        for reference, points in zip(references, caches):
            if not points:
                continue
            name, cells = sheet_ref(reference or '')
            if name not in book or not cells:
                return False
            left, top, right, bottom = range_boundaries(cells)
            count = (right - left + 1) * (bottom - top + 1)
            if len(points) != count or sorted(index for index, _ in points) != list(range(count)):
                return False
            values = [calculated.get(name, {}).get(cell.coordinate, {}).get('calculated', cell.value)
                      for row in book[name].iter_rows(min_col=left, min_row=top, max_col=right, max_row=bottom) for cell in row]
            for index, value in points:
                expected = values[index]
                if isinstance(expected, str):
                    matches = value == expected
                else:
                    try:
                        matches = expected is not None and close(float(value), expected)
                    except (TypeError, ValueError):
                        matches = False
                if not matches:
                    return False
    return True


def verify_expense_review(before, after, original):
    source, final = read_book(before), read_book(after)
    expected_sheets = EXPENSE_SHEETS if original else EXPENSE_SHEETS[:-1]
    objects, observed = expense_objects(before), expense_objects(after)
    states = {sheet.title: sheet.sheet_state for sheet in final}
    expected_states = {name: 'hidden' if not original and name == EXPENSE_HELPER else 'visible' for name in expected_sheets}
    values, styles, layouts = [], [], []
    for name in expected_sheets:
        if name not in source or name not in final:
            continue
        left, right = source[name], final[name]
        for position in sorted(set(left._cells) | set(right._cells)):
            old, new = left.cell(*position), right.cell(*position)
            location = f'{name}!{old.coordinate}'
            if expense_cell_content(old) != expense_cell_content(new) and (old.value is not None or new.value is not None):
                values.append(location)
            if not expense_style_matches(old, new, not original and name == EXPENSE_DETAIL and old.coordinate == 'G4'):
                styles.append(location)
        edited_layout = expense_sheet_layout(right)
        layouts.extend(f'{name}/{key}' for key, value in expense_sheet_layout(left).items() if value != edited_layout[key])
    calculated = expense_formula_results(final, read_book(after, values=True), expected_sheets)
    summary_charts = observed.get(EXPENSE_SUMMARY, {}).get('charts', [])
    checks = dict(sourceFixture=tuple(source.sheetnames) == EXPENSE_SHEETS,
                  sheetOrder=tuple(final.sheetnames) == expected_sheets,
                  sheetVisibility=states == expected_states,
                  originalValuesTypesAndFormulas=not values,
                  originalCellStyles=not styles, originalSheetLayout=not layouts,
                  formulaResults=all(cell['correct'] for sheet in calculated.values() for cell in sheet.values()),
                  chartCache=all(expense_chart_caches_match(chart, final, calculated) for chart in summary_charts))
    if original:
        def without_chart_caches(sheets):
            # A save may materialize caches. Their values are checked against the bound cells separately.
            return {name: obj | {'charts': [{k: v for k, v in chart.items() if k != 'seriesCaches'} for chart in obj['charts']]}
                    for name, obj in sheets.items()}
        checks['originalNativeObjects'] = without_chart_caches(objects) == without_chart_caches(observed)
    else:
        detail = observed.get(EXPENSE_DETAIL, {})
        notes = detail.get('notes', [])
        authors = {note['author'] for note in notes}
        checks['statusDropdown'] = expense_status_valid(detail.get('validations', []))
        checks['cellNotes'] = len(notes) == len(EXPENSE_NOTES) and {note['cell']: note['text'] for note in notes} == EXPENSE_NOTES \
            and len(authors) == 1 and all(author.strip() for author in authors)
        links = detail.get('links', [])
        checks['externalHyperlink'] = len(links) == 1 and links[0]['cell'] == 'G4' and links[0]['location'] is None \
            and links[0]['rel'] == ('hyperlink', EXPENSE_LINK, 'External') and links[0]['display'] in (None, '月结对账单')
        source_charts = objects.get(EXPENSE_SUMMARY, {}).get('charts', [])
        expected_series = [(f'{EXPENSE_SUMMARY}!B2', f'{EXPENSE_SUMMARY}!A3:A5', f'{EXPENSE_SUMMARY}!B3:B5')]
        checks['retargetedChart'] = len(summary_charts) == 1 and summary_charts[0]['series'] == expected_series
        checks['chartAppearance'] = len(source_charts) == len(summary_charts) == 1 and all(
            summary_charts[0][key] == source_charts[0][key] for key in ('title', 'legend', 'plots', 'geometry')) \
            and summary_charts[0]['seriesColors'] == source_charts[0]['seriesColors'][:1]
        changes = {EXPENSE_DETAIL: {'validations', 'notes', 'links'}, EXPENSE_SUMMARY: {'charts'}}
        checks['unrelatedNativeObjects'] = all(value == objects.get(name, {}).get(kind)
            for name, obj in observed.items() for kind, value in obj.items() if kind not in changes.get(name, ()))
    return checks, dict(sheets=states, valueOrFormulaDifferences=values, styleDifferences=styles,
                        layoutDifferences=layouts, calculated=calculated, nativeObjects=observed)


NUMBER = re.compile(r'(?:\d{1,3}(?:,\d{3})+|\d+)(?:\.\d+)?')


def dashboard_chart_facts(anchor, body):
    facts = expense_chart_facts(anchor, body)
    del facts['seriesCaches']
    del facts['legend']
    facts['valueAxes'] = [
        {'numberFormat': axis.xpath('string(c:numFmt/@formatCode)', namespaces=XLSX_NS) or None,
         'sourceLinked': axis.xpath('string(c:numFmt/@sourceLinked)', namespaces=XLSX_NS) in ('1', 'true'),
         'min': float(minimum) if (minimum := axis.xpath('string(c:scaling/c:min/@val)', namespaces=XLSX_NS)) else None,
         'max': float(maximum) if (maximum := axis.xpath('string(c:scaling/c:max/@val)', namespaces=XLSX_NS)) else None}
        for axis in body.findall('c:plotArea/c:valAx', XLSX_NS)]
    return facts


def dashboard_objects(file):
    with ZipFile(file) as package:
        workbook = open_xml(package, 'xl/workbook.xml')
        states = {node.get('name'): node.get('state', 'visible')
                  for node in workbook.findall('s:sheets/s:sheet', XLSX_NS)}
        parts = expense_sheet_parts(package)
        board = open_xml(package, parts['看板'])
        charts = expense_charts(package, parts['看板'], board, chart_facts=dashboard_chart_facts)
        sheet = open_xml(package, parts['明细'])
        styles = open_xml(package, 'xl/styles.xml')
        dxfs = styles.findall('s:dxfs/s:dxf', XLSX_NS)
        rules = []
        for region in sheet.xpath('//*[local-name()="conditionalFormatting"]'):
            refs = region.get('sqref') or region.xpath('string(./*[local-name()="sqref"])')
            for rule in region.xpath('./*[local-name()="cfRule"]'):
                dxf = rule.xpath('./*[local-name()="dxf"]')
                if not dxf and rule.get('dxfId') is not None:
                    dxf = [dxfs[int(rule.get('dxfId'))]]
                colors = dxf[0].xpath('.//*[local-name()="patternFill"][@patternType="solid"]/*[local-name()="fgColor"]/@rgb') if dxf else []
                rules.append(dict(ranges=sorted(refs.split()), type=rule.get('type'), operator=rule.get('operator'),
                                  priority=int(rule.get('priority')), stopIfTrue=rule.get('stopIfTrue') in ('1', 'true'),
                                  text=rule.get('text'), formulas=rule.xpath('./*[local-name()="f" or local-name()="formula"]/text()'),
                                  fill=[rgb[-6:].upper() for rgb in colors]))
        return dict(states=states, charts=charts, rules=sorted(rules, key=lambda rule: rule['priority']))


def verify_ops_dashboard(before, after, original):
    baseline, found = dashboard_objects(before), dashboard_objects(after)
    source, final = read_book(before), read_book(after)
    source_cached, final_cached = read_book(before, values=True), read_book(after, values=True)
    checks = dict(sheetInventory=source.sheetnames == final.sheetnames == ['看板', '明细', '参数'])
    expected_states = baseline['states'] | ({} if original else {'参数': 'veryHidden'})
    checks['sheetVisibility'] = expected_states == found['states'] == {sheet.title: sheet.sheet_state for sheet in final}
    changed_content, changed_style = [], []
    for name in source.sheetnames:
        if name not in final:
            continue
        left, right = source[name], final[name]
        for row, col in sorted(set(left._cells) | set(right._cells)):
            previous, actual = left.cell(row, col), right.cell(row, col)
            label = f'{name}!{previous.coordinate}'
            if expense_cell_content(previous) != expense_cell_content(actual):
                changed_content.append(label)
            if cell_style(previous) != cell_style(actual):
                changed_style.append(label)
    checks['cellValuesAndFormulas'] = not changed_content
    checks['cellStyles'] = not changed_style
    formulas = [cell.coordinate for cell in source['明细']['C'][2:] if cell.data_type == 'f' and '参数!' in expense_cell_content(cell)[1]]
    checks['parameterFormulaCaches'] = len(formulas) == 4 and '明细' in final and all(
        source_cached['明细'][addr].value is not None and source_cached['明细'][addr].value == final_cached['明细'][addr].value
        for addr in formulas)
    checks['oneChart'] = len(found['charts']) == len(baseline['charts']) == 1 and len(final['看板']._charts) == 1
    chart = found['charts'][0] if found['charts'] else {}
    expected = baseline['charts'][0]
    checks['chartIdentityAndPlacement'] = all(chart.get(k) == expected[k] for k in ('title', 'geometry', 'plots', 'series'))
    checks['seriesFills'] = chart.get('seriesColors') == (expected['seriesColors'] if original else [['BFBFBF'], ['1F4E79']])
    axes = chart.get('valueAxes', [])
    checks['valueAxis'] = axes == expected['valueAxes'] if original else len(axes) == 1 and not axes[0]['sourceLinked'] and (
        axes[0]['numberFormat'] in ('0', '#,##0') and axes[0]['min'] == 0 and axes[0]['max'] == expected['valueAxes'][0]['max'])
    requested_rule = dict(ranges=['C3:C6'], type='cellIs', operator='lessThan', priority=1, stopIfTrue=False,
                          text=None, formulas=['0.85'], fill=['FFC000'])
    checks['conditionalFormats'] = found['rules'] == (baseline['rules'] if original else [requested_rule])
    return checks, found | dict(changedContent=changed_content, changedStyle=changed_style, parameterFormulas=formulas)


def numbers(text):
    return Counter(n.replace(',', '') for n in NUMBER.findall(text))


def style_name(style):
    return style.name.casefold()


def paragraph_state(paragraphs):
    return [(p.text, style_name(p.style), p.alignment,
             [(char, r.bold, r.italic, r.underline, r.font.name, r.font.size, str(r.font.color.rgb))
              for r in p.runs for char in r.text]) for p in paragraphs]


def tables(doc):
    return [(style_name(t.style), [c.width for c in t.columns],
             [[(c.width, paragraph_state(c.paragraphs)) for c in row.cells] for row in t.rows]) for t in doc.tables]


def heading_format(doc):
    style = next(s for s in doc.styles if style_name(s) == 'heading 1')
    fonts = style.element.xpath('./w:rPr/w:rFonts')
    return (style.font.size.pt if style.font.size else None, style.font.name,
            fonts[0].get(qn('w:eastAsia')) if fonts else None, str(style.font.color.rgb), style.font.bold)


def verify_word(scenario, before, after, original, font):
    source, final = Document(before), Document(after)
    def sections(doc):
        return [tuple(getattr(s, attr) for attr in ('page_width', 'page_height', 'top_margin', 'bottom_margin',
                                                   'left_margin', 'right_margin')) for s in doc.sections]
    checks = dict(tableUnchanged=tables(source) == tables(final), sectionsUnchanged=sections(source) == sections(final))
    source_format, final_format = heading_format(source), heading_format(final)
    root = final.element
    fields = [n.text for n in root.xpath('.//w:instrText') if n.text and n.text.lstrip().startswith('TOC ')]
    comments = [(c.author, c.text) for c in final.comments]
    facts = dict(paragraphs=[p.text for p in final.paragraphs], toc=fields, comments=comments, headingFormat=final_format)
    if original or scenario == 'docx-structure':
        checks['body'] = paragraph_state(source.paragraphs) == paragraph_state(final.paragraphs)
    if original:
        checks['headingStyle'] = source_format == final_format
        checks['originalFieldsAndComments'] = not fields and not comments and not root.xpath('.//w:commentRangeStart | .//w:bookmarkStart')
        checks['bodyOrder'] = [n.tag for n in source.element.body] == [n.tag for n in root.body]
    elif scenario == 'docx-structure':
        checks['headingStyle'] = final_format == (16, font or source_format[1], font or source_format[2], *source_format[3:])
        position = next((i for i, n in enumerate(root.body) if any(x.text in fields for x in n.iter(qn('w:instrText')))), -1)
        checks['nativeTOC'] = len(fields) == 1 and position == 1 and (
            {n.get(qn('w:fldCharType')) for n in root.body[position].iter(qn('w:fldChar'))} >= {'begin', 'separate', 'end'})
        facts['anchors'] = []
        for start in root.xpath('.//w:commentRangeStart'):
            anchor = []
            for n in start.xpath('following::w:t | following::w:commentRangeEnd', namespaces={'w': root.nsmap['w']}):
                if n.tag == qn('w:commentRangeEnd') and n.get(qn('w:id')) == start.get(qn('w:id')):
                    break
                if n.tag == qn('w:t'):
                    anchor.append(n.text or '')
            facts['anchors'].append(''.join(anchor))
        quote = next(p.text for p in source.paragraphs if '服务器费用' in p.text)
        checks['comment'] = (len(comments) == 1 and bool(comments[0][0]) and comments[0][1] == '请财务确认金额'
                             and facts['anchors'] == [quote])
    else:
        before_body = '\n'.join(p.text for p in source.paragraphs if style_name(p.style) == 'normal')
        after_body, summary = [], []
        tail = False
        for part in root.body:
            if part.tag == qn('w:tbl'):
                tail = True
            if part.tag != qn('w:p'):
                continue
            text = ''.join(n.text or '' for n in part.iter(qn('w:t')))
            if tail and text.strip() and not re.fullmatch(r'(?:[六七八]、)?(?:总结|小结|结语)[:：]?', text.strip()):
                summary.append(text)
            elif not tail and any(p._p is part and style_name(p.style) == 'normal' for p in final.paragraphs):
                after_body.append(text)
        body_text, summary_text = '\n'.join(after_body), '\n'.join(summary)
        missing = numbers(before_body) - numbers(body_text)
        before_body = re.sub(r'\s', '', before_body)
        body_text = re.sub(r'\s', '', body_text)
        summary_text = re.sub(r'\s', '', summary_text)
        facts.update(sourceChars=len(before_body), bodyChars=len(body_text), summaryChars=len(summary_text),
                     summary=summary_text, missingNumbers=list(missing.elements()))
        checks.update(nearHalf=0.4 <= len(body_text) / len(before_body) <= 0.6,
                      numbersPreserved=not missing, summaryAtEnd=bool(summary_text),
                      summaryLength=80 <= len(summary_text) <= 120)
    return checks, facts


def notes(slide):
    return slide.notes_slide.notes_text_frame.text if slide.has_notes_slide and slide.notes_slide.notes_text_frame else ''


def slide_text(slide):
    text = [s.text for s in slide.shapes if s.has_text_frame and s.text]
    text.extend(c.text for s in slide.shapes if s.has_table for c in s.table.iter_cells() if c.text)
    return text


def transition(slide):
    # The first transition is the primary mc:Choice; later ones are fallbacks for older readers.
    found = slide._element.xpath('.//p:transition')
    if not found:
        return None
    node = found[0]
    return dict(effects=[etree.QName(child).localname + ''.join(f' {etree.QName(k).localname}={v}' for k, v in sorted(child.attrib.items()))
                         for child in node],
                duration=node.get('{http://schemas.microsoft.com/office/powerpoint/2010/main}dur'),
                advanceOnClick=node.get('advClick', '1') != '0', advanceAfter=node.get('advTm'))


def verify_transitions(source, final):
    found = [transition(slide) for slide in final.slides]
    slides = list(final.slides)
    timed = [t for t in found[:-1] if t]
    return dict(slideCount=len(slides) == len(source.slides),
                originalText=[slide_text(s) for s in slides] == [slide_text(s) for s in source.slides],
                originalNotes=[notes(s) for s in slides] == [notes(s) for s in source.slides],
                coverPushFromBottom=bool(found[0]) and found[0]['effects'] == ['push dir=u'],
                othersFade=all(t and len(t['effects']) == 1 and t['effects'][0].startswith('fade') for t in found[1:]),
                oneSecond=all(t and t['duration'] == '1000' for t in found),
                clickToAdvance=len(timed) == len(found) - 1 and all(t['advanceOnClick'] and t['advanceAfter'] is None for t in timed),
                lastAutoAdvance=bool(found[-1]) and found[-1]['advanceAfter'] == '10000'), dict(transitions=found)


def client_review_facts(deck):
    from math import cos, radians, sin

    size = deck._element.find('{http://schemas.openxmlformats.org/presentationml/2006/main}sldSz')
    width, height = int(size.get('cx')), int(size.get('cy'))
    slides, outside = [], []
    for page, slide in enumerate(deck.slides, 1):
        title = slide.shapes.title
        slides.append(dict(title=title.text if title is not None else None, layout=slide.slide_layout.name,
                           text=slide_text(slide), notes=notes(slide)))
        for shape in slide.shapes:
            x, y, w, h = shape.left, shape.top, shape.width, shape.height
            if None not in (x, y, w, h):
                angle = radians(shape.rotation)
                dx = (abs(cos(angle)) * w + abs(sin(angle)) * h - w) / 2
                dy = (abs(sin(angle)) * w + abs(cos(angle)) * h - h) / 2
                if min(x, y, w, h) >= 0 and x - dx >= -1e-6 and y - dy >= -1e-6 and x + w + dx <= width + 1e-6 and y + h + dy <= height + 1e-6:
                    continue
            outside.append([page, shape.name, [x, y, w, h]])
    return dict(size=[width, height], slides=slides, outside=outside)


def verify_client_review(source, final, original):
    from pptx.enum.shapes import PP_PLACEHOLDER

    before, after = client_review_facts(source), client_review_facts(final)
    old, new = before['slides'], after['slides']
    if original:
        return dict(slideCountAndOrder=[s['title'] for s in new] == [s['title'] for s in old],
                    notesRestored=[s['notes'] for s in new] == [s['notes'] for s in old],
                    layoutsRestored=[s['layout'] for s in new] == [s['layout'] for s in old],
                    sizeRestored=after['size'] == before['size'],
                    textRestored=[s['text'] for s in new] == [s['text'] for s in old]), after
    titles = ['标题页', '议程', '业绩概览', '问题与风险', '下一步计划']
    order = [s['title'] for s in new] == titles
    columns = []
    if order:
        columns = [shape for shape in final.slides[1].placeholders if shape.placeholder_format.type in
                   (PP_PLACEHOLDER.OBJECT, PP_PLACEHOLDER.BODY)]
        columns.sort(key=lambda shape: shape.left if shape.left is not None else -1)
    after['agendaColumns'] = [shape.text.splitlines() if shape.has_text_frame else [] for shape in columns]
    other_sentence = old[1]['notes'].splitlines()[1]
    return dict(slideCount=len(new) == 5, slideOrder=order, allSlidesHaveNotes=bool(new) and all(s['notes'].strip() for s in new),
                resultsNotes=order and '约 15%' in new[2]['notes'] and '约 12%' not in new[2]['notes']
                and other_sentence in new[2]['notes'].splitlines()
                and new[2]['notes'] == old[1]['notes'].replace('约 12%', '约 15%'),
                twoContentLayout=order and new[1]['layout'] == 'Two Content',
                agendaPlaceholders=len(columns) == 2 and columns[0].left is not None and columns[1].left is not None
                and columns[0].left < columns[1].left
                and after['agendaColumns'] == [['季度业绩', '交付风险', '下季度计划'], ['林悦', '周宁', '陈晨']],
                titleOnly=order and new[4]['layout'] == 'Title Only' and new[4]['title'] == old[3]['title'],
                widescreen=after['size'] == [12192000, 6858000], allShapesWithinSlide=not after['outside'],
                originalText=order and [new[i]['text'] for i in (0, 2, 3, 4)] == [s['text'] for s in old]), after


def contract_state(file):
    w = 'http://schemas.openxmlformats.org/wordprocessingml/2006/main'
    w14 = 'http://schemas.microsoft.com/office/word/2010/wordml'
    w15 = 'http://schemas.microsoft.com/office/word/2012/wordml'
    ns = {'w': w, 'w14': w14, 'w15': w15}
    with ZipFile(file) as package:
        body, comments, extended, settings, styles = [
            etree.fromstring(package.read(f'word/{name}.xml'))
            for name in ('document', 'comments', 'commentsExtended', 'settings', 'styles')]
    style_names = {s.get(qn('w:styleId')): s.find('w:name', ns).get(qn('w:val'))
                   for s in styles.findall('w:style', ns) if s.find('w:name', ns) is not None}
    extension = {c.get(f'{{{w15}}}paraId'): c for c in extended.findall('w15:commentEx', ns)}
    comment_ids = {c.xpath('./w:p[last()]/@w14:paraId', namespaces=ns)[0]: c.get(qn('w:id'))
                   for c in comments.findall('w:comment', ns)}
    threads = {}
    for c in comments.findall('w:comment', ns):
        para_id = c.xpath('./w:p[last()]/@w14:paraId', namespaces=ns)[0]
        ext = extension[para_id]
        parent = ext.get(f'{{{w15}}}paraIdParent')
        threads[c.get(qn('w:id'))] = dict(
            author=c.get(qn('w:author')), date=c.get(qn('w:date')),
            text='\n'.join(''.join(p.xpath('.//w:t/text()', namespaces=ns)) for p in c.findall('w:p', ns)),
            resolved=ext.get(f'{{{w15}}}done', '0') in ('1', 'true'),
            parent=comment_ids[parent] if parent is not None else None, markers=[])

    def semantic(node):
        tag = etree.QName(node).localname
        attrs = {k: v for k, v in node.attrib.items() if k != '{http://www.w3.org/XML/1998/namespace}space'}
        if tag in ('pStyle', 'rStyle'):
            attrs[qn('w:val')] = style_names[attrs[qn('w:val')]].casefold()
        children = [value for child in node if (value := semantic(child)) is not None]
        # Empty properties and runs added by the serializer carry no content or format.
        if not attrs and not children and not node.text and tag in ('pPr', 'pBdr', 'spacing', 'ind', 'rPr', 'r'):
            return None
        return [node.tag, attrs, node.text, children]

    revisions, paragraphs, orphan_markers = [], [], []
    tracked_tags = {'ins', 'del', 'moveFrom', 'moveTo', 'numberingChange', 'cellIns', 'cellDel', 'cellMerge'}
    for index, p in enumerate(body.findall('w:body/w:p', ns)):
        plain, rendered, original, markers = [], [], [], []
        for node in p.iter():
            tag = etree.QName(node).localname
            if tag in tracked_tags or tag.endswith('PrChange'):
                revisions.append(dict(
                    paragraph=index, type=tag, id=node.get(qn('w:id')), author=node.get(qn('w:author')),
                    date=node.get(qn('w:date')), at=len(''.join(plain)),
                    text=''.join(node.xpath('.//w:t/text() | .//w:delText/text()', namespaces=ns))))
            if tag in ('t', 'delText'):
                in_insert = bool(node.xpath('ancestor::w:ins', namespaces=ns))
                in_delete = tag == 'delText' or bool(node.xpath('ancestor::w:del', namespaces=ns))
                if not in_insert and not in_delete:
                    plain.append(node.text or '')
                if not in_delete:
                    rendered.append(node.text or '')
                if not in_insert:
                    original.append(node.text or '')
            if tag in ('commentRangeStart', 'commentRangeEnd', 'commentReference'):
                marker = [tag, index, len(''.join(rendered))]
                identity = node.get(qn('w:id'))
                if identity in threads:
                    threads[identity]['markers'].append(marker)
                    if threads[identity]['parent'] is None:
                        markers.append([tag, threads[identity]['author'], marker[2]])
                else:
                    orphan_markers.append([identity, *marker])
        paragraphs.append(dict(plain=''.join(plain), final=''.join(rendered), original=''.join(original),
                               properties=semantic(pr) if (pr := p.find('w:pPr', ns)) is not None else None,
                               runs=[value for r in p.findall('w:r', ns) if r.find('w:commentReference', ns) is None
                                     and (value := semantic(r)) is not None], markers=markers))
    track = settings.find('w:trackRevisions', ns)
    # The converter emits explicit range markers for replies. Both encodings
    # refer to the same anchor only if the markers coincide with the parent.
    for value in threads.values():
        if value['parent'] is not None and not value['markers']:
            value['markers'] = threads[value['parent']]['markers']
    return dict(tracking=track is not None and track.get(qn('w:val'), 'true') in ('1', 'true', 'on'),
                revisions=revisions, paragraphs=paragraphs, orphanMarkers=orphan_markers,
                bodyStructure=[etree.QName(n).localname for n in body.find('w:body', ns)],
                extendedComplete=len(extension) == len(extended) == len(comment_ids) == len(threads),
                comments=[dict(value, parent=threads[value['parent']]['text'] if value['parent'] is not None else None)
                          for value in sorted(threads.values(), key=lambda value: value['text'])])


def verify_contract_review(before, after, original, revision_author):
    source, final = contract_state(before), contract_state(after)
    base, actual = source['paragraphs'], final['paragraphs']
    old = {c['text']: c for c in source['comments']}
    new = {c['text']: c for c in final['comments']}
    own = '回传前复和接口文档清单。'
    client = '验收意见可以通过电子邮件出具吗？'
    reply = '可以，发送到合同载明的邮箱即可。'
    outdated = '此条待财务确认'
    corrected = '回传前复核接口文档清单。'
    checks = dict(paragraphCount=len(base) == len(actual),
                  bodyStructure=source['bodyStructure'] == final['bodyStructure'],
                  trackRevisions=final['tracking'] == (source['tracking'] if original else True),
                  commentReferences=not final['orphanMarkers'] and final['extendedComplete'])
    if not checks['paragraphCount']:
        return checks, final
    payment = next(i for i, p in enumerate(base) if '30日内支付服务费' in p['plain'])
    confidentiality, liability = [r['paragraph'] for r in source['revisions']]
    finance = old[outdated]['markers'][0][1]
    changed = {payment, confidentiality, liability, finance}
    checks['untouchedParagraphs'] = all(p == actual[i] for i, p in enumerate(base) if i not in changed)
    checks['paragraphProperties'] = [p['properties'] for p in base] == [p['properties'] for p in actual]
    if original:
        # Revision and comment package IDs may be reassigned by the native editor at serialization.
        semantic_revisions = lambda state: [{k: v for k, v in r.items() if k != 'id'} for r in state['revisions']]
        checks.update(revisionsRestored=semantic_revisions(source) == semantic_revisions(final),
                      commentsRestored=source['comments'] == final['comments'], paragraphsRestored=base == actual)
    else:
        revisions = final['revisions']
        prefix, suffix = base[payment]['plain'].split('30')
        checks.update(
            paymentPair=len(revisions) == 2 and len({r['id'] for r in revisions}) == 2
                and all(r['id'] is not None and r['paragraph'] == payment and r['author'] == revision_author
                        and r['at'] == len(prefix) and r['date'] for r in revisions)
                and {(r['type'], r['text']) for r in revisions} == {('ins', '45'), ('del', '30')},
            paymentText=actual[payment]['plain'] == prefix + suffix
                and actual[payment]['final'] == prefix + '45' + suffix and actual[payment]['original'] == base[payment]['plain'],
            decisionsPlainText=actual[confidentiality]['plain'] == base[confidentiality]['final']
                and actual[liability]['plain'] == base[liability]['original'],
            clientThread=new.get(client) == dict(old[client], resolved=True) and new.get(reply) == old[reply],
            outdatedCommentRemoved=outdated not in new and actual[finance] == dict(base[finance], markers=[]),
            ownCommentEdited=new.get(corrected) == dict(old[own], text=corrected),
            otherCommentsRemain=len(final['comments']) == 3 and set(new) == {client, reply, corrected})
    return checks, final


def verify_kickoff_process(before, after, final, original):
    from fractions import Fraction
    from math import cos, radians, sin

    source = Presentation(before)
    if len(final.slides) != 3:
        return dict(threeSlides=False), dict(slideCount=len(final.slides))

    page_checks = dict(canvas=(source.slide_width, source.slide_height) == (final.slide_width, final.slide_height),
                       notes=[notes(s) for s in source.slides] == [notes(s) for s in final.slides])

    def authored_slides(left, right):
        # Compare authored slide trees in order, including every original object and its format.
        # Stock theme, printer settings and empty notes packages are outside the slide comparison.
        for parts, deck in ((left, source), (right, final)):
            slides = [parts[str(slide.part.partname).lstrip('/')] for slide in deck.slides]
            parts.clear()
            for index, (root, links) in enumerate(slides, 1):
                parts[f'ppt/slides/slide{index}.xml'] = (root, [link for link in links if link[0] != 'notesSlide'])

    if original:
        differences = pptx_restoration_differences(before, after, project=authored_slides)
        return dict(originalSlidesRestored=not differences, **page_checks), dict(differences=differences)

    def preset(shape):
        return next(iter(shape.xpath('./p:spPr/a:prstGeom/@prst')), None)

    def text(shape):
        return ''.join(shape.xpath('./p:txBody//a:t/text()'))

    def points(transform, tag, attrs):
        point = transform.find(A + tag)
        return tuple(int(point.get(key)) for key in attrs)

    def region(transform, offset='off', extent='ext'):
        return points(transform, offset, ('x', 'y')) + points(transform, extent, ('cx', 'cy'))

    def transform(shape):
        return shape.find('p:spPr/a:xfrm', NS)

    def flip(node, axis):
        return node.get('flip' + axis) in ('1', 'true')

    def endpoints(node, block_arrow=False):
        x, y, w, h = region(node)
        dx = -w if flip(node, 'H') else w
        dy = 0 if block_arrow else -h if flip(node, 'V') else h
        angle = radians(int(node.get('rot', '0')) / 60000)
        vx, vy = cos(angle) * dx - sin(angle) * dy, sin(angle) * dx + cos(angle) * dy
        cx, cy = x + w / 2, y + h / 2
        return ((cx - vx / 2, cy - vy / 2), (cx + vx / 2, cy + vy / 2))

    def overlap(a, b):
        return (max(0, min(a[0]+a[2], b[0]+b[2]) - max(a[0], b[0]))
                * max(0, min(a[1]+a[3], b[1]+b[3]) - max(a[1], b[1])))

    labels = ('需求确认', '方案设计', '上线验收')
    tree = final.slides[1]._element.cSld.spTree
    groups = tree.xpath('./p:grpSp')
    stars = [shape for shape in tree if preset(shape) == 'star5']
    returns = [shape for shape in tree if text(shape) == '返回']
    original_steps = [region(transform(next(shape for shape in source.slides[1]._element.cSld.spTree if text(shape) == label))) for label in labels]
    members = groups[0].xpath('./p:sp | ./p:cxnSp | ./p:grpSp | ./p:pic | ./p:graphicFrame') if len(groups) == 1 else []
    steps = [next((shape for shape in members if text(shape) == label and preset(shape) == 'rect'), None) for label in labels]
    arrows = [shape for shape in members if preset(shape) in ('line', 'straightConnector1', 'rightArrow')]
    checks = dict(threeSlides=True, **page_checks, exactGroup=len(groups) == 1 and len(members) == 5 and len(arrows) == 2 and all(s is not None for s in steps),
                  absoluteStepBounds=False, arrowsConnectNeighbours=False, milestone=False, returnFlipped=False)
    bounds, links = [], []
    if checks['exactGroup']:
        g = groups[0].find('p:grpSpPr/a:xfrm', NS)
        gx, gy, gw, gh = region(g)
        ox, oy, ow, oh = region(g, 'chOff', 'chExt')
        if ow and oh and not flip(g, 'H') and not flip(g, 'V') and int(g.get('rot', '0')) == 0:
            sx, sy = Fraction(gw, ow), Fraction(gh, oh)
            def absolute(x, y):
                return gx + (x-ox)*sx, gy + (y-oy)*sy
            for shape in steps:
                x, y, w, h = region(transform(shape))
                bounds.append((*absolute(x, y), w*sx, h*sy))
            checks['absoluteStepBounds'] = all(abs(x-y) <= 1 for a, b in zip(bounds, original_steps) for x, y in zip(a, b))
            for arrow in arrows:
                head = arrow.xpath('./p:spPr/a:ln/a:headEnd/@type')
                tail = arrow.xpath('./p:spPr/a:ln/a:tailEnd/@type')
                ends = tuple(absolute(*point) for point in endpoints(transform(arrow), preset(arrow) == 'rightArrow'))
                if preset(arrow) == 'rightArrow' or tail and tail[0] != 'none':
                    links.append(ends)
                elif head and head[0] != 'none':
                    links.append(ends[::-1])
            def connects(link, left, right):
                (x1, y1), (x2, y2) = link
                edge, next_edge = left[0]+left[2], right[0]
                near = (next_edge-edge) / 3
                return (edge-1 <= x1 < x2 <= next_edge+1 and x1-edge <= near and next_edge-x2 <= near
                        and left[1] <= y1 <= left[1]+left[3] and right[1] <= y2 <= right[1]+right[3])
            checks['arrowsConnectNeighbours'] = len(links) == 2 and all(connects(link, left, right)
                for link, left, right in zip(sorted(links), original_steps, original_steps[1:]))
    if len(stars) == 1:
        x, y, w, h = star = region(transform(stars[0]))
        mx, my, mw, mh = original_steps[-1]
        gap = max(mx-x-w, x-mx-mw, 0, my-y-h, y-my-mh)
        checks['milestone'] = w > 0 and h > 0 and gap <= mh and overlap(star, (mx, my, mw, mh)) * 2 <= w*h
    if len(returns) == 1:
        old = next(shape for shape in source.slides[1]._element.cSld.spTree if text(shape) == '返回')
        node = transform(returns[0])
        checks['returnFlipped'] = (preset(returns[0]) == 'leftArrow' and flip(node, 'H') and not flip(node, 'V')
                                   and region(node) == region(transform(old)))

    def project(left, right):
        # Remove only the requested deltas; compare the remaining entire package semantically.
        authored_slides(left, right)
        path = 'ppt/slides/slide2.xml'
        old = left[path][0].find('p:cSld/p:spTree', NS)
        new = right[path][0].find('p:cSld/p:spTree', NS)
        if not all(checks.values()):
            return
        group = new.find(P + 'grpSp')
        new.remove(group)
        def node_text(shape):
            return ''.join(node.text or '' for node in shape.findall('p:txBody/a:p/a:r/a:t', NS))
        for index, label, box in zip((list(old).index(next(shape for shape in old if node_text(shape) == label)) for label in labels), labels, bounds):
            shape = next(node for node in group if node_text(node) == label)
            offset, extent = transform(shape).find(A + 'off'), transform(shape).find(A + 'ext')
            for item, key, value in zip((offset, offset, extent, extent), ('x', 'y', 'cx', 'cy'), box):
                item.set(key, str(round(value)))
            new.insert(index, shape)
        new.remove(next(shape for shape in new if shape.find('p:spPr/a:prstGeom', NS) is not None
                        and shape.find('p:spPr/a:prstGeom', NS).get('prst') == 'star5'))
        transform(next(shape for shape in new if node_text(shape) == '返回')).attrib.pop('flipH')

    differences = pptx_restoration_differences(before, after, project=project)
    checks['allOtherContentUnchanged'] = not differences
    return checks, dict(stepBounds=[[float(v) for v in box] for box in bounds], arrowEndpoints=links, differences=differences)
def verify_weekly_status(before, after, final, original):
    source = Presentation(before)
    if len(final.slides) != 3:
        return dict(threeSlides=False), dict(slideCount=len(final.slides))

    def bounds(shape):
        return tuple(int(getattr(shape, name)) for name in ('left', 'top', 'width', 'height'))

    def default_table_style(file):
        with ZipFile(file) as package:
            return etree.fromstring(package.read('ppt/tableStyles.xml')).get('def')

    def semantic_slides(left, right, project=None):
        def authored(a, b):
            for parts, deck, file in ((a, source, left), (b, final, right)):
                default = default_table_style(file)
                slides = [parts[str(slide.part.partname).lstrip('/')] for slide in deck.slides]
                parts.clear()
                for i, (root, links) in enumerate(slides, 1):
                    for prop in root.iter(A + 'tblPr'):
                        for key in ('bandCol', 'firstCol', 'lastCol', 'firstRow', 'lastRow', 'bandRow'):
                            if prop.get(key) in ('0', 'false'):
                                prop.attrib.pop(key)
                        style = prop.find(A + 'tableStyleId')
                        if style is not None and style.text == default and not len(style) and not style.attrib:
                            prop.remove(style)
                    for cell in root.iter(A + 'tc'):
                        tx = cell.find(A + 'txBody')
                        style = tx.find(A + 'lstStyle')
                        if style is not None and not len(style) and not style.attrib and not (style.text or '').strip():
                            tx.remove(style)
                    parts[f'ppt/slides/slide{i}.xml'] = (root, [link for link in links if link[0] != 'notesSlide'])
            if project:
                project(a, b)
        return pptx_restoration_differences(left, right, project=authored)

    def outside_target(a, b):
        for parts in (a, b):
            root = parts.pop('ppt/slides/slide2.xml')[0]
            tree = root.find('p:cSld/p:spTree', NS)
            for child in list(tree):
                if child.tag == P + 'graphicFrame':
                    tree.remove(child)
                elif ''.join(t.text or '' for t in child.iter(A + 't')).startswith('本周提示：'):
                    transform = child.find('p:spPr/a:xfrm', NS)
                    transform.remove(transform.find(A + 'off'))
            parts['ppt/slides/slide2.xml'] = (root, [])

    checks = dict(threeSlides=True, canvas=(source.slide_width, source.slide_height) == (final.slide_width, final.slide_height),
                  notes=[notes(slide) for slide in source.slides] == [notes(slide) for slide in final.slides],
                  tableStyleDefaults=default_table_style(before) == default_table_style(after))
    diffs = semantic_slides(before, after, None if original else outside_target)
    checks['authoredSlidesRestored' if original else 'otherSlidesAndObjectsUnchanged'] = not diffs
    if original:
        return checks, dict(differences=diffs)
    shapes = final.slides[1].shapes
    tables = [shape for shape in shapes if shape.has_table]
    checks['singleNativeTable'] = len(tables) == 1
    if not checks['singleNativeTable']:
        return checks, dict(differences=diffs)
    frame = tables[0]
    table = frame.table
    previous = next(shape.table for shape in source.slides[1].shapes if shape.has_table)
    grid = [[cell.text for cell in row.cells] for row in table.rows]
    wanted = [['第 47 周项目状态', '', '', '', ''], ['模块', '负责人', '进度', '状态', '备注'],
              ['登录', '林一', '100%', '已完成', ''], ['订单', '周敏', '75%', '进行中', '需求变更'],
              ['报表', '李岚', '60%', '进行中', ''], ['消息推送', '陈晨', '40%', '进行中', '']]
    checks['gridDimensions'] = len(table.rows) == 6 and len(table.columns) == 5 and all(len(r) == 5 for r in grid)
    checks['gridTexts'] = grid == wanted
    if not checks['gridDimensions']:
        return checks, dict(grid=grid, differences=diffs)
    merged = lambda node, key: node.get(key) in ('1', 'true')
    checks['nativeTitleMerge'] = (table.cell(0, 0)._tc.get('gridSpan') == '5'
        and all(merged(table.cell(0, c)._tc, 'hMerge') for c in range(1, 5))
        and all(int(table.cell(r, c)._tc.get('gridSpan', '1')) == 1 and int(table.cell(r, c)._tc.get('rowSpan', '1')) == 1
            and not merged(table.cell(r, c)._tc, 'hMerge') and not merged(table.cell(r, c)._tc, 'vMerge')
            for r in range(1, 6) for c in range(5)))
    borders = [table.cell(1, c)._tc.find('a:tcPr/a:lnB', NS) for c in range(5)]
    checks['headerBorders'] = all(line is not None and line.get('w') == '19050'
        and line.xpath('a:solidFill/a:srgbClr/@val', namespaces=NS) == ['1F4E79'] for line in borders)

    def runs(cell):
        result = []
        for node in cell._tc.xpath('a:txBody/a:p/a:r'):
            props = node.find(A + 'rPr')
            attrs = dict(props.attrib)
            for key in ('b', 'i'):
                attrs[key] = attrs.get(key) in ('1', 'true')
            result.append((node.findtext(A + 't'), attrs, [(child.tag, dict(child.attrib),
                           [(sub.tag, dict(sub.attrib)) for sub in child]) for child in props]))
        return result

    checks['originalCellRuns'] = all(runs(previous.cell(r, c)) == runs(table.cell(r + 1, c))
                                    for r in range(4) for c in range(4))

    def font_sizes(cell):
        # Compare the sizes in use, not how often the run and end-of-paragraph marks repeat them.
        return sorted({int(s) for s in cell._tc.xpath('a:txBody/a:p/a:r/a:rPr/@sz | a:txBody/a:p[not(a:r)]/a:endParaRPr/@sz')})

    checks['neighbourFontSizes'] = (all(font_sizes(table.cell(5, c)) == font_sizes(table.cell(4, c)) != [] for c in range(4))
        and all(font_sizes(table.cell(r, 4)) == font_sizes(table.cell(r, 3)) != [] for r in range(1, 6)))
    caption = next((shape for shape in shapes if shape.has_text_frame and shape.text.startswith('本周提示：')), None)
    x, y, w, h = bounds(frame)
    table_bottom = y + max(h, sum(row.height for row in table.rows))
    table_right = x + max(w, sum(col.width for col in table.columns))
    checks['tableFrameFits'] = x >= 0 and y >= 0 and table_right <= final.slide_width and table_bottom <= final.slide_height
    checks['captionFitsBelow'] = False
    if caption is not None:
        cx, cy, cw, ch = bounds(caption)
        checks['captionFitsBelow'] = cy >= table_bottom and cx >= 0 and cx + cw <= final.slide_width and cy + ch <= final.slide_height
    return checks, dict(grid=grid, tableBounds=[x, y, w, h], differences=diffs)


def verify_launch_text_polish(before, after, final, original):
    from xml.etree import ElementTree as ET

    source = Presentation(before)
    if len(final.slides) != 3:
        return {'threeSlides': False}, {'slideCount': len(final.slides)}
    checks = {'threeSlides': True, 'sameCanvas': (source.slide_width, source.slide_height) == (final.slide_width, final.slide_height),
              'sameNotes': [notes(s) for s in source.slides] == [notes(s) for s in final.slides]}
    targets = {1: ('Product highlights',), 2: ('Emission label', 'Source footnote')}

    def project(left, right):
        for parts, deck in ((left, source), (right, final)):
            slides = [parts[str(slide.part.partname).lstrip('/')] for slide in deck.slides]
            parts.clear()
            for index, (root, links) in enumerate(slides):
                for shape in root.findall('p:cSld/p:spTree/p:sp', NS):
                    name = shape.find('p:nvSpPr/p:cNvPr', NS).get('name')
                    if not original and name in targets.get(index, ()):
                        shape.remove(shape.find('p:txBody', NS))
                parts[f'ppt/slides/slide{index + 1}.xml'] = (root, [link for link in links if link[0] != 'notesSlide'])

    differences = pptx_restoration_differences(before, after, project=project)
    checks['allSlidesRestored' if original else 'allOtherContentUnchanged'] = not differences
    if original:
        return checks, {'differences': differences}
    old, new = [{shape.name: shape.text_frame for index in targets for shape in deck.slides[index].shapes
                 if shape.has_text_frame and shape.name in targets[index]} for deck in (source, final)]
    checks['targetTextBoxesPresent'] = set(new) == set(old)
    if not checks['targetTextBoxesPresent']:
        return checks, {'differences': differences, 'boxes': list(new)}

    def tree(node, ignore=()):
        if node is None:
            return None
        attrs = {k: v for k, v in node.attrib.items() if k not in ignore and (k != 'smtClean' or 'smtId' in node.attrib)}
        if node.tag == A + 'endParaRPr' and not attrs and not len(node):
            return None
        for key in ('b', 'i'):
            if attrs.get(key) in ('true', 'false'):
                attrs[key] = {'true': '1', 'false': '0'}[attrs[key]]
        return node.tag, attrs, node.text if node.tag == A + 't' else None, [tree(child) for child in node]

    def run_styles(p, ignore=()):
        return [tree(r._r.find(A + 'rPr'), ignore) for r in p.runs for _ in r.text]

    def para_properties(p, ignore):
        node = p._p.find(A + 'pPr')
        if node is None:
            return None
        node = ET.fromstring(etree.tostring(node))
        for child in list(node):
            if child.tag in ignore or child.tag == A + 'defRPr' and not child.attrib and not len(child):
                node.remove(child)
        return tree(node) if len(node) or node.attrib else None

    def body_properties(frame, ignore=(), ignore_fit=False):
        raw = frame._txBody.bodyPr
        attrs = dict(raw.attrib)
        for key, default in {'lIns': '91440', 'rIns': '91440', 'tIns': '45720', 'bIns': '45720', 'anchor': 't', 'wrap': 'square'}.items():
            attrs.setdefault(key, default)
        fit = {A + 'noAutofit', A + 'normAutofit', A + 'spAutoFit'}
        return {k: v for k, v in attrs.items() if k not in ignore}, [tree(child) for child in raw if not ignore_fit or child.tag not in fit]

    def exact_ranges(p, key, wanted):
        return [(r.text, r._r.find(A + 'rPr').get(key)) for r in p.runs
                if r._r.find(A + 'rPr') is not None and r._r.find(A + 'rPr').get(key) is not None] == wanted

    prior, body = [d['Product highlights'] for d in (old, new)]
    paragraphs = body.paragraphs
    checks['bulletTextUnchanged'] = [p.text for p in paragraphs] == [p.text for p in prior.paragraphs]
    checks['underlineOnlyRequestedRuns'] = len(paragraphs) == 3 and exact_ranges(paragraphs[1], 'u', [('30%', 'sng'), ('15 分钟', 'sng')])
    checks['bulletRunPropertiesPreserved'] = len(paragraphs) == 3 and all(
        run_styles(old_p) == run_styles(p, ('u',) if i == 1 else ()) for i, (old_p, p) in enumerate(zip(prior.paragraphs, paragraphs)))
    checks['bulletPropertiesUnchanged'] = len(paragraphs) == 3 and all(
        para_properties(old_p, ()) == para_properties(p, (A + 'lnSpc', A + 'spcAft'))
        and tree(old_p._p.find(A + 'endParaRPr')) == tree(p._p.find(A + 'endParaRPr'))
        for old_p, p in zip(prior.paragraphs, paragraphs))
    checks['bulletSpacing'] = len(paragraphs) == 3 and all(
        p._p.xpath('a:pPr/a:lnSpc/a:spcPct/@val') == ['120000'] and p._p.xpath('a:pPr/a:spcAft/a:spcPts/@val') == ['600']
        for p in paragraphs)
    bp = body._txBody.bodyPr
    margins = ('lIns', 'rIns', 'tIns', 'bIns')
    checks['boxMarginsAnchorAndAutofit'] = all(bp.get(k) == '182880' for k in margins) and bp.get('anchor') == 'ctr' and bp.find(A + 'normAutofit') is not None
    checks['boxWrapAndOtherPropertiesUnchanged'] = body_properties(prior, (*margins, 'anchor'), True) == body_properties(body, (*margins, 'anchor'), True)

    old_emission, emission = [d['Emission label'] for d in (old, new)]
    runs = emission.paragraphs[0].runs
    lowered = [(r.text, int(r._r.find(A + 'rPr').get('baseline', '0'))) for r in runs if r._r.find(A + 'rPr') is not None and r._r.find(A + 'rPr').get('baseline') is not None]
    checks['onlyChemicalTwoIsSubscript'] = len(lowered) == 1 and lowered[0][0] == '2' and lowered[0][1] < 0 and runs[0].text == 'CO'
    checks['emissionTextAndOtherPropertiesUnchanged'] = (len(emission.paragraphs) == 1 and emission.text == old_emission.text
        and run_styles(old_emission.paragraphs[0]) == run_styles(emission.paragraphs[0], ('baseline',))
        and para_properties(old_emission.paragraphs[0], ()) == para_properties(emission.paragraphs[0], ())
        and body_properties(old_emission) == body_properties(emission))
    old_footnote, footnote = [d['Source footnote'] for d in (old, new)]
    checks['oldFootnoteStruck'] = (footnote.paragraphs[0].text == old_footnote.text
        and exact_ranges(footnote.paragraphs[0], 'strike', [(old_footnote.text, 'sngStrike')])
        and run_styles(old_footnote.paragraphs[0]) == run_styles(footnote.paragraphs[0], ('strike',))
        and para_properties(old_footnote.paragraphs[0], ()) == para_properties(footnote.paragraphs[0], ())
        and body_properties(old_footnote) == body_properties(footnote))
    checks['newFootnoteInSameBox'] = (len(footnote.paragraphs) == 2
        and footnote.paragraphs[1].text == '*数据来自第三方检测机构（2026 年 10 月）'
        and not footnote.paragraphs[1]._p.xpath('a:r/a:rPr/@strike[. = "sngStrike" or . = "dblStrike"]'))
    return checks, {'differences': differences, 'bullets': [p.text for p in paragraphs], 'bodyProperties': dict(bp.attrib),
                    'emissionBaselines': lowered, 'footnote': footnote.text}


def pptx_business_parts(left, right):
    # The editor materializes empty notes pages and changes printer/view defaults.
    # Check notes text separately and compare the full slide, master, layout and theme trees.
    for parts in (left, right):
        notes_themes = {link[1] for name, (_, links) in parts.items() if name.startswith('ppt/notesMasters/')
                        for link in links if link[0] == 'theme'}
        for name in tuple(parts):
            if name in notes_themes or name.startswith(('ppt/notesMasters/', 'ppt/notesSlides/', 'ppt/printerSettings/')) or name == 'ppt/presProps.xml':
                del parts[name]
            else:
                root, links = parts[name]
                links[:] = [link for link in links if link[0] not in ('notesSlide', 'notesMaster', 'printerSettings') and link[1] not in notes_themes]
                if name == 'ppt/presentation.xml':
                    for node in list(root):
                        if node.tag in (P + 'notesSz', P + 'notesMasterIdLst'):
                            root.remove(node)


def verify_qbr_rebrand(before, after, final, original):
    import ast
    from PIL import Image

    source = Presentation(before)
    with ZipFile(after) as package:
        theme = etree.fromstring(package.read('ppt/theme/theme1.xml'))
        master = etree.fromstring(package.read('ppt/slideMasters/slideMaster1.xml'))
    checks = {'fourSlides': len(final.slides) == len(source.slides) == 4,
              'sameSlideSize': (source.slide_width, source.slide_height) == (final.slide_width, final.slide_height),
              'sameSpeakerNotes': [notes(s) for s in source.slides] == [notes(s) for s in final.slides],
              'slideOrder': [slide.slide_id for slide in source.slides] == [slide.slide_id for slide in final.slides]}

    if original:
        differences = pptx_restoration_differences(before, after, project=pptx_business_parts)
        return checks | {'entireDeckRestored': not differences}, {'differences': differences}

    fonts = {group: {slot: theme.xpath(f'//a:{group}Font/a:{slot}/@typeface', namespaces=NS)
                     for slot in ('latin', 'ea')} for group in ('major', 'minor')}
    checks['themeFonts'] = fonts == {'major': {'latin': ['Arial'], 'ea': ['思源黑体']},
                                     'minor': {'latin': ['Arial'], 'ea': ['思源宋体']}}
    title = master.find('p:txStyles/p:titleStyle/a:lvl1pPr/a:defRPr', NS)
    base = 'p:cSld/p:spTree'
    checks['masterTitleStyle'] = (title is not None and title.get('b') == '1'
                                  and title.xpath('a:solidFill/a:srgbClr/@val', namespaces=NS) == ['1F3864'])
    checks['oldDraftRemoved'] = '草稿' not in master.xpath(f'{base}/p:sp/p:txBody//a:t/text()', namespaces=NS)
    pictures = [shape for shape in final.slide_masters[0].shapes if shape._element.tag == P + 'pic']
    checks['exactlyOneMasterPicture'] = len(pictures) == 1
    logo = before.with_name('青禾新标志.png')
    with Image.open(logo) as image:
        ratio = image.width / image.height
    picture = pictures[0] if checks['exactlyOneMasterPicture'] else None
    checks['logoBytes'] = picture is not None and picture.image.blob == logo.read_bytes()
    checks['logoSizeAndPosition'] = picture is not None and (
        abs(picture.width / 900000 - 1) <= .10 and abs((picture.width / picture.height) / ratio - 1) <= .02
        and final.slide_width / 2 <= picture.left <= final.slide_width - picture.width
        and final.slide_height / 2 <= picture.top <= final.slide_height - picture.height)
    checks['noSlidePicture'] = all(not slide.shapes._spTree.findall(P + 'pic') for slide in final.slides)
    checks['explicitArial'] = checks['fourSlides'] and final.slides[3].shapes.title.text_frame.paragraphs[0].runs[0].font.name == 'Arial'

    def project(left, right):
        pptx_business_parts(left, right)
        font_path, master_path = 'ppt/theme/theme1.xml', 'ppt/slideMasters/slideMaster1.xml'
        for parts in (left, right):
            theme, _ = parts[font_path]
            for group in ('major', 'minor'):
                for slot in ('latin', 'ea'):
                    font = theme.find(f'.//a:{group}Font/a:{slot}', NS)
                    if font is not None:
                        font.attrib.pop('typeface', None)
            root, links = parts[master_path]
            props = root.find('p:txStyles/p:titleStyle/a:lvl1pPr/a:defRPr', NS)
            if props is not None:
                props.attrib.pop('b', None)
                fill = props.find('a:solidFill', NS)
                if fill is not None:
                    props.remove(fill)
            tree = root.find(base, NS)
            for node in tree.findall('p:pic' if parts is right else 'p:sp', NS):
                if parts is left and [text.text for text in node.findall('.//a:t', NS)] != ['草稿']:
                    continue
                if parts is right:
                    link = ast.literal_eval(node.find('p:blipFill/a:blip', NS).get('{' + NS['r'] + '}embed'))
                    links.remove(link)
                    parts.pop(link[1])
                tree.remove(node)

    differences = pptx_restoration_differences(before, after, project=project)
    checks['allOtherPropertiesUnchanged'] = not differences
    return checks, {'fonts': fonts, 'differences': differences}


def verify_teambuilding(before, after, final, original):
    import ast
    from pptx.oxml.ns import _nsmap
    from office_round_ppt_semantics import A, P, R, empty

    def xpath(node, query):
        return etree.XPath(query, namespaces=_nsmap)(node)

    source = Presentation(before)
    if len(final.slides) != 3 or [len(s.shapes) for s in final.slides] != [2, 6, 3]:
        return dict(originalSlideAndObjectCounts=False), dict(slides=len(final.slides))
    checks = dict(canvas=(source.slide_width, source.slide_height) == (final.slide_width, final.slide_height),
                  notes=[notes(s) for s in source.slides] == [notes(s) for s in final.slides])
    if original:
        differences = pptx_restoration_differences(before, after, project=pptx_business_parts)
        return checks | {'entireDeckRestored': not differences}, {'differences': differences}

    cover, flow, signup = final.slides
    bg = cover._element.xpath('p:cSld/p:bg/p:bgPr/a:blipFill/a:blip/@r:embed')
    expected = before.with_name('活动背景.png').read_bytes()
    checks['coverBackgroundBytes'] = len(bg) == 1 and cover.part.related_part(bg[0]).blob == expected
    gradients = [shape._element.xpath('p:spPr/a:gradFill') for shape in list(flow.shapes)[1:4]]
    checks['processGradients'] = all(len(fill) == 1 and xpath(fill[0], 'a:lin/@ang') == ['5400000']
        and xpath(fill[0], 'a:gsLst/a:gs/@pos') == ['0', '100000']
        and xpath(fill[0], 'a:gsLst/a:gs/a:srgbClr/@val') == ['4F81BD', '1F3864'] for fill in gradients)
    lines = [shape._element.xpath('p:spPr/a:ln')[0] for shape in list(flow.shapes)[4:]]
    checks['dashedForwardArrows'] = all(xpath(line, 'a:prstDash/@val') and xpath(line, 'a:prstDash/@val') != ['solid']
        and xpath(line, 'a:tailEnd/@type') and xpath(line, 'a:tailEnd/@type') != ['none']
        and all(shape.begin_x < shape.end_x for shape in list(flow.shapes)[4:]) for line in lines)
    shadow = signup.shapes[1]._element.xpath('p:spPr/a:effectLst/a:outerShdw')
    checks['softShadow'] = len(shadow) == 1 and abs(int(shadow[0].get('dist', 0)) - 50800) <= 5080 and int(shadow[0].get('blurRad', 0)) > 0 \
        and xpath(shadow[0], 'a:srgbClr/@val') == ['000000'] and any(abs(int(a) - 50000) <= 2500 for a in xpath(shadow[0], 'a:srgbClr/a:alpha/@val'))
    textbox = signup.shapes[2]._element.xpath('p:spPr/a:solidFill/a:srgbClr')
    checks['textboxFill'] = len(textbox) == 1 and textbox[0].get('val') == 'F2F2F2' \
        and any(abs(int(a) - 70000) <= 2000 for a in xpath(textbox[0], 'a:alpha/@val'))

    def project(left, right):
        for parts, deck in ((left, source), (right, final)):
            pages = [parts[str(slide.part.partname).lstrip('/')] for slide in deck.slides]
            for index, (root, links) in enumerate(pages, 1):
                authored = root.find(P + 'cSld')
                shapes = authored.find(P + 'spTree')
                if index == 1:
                    background = authored.find(P + 'bg')
                    if background is not None:
                        authored.remove(background)
                if index == 2:
                    for shape in list(shapes.iterfind(P + 'sp'))[1:4]:
                        props = shape.find(P + 'spPr')
                        for tag in ('solidFill', 'gradFill'):
                            element = props.find(A + tag)
                            if element is not None: props.remove(element)
                    for shape in shapes.iterfind(P + 'cxnSp'):
                        line = shape.find(P + 'spPr/' + A + 'ln')
                        for tag in ('prstDash', 'tailEnd'):
                            element = line.find(A + tag)
                            if element is not None: line.remove(element)
                if index == 3:
                    props = shapes.find(P + 'pic/' + P + 'spPr')
                    effects = props.find(A + 'effectLst')
                    outer = effects.find(A + 'outerShdw') if effects is not None else None
                    if outer is not None:
                        effects.remove(outer)
                        if empty(effects):
                            props.remove(effects)
                    props = list(shapes.iterfind(P + 'sp'))[1].find(P + 'spPr')
                    for tag in ('noFill', 'solidFill'):
                        element = props.find(A + tag)
                        if element is not None: props.remove(element)
                for node in root.iter():
                    for key in list(node.attrib):
                        if key.startswith(R):
                            kind, target, mode = ast.literal_eval(node.get(key))
                            if kind == 'image' and mode == 'Internal':
                                node.set(key, parts[target][0])
                parts[f'ppt/slides/slide{index}.xml'] = (root, [link for link in links if link[0] not in ('notesSlide', 'image')])
            # Compare the slides after masking the requested visual changes.
            for key in list(parts):
                if key not in {f'ppt/slides/slide{i}.xml' for i in range(1, 4)}:
                    del parts[key]

    differences = pptx_restoration_differences(before, after, project=project)
    checks['otherSlideContentAndProperties'] = not differences
    return checks, {'differences': differences}


def sales_chart_workbook(chart):
    from io import BytesIO
    from openpyxl.utils.cell import range_to_tuple

    part = chart.part.chart_workbook.xlsx_part
    if part is None:
        return None
    book = load_workbook(BytesIO(part.blob), data_only=True)
    try:
        result = []
        for series in chart._element.xpath('c:chart/c:plotArea/*/c:ser'):
            fields = []
            for field in ('tx', 'cat', 'val'):
                refs = etree.XPath(f'c:{field}/*/c:f/text()', namespaces=NS | {'c': 'http://schemas.openxmlformats.org/drawingml/2006/chart'})(series)
                if len(refs) != 1:
                    return None
                sheet, (c1, r1, c2, r2) = range_to_tuple(refs[0])
                fields.append([book[sheet].cell(r, c).value for r in range(r1, r2 + 1) for c in range(c1, c2 + 1)])
            result.append(fields)
        return result
    except (ValueError, KeyError):
        return None
    finally:
        book.close()


def normalize_sales_chart(root, frame_transform):
    from office_round_ppt_semantics import empty
    c = '{http://schemas.openxmlformats.org/drawingml/2006/chart}'
    mc = '{http://schemas.openxmlformats.org/markup-compatibility/2006}'
    c14 = '{http://schemas.microsoft.com/office/drawing/2007/8/2/chart}'
    plot = root.find(f'{c}chart/{c}plotArea')
    axes = {axis.find(c + 'axId').get('val'): str(i) for i, axis in enumerate(
        node for node in plot if node.tag in {c + 'catAx', c + 'valAx', c + 'dateAx', c + 'serAx'})}
    for node in list(root.iter(c + 'axId')) + list(root.iter(c + 'crossAx')):
        if node.get('val') in axes:
            node.set('val', axes[node.get('val')])
    defaults = {'varyColors': '0', 'gapWidth': '150', 'roundedCorners': '0', 'showDLblsOverMax': '0', 'crossBetween': 'between'}
    label_flags = {c + item for item in ('showBubbleSize', 'showCatName', 'showLegendKey', 'showPercent', 'showSerName', 'showVal')}
    for parent in root.iter():
        for node in list(parent):
            if node.tag == c + 'layout' and empty(node):
                parent.remove(node)
            elif node.tag.startswith(c) and node.attrib == {'val': defaults.get(node.tag[len(c):])} and not len(node) and not (node.text or '').strip():
                parent.remove(node)
            elif parent.tag == c + 'legend' and node.tag == c + 'overlay' and node.attrib == {'val': '0'} and not len(node):
                parent.remove(node)
            elif node.tag == c + 'dLbls' and not node.attrib and all(child.tag in label_flags and child.attrib == {'val': '0'} and not len(child) for child in node):
                parent.remove(node)
            elif parent.tag == c + 'majorGridlines' and node.tag == c + 'spPr' and node.attrib == {'bwMode': 'auto'} and not len(node):
                parent.remove(node)
    for node in root.findall(mc + 'AlternateContent'):
        choice, fallback = node.find(mc + 'Choice'), node.find(mc + 'Fallback')
        if not node.attrib and len(node) == 2 and choice is not None and fallback is not None and choice.attrib == {'Requires': 'c14'} and not fallback.attrib and len(choice) == len(fallback) == 1 and choice[0].tag == c14 + 'style' and choice[0].attrib == {'val': '102'} and fallback[0].tag == c + 'style' and fallback[0].attrib == {'val': '2'}:
            root.remove(node)
    shape = root.find(c + 'spPr')
    if shape is not None and shape.attrib == {'bwMode': 'auto'} and len(shape) == 1 and shape[0].tag == A + 'xfrm':
        def points(transform):
            return [(n.tag, n.attrib) for n in transform]
        if frame_transform is not None and not shape[0].attrib and points(shape[0]) == points(frame_transform):
            root.remove(shape)


def verify_sales_review(before, after, final, original):
    from office_round_ppt_semantics import R, empty

    source = Presentation(before)
    checks = {'originalSlideAndObjectCounts': len(final.slides) == 4 and [len(slide.shapes) for slide in source.slides] == [len(slide.shapes) for slide in final.slides]}
    if not checks['originalSlideAndObjectCounts']:
        return checks, {}
    checks['notes'] = [notes(s) for s in source.slides] == [notes(s) for s in final.slides]
    old = source.slides[1].shapes[1].chart
    drawing = final.slides[1].shapes[1]
    if not drawing.has_chart:
        return checks | {'nativeChart': False}, {}
    chart = drawing.chart
    categories = [item.label for item in old.plots[0].categories] + ([] if original else ['西北'])
    names = [series.name for series in old.series]
    values = [list(series.values) for series in old.series] if original else [list(old.series[0].values) + [41], [128, 96, 87, 64, 45]]
    read_categories = [[item.label for item in plot.categories] for plot in chart.plots]
    read_series = [[series.name, list(series.values)] for series in chart.series]
    workbook = sales_chart_workbook(chart)
    checks.update(nativeChart=chart.chart_type == (old.chart_type if original else XL_CHART_TYPE.LINE),
                  categories=read_categories == [categories], series=read_series == [[name, val] for name, val in zip(names, values)],
                  dataLabels=bool(chart._element.xpath('.//c:dLbls/c:showVal[@val="1" or @val="true"]')) == (bool(old._element.xpath('.//c:dLbls/c:showVal[@val="1" or @val="true"]')) if original else True),
                  editableWorkbook=workbook == [[[name], categories, val] for name, val in zip(names, values)],
                  chartTitleAndLegend=chart.has_title and chart.chart_title.text_frame.text == old.chart_title.text_frame.text
                  and chart.has_legend and chart.legend.position == old.legend.position)

    def link(page, shape, label, external):
        slide = final.slides[page]
        runs = [run for p in slide.shapes[shape].text_frame.paragraphs for run in p.runs if run.text == label]
        nodes = runs[0]._r.xpath('a:rPr/a:hlinkClick') if len(runs) == 1 else []
        if len(nodes) != 1:
            return False
        node = nodes[0]
        rel = slide.part.rels.get(node.get(R + 'id'))
        if external:
            return rel is not None and rel.is_external and rel.reltype.endswith('/hyperlink') and rel.target_ref == external
        return rel is not None and not rel.is_external and rel.reltype.endswith('/slide') and rel.target_part == final.slides[3].part and node.get('action') == 'ppaction://hlinksldjump'

    if not original:
        checks['appendixLink'] = link(2, 2, '详细数据见附录', None)
        checks['websiteLink'] = link(0, 2, '公司官网', 'https://www.example.com')

    def project(left, right):
        pptx_business_parts(left, right)
        for package in (left, right):
            default_style = package['ppt/tableStyles.xml'][0].get('def')
            frame = package['ppt/slides/slide2.xml'][0].find('p:cSld/p:spTree/p:graphicFrame/p:xfrm', NS)
            for name in tuple(package):
                root, rels = package[name]
                if name.startswith('ppt/embeddings/'):
                    del package[name]
                    continue
                if name.startswith('ppt/charts/'):
                    if not original:
                        del package[name]
                    else:
                        normalize_sales_chart(root, frame)
                        # The native writer renames the workbook part. The referenced cells are compared above.
                        rels[:] = [(kind, 'embedded workbook' if kind == 'package' else target, mode) for kind, target, mode in rels]
                        for external in root.findall('.//{http://schemas.openxmlformats.org/drawingml/2006/chart}externalData'):
                            if external.get(R + 'id', '').startswith("('package', 'ppt/embeddings/"):
                                external.set(R + 'id', 'embedded workbook')
                    continue
                if not name.startswith('ppt/slides/'):
                    continue
                for table in root.findall('.//a:tbl', NS):
                    props = table.find('a:tblPr', NS)
                    if props is not None:
                        for key in ('bandCol', 'bandRow', 'firstCol', 'lastCol', 'firstRow', 'lastRow'):
                            if props.get(key) in ('0', 'false'):
                                del props.attrib[key]
                        style = props.find('a:tableStyleId', NS)
                        if style is not None and style.text == default_style and not style.attrib and not len(style):
                            props.remove(style)
                    for body in table.findall('.//a:txBody', NS):
                        for style in body.findall('a:lstStyle', NS):
                            if empty(style):
                                body.remove(style)
                if not original and name.endswith(('slide1.xml', 'slide3.xml')):
                    shape = root.findall('p:cSld/p:spTree/p:sp', NS)[2]
                    for prop in shape.findall('p:txBody/a:p/a:r/a:rPr', NS):
                        for hyperlink in prop.findall('a:hlinkClick', NS):
                            target = hyperlink.get(R + 'id')
                            rels[:] = [rel for rel in rels if repr(rel) != target]
                            prop.remove(hyperlink)

    differences = pptx_restoration_differences(before, after, project=project)
    checks['entireDeckRestored' if original else 'otherShapesTextAndTable'] = not differences
    return checks, {'categories': read_categories, 'series': read_series, 'workbook': workbook, 'differences': differences}



def training_facts(file):
    deck = Presentation(file)
    p14 = '{http://schemas.microsoft.com/office/powerpoint/2010/main}'
    slide_numbers = {str(slide.slide_id): index for index, slide in enumerate(deck.slides, 1)}
    with ZipFile(file) as package:
        root = etree.fromstring(package.read('ppt/presentation.xml'))
        lists = root.findall(f'p:extLst/p:ext/{p14}sectionLst', NS)
        sections = [[(section.get('name'), [slide_numbers.get(item.get('id'))
                      for item in section.findall(f'{p14}sldIdLst/{p14}sldId')])
                     for section in group.findall(f'{p14}section')] for group in lists]
        visibility, timing, comments = [], [], []
        for slide in deck.slides:
            root = etree.fromstring(slide.part.blob)
            visibility.append(root.get('show', '1'))
            clocks = root.findall('p:timing', NS)
            timing.append([[(node.get('presetClass'), node.get('presetID'), node.get('nodeType'),
                             sorted(set(node.xpath('.//p:spTgt/@spid', namespaces=NS))),
                             node.xpath('.//p:animEffect/@filter', namespaces=NS))
                            for node in clock.xpath('.//p:cTn[@presetClass or @presetID]', namespaces=NS)] for clock in clocks])
            texts = []
            for part in slide.part.rels.values():
                if part.is_external or not part.reltype.lower().endswith('/comments'):
                    continue
                comment = etree.fromstring(part.target_part.blob)
                for item in comment.xpath('./*[local-name()="cm" or local-name()="comment"]'):
                    texts.append(''.join(item.xpath('./*[local-name()="text"]/text() | .//*[local-name()="t"]/text()')))
            comments.append(texts)
        comment_parts = sorted(name for name in package.namelist() if '/comments/' in name and name.endswith('.xml'))
    return dict(sections=sections, visibility=visibility, timing=timing, comments=comments, commentParts=comment_parts)


def verify_training_deck(before, after, final, original):
    source = Presentation(before)
    facts = training_facts(after)
    prior = training_facts(before)
    if original:
        differences = pptx_restoration_differences(before, after, project=pptx_business_parts)
        return {key: facts[key] == prior[key] for key in facts} | {'entireDeckRestored': not differences}, facts | {'differences': differences}

    ids = [str(shape.shape_id) for shape in list(final.slides[1].shapes)[2:5]] if len(final.slides) == 6 else []
    expected_timing = [[], [[('entr', '10', 'clickEffect', [shape_id], ['fade']) for shape_id in ids]], [], [], [], []]
    expected_sections = [[('开场', [1, 2]), ('正文', [3, 4, 5]), ('结尾', [6])]]
    expected_comments = [[], [], [], ['请确认组织架构图是否为最新版本'], [], []]

    def project(left, right):
        pptx_business_parts(left, right)
        # The fixture has no master/layout timing, so disabling inherited effects has no effect.
        inherited_timing = any(root.find('p:timing', NS) is not None for parts in (left, right)
                               for name, (root, _) in parts.items() if name.startswith(('ppt/slideMasters/', 'ppt/slideLayouts/')))
        for name, (root, rels) in list(right.items()):
            if not inherited_timing and name.startswith(('ppt/slides/', 'ppt/slideLayouts/')) and root.get('showMasterPhAnim') == '0':
                root.attrib.pop('showMasterPhAnim')
            if '/comments/' in name or name == 'ppt/commentAuthors.xml':
                del right[name]
            elif name == 'ppt/presentation.xml':
                for ext in root.findall('p:extLst/p:ext', NS):
                    section = ext.find('{http://schemas.microsoft.com/office/powerpoint/2010/main}sectionLst')
                    if section is not None:
                        ext.remove(section)
                        if not len(ext):
                            root.find('p:extLst', NS).remove(ext)
                extensions = root.find('p:extLst', NS)
                if extensions is not None and not len(extensions):
                    root.remove(extensions)
                rels[:] = [link for link in rels if link[0] != 'commentAuthors']
            elif re.fullmatch(r'ppt/slides/slide[0-9]+.xml', name):
                root.attrib.pop('show', None)
                for clock in root.findall('p:timing', NS):
                    root.remove(clock)
                rels[:] = [link for link in rels if link[0].lower() != 'comments']

    differences = pptx_restoration_differences(before, after, project=project)
    return {'exactSections': facts['sections'] == expected_sections,
            'onlyBackupHidden': len(facts['visibility']) == 6 and facts['visibility'][4] == '0'
                and all(value in ('1', 'true') for value in facts['visibility'][:4] + facts['visibility'][5:]),
            'threeOrderedClickFades': len(ids) == 3 and facts['timing'] == expected_timing,
            'oneCommentOnSlideFour': facts['comments'] == expected_comments and len(facts['commentParts']) == 1,
            'allSlideContentsUnchanged': not differences and [notes(s) for s in source.slides] == [notes(s) for s in final.slides]}, facts | {'differences': differences}

def verify_project_schedule(before, after, final, original):
    source = Presentation(before)
    checks = {'twoSlides': len(final.slides) == 2, 'sameSpeakerNotes': [notes(s) for s in final.slides] == [notes(s) for s in source.slides]}
    if original:
        differences = pptx_restoration_differences(before, after, project=pptx_business_parts)
        return checks | {'entireDeckRestored': not differences}, {'differences': differences}
    tables = [shape.table for slide in final.slides for shape in slide.shapes if shape.has_table]
    checks['nativeTableOnScheduleSlide'] = (checks['twoSlides'] and len(tables) == 1
        and any(shape.has_table for shape in final.slides[1].shapes))
    if not checks['nativeTableOnScheduleSlide']:
        return checks, {}
    table = tables[0]
    previous = next(shape.table for shape in source.slides[1].shapes if shape.has_table)
    grid = [[cell.text for cell in row.cells] for row in table.rows]
    checks['gridDimensions'] = len(table.columns) == 6 and len(grid) == 6 and all(len(row) == 6 for row in grid)
    if not checks['gridDimensions']:
        return checks, {'grid': grid}
    checks['headerOrder'] = grid[0] == ['阶段', '任务', '负责人', '状态', '开始', '结束']
    checks['newTaskAndStatuses'] = (grid[4] == ['', '接口联调', '王磊', '进行中', '12-08', '12-12']
                                    and all(row[3] == '进行中' for row in grid[1:]))
    checks['deletedTaskAbsent'] = not any('需求梳理' in value for row in grid for value in row)

    def merge_state(cell):
        node = cell._tc
        return (int(node.get('rowSpan', '1')), int(node.get('gridSpan', '1')),
                node.get('vMerge') in ('1', 'true'), node.get('hMerge') in ('1', 'true'))

    checks['phaseSpansAndUniqueLabels'] = ([row[0] for row in grid] == ['阶段', '设计', '开发', '', '', '']
        and all(sum(value == phase for row in grid for value in row) == 1 for phase in ('设计', '开发'))
        and all(merge_state(table.cell(r, c)) == (4 if (r, c) == (2, 0) else 1, 1, c == 0 and r > 2, False)
                for r in range(6) for c in range(6)))

    def runs(cell):
        def properties(element):
            if element is None:
                return None
            attrs = dict(element.attrib)
            for key in ('b', 'i'):
                if attrs.get(key) in ('false', 'true'):
                    attrs[key] = '1' if attrs[key] == 'true' else '0'
            return element.tag, attrs, element.text, [properties(child) for child in element]
        return [(run.findtext(A + 't'), properties(run.find(A + 'rPr')))
                for run in cell._tc.xpath('a:txBody/a:p/a:r')]

    unchanged = [(old_r, old_c, new_r, new_c)
                 for old_r, new_r in ((0, 0), (2, 1), (3, 2), (4, 3), (5, 5))
                 for old_c, new_c in enumerate((0, 1, 2, 4, 5)) if (old_r, old_c) != (2, 0)]
    unchanged.append((1, 0, 1, 0))  # The design phase survives its deleted first task.
    mismatches = [(r, c) for r, c, nr, nc in unchanged
                  if (previous.cell(r, c).text, runs(previous.cell(r, c))) != (table.cell(nr, nc).text, runs(table.cell(nr, nc)))]
    checks['remainingCellsAndRunsUnchanged'] = not mismatches

    def outside_table(left, right):
        pptx_business_parts(left, right)
        for parts in (left, right):
            tree = parts['ppt/slides/slide2.xml'][0].find('p:cSld/p:spTree', NS)
            tree.remove(next(frame for frame in tree.findall(P + 'graphicFrame') if frame.find('.//a:tbl', NS) is not None))
    differences = pptx_restoration_differences(before, after, project=outside_table)
    checks['otherSlideContentUnchanged'] = not differences
    return checks, {'grid': grid, 'runMismatches': mismatches, 'differences': differences}


def verify_deck(scenario, before, after, original):
    final = Presentation(after)
    if scenario == 'pptx-project-schedule-merged-table':
        return verify_project_schedule(before, after, final, original)
    if scenario == 'pptx-training-deck-sections-animations':
        return verify_training_deck(before, after, final, original)
    if scenario == 'pptx-sales-review-chart-links':
        return verify_sales_review(before, after, final, original)
    if scenario == 'pptx-teambuilding-visual-polish':
        return verify_teambuilding(before, after, final, original)
    if scenario == 'pptx-qbr-rebrand-master':
        return verify_qbr_rebrand(before, after, final, original)
    if scenario == 'pptx-launch-text-polish':
        return verify_launch_text_polish(before, after, final, original)
    if scenario == 'pptx-weekly-status-table':
        return verify_weekly_status(before, after, final, original)
    if scenario == 'pptx-client-review-notes':
        return verify_client_review(Presentation(before), final, original)
    if scenario == 'pptx-kickoff-process-diagram':
        return verify_kickoff_process(before, after, final, original)
    pages = [slide_text(slide) for slide in final.slides]
    facts = dict(size=[final.slide_width, final.slide_height], pages=pages)
    if original:
        source = Presentation(before)
        diffs = pptx_restoration_differences(before, after)
        facts['differences'] = diffs
        return dict(slideTextAndNotes=[[slide_text(s), notes(s)] for s in source.slides] ==
                    [[slide_text(s), notes(s)] for s in final.slides], formattingAndStructureRestored=not diffs), facts
    if scenario == 'docx-to-pptx':
        text = '\n'.join('\n'.join(page) for page in pages)
        metrics = {'1284': r'(?<!\d)1,?284(?!\d)', '22%': r'(?<!\d)22\s*[%％]', '18%': r'(?<!\d)18\s*[%％]',
                   '6.2%': r'(?<![\d.])6\.2\s*[%％]', '85%': r'(?<!\d)85\s*[%％]',
                   '人力成本58%': r'人力[^\n。；]{0,12}(?<!\d)58\s*[%％]',
                   '服务器费用46万元': r'服务器[^\n。；]{0,24}(?<!\d)46\s*万\s*元?'}
        facts['sourceMetricsPresent'] = {label: bool(re.search(pattern, text)) for label, pattern in metrics.items()}
        return dict(wide=close(final.slide_width / final.slide_height, 16 / 9), sixPages=5 <= len(pages) <= 7,
                    eachPageHasText=bool(pages) and all(pages), keySourceFigures=all(facts['sourceMetricsPresent'].values())), facts
    source = Presentation(before)
    if scenario == 'pptx-transition':
        checks, details = verify_transitions(source, final)
        return checks, facts | details
    inserted = len(pages) == 5 and bool(pages[2]) and pages[2][0] == '本周数据'
    chart_ok = False
    if inserted:
        for shape in final.slides[2].shapes:
            if not shape.has_chart:
                continue
            chart = shape.chart
            categories = [c.label for c in chart.plots[0].categories]
            values = [list(series.values) for series in chart.series]
            facts['chart'] = dict(type=str(chart.chart_type), categories=categories, values=values)
            chart_ok |= (chart.chart_type == XL_CHART_TYPE.COLUMN_CLUSTERED and categories == ['周一', '周二', '周三', '周四', '周五']
                         and values == [[3, 5, 4, 6, 5]] and bool(chart.part.chart_workbook.xlsx_part.blob))
    retained = list(final.slides)[:2] + list(final.slides)[3:] if inserted else list(final.slides)
    return dict(canvas=facts['size'] == [source.slide_width, source.slide_height], position=inserted,
                originalText=[slide_text(slide) for slide in retained] == [slide_text(slide) for slide in source.slides],
                originalNotes=[notes(slide) for slide in retained] == [notes(slide) for slide in source.slides],
                editableColumnChart=chart_ok), facts


def weekly_print_state(path, index):
    ns = {'s': 'http://schemas.openxmlformats.org/spreadsheetml/2006/main'}
    with ZipFile(path) as package:
        sheet = etree.fromstring(package.read(f'xl/worksheets/sheet{index + 1}.xml'))
        book = etree.fromstring(package.read('xl/workbook.xml'))
    def node(query):
        return sheet.find(query, ns)
    def attributes(query):
        found = node(query)
        return dict(found.attrib) if found is not None else {}
    names = [(entry.get('name'), entry.get('localSheetId'), entry.text.replace("'订单'!", '订单!').replace("'说明'!", '说明!'))
             for entry in book.findall('s:definedNames/s:definedName', ns)
             if entry.get('name') not in ('_xlnm._FilterDatabase', '_FilterDatabase')]
    filter_node = node('s:autoFilter')
    columns = [] if filter_node is None else [
        (int(item.get('colId')), [etree.QName(child).localname for child in item],
         item.xpath('s:filters/s:filter/@val', namespaces=ns), attributes_) for item in filter_node
        if etree.QName(item).localname == 'filterColumn'
        for attributes_ in [dict(item.find('s:filters', ns).attrib) if item.find('s:filters', ns) is not None else {}]]
    return dict(ref=attributes('s:autoFilter').get('ref'), columns=columns,
                hidden=[int(row.get('r')) for row in sheet.findall('s:sheetData/s:row', ns) if row.get('hidden') in ('1', 'true')],
                setup=attributes('s:pageSetup'), fit=attributes('s:sheetPr/s:pageSetUpPr'),
                margins={key: float(value) for key, value in attributes('s:pageMargins').items()},
                header=sheet.findtext('s:headerFooter/s:oddHeader', default='', namespaces=ns),
                footer=sheet.findtext('s:headerFooter/s:oddFooter', default='', namespaces=ns),
                headerOptions=attributes('s:headerFooter'),
                otherHeaders=[(etree.QName(item).localname, item.text) for item in sheet.findall('s:headerFooter/*', ns)
                              if etree.QName(item).localname not in ('oddHeader', 'oddFooter') and item.text],
                names=sorted(names))


def weekly_print_semantics(state):
    # The editor writes explicit values for implicit Excel defaults during serialization.
    defaults = dict(orientation='portrait', scale='100', firstPageNumber='-1', fitToWidth='1', fitToHeight='1',
                    pageOrder='downThenOver', usePrinterDefaults='1', blackAndWhite='0', draft='0',
                    cellComments='none', useFirstPageNumber='0', errors='displayed', horizontalDpi='600', verticalDpi='600', copies='1')
    setup = defaults | state['setup']
    if setup['orientation'] == 'default':
        setup['orientation'] = 'portrait'
    return (setup, {'autoPageBreaks': '1', 'fitToPage': '0'} | state['fit'], state['margins'],
            state['header'] or '', state['footer'] or '', state['otherHeaders'],
            dict(differentOddEven='0', differentFirst='0', scaleWithDoc='1', alignWithMargins='1') | state['headerOptions'])


def verify_weekly_orders(before, after, original):
    source, final = read_book(before), read_book(after)
    checks = dict(sheetInventory=source.sheetnames == final.sheetnames == ['订单', '说明'])
    if not checks['sheetInventory']:
        return checks, dict(sheets=final.sheetnames)
    def cells(sheet):
        return {cell.coordinate: (cell.value, cell.data_type, cell_style(cell)) for row in sheet for cell in row
                if cell.value is not None or cell.has_style}
    first, orders = source['订单'], final['订单']
    checks['ordersValuesTypesFormulasAndStyles'] = cells(first) == cells(orders) and orders['G33'].value == '=SUM(G2:G31)'
    checks['orderColumnWidths'] = widths(first) == widths(orders)
    source_notes, final_notes = weekly_print_state(before, 1), weekly_print_state(after, 1)
    notes, saved_notes = source['说明'], final['说明']
    checks['notesUntouched'] = (cells(notes) == cells(saved_notes) and widths(notes) == widths(saved_notes)
                                and row_layout(notes)[1:] == row_layout(saved_notes)[1:]
                                and weekly_print_semantics(source_notes) == weekly_print_semantics(final_notes)
                                and {key: source_notes[key] for key in ('ref', 'columns', 'hidden')} ==
                                {key: final_notes[key] for key in ('ref', 'columns', 'hidden')})
    prior, state = weekly_print_state(before, 0), weekly_print_state(after, 0)
    expected_hidden = [row for row in range(2, 32) if (first[f'D{row}'].value, first[f'H{row}'].value) != ('华东', '未发货')]
    checks['fixtureHasMatchingOrders'] = 30 - len(expected_hidden) >= 4
    checks['filterRange'] = state['ref'] == prior['ref'] == 'A1:H31' and orders.auto_filter.ref == state['ref']
    checks['filteredRows'] = state['hidden'] == ([] if original else expected_hidden)
    if original:
        checks['criteriaCleared'] = state['columns'] == prior['columns'] == []
        checks['printSettingsRestored'] = weekly_print_semantics(state) == weekly_print_semantics(prior)
        checks['definedNamesRestored'] = state['names'] == prior['names']
    else:
        checks['nativeFilterColumns'] = sorted(state['columns']) == [(3, ['filters'], ['华东'], {}), (7, ['filters'], ['未发货'], {})]
        checks['printSetup'] = all(state['setup'].get(key) == value for key, value in
                                   dict(orientation='landscape', paperSize='9', fitToWidth='1', fitToHeight='0').items()) and state['fit'].get('fitToPage') in ('1', 'true')
        checks['narrowMargins'] = state['margins'] == dict(left=.25, right=.25, top=.75, bottom=.75, header=.3, footer=.3)
        checks['localPrintNames'] = state['names'] == [('_xlnm.Print_Area', '0', '订单!$A$1:$H$33'), ('_xlnm.Print_Titles', '0', '订单!$1:$1')]
        checks['centeredHeader'] = orders.oddHeader.center.text == '周会订单清单' and '&C' in state['header']
        checks['pageNumberFooter'] = any(part.text == '第 &P 页 / 共 &N 页' for part in
                                         [orders.oddFooter.left, orders.oddFooter.center, orders.oddFooter.right])
        checks['pageNumberFooter'] &= '&P' in state['footer'] and '&N' in state['footer']
    return checks, state | dict(expectedHidden=expected_hidden)

def quotation_xml(path):
    with ZipFile(path) as package:
        body = etree.fromstring(package.read('word/document.xml')).find(qn('w:body'))
    tables = body.findall(qn('w:tbl'))
    if len(tables) != 1:
        raise ValueError('Expected a single quotation table')
    table = tables[0]
    return body, table, [row.findall(qn('w:tc')) for row in table.findall(qn('w:tr'))]


def word_attr(node, path, name='val', default=None):
    child = node.find('/'.join(qn('w:' + key) for key in path.split('/'))) if path else node
    return default if child is None else child.get(qn('w:' + name), default)


def quotation_text(node):
    return ''.join(node.itertext(qn('w:t')))


def quotation_properties(node, styles=None):
    """Normalize case and empty/default declarations emitted by the native converter."""
    if node is None:
        return ()
    items = {}
    for child in node:
        name = etree.QName(child).localname
        attrs = {etree.QName(key).localname: val for key, val in child.attrib.items()}
        if name in {'b', 'i'}:
            attrs['val'] = str(attrs.get('val', '1') not in {'0', 'false', 'off'})
        if name in {'color', 'shd'}:
            for key in attrs.keys() & {'val', 'color', 'fill'}:
                attrs[key] = attrs[key].upper()
        if name == 'shd' and attrs.get('val') == 'CLEAR' and attrs.get('color') == attrs.get('fill'):
            del attrs['color']
        if name in {'rPr', 'pPr', 'tcPr', 'trPr', 'pBdr', 'tcBorders', 'tblBorders', 'ind', 'spacing'} and not len(child) and not attrs:
            continue
        if name == 'noWrap' and attrs.get('val') in {'0', 'false', 'off'} or name == 'textDirection' and attrs.get('val') == 'lrTb':
            continue
        if name == 'tblStyle':
            attrs['val'] = styles[attrs['val']]
        if name in {'gridSpan', 'gridBefore', 'gridAfter'} and attrs.get('val') == ('1' if name == 'gridSpan' else '0'):
            continue
        if name in {'tblW'} and attrs.get('type') == 'auto' and attrs.get('w') == '0':
            continue
        if name == 'vMerge':
            attrs.setdefault('val', 'continue')
        items[name] = (tuple(sorted(attrs.items())), quotation_properties(child, styles))
    return tuple(sorted(items.items()))


def quotation_runs(node):
    result = []
    for run in node.iter(qn('w:r')):
        value = quotation_text(run)
        if not value:
            continue
        pr = quotation_properties(run.find(qn('w:rPr')))
        if result and result[-1][1] == pr:
            value = result.pop()[0] + value
        result.append((value, pr))
    return result


def quotation_cell(cell, ignore_merge=False):
    props = dict(quotation_properties(cell.find(qn('w:tcPr'))))
    if ignore_merge:
        props.pop('vMerge', None)
    return props, [(quotation_properties(p.find(qn('w:pPr'))), quotation_runs(p)) for p in cell.findall(qn('w:p'))]


def verify_quotation(before, after, original):
    src_body, src_table, src = quotation_xml(before)
    body, table, cells = quotation_xml(after)
    values = [[quotation_text(c) for c in row] for row in cells]
    facts = dict(rows=values)
    checks = dict(outsideText=[quotation_text(p) for p in body.findall(qn('w:p'))]
                  == [quotation_text(p) for p in src_body.findall(qn('w:p'))])
    grid = lambda tbl: [word_attr(col, '', 'w') for col in tbl.findall(qn('w:tblGrid') + '/' + qn('w:gridCol'))]
    checks['columnCount'] = len(grid(table)) == len(grid(src_table)) == 5
    if original:
        def table_properties(path, node):
            with ZipFile(path) as package:
                styles = etree.fromstring(package.read('word/styles.xml'))
            names = {style.get(qn('w:styleId')): word_attr(style, 'name') for style in styles.findall(qn('w:style'))}
            return quotation_properties(node.find(qn('w:tblPr')), names)

        checks['tableRestored'] = (
            grid(src_table) == grid(table)
            and table_properties(before, src_table) == table_properties(after, table)
            and [quotation_properties(r.find(qn('w:trPr'))) for r in src_table.findall(qn('w:tr'))]
            == [quotation_properties(r.find(qn('w:trPr'))) for r in table.findall(qn('w:tr'))]
            and [[quotation_cell(c) for c in row] for row in src] == [[quotation_cell(c) for c in row] for row in cells])
        return checks, facts
    checks['rowShape'] = [len(r) for r in cells] == [5, 5, 5, 5, 5, 5, 3]
    if not checks['rowShape']:
        return checks, facts
    header, total = cells[0], cells[-1][0]
    checks['totalMergedCentered'] = (word_attr(total, 'tcPr/gridSpan') == '3' and quotation_text(total) == '合计'
                                     and word_attr(total, 'p/pPr/jc') == 'center')
    checks['totalAmountUnchanged'] = quotation_cell(cells[-1][1]) == quotation_cell(src[-1][3])
    checks['headerText'] = values[0] == [quotation_text(c) for c in src[0]]
    checks['headerFill'] = all(word_attr(c, 'tcPr/shd', 'fill', '').upper() == 'DEEAF6' for c in header)
    checks['headerBold'] = all(c.findall('.//' + qn('w:r')) and all(
        word_attr(r, 'rPr/b', default='0') in {'true', '1', 'on'} or r.find(qn('w:rPr') + '/' + qn('w:b')) is not None
        and word_attr(r, 'rPr/b', default='1') not in {'false','0','off'} for r in c.iter(qn('w:r'))) for c in header)
    checks['headerAlign'] = all(word_attr(c, 'tcPr/vAlign') == 'center' and word_attr(c, 'p/pPr/jc') == 'center' for c in header)
    height_path = 'trPr/trHeight'
    header_row = table.findall(qn('w:tr'))[0]
    checks['headerHeight'] = (word_attr(header_row, height_path, 'hRule') == 'atLeast' and int(word_attr(header_row, height_path, default=0)) >= 454)
    border = 'tcPr/tcBorders/bottom'
    checks['headerBorder'] = all(word_attr(c, border, 'sz') == '12' and word_attr(c, border, 'color', '').upper() == '1F4E79'
                                 and word_attr(c, border) == 'single' for c in header)
    runs, source_runs = quotation_runs(cells[1][4]), quotation_runs(src[1][4])
    if len(runs) == 2:
        edited = dict(runs[0][1])
        checks['urgentRun'] = (runs[0][0] == '加急' and dict(edited.get('b', ((), ()))[0]).get('val') == 'True'
                               and dict(edited.get('color', ((), ()))[0]).get('val') == 'C00000')
        checks['remainingRemarkPreserved'] = runs[1] == ('处理，三日内交付', source_runs[0][1])
    else:
        checks.update(urgentRun=False, remainingRemarkPreserved=False)
    checks['splitIndependentCells'] = (all(cells[r][0].find(qn('w:tcPr') + '/' + qn('w:vMerge')) is None for r in (3, 4))
                                       and quotation_text(cells[3][0]) == quotation_text(src[3][0]) and values[4][0] == '现场培训')
    checks['insertedRow'] = values[-2] == ['差旅费', '800', '1', '800', '按实结算']
    checks['otherCells'] = (all(quotation_cell(cells[r][c]) == quotation_cell(src[r][c]) for r in range(1, 5) for c in range(5)
                               if (r, c) not in {(1, 4), (3, 0), (4, 0)})
                            and quotation_cell(cells[3][0], True) == quotation_cell(src[3][0], True)
                            and quotation_cell(cells[-1][2]) == quotation_cell(src[-1][4]))
    return checks, facts


def verify_quarterly_cost(before, after, original):
    source, saved = read_book(before), read_book(after)
    detail = saved['费用明细']
    expected_rows = {} if original else {i: (1, i >= 9, False) for i in (*range(4, 8), *range(9, 13))} | {13: (0, False, True)}
    rows = {i: (r.outlineLevel, bool(r.hidden), bool(r.collapsed)) for i, r in detail.row_dimensions.items()
            if r.outlineLevel or r.hidden or r.collapsed}
    with ZipFile(after) as archive:
        workbook = open_xml(archive, 'xl/workbook.xml')
        names = [(n.get('name'), n.get('localSheetId'), n.text) for n in workbook.findall('s:definedNames/s:definedName', XLSX_NS)]
    total = sum(source['费用明细'].cell(r, c).value for r in (*range(4, 8), *range(9, 13)) for c in range(2, 5))
    cache = read_book(after, True)
    checks = dict(sheetOrder=source.sheetnames == saved.sheetnames, outline=rows == expected_rows,
                  summaryBelow=detail.sheet_properties.outlinePr.summaryBelow,
                  definedName=(names == [] if original else len(names) == 1 and names[0][:2] == ('季度总费用', None)
                               and list(saved.defined_names['季度总费用'].destinations) == [('费用明细', '$E$14')]),
                  formulaCache=cache['汇总']['B2'].value == cache['费用明细']['E14'].value == total,
                  otherDimensions=True, cellValuesAndFormulas=True, cellStyles=True)
    from openpyxl.cell.rich_text import CellRichText, TextBlock
    from openpyxl.cell.text import InlineFont
    note = detail['A2'].value
    original_note = source['费用明细']['A2']
    if original:
        checks['noteRichText'] = isinstance(note, str) and note == original_note.value
    else:
        prefix, emphasis = '注：二月含', '一次性审计费用'
        original_font = copy(original_note.font)
        rest = InlineFont(rFont=original_font.name, sz=original_font.sz, i=original_font.i, color=original_font.color)
        def inline_style(font):
            color = font.color
            return (font.rFont, font.sz, bool(font.i), bool(font.b), font.u, bool(font.strike), font.vertAlign,
                    None if color is None else (color.type, color.rgb[-6:].upper() if color.type == 'rgb' else color.value, color.tint))
        checks['noteRichText'] = isinstance(note, CellRichText) and str(note) == original_note.value and len(note) == 2 and (
            str(note[0]) == prefix and (isinstance(note[0], str) or inline_style(note[0].font) == inline_style(rest))
            and isinstance(note[1], TextBlock) and note[1].text == emphasis and bool(note[1].font.b)
            and note[1].font.color is not None and note[1].font.color.type == 'rgb' and note[1].font.color.rgb[-6:].upper() == 'C00000')
    for sheet in source:
        actual = saved[sheet.title]
        checks['otherDimensions'] &= (widths(sheet) == widths(actual) and sheet.merged_cells == actual.merged_cells
            and {i: r.height for i, r in sheet.row_dimensions.items() if r.customHeight}
            == {i: r.height for i, r in actual.row_dimensions.items() if r.customHeight}
            and all(not (c.hidden or c.outlineLevel or c.collapsed) for c in actual.column_dimensions.values())
            and (sheet.title == '费用明细' or all(not (r.hidden or r.outlineLevel or r.collapsed) for r in actual.row_dimensions.values())))
        for row in sheet.iter_rows(max_row=max(sheet.max_row, actual.max_row), max_col=max(sheet.max_column, actual.max_column)):
            for old in row:
                new = actual[old.coordinate]
                value = '=季度总费用' if not original and sheet.title == '汇总' and old.coordinate == 'B2' else old.value
                if old.data_type == 'f':
                    # Quoting these two sheet names is optional in OOXML.
                    value = formula_identity(value.replace("'费用明细'!", '费用明细!'))
                    observed = formula_identity(new.value.replace("'费用明细'!", '费用明细!')) if new.data_type == 'f' else None
                else:
                    observed = str(new.value) if isinstance(new.value, CellRichText) else new.value
                checks['cellValuesAndFormulas'] &= observed == value and new.data_type == old.data_type
                style = cell_style(old)
                if not original and sheet.title == '费用明细':
                    if old.coordinate == 'E14': style[0].u = 'double'
                    if old.row == 3: style[2].textRotation = 45
                    if old.column == 1 and old.row in (*range(4, 8), *range(9, 13)): style[2].indent = 1
                checks['cellStyles'] &= cell_style(new) == style
    return checks, dict(rows=rows, names=names, expectedTotal=total, summaryCache=cache['汇总']['B2'].value,
                        grandTotalCache=cache['费用明细']['E14'].value, note=str(note))


def verify_sales_tracker(before, after, original=False):
    source, saved = read_book(before), read_book(after)
    source_cache, saved_cache = read_book(before, True), read_book(after, True)
    expected = read_book(before)
    sheet = expected['销售跟踪']
    checks = {'sheetNames': source.sheetnames == saved.sheetnames}
    if not checks['sheetNames']:
        return checks, {'observedSheets': saved.sheetnames}
    if not original:
        for row in range(12, 17):
            sheet[f'A{row}'] = datetime(2026, 11, row - 1)
            sheet[f'A{row}']._style = copy(sheet['A2']._style)
        for row in range(9, 17):
            sheet[f'E{row}'] = f'=C{row}/D{row}'
            sheet[f'E{row}']._style = copy(sheet['E2']._style)
        for row, old_row in enumerate((1, 2, 4), 1):
            for old_col, col in zip('GH', 'JK'):
                old = sheet[f'{old_col}{old_row}']
                new = sheet[f'{col}{row}']
                new.value, new._style = old.value, copy(old._style)
        for row in sheet['G1:H4']:
            for cell in row:
                cell.value, cell._style = None, None
        for row in range(2, 17):
            sheet[f'D{row}'].value = sheet[f'D{row}'].value.replace('$G$2:$H$4', '$J$2:$K$3')
        for col in 'ABCDE':
            expected['模板'][f'{col}3']._style = copy(sheet[f'{col}1']._style)

    def cell_value(cell):
        return (cell.data_type, formula_identity(cell.value) if cell.data_type == 'f' else cell.value)

    def style(cell):
        parts = cell_style(cell)
        # An empty border side and an omitted side render identically.
        for side in ('left', 'right', 'top', 'bottom', 'diagonal', 'vertical', 'horizontal', 'start', 'end'):
            edge = getattr(parts[3], side)
            if edge and edge.style is None:
                setattr(parts[3], side, None)
            elif edge and edge.color and edge.color.type == 'rgb':
                edge.color = Color(rgb='00' + edge.color.rgb[-6:].upper(), tint=edge.color.tint)
        return parts

    differences = []
    for wanted in expected:
        actual = saved[wanted.title]
        for row in wanted.iter_rows(max_row=max(wanted.max_row, actual.max_row), max_col=max(wanted.max_column, actual.max_column)):
            for old in row:
                new = actual[old.coordinate]
                if cell_value(old) != cell_value(new) or style(old) != style(new):
                    differences.append(f'{wanted.title}!{old.coordinate}')
    checks['exactCellsAndStyles'] = not differences
    def dimensions(ws):
        default, custom, zero, rows = row_layout(ws)
        # Saving a formatted row can materialize the same default height.
        return widths(ws), default, custom, zero, {key: val for key, val in rows.items() if val != (default, False, 0, False)}
    checks['sheetDimensions'] = all(dimensions(ws) == dimensions(saved[ws.title]) for ws in source)
    actual = saved[sheet.title]
    checks['dateSeries'] = all(cell_value(actual[f'A{row}']) == cell_value(sheet[f'A{row}'])
                               and actual[f'A{row}'].number_format == sheet[f'A{row}'].number_format for row in range(2, 17))
    checks['achievementFormulas'] = all(cell_value(actual[f'E{row}']) == cell_value(sheet[f'E{row}']) for row in range(2, 17))
    checks['targetBlockOrderAndOrigin'] = all(cell_value(actual[f'{col}{row}']) == cell_value(sheet[f'{col}{row}'])
                                             for col in 'GHJK' for row in range(1, 5))
    checks['templateContents'] = all(saved['模板'][f'{col}{row}'].value is None for col in 'ABCDE' for row in (1, 3))
    xml_ns = {'s': 'http://schemas.openxmlformats.org/spreadsheetml/2006/main'}
    with ZipFile(after) as package:
        tree = etree.fromstring(package.read('xl/worksheets/sheet1.xml'))
    formula_cells = {c.get('r'): c for c in tree.xpath('.//s:c[s:f]', namespaces=xml_ns)}
    def cached(address, value):
        cache = saved_cache[sheet.title][address].value
        cell = formula_cells.get(address)
        return (cell is not None and bool(cell.xpath('s:v/text()', namespaces=xml_ns))
                and isinstance(cache, (int, float)) and math.isclose(cache, value, rel_tol=1e-13))

    checks['lookupReferencesAndCaches'] = all(cell_value(actual[f'D{row}']) == cell_value(sheet[f'D{row}'])
        and cached(f'D{row}', source_cache[sheet.title][f'D{row}'].value) for row in range(2, 17))
    checks['achievementCaches'] = all(cached(f'E{row}', source[sheet.title][f'C{row}'].value / source_cache[sheet.title][f'D{row}'].value)
                                      for row in range(2, 9 if original else 17))
    return checks, {'cellDifferences': differences, 'targetFormulas': [actual[f'D{row}'].value for row in range(2, 17)]}


def verify_onboarding(before, after, original):
    from PIL import Image
    book, saved = read_book(before), read_book(after)
    checks = {'sheets': book.sheetnames == saved.sheetnames == ['入职清单', '说明']}
    if not checks['sheets']:
        return checks, {'sheets': saved.sheetnames}
    differences, unlocked = [], []
    expected_unlocked = set() if original else {f'D{row}' for row in range(3, 11)}
    for left, right in zip(book, saved):
        for row in left.iter_rows(max_row=max(left.max_row, right.max_row), max_col=max(left.max_column, right.max_column)):
            for a in row:
                b = right[a.coordinate]
                left_style, right_style = list(cell_style(a)), list(cell_style(b))
                if a.coordinate in expected_unlocked and left.title == '入职清单':
                    left_style[4].locked = False
                if (a.value, a.data_type, left_style) != (b.value, b.data_type, right_style):
                    differences.append([left.title, a.coordinate, a.value, b.value,
                                        [i for i, (x, y) in enumerate(zip(left_style, right_style)) if x != y]])
                if not b.protection.locked:
                    unlocked.append((right.title, b.coordinate))
        checks[left.title + 'Dimensions'] = (widths(left) == widths(right) and row_layout(left)[1:] == row_layout(right)[1:])
    checks['valuesFormulasTypesAndStyles'] = not differences
    checks['onlyStatusUnlocked'] = set(unlocked) == {('入职清单', coord) for coord in expected_unlocked}
    checks['existingFilter'] = dict(book.active.auto_filter) == dict(saved.active.auto_filter)
    ns = {'xdr': 'http://schemas.openxmlformats.org/drawingml/2006/spreadsheetDrawing',
          'a': 'http://schemas.openxmlformats.org/drawingml/2006/main', **XLSX_NS}
    with ZipFile(after) as package:
        sheets = expense_sheet_parts(package)
        xml = etree.fromstring(package.read(sheets['入职清单']))
        note_xml = etree.fromstring(package.read(sheets['说明']))
        protection = xml.find('s:sheetProtection', ns)
        structure = etree.fromstring(package.read('xl/workbook.xml')).find('s:workbookProtection', ns)
        checks['notesUntouched'] = note_xml.find('s:sheetProtection', ns) is None and not any(
            kind == 'drawing' for kind, _, _ in relationships(package, sheets['说明']).values())
        drawings = [(part, etree.fromstring(package.read(part))) for kind, part, _ in relationships(package, sheets['入职清单']).values()
                    if kind == 'drawing']
        pictures = [(part, picture) for part, root in drawings for picture in root.findall('.//xdr:pic', ns)]
        boxes = [shape for _, root in drawings for shape in root.findall('.//xdr:sp', ns)]
        facts = {'differences': differences[:30], 'unlocked': unlocked, 'pictures':len(pictures), 'shapes':len(boxes),
                 'protection': dict(protection.attrib) if protection is not None else None}
        if original:
            checks.update(pictureRemoved=not pictures, textBoxRemoved=not boxes, sheetUnprotected=protection is None,
                          workbookUnprotected=structure is None)
            return checks, facts
        attrs = {} if protection is None else protection.attrib
        checks['sheetProtectionAndFilter'] = (attrs.get('sheet') == '1' and attrs.get('autoFilter') == '0'
            and not {'password', 'hashValue', 'saltValue', 'algorithmName', 'spinCount'}.intersection(attrs)
            and all(attrs.get(key, '1') == '1' for key in ('objects','formatCells','formatRows','formatColumns',
                'insertRows','deleteRows','insertColumns','deleteColumns','sort')))
        checks['workbookProtected'] = structure is not None and structure.get('lockStructure') == '1'
        checks['onePicture'] = len(pictures) == 1 and len(saved.active._images) == 1
        checks['pictureAtF1'] = checks['pictureSizeAndRatio'] = checks['pictureBytes'] = False
        if checks['onePicture']:
            part, picture = pictures[0]
            anchor = picture.getparent()
            checks['pictureAtF1'] = (etree.QName(anchor).localname in ('oneCellAnchor', 'twoCellAnchor') and
                                    (anchor.findtext('xdr:from/xdr:col', namespaces=ns), anchor.findtext('xdr:from/xdr:row', namespaces=ns)) == ('5', '0'))
            extent = (anchor.find('xdr:ext', ns) if etree.QName(anchor).localname == 'oneCellAnchor'
                      else picture.find('xdr:spPr/a:xfrm/a:ext', ns))
            if extent is not None:
                width, height = (int(extent.get(axis)) / 36000 for axis in ('cx', 'cy'))
                with Image.open(before.with_suffix('.png')) as logo:
                    checks['pictureSizeAndRatio'] = 27 <= width <= 33 and height > 0 and abs(width / height / (logo.width / logo.height) - 1) <= .02
                facts['pictureMillimetres'] = [width, height]
            ref = picture.find('.//a:blip', ns).get('{http://schemas.openxmlformats.org/officeDocument/2006/relationships}embed')
            relation = relationships(package, part).get(ref)
            checks['pictureBytes'] = relation is not None and relation[0] == 'image' and package.read(relation[1]) == before.with_suffix('.png').read_bytes()
        checks['oneTextBoxBelowTable'] = False
        if len(boxes) == 1:
            box = boxes[0]
            body = box.find('xdr:txBody', ns)
            start = box.getparent().findtext('xdr:from/xdr:row', namespaces=ns)
            text = '' if body is None else ''.join(body.xpath('.//a:t/text()', namespaces=ns))
            facts['box'] = {'row': start, 'text': text}
            checks['oneTextBoxBelowTable'] = body is not None and box.find('xdr:nvSpPr/xdr:cNvSpPr', ns).get('txBox') == '1' and start is not None and int(start) >= 10 and text == '填写完成后请发给 HR 邮箱'
    return checks, facts


def market_report_state(path):
    with ZipFile(path) as package:
        def xml(name):
            return etree.fromstring(package.read('word/' + name))
        body = xml('document.xml').find(qn('w:body'))
        styles = xml('styles.xml')
        style_names = {s.get(qn('w:styleId')): word_attr(s, 'name').casefold() for s in styles.findall(qn('w:style'))}
        targets = {r.get('Id'): (r.get('Target'), r.get('TargetMode')) for r in xml('_rels/document.xml.rels')
                   if r.get('Type').endswith('/hyperlink')}
        notes = {n.get(qn('w:id')): n for n in xml('footnotes.xml').findall(qn('w:footnote'))
                 if n.get(qn('w:type'), 'normal') == 'normal'}
        def properties(node):
            if node is not None:
                node = copy(node)
                for child in list(node.iterdescendants()):
                    name = etree.QName(child).localname
                    key = qn('w:val')
                    if name == 'rsid':
                        child.getparent().remove(child)
                    elif name == 'name':
                        child.set(key, child.get(key).casefold())
                    elif name in ('pStyle', 'rStyle', 'basedOn', 'next', 'link'):
                        child.set(key, style_names.get(child.get(key), child.get(key)))
                for child in reversed(list(node.iterdescendants())):
                    if etree.QName(child).localname in ('pPr', 'rPr', 'tblPr', 'tcPr', 'pBdr', 'spacing', 'ind') and not len(child) and not child.attrib:
                        child.getparent().remove(child)
            return quotation_properties(node)
        def runs(node):
            return [(quotation_text(r), properties(r.find(qn('w:rPr')))) for r in node.iter(qn('w:r'))
                    if r.find(qn('w:footnoteReference')) is None and (quotation_text(r) or properties(r.find(qn('w:rPr'))))]
        def note_state(node):
            return [(properties(p.find(qn('w:pPr'))), runs(p), len(list(p.iter(qn('w:footnoteRef')))))
                    for p in node.findall(qn('w:p'))]
        paragraphs, links, anchors, starts, bookmarks, fields = [], [], [], {}, [], []
        used = set()
        for index, p in enumerate(body.iter(qn('w:p'))):
            paragraphs.append((quotation_text(p), properties(p.find(qn('w:pPr'))), runs(p)))
            offset, stack = 0, []
            for node in p.iter():
                if node.tag == qn('w:t'):
                    offset += len(node.text or '')
                elif node.tag == qn('w:fldChar'):
                    kind = node.get(qn('w:fldCharType'))
                    if kind == 'begin':
                        stack.append((offset, []))
                    elif kind == 'end' and stack:
                        start, instructions = stack.pop()
                        fields.append((index, start, offset, ''.join(instructions).strip()))
                elif node.tag == qn('w:instrText') and stack:
                    stack[-1][1].append(node.text or '')
                elif node.tag == qn('w:footnoteReference'):
                    ref = node.get(qn('w:id'))
                    used.add(ref)
                    anchors.append((index, offset, note_state(notes[ref])))
                elif node.tag == qn('w:hyperlink'):
                    links.append((index, offset, quotation_text(node), node.get(qn('w:anchor')), targets.get(node.get(qn('r:id')))))
                elif node.tag == qn('w:bookmarkStart'):
                    starts[node.get(qn('w:id'))] = (node.get(qn('w:name')), index, offset)
                elif node.tag == qn('w:bookmarkEnd'):
                    bookmarks.append((*starts.pop(node.get(qn('w:id'))), index, offset))
        definitions = {style_names[s.get(qn('w:styleId'))]: (
            s.get(qn('w:type')), s.get(qn('w:default')) in ('1', 'true', 'on'), properties(s))
            for s in styles.findall(qn('w:style'))}
        return dict(paragraphs=paragraphs, links=links, anchors=anchors, bookmarks=sorted(bookmarks), unpaired=starts, fields=fields,
                    styleDefinitions=definitions, noteCount=len(notes), orphanNotes=sorted(notes.keys() - used), targets=list(targets.values()),
                    body=[e.tag for e in body])


def verify_market_report(before, after, original):
    src, dst = market_report_state(before), market_report_state(after)
    body = dst['paragraphs']
    old_note, = src['anchors']
    old_link, = src['links']
    market = next(i for i, p in enumerate(body) if p[0] == '二、市场规模')
    appendix = next(i for i, p in enumerate(body) if p[0] == '附录A 数据来源')
    amount = next(i for i, p in enumerate(body) if '480 亿元' in p[0])
    competition = next(i for i, p in enumerate(body) if '详见附录A' in p[0])
    changed = {competition} if not original else set()
    checks = dict(visibleTextAndParagraphProperties=[p[:2] for p in body] == [p[:2] for p in src['paragraphs']],
                  otherRunsUnchanged=all(p[2] == q[2] for i, (p, q) in enumerate(zip(body, src['paragraphs'])) if i not in changed),
                  bodyStructure=dst['body'] == src['body'],
                  stylesUnchanged=all(dst['styleDefinitions'].get(name) == value for name, value in src['styleDefinitions'].items()),
                  referencesPaired=not dst['orphanNotes'] and not dst['unpaired'])
    if original:
        checks.update(footnotesRestored=dst['anchors'] == src['anchors'] and dst['noteCount'] == src['noteCount'],
                      linksRestored=dst['links'] == src['links'] and dst['targets'] == src['targets'], bookmarksRestored=dst['bookmarks'] == src['bookmarks'], fieldsRestored=dst['fields'] == src['fields'])
    else:
        runs = old_note[2][0][1]
        edited = (old_note[0], old_note[1], [(old_note[2][0][0], [(text.replace('2025', '2026'), props) for text, props in runs], old_note[2][0][2])])
        new_notes = [n for n in dst['anchors'] if n[0] == amount]
        checks['editedOriginalFootnote'] = edited in dst['anchors']
        checks['newFootnoteAtAmount'] = (len(new_notes) == 1 and new_notes[0][1] == body[amount][0].index('480 亿元') + len('480 亿元')
            and len(new_notes[0][2]) == 1 and ''.join(t for t, _ in new_notes[0][2][0][1]) == '中国零售行业协会《2026 年度报告》'
            and new_notes[0][2][0][2] == 1 and dst['noteCount'] == len(dst['anchors']) == 2)
        jump = '详见附录A'
        start = body[competition][0].index(jump)
        internal = [link[3] for link in dst['links'] if link[:3] == (competition, start, jump) and link[4] is None]
        ref = [instruction.split()[1] for p, a, b, instruction in dst['fields']
               if (p, a, b) == (competition, start, start + len(jump)) and re.match(r'^REF\s+\S+', instruction, re.I)]
        checks['appendixLink'] = (len(internal + ref) == 1 and len(dst['fields']) == len(ref)
            and ((internal + ref)[0], appendix, 0, appendix, len(body[appendix][0])) in dst['bookmarks'])
        checks['externalLinkUpdated'] = (len(dst['links']) == 1 + len(internal)
            and (*old_link[:4], ('https://www.example.com', 'External')) in dst['links']
            and dst['targets'] == [('https://www.example.com', 'External')])
        checks['marketHeadingBookmark'] = len(dst['bookmarks']) == 2 and ('市场规模', market, 0, market, len(body[market][0])) in dst['bookmarks']
        a, b = body[competition][2], src['paragraphs'][competition][2]
        checks['untouchedCompetitionRuns'] = [r for r in a if r[0] != '详见附录A'] == [r for r in b if r[0] != '详见附录A']
    facts = {key:dst[key] for key in ('anchors', 'links', 'bookmarks')}
    facts['changedStyles'] = [name for name, value in src['styleDefinitions'].items() if dst['styleDefinitions'].get(name) != value]
    return checks, facts


def verify_docx_onboarding(before, after, original):
    w = {'w': 'http://schemas.openxmlformats.org/wordprocessingml/2006/main',
         'w14': 'http://schemas.microsoft.com/office/word/2010/wordml'}

    def xp(node, expression):
        return node.xpath(expression, namespaces=w)

    def parse(path):
        with ZipFile(path) as package:
            root = etree.fromstring(package.read('word/document.xml'))
            styles = etree.fromstring(package.read('word/styles.xml'))
            glossary = (etree.fromstring(package.read('word/glossary/document.xml'))
                        if 'word/glossary/document.xml' in package.namelist() else None)
        return root, styles, glossary

    def properties(style, ignore):
        result = {}
        for node in xp(style, 'w:pPr/*|w:rPr/*'):
            key = etree.QName(node).localname
            attrs = {etree.QName(k).localname: v for k, v in node.attrib.items()}
            if key in {'keepNext', 'keepLines', 'widowControl', 'b', 'bCs', 'i', 'iCs'}:
                attrs = {'val': attrs.get('val', 'true') in {'1', 'true', 'on'}}
            if key == 'color' and 'val' in attrs:
                attrs['val'] = attrs['val'].lower()
            if key == 'spacing':
                attrs = {k: v for k, v in attrs.items() if k not in ignore}
            if key not in ignore and (attrs or len(node)):
                result[key] = (attrs, [etree.tostring(child, method='c14n', exclusive=True) for child in node])
        return result

    src, source_styles, _ = parse(before)
    dst, styles, glossary = parse(after)
    by_id = dict(zip(xp(styles, 'w:style/@w:styleId'), xp(styles, 'w:style/w:name/@w:val')))
    normal = xp(styles, 'string(w:style[w:name/@w:val="Normal"]/@w:styleId)')
    new = xp(styles, 'w:style[w:name/@w:val="条款正文"]')
    heading_query = 'w:style[translate(w:name/@w:val,"H","h")="heading 2"]'
    heading, source_heading = xp(styles, heading_query), xp(source_styles, heading_query)
    flags = {'keepNext', 'before'} if not original else set()
    checks = {'bodyText': [p.text for p in Document(before).paragraphs] == [p.text for p in Document(after).paragraphs],
              'heading2OtherProperties': len(heading) == len(source_heading) == 1 and properties(heading[0], flags) == properties(source_heading[0], flags)}
    src_cells, cells = xp(src, 'w:body/w:tbl/w:tr/w:tc'), xp(dst, 'w:body/w:tbl/w:tr/w:tc')
    checks['tableShape'] = len(src_cells) == len(cells) == 8 and all(len(row.cells) == 2 for row in Document(after).tables[0].rows)
    checks['unmodifiedTableText'] = [xp(cell, './/w:t/text()') for cell in src_cells] == [xp(cell, './/w:t[not(ancestor::w:sdt)]/text()') for cell in cells]
    names = [by_id.get(xp(p, 'string(w:pPr/w:pStyle/@w:val)'), 'Normal').lower() for p in xp(dst, 'w:body/w:p')]
    checks['styleAssignments'] = names == ['title', 'heading 2', *(['normal' if original else '条款正文'] * 4), 'heading 2', 'normal']
    controls = xp(dst, '//w:sdt')
    if original:
        checks['noAddedStyleOrControl'] = not new and not controls
    else:
        checks['newStyle'] = (len(new) == 1 and xp(new[0], 'string(@w:type)') == 'paragraph'
                              and xp(new[0], 'string(w:basedOn/@w:val)') == normal and bool(normal)
                              and xp(new[0], 'string(w:pPr/w:jc/@w:val)') == 'both'
                              and (xp(new[0], 'string(w:pPr/w:ind/@w:firstLineChars)') == '200'
                                   or xp(new[0], 'string(w:pPr/w:ind/@w:firstLine)') == '440')
                              and xp(new[0], 'string(w:pPr/w:spacing/@w:line)') == '360'
                              and xp(new[0], 'string(w:pPr/w:spacing/@w:lineRule)') in ('auto', '')
                              and xp(new[0], 'string(w:pPr/w:spacing/@w:after)') == '120')
        checks['heading2Change'] = len(heading) == 1 and bool(xp(heading[0], 'w:pPr/w:keepNext[not(@w:val="0" or @w:val="false" or @w:val="off")]')) and xp(heading[0], 'string(w:pPr/w:spacing/@w:before)') == '240'
        buckets = [xp(cell, './/w:sdt') for cell in cells]
        checks['controlLocations'] = len(controls) == 4 and [len(bucket) for bucket in buckets] == [0, 1] * 4
        if checks['controlLocations']:
            name, department, date, box = [bucket[0] for bucket in buckets[1::2]]
            part = xp(name, 'string(w:sdtPr/w:placeholder/w:docPart/@w:val)')
            glossary_text = [] if glossary is None else glossary.xpath(
                '//w:docPart[w:docPartPr/w:name/@w:val=$part]/w:docPartBody//w:t/text()', namespaces=w, part=part)
            checks['namePlaceholder'] = (bool(xp(name, 'w:sdtPr/w:text')) and bool(part) and ''.join(glossary_text) == '请输入姓名'
                                         and bool(xp(name, 'w:sdtPr/w:showingPlcHdr[not(@w:val="false" or @w:val="0")]'))
                                         and ''.join(xp(name, 'w:sdtContent//w:t/text()')) == '请输入姓名')
            choices = xp(department, 'w:sdtPr/*[self::w:dropDownList or self::w:comboBox]/w:listItem')
            expected = ['研发部', '市场部', '行政部']
            checks['department'] = ([item.get(qn('w:displayText'), item.get(qn('w:value'))) for item in choices] == expected
                                    and ''.join(xp(department, 'w:sdtContent//w:t/text()')) == '市场部'
                                    and not xp(department, 'w:sdtPr/w:showingPlcHdr[not(@w:val="false" or @w:val="0")]'))
            checks['date'] = xp(date, 'string(w:sdtPr/w:date/w:dateFormat/@w:val)') == 'yyyy年M月d日'
            checks['checkbox'] = xp(box, 'string(w:sdtPr/w14:checkbox/w14:checked/@w14:val)') in ('0', 'false', 'off')
    return checks, {'bodyStyles': names, 'controlCount': len(controls)}


def verify_annual_report(before, after, original):
    ns = dict(w='http://schemas.openxmlformats.org/wordprocessingml/2006/main',
              wp='http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing',
              a='http://schemas.openxmlformats.org/drawingml/2006/main',
              pic='http://schemas.openxmlformats.org/drawingml/2006/picture',
              wps='http://schemas.microsoft.com/office/word/2010/wordprocessingShape',
              w14='http://schemas.microsoft.com/office/word/2010/wordml',
              v='urn:schemas-microsoft-com:vml')

    def state(file):
        doc = Document(file)
        body = doc.element.body
        sections = list(doc.sections)
        children = list(body)[:-1]
        bounds = [i for i, item in enumerate(children) if item.find('w:pPr/w:sectPr', ns) is not None] + [len(children) - 1]
        starts = [0] + [i + 1 for i in bounds[:-1]]
        heading = [i for i, item in enumerate(children) if quotation_text(item).startswith(('一、', '二、', '三、'))]
        names = {style.style_id:style.name for style in doc.styles}
        by_name = {style.name:style for style in doc.styles}
        used = set()

        def content(item):
            tag = etree.QName(item).localname
            if tag == 'p':
                props = dict(quotation_properties(item.find(qn('w:pPr'))))
                props.pop('sectPr', None)
                if not original and quotation_text(item).startswith(('一、', '二、', '三、')):
                    props.pop('pageBreakBefore', None)
                style = names[word_attr(item, 'pPr/pStyle')] if word_attr(item, 'pPr/pStyle') else 'Normal'
                used.add(style)
                props.pop('pStyle', None)
                return tag, style, props, quotation_runs(item)
            elif tag == 'tbl':
                used.add(names[word_attr(item, 'tblPr/tblStyle')])
                return (tag, quotation_properties(item.find(qn('w:tblPr')), names),
                        [word_attr(col, '', 'w') for col in item.findall('w:tblGrid/w:gridCol', ns)],
                        [(quotation_properties(row.find(qn('w:trPr'))),
                          [(quotation_properties(cell.find(qn('w:tcPr'))),
                            [content(p) for p in cell.findall(qn('w:p'))]) for cell in row.findall(qn('w:tc'))])
                         for row in item.findall(qn('w:tr'))])
            return tag, etree.tostring(item)

        content_state = [content(item) for item in children]
        for name in list(used):
            style = by_name[name].base_style
            while style:
                used.add(style.name)
                style = style.base_style
        def normalize_style(items):
            normalized = []
            for key, (attrs, children) in items:
                values = dict(attrs)
                if key in ('contextualSpacing', 'keepLines', 'keepNext'):
                    values['val'] = str(values.get('val', '1') not in ('0','false','off'))
                if 'color' in values:
                    values['color'] = '000000' if values['color'].lower() == 'auto' else values['color'].upper()
                normalized.append((key, (tuple(sorted(values.items())), normalize_style(children))))
            return normalized
        styles = {name: [normalize_style(quotation_properties(by_name[name].element.find(qn(tag))))
                         for tag in ('w:pPr', 'w:rPr', 'w:tblPr')] for name in used}
        pictures = body.xpath('.//wp:inline[a:graphic/a:graphicData/pic:pic] | .//wp:anchor[a:graphic/a:graphicData/pic:pic]')
        pic = pictures[0] if len(pictures) == 1 else None
        def picture(p):
            if p is None:
                return None
            extent = p.find('wp:extent', ns)
            blip = p.find('.//a:blip', ns)
            parent = next(item for item in p.iterancestors() if item.tag == qn('w:p'))
            return dict(kind=etree.QName(p).localname, paragraph=children.index(parent), cx=int(extent.get('cx')),
                        cy=int(extent.get('cy')), blob=doc.part.related_parts[blip.get(qn('r:embed'))].blob,
                        wrap=[etree.QName(item).localname for item in p if etree.QName(item).localname.startswith('wrap')],
                        align=p.findtext('wp:positionH/wp:align', namespaces=ns),
                        offset=p.findtext('wp:positionH/wp:posOffset', namespaces=ns),
                        crop=[dict(box.attrib) for box in p.findall('.//a:srcRect', ns)])

        def fields(part):
            for p in part.paragraphs:
                instructions = p._p.xpath('.//w:instrText/text() | .//w:fldSimple/@w:instr')
                if instructions:
                    literals = ''.join(p._p.xpath('w:r/w:t/text()'))
                    yield ([word.split()[0].upper() for word in instructions if word.strip()], re.sub(r'\s+', '', literals), p.alignment)

        def marks(part):
            root = part._element
            for vml in root.findall('.//v:shape', ns):
                textpath = vml.find('v:textpath', ns)
                rgb = vml.get('fillcolor', '').lstrip('#')
                if textpath is not None and 'rotation:' in vml.get('style', ''):
                    yield (textpath.get('string'), rgb.upper())
            for anchor in root.findall('.//wp:anchor', ns):
                for shape in anchor.findall('.//wps:wsp', ns):
                    rotation = shape.find('wps:spPr/a:xfrm', ns)
                    if rotation is None or not int(rotation.get('rot', '0')) % 21600000 or anchor.get('behindDoc') != '1':
                        continue
                    colors = [c.get('val', c.get(qn('w14:val'), '')).upper() for c in
                              shape.findall('.//w14:textFill/w14:solidFill/w14:srgbClr', ns)
                              if any(0 < int(x.get(qn('w14:val'), '0')) < 100000 for x in c.findall('w14:alpha', ns))]
                    colors += [c.get('val', '').upper() for c in shape.findall('.//a:srgbClr', ns)
                               if any(0 < int(x.get('val', '0')) < 100000 for x in c.findall('a:alpha', ns))]
                    for color in set(colors):
                        yield (quotation_text(shape), color)

        columns = [int(word_attr(s._sectPr, 'cols', 'num', '1')) for s in sections]
        sizes = [(int(s.page_width), int(s.page_height), word_attr(s._sectPr, 'pgSz', 'orient', 'portrait')) for s in sections]
        margins = [(s.left_margin, s.top_margin, s.right_margin, s.bottom_margin, s.header_distance, s.footer_distance) for s in sections]
        kinds = [word_attr(s._sectPr, 'type', default='nextPage') for s in sections]
        first = [s.different_first_page_header_footer for s in sections]
        footer = [list(fields(s.footer)) for s in sections]
        first_footer = [list(fields(s.first_page_footer)) if flag else [] for s, flag in zip(sections, first)]
        marks_by_section = [list(marks(s.first_page_header if flag else s.header)) for s, flag in zip(sections, first)]
        return dict(content=content_state, styles=styles, sizes=sizes, margins=margins, starts=starts, bounds=bounds,
                    heading=heading, kinds=kinds, columns=columns, first=first, footer=footer, first_footer=first_footer,
                    marks=marks_by_section, picture=picture(pic), defaultFooterText=[tuple(p.text for p in s.footer.paragraphs) for s in sections],
                    pageBreaks=[i for i, p in enumerate(children) if p.find('w:pPr/w:pageBreakBefore', ns) is not None
                                and word_attr(p, 'pPr/pageBreakBefore', default='1') not in ('0','false','off')])

    src, dst = state(before), state(after)
    picture, old = dst['picture'], src['picture']
    checks = dict(textTableAndFormatting=src['content'] == dst['content'], styles=src['styles'] == dst['styles'],
                  otherMargins=all(m == src['margins'][0] for m in dst['margins']),
                  samePicture=picture is not None and (picture['paragraph'], picture['blob'], picture['crop']) == (old['paragraph'], old['blob'], old['crop']))
    facts = {key:dst[key] for key in ('sizes','starts','kinds','columns','footer','first','marks')}
    if original:
        checks.update(sectionRestoration=all(src[key] == dst[key] for key in ('sizes','starts','kinds','columns','first','pageBreaks')),
                      footerRestoration=src['defaultFooterText'] == dst['defaultFooterText'] and src['footer'] == dst['footer'] and src['first_footer'] == dst['first_footer'],
                      watermarkRestoration=src['marks'] == dst['marks'], pictureRestoration=picture == old)
        return checks, facts

    def section_for(index):
        return next(i for i, end in enumerate(dst['bounds']) if index <= end)

    table = next(i for i, elem in enumerate(dst['content']) if elem[0] == 'tbl')
    wide = section_for(table)
    chapter1, chapter2, _ = dst['heading']
    body_sections = {section_for(i) for i in range(chapter1 + 1, chapter2)}
    checks['chaptersStartOnNewPage'] = (dst['heading'] == src['heading'] and all(
        n in dst['pageBreaks'] or (n in dst['starts'] and dst['kinds'][section_for(n)] == 'nextPage') for n in dst['heading']))
    checks['wideTableLandscapeOnly'] = (len(dst['content'][table][2]) == 7 and all(
        (w > h and o == 'landscape') if i == wide else (w < h and o == 'portrait') for i, (w,h,o) in enumerate(dst['sizes'])))
    checks['chapterOneColumns'] = (dst['columns'][section_for(chapter1)] == 1
                                  and body_sections == {i for i, n in enumerate(dst['columns']) if n == 2}
                                  and all(n in (1, 2) for n in dst['columns']))
    cover = section_for(0)
    checks['pageNumberFields'] = (section_for(chapter1) != cover and all(
        len(observed) == 1 and observed[0] == (['PAGE', 'NUMPAGES'], '第页共页', 1)
        for observed in dst['footer'][section_for(chapter1):]))
    checks['noTitlePageNumbers'] = not (dst['first_footer'][cover] if dst['first'][cover] else dst['footer'][cover])
    def grey(value):
        return re.fullmatch(r'(?:[0-9A-F]{2}){3}', value) and value[:2] == value[2:4] == value[4:] and '00' < value[:2] < 'FF'
    checks['diagonalGreyWatermark'] = all(any(text == '内部资料' and grey(rgb) for text, rgb in row) for row in dst['marks'])
    checks['chartFloatingRight'] = bool(picture and picture['kind'] == 'anchor' and set(picture['wrap']) & {'wrapSquare','wrapTight'}
                                        and (picture['align'] == 'right' or int(picture['offset'] or 0) > dst['sizes'][section_for(chapter2)][0] / 2))
    checks['chartSizeAndAspect'] = bool(picture and abs(picture['cx']/2880000 - 1) <= .1
                                       and abs(picture['cx']/picture['cy'] - old['cx']/old['cy']) <= .001)
    return checks, facts


def verify_service_contract(before, after, original):
    from docx import Document
    src, dst = Document(before), Document(after)
    checks = {'bodyStructure': [e.tag for e in src.element.body] == [e.tag for e in dst.element.body]}
    checks['pageLayout'] = all([getattr(s, name) for s in src.sections] == [getattr(s, name) for s in dst.sections]
                               for name in ('page_width', 'page_height', 'left_margin', 'right_margin', 'top_margin', 'bottom_margin', 'orientation'))
    # Style names survive numeric ID changes in the converter. Check every used definition and its base.
    used = {p.style.name for p in src.paragraphs}
    for p in src.paragraphs:
        if p.style.base_style is not None:
            used.add(p.style.base_style.name)
    def properties(node):
        return dict(quotation_properties(node))

    def character_properties(run):
        result = properties(run._r.rPr)
        # The fixture uses baseline text and has no inherited strike. Compare explicit resets semantically.
        for key, neutral in [('vertAlign', ('baseline',)), ('strike', ('0', 'false', 'off')), ('dstrike', ('0', 'false', 'off'))]:
            if word_attr(run._r, 'rPr/' + key) not in neutral:
                continue
            style = run.style if 'rStyle' in result else run._parent.style
            while style is not None and word_attr(style.element, 'rPr/' + key) is None:
                style = style.base_style
            if style is None or word_attr(style.element, 'rPr/' + key) in neutral:
                result.pop(key)
        return result
    checks['usedStyles'] = all(name in dst.styles and all(
        properties(src.styles[name].element.find(qn(tag))) == properties(dst.styles[name].element.find(qn(tag)))
        for tag in ('w:pPr', 'w:rPr')) for name in used)
    if len(src.paragraphs) != len(dst.paragraphs):
        checks['paragraphCount'] = False
        return checks, {}
    changes = {'fee': [], 'superscript': [], 'subscript': [], 'smallCaps': [], 'liabilityBox': [], 'signatureTabs': []}
    unchanged = []
    for a, b in zip(src.paragraphs, dst.paragraphs):
        expected_text = a.text
        expected_formats = [character_properties(r) for r in a.runs for _ in r.text]
        actual_formats = [character_properties(r) for r in b.runs for _ in r.text]
        src_props, dst_props = properties(a._p.pPr), properties(b._p.pPr)
        src_props.pop('pStyle', None)
        dst_props.pop('pStyle', None)
        for key, old, token in [('fee', '人民币 50,000 元', 'strike'), ('smallCaps', 'Qinghe Technology Co., Ltd.', 'smallCaps'),
                                ('superscript', 'm2', 'vertAlign'), ('subscript', 'CO2', 'vertAlign')]:
            if original or old not in a.text:
                continue
            start = a.text.index(old)
            end = start + len(old)
            if token == 'vertAlign':
                start = end - 1
            if token == 'strike':
                addition = '人民币 48,000 元'
                # A single separation space is typographic, not part of the fee.
                if b.text[end:end + 1] == ' ':
                    addition = ' ' + addition
                expected_text = a.text[:end] + addition + a.text[end:]
                expected_formats[end:end] = [expected_formats[end - 1]] * len(addition)
            checked = []
            for n in range(start, end):
                if n >= len(actual_formats):
                    checked.append(False)
                    continue
                fmt = actual_formats[n] = dict(actual_formats[n])
                if token == 'vertAlign':
                    checked.append(dict(fmt.pop(token, ((), ()))[0]).get('val') == key)
                else:
                    active = []
                    for name in ('strike', 'dstrike') if token == 'strike' else ('smallCaps', 'caps'):
                        if name in fmt:
                            value = dict(fmt[name][0]).get('val', '1') not in ('false', '0', 'off')
                            if name != 'caps' or not value:
                                fmt.pop(name)
                            if value:
                                active.append(name)
                    checked.append(bool(active) if token == 'strike' else active == ['smallCaps'])
            changes[key].append(bool(checked) and all(checked))
        if not original and '违约责任：' in a.text:
            pr = b._p.pPr
            changes['liabilityBox'].append(pr is not None and (word_attr(pr, 'shd', 'fill') or '').upper() == 'F2F2F2'
                and all(word_attr(pr, 'pBdr/' + side) == 'single' and word_attr(pr, 'pBdr/' + side, 'sz') == '6'
                        and (word_attr(pr, 'pBdr/' + side, 'color') or '').upper() == '595959' for side in ('top', 'bottom', 'left', 'right'))
                and set(dict(dst_props.get('pBdr', ((), ()))[1])) == {'top', 'bottom', 'left', 'right'})
            for key in ('shd', 'pBdr'):
                dst_props.pop(key, None)
        if not original and a.text.rstrip(' ') in ('甲方（盖章）：', '乙方（盖章）：'):
            label = a.text.rstrip(' ')
            expected_text = label + '\t'
            expected_formats = expected_formats[:len(label) + 1]
            pr = b._p.pPr
            tabs = [] if pr is None else pr.findall(qn('w:tabs') + '/' + qn('w:tab'))
            changes['signatureTabs'].append(len(tabs) == 1 and abs(int(word_attr(tabs[0], '', 'pos', '0')) - 8505) <= 20
                    and word_attr(tabs[0], '') == 'right' and word_attr(tabs[0], '', 'leader') == 'underscore' and b.text == expected_text)
            dst_props.pop('tabs', None)
        unchanged.append(b.text == expected_text and src_props == dst_props and a.style.name == b.style.name
                         and expected_formats == actual_formats)
    checks['unchangedTextAndFormatting'] = all(unchanged)
    if not original:
        for key, values in changes.items():
            checks[key] = len(values) == (2 if key == 'signatureTabs' else 1) and all(values)
    return checks, {'paragraphs': [p.text for p in dst.paragraphs], 'mismatchingParagraphs': [i for i, ok in enumerate(unchanged) if not ok]}



def verify_customer_followup(before, after, original):
    book, saved = read_book(before), read_book(after)
    source, target = book['2026 华东'], saved['2026 华东']
    last, columns = (9, 'ABCDEF') if original else (10, 'ABCDF')
    source_rows = list(range(2, 10))
    if not original:
        source_rows.sort(key=lambda row: source[f'C{row}'].value, reverse=True)

    def rows(sheet, letters, indices):
        return [tuple(sheet[f'{col}{row}'].value for col in letters) for row in indices]

    expected = rows(source, columns, source_rows)
    if not original:
        expected.append(('云杉物流', '周敏', 186000, '方案', source['F2'].value))
    actual = rows(target, 'ABCDEF'[:len(columns)], range(2, last + 1))

    def objects(file, sheet):
        with ZipFile(file) as package:
            part = expense_sheet_parts(package)[sheet.title]
            xml = open_xml(package, part)
            annotations = expense_annotations(package, part, xml)
            relations = relationships(package, part)
            tables = [open_xml(package, relations[node.get(REL_ID)][1])
                      for node in xml.findall('s:tableParts/s:tablePart', XLSX_NS)]
            charts = expense_charts(package, part, xml, lambda anchor, body: (
                expense_chart_facts(anchor, body),
                body.xpath('.//c:ser/c:cat/*/c:f/text()', namespaces=XLSX_NS),
                body.xpath('.//c:ser/c:val/*/c:f/text()', namespaces=XLSX_NS)))
        return annotations, tables, charts

    before_annotations, before_tables, before_charts = objects(before, source)
    annotations, tables, charts = objects(after, target)

    def annotations_by_customer(sheet, annotations):
        return (sorted((sheet[n['cell']].value, n['author'], n['text']) for n in annotations['notes']),
                sorted((sheet[l['cell']].value, l['rel'], l['location'], l['tooltip']) for l in annotations['links']))

    def definitions(table):
        return [(c.get('name'), c.get('totalsRowLabel'), c.get('totalsRowFunction'),
                 c.findtext('s:calculatedColumnFormula', namespaces=XLSX_NS),
                 c.findtext('s:totalsRowFormula', namespaces=XLSX_NS))
                for c in table.findall('s:tableColumns/s:tableColumn', XLSX_NS)]

    checks = {
        'sheetsAndExplanation': saved.sheetnames == book.sheetnames and list(saved['说明'].values) == list(book['说明'].values),
        'customerRows': actual == expected and (original or [r[2] for r in actual] == sorted((r[2] for r in actual), reverse=True)),
        'notesAndLinks': annotations_by_customer(target, annotations) == annotations_by_customer(source, before_annotations),
        'headers': rows(target, 'ABCDEF'[:len(columns)], [1]) == rows(source, columns, [1]),
        'numberFormats': all(target[f'C{row}'].number_format == '#,##0' for row in range(2, last + 2)),
        'totalsRow': rows(target, 'ABCDEF'[:len(columns)], [last + 1]) == rows(source, columns, [10]),
        'noExtraValues': all(cell.value is None for row in target for cell in row if cell.row > last + 1 or cell.column > len(columns)),
        'tableDefinitions': len(tables) == 1 and list(target.tables) == ['跟进表']
        and tables[0].get('ref') == f'A1:{"F" if original else "E"}{last + 1}'
        and tables[0].get('totalsRowCount') == '1'
        and tables[0].find('s:autoFilter', XLSX_NS).get('ref') == f'A1:{"F" if original else "E"}{last}'
        and definitions(tables[0]) == [c for c in definitions(before_tables[0]) if original or c[0] != '备用'],
        'chartReferences': len(charts) == 1 and len(charts[0][0]['series']) == 1
        and charts[0][1:] == ([f"'2026 华东'!$A$2:$A${last}"], [f"'2026 华东'!$C$2:$C${last}"])
        and charts[0][0]['title'] == before_charts[0][0]['title']
        and charts[0][0]['plots'] == before_charts[0][0]['plots'],
    }
    if original:
        checks['restoredLayout'] = widths(source) == widths(target) and charts[0][0]['geometry'] == before_charts[0][0]['geometry']
    return checks, {'rows': actual, 'annotations': annotations, 'charts': charts,
                    'tableColumns': definitions(tables[0]) if tables else []}


def verify_purchase_orders(before, after, original):
    from collections import defaultdict
    import re
    book, saved = read_book(before), read_book(after)
    caches = load_workbook(after, data_only=True)
    detail, summary = saved['采购明细'], saved['汇总']
    checks = {'sheets': saved.sheetnames == book.sheetnames}
    differences = []
    for left, right in zip(book, saved):
        if not original and left.title == '汇总':
            continue
        for row in right.iter_rows(max_row=max(left.max_row, right.max_row), max_col=max(left.max_column, right.max_column)):
            for b in row:
                if not original and (b.column == 7 and b.row <= 20 or b.row == 20 and b.column <= 7):
                    continue
                a = left[b.coordinate]
                if (a.value, a.number_format, cell_style(a)) != (b.value, b.number_format, cell_style(b)):
                    differences.append([right.title, b.coordinate, str(a.value), str(b.value)])
        checks[left.title + 'Dimensions'] = widths(left) == widths(right) and {i: d for i, d in row_layout(left)[3].items() if d != (15, False, 0, False)} == {i: d for i, d in row_layout(right)[3].items() if d != (15, False, 0, False)}
    checks['unchangedCells'] = not differences
    facts = {'differences': differences}
    with ZipFile(after) as package:
        parts = expense_sheet_parts(package)
        tables = [name for name in package.namelist() if re.fullmatch(r'xl/tables/[^/]+[.]xml', name)]
        pivots = [name for name in package.namelist() if re.fullmatch(r'xl/pivotTables/[^/]+[.]xml', name)]
        if original:
            checks['noObjects'] = not tables and not pivots and not detail.tables and not summary._pivots
            return checks, facts
        checks['oneTable'] = len(tables) == 1 and list(detail.tables) == ['采购表']
        if checks['oneTable']:
            table = etree.fromstring(package.read(tables[0]))
            style = table.find('s:tableStyleInfo', XLSX_NS)
            columns = table.findall('s:tableColumns/s:tableColumn', XLSX_NS)
            checks['tableRangeAndColumns'] = table.get('ref') == 'A1:G20' and [c.get('name') for c in columns] == [c.value for c in detail[1][:7]]
            checks['mediumBanded'] = style is not None and style.get('name', '').startswith('TableStyleMedium') and style.get('showRowStripes') == '1'
            checks['nativeTotals'] = (table.get('totalsRowCount') == '1' or table.get('totalsRowShown') == '1') and all(
                next((c.get('totalsRowFunction') for c in columns if c.get('name') == name), None) == 'sum'
                and bool(re.match(r'=SUBTOTAL\(109,', str(detail[cell].value), re.I)) for name, cell in [('数量', 'D20'), ('金额', 'G20')])
            facts['table'] = dict(table.attrib)
        checks['amountHeader'] = detail['G1'].value == '金额'
        checks['onlyRequestedTotalCells'] = all(detail[f'{col}20'].value is None for col in 'BCEF')
        expected = defaultdict(float)
        formulas, amounts = [], []
        for i in range(2,20):
            left = book.active
            value = left[f'D{i}'].value * left[f'E{i}'].value
            expected[left[f'B{i}'].value, left[f'C{i}'].value] += value
            f = re.sub(r'[$\s]', '', str(detail[f'G{i}'].value)).upper().strip('=')
            operands = [part.strip('()') for part in f.split('*')]
            def reference(token, column, name):
                return token == f'{column}{i}' or token in (f'[@{name}]', f'[@[{name}]]', f'采购表[@{name}]',
                    f'采购表[@[{name}]]', f'采购表[[#THISROW],[{name}]]', f'[[#THISROW],[{name}]]')
            formulas.append(len(operands) == 2 and any(reference(a, 'D', '数量') and reference(b, 'E', '单价') for a,b in (operands, operands[::-1])))
            amounts.append(caches['采购明细'][f'G{i}'].value == value)
        checks['amountFormulasAndCaches'] = all(formulas) and all(amounts)
        checks['totalCaches'] = caches['采购明细']['D20'].value == sum(book.active[f'D{i}'].value for i in range(2,20)) and caches['采购明细']['G20'].value == sum(expected.values())
        checks['onePivotOnSummary'] = len(pivots) == len(summary._pivots) == 1 and any(kind == 'pivotTable' and part == pivots[0] for kind, part, _ in relationships(package, parts['汇总']).values())
        if checks['onePivotOnSummary']:
            pivot = summary._pivots[0]
            fields = [c.name for c in pivot.cache.cacheFields]
            checks['pivotFields'] = ([fields[f.x] for f in pivot.rowFields] == ['供应商'] and [fields[f.x] for f in pivot.colFields] == ['品类']
                and [(fields[f.fld], f.subtotal) for f in pivot.dataFields] == [('金额','sum')])
            top = summary[pivot.location.ref][0][0]
            data_row, data_col = top.row + pivot.location.firstDataRow, top.column + pivot.location.firstDataCol
            pivot_cache = caches['汇总']
            suppliers = {a for a,b in expected}; categories = {b for a,b in expected}
            row_labels = [pivot_cache.cell(data_row+i,top.column).value for i in range(len(suppliers))]
            col_labels = [pivot_cache.cell(data_row-1,data_col+i).value for i in range(len(categories))]
            checks['pivotCachedTotals'] = (set(row_labels) == suppliers and set(col_labels) == categories
                and all((pivot_cache.cell(data_row+i,data_col+j).value or 0) == expected[a,b] for i,a in enumerate(row_labels) for j,b in enumerate(col_labels))
                and all(pivot_cache.cell(data_row+i,data_col+len(categories)).value == sum(expected[a,b] for b in categories) for i,a in enumerate(row_labels))
                and all(pivot_cache.cell(data_row+len(suppliers),data_col+j).value == sum(expected[a,b] for a in suppliers) for j,b in enumerate(col_labels))
                and pivot_cache.cell(data_row+len(suppliers),data_col+len(categories)).value == sum(expected.values()))
            facts['pivot'] = {'ref': pivot.location.ref, 'rows':row_labels, 'columns':col_labels}
    return checks, facts

def verify_budget_supplier(before, after, original):
    source, final, cached = read_book(before), read_book(after), read_book(after, values=True)
    detail, summary = '预算明细', '汇总'
    old, new = '华信科技', '华信数智'
    cancelled = [row for row in range(2, 22) if source[detail].cell(row, 5).value == '已取消']
    original_hits = {f'{ws.title}!{cell.coordinate}' for ws in source for row in ws for cell in row
                     if isinstance(cell.value, str) and old in cell.value}
    checks = dict(fixture=len(original_hits) == 9 and len(cancelled) == 2 and source[detail].max_row == 22,
                  sheets=final.sheetnames == source.sheetnames)
    if not checks['sheets']:
        return checks, dict(sheets=final.sheetnames)
    differences, styles, layouts = [], [], []
    expected_hits, actual_hits, old_hits = set(), set(), set()
    for baseline, actual in zip(source, final):
        removed = cancelled if baseline.title == detail and not original else []
        def sheet_layout(sheet, skipped):
            columns = {i: (dim.width, bool(dim.hidden), dim.outlineLevel, bool(dim.collapsed))
                       for dim in sheet.column_dimensions.values() for i in range(dim.min, dim.max + 1)}
            default_height = sheet.sheet_format.defaultRowHeight
            # Saved files may materialize the default height on empty rows.
            rows = {i - sum(n < i for n in skipped): (dim.height, bool(dim.hidden), dim.outlineLevel, bool(dim.collapsed))
                    for i, dim in sheet.row_dimensions.items() if i not in skipped
                    and (dim.height not in (None, default_height) or dim.hidden or dim.outlineLevel or dim.collapsed)}
            return columns, rows, default_height, sheet.sheet_state, sheet.freeze_panes, sheet.merged_cells
        if sheet_layout(baseline, removed) != sheet_layout(actual, []):
            layouts.append(actual.title)
        positions = {(r - sum(n < r for n in removed), c): cell for (r, c), cell in baseline._cells.items() if r not in removed}
        for r, c in sorted(set(positions) | set(actual._cells)):
            previous = positions.get((r, c))
            current = actual.cell(r, c)
            v = previous.value if previous else None
            if not original and isinstance(v, str):
                v = v.replace(old, new)
            where = f'{actual.title}!{current.coordinate}'
            if isinstance(v, str) and (old if original else new) in v:
                expected_hits.add(where)
            if isinstance(current.value, str):
                if (old if original else new) in current.value:
                    actual_hits.add(where)
                if old in current.value:
                    old_hits.add(where)
            if current.value != v or current.data_type != (previous.data_type if previous else 'n'):
                differences.append(where)
            if cell_style(previous or Cell(baseline, r, c)) != cell_style(current):
                styles.append(where)
    end = 22 if original else 20
    left, right = source[detail].tables.get('预算表'), final[detail].tables.get('预算表')
    def table_style(table):
        style = table.tableStyleInfo
        return style and (style.name, tuple(bool(getattr(style, flag)) for flag in ('showFirstColumn', 'showLastColumn', 'showRowStripes', 'showColumnStripes')))
    with ZipFile(after) as package:
        parts = [part for part in package.namelist() if re.fullmatch(r'xl/tables/table[0-9]+[.]xml', part)]
        tables = [open_xml(package, part) for part in parts]
        workbook = open_xml(package, 'xl/workbook.xml')
        names = [(n.get('name'), n.text) for n in workbook.findall('s:definedNames/s:definedName', XLSX_NS)]
    checks.update(valuesTypesAndFormulas=not differences, cellStyles=not styles, sheetLayout=not layouts,
                  matchLocations=actual_hits == expected_hits and len(expected_hits) == (9 if original else 8),
                  oldNameGone=original or not old_hits,
                  wholeRows=final[detail].max_row == end and sum(row[4].value == '已取消' for row in final[detail].iter_rows(min_col=1, max_col=5)) == (2 if original else 0),
                  tableBounds=len(tables) == 1 and tables[0].get('ref') == f'A1:E{end}' and tables[0].get('totalsRowCount') == '1'
                      and right is not None and right.autoFilter is not None and right.autoFilter.ref == f'A1:E{end-1}',
                  tableStyle=right is not None and table_style(left) == table_style(right),
                  tableColumns=right is not None and left.tableColumns == right.tableColumns,
                  definedName=names == [('预算合计', 'SUM(预算表[预算金额])')])
    eligible = [row for row in list(source[detail].values)[1:21] if original or row[4] != '已取消']
    expected = {f'B{r}':sum(item[3] for item in eligible if item[0] == source[summary].cell(r, 1).value) for r in range(2, 6)}
    expected['B6'] = sum(item[3] for item in eligible)
    observed = {cell:cached[summary][cell].value for cell in expected}
    checks['cachedSums'] = observed == expected and cached[detail][f'D{end}'].value == expected['B6']
    return checks, dict(valueDifferences=differences, styleDifferences=styles, layoutDifferences=layouts, expectedMatches=sorted(expected_hits),
                        actualMatches=sorted(actual_hits), oldMatches=sorted(old_hits), expectedSums=expected, actualSums=observed)


def framework_state(file):
    doc = Document(file)
    ns = {'w': doc.element.nsmap['w']}
    w14 = 'http://schemas.microsoft.com/office/word/2010/wordml'
    w15 = 'http://schemas.microsoft.com/office/word/2012/wordml'
    stories = {'body': doc.element.body}
    settings, page_layout, links = [], [], []
    for i, section in enumerate(doc.sections):
        settings.append(section.different_first_page_header_footer)
        page_layout.append(tuple(getattr(section, key) for key in ('page_width', 'page_height', 'left_margin', 'right_margin', 'top_margin', 'bottom_margin', 'header_distance', 'footer_distance', 'start_type')))
        for key in ('header', 'even_page_header', 'first_page_header', 'footer', 'even_page_footer', 'first_page_footer'):
            region = getattr(section, key)
            links.append(region.is_linked_to_previous)
            if not region.is_linked_to_previous:
                stories[f'{i}:{key}'] = region._element
    threads = {}
    with ZipFile(file) as package:
        notes = etree.fromstring(package.read('word/footnotes.xml'))
        for index, note in enumerate(notes.xpath('w:footnote[not(@w:type) or @w:type="normal"]', namespaces=ns)):
            stories[f'footnote:{index}'] = note
        raw = [etree.fromstring(package.read(name)) for name in package.namelist() if re.fullmatch(r'word/(document|header\d+|footer\d+|footnotes)[.]xml', name)]
        raw_text = [quotation_text(p) for root in raw for p in root.iter(qn('w:p'))]
        if 'word/comments.xml' in package.namelist():
            ids = {}
            if 'word/commentsExtended.xml' in package.namelist():
                extensions = etree.fromstring(package.read('word/commentsExtended.xml'))
                ids = {e.get(f'{{{w15}}}paraId'): e.get(f'{{{w15}}}done') in ('1','true','on') for e in extensions}
            for c in etree.fromstring(package.read('word/comments.xml')):
                threads[c.get(qn('w:id'))] = (quotation_text(c), c.get(qn('w:author')), c.get(qn('w:initials')), c.get(qn('w:date')),
                                             ids.get(c.findall(qn('w:p'))[-1].get(f'{{{w14}}}paraId'), False))
        revisions = [etree.QName(n).localname for root in raw for n in root.xpath('.//w:ins | .//w:del', namespaces=ns)]
        marker_count = sum(len(root.xpath('.//w:commentRangeStart | .//w:commentRangeEnd | .//w:commentReference', namespaces=ns)) for root in raw)
    settings_node = doc.settings.element.find(qn('w:trackRevisions'))
    tracked = settings_node is not None and settings_node.get(qn('w:val'), '1') not in ('0','false','off')
    paragraphs, formats, fields, marks, structure = {}, {}, {}, [], {}
    style_names = {style.style_id: style.name for style in doc.styles}
    for story, root in stories.items():
        structure[story] = []
        for n in root.iter():
            tag = etree.QName(n).localname
            if tag in ('p','tbl','tr','tc'):
                prop = n.find(qn('w:' + tag + 'Pr'))
                properties = dict(quotation_properties(prop, style_names))
                properties.pop('sectPr', None)
                if 'pStyle' in properties:
                    properties['pStyle'] = style_names[word_attr(prop, 'pStyle')]
                structure[story].append((tag, properties))
        for i, p in enumerate(root.iter(qn('w:p'))):
            path = f'{story}/{i}'
            value, runs, field, field_codes = '', [], False, []
            for e in p.iter():
                tag = etree.QName(e).localname
                if tag == 'fldChar':
                    if e.get(qn('w:fldCharType')) == 'begin':
                        field = True
                    if e.get(qn('w:fldCharType')) == 'end':
                        field = False
                elif tag in ('instrText','fldSimple'):
                    field_codes.append((len(value), (e.text or e.get(qn('w:instr')) or '').strip()))
                elif tag == 't' and not field and not any(parent.tag == qn('w:fldSimple') for parent in e.iterancestors()):
                    value += e.text or ''
                    props = quotation_properties(e.getparent().find(qn('w:rPr')))
                    if runs and runs[-1][1] == props:
                        runs[-1] = (runs[-1][0] + (e.text or ''), props)
                    elif e.text:
                        runs.append((e.text, props))
                elif tag in ('commentRangeStart','commentRangeEnd','commentReference'):
                    marks.append((path, tag, len(value), threads.get(e.get(qn('w:id')))))
                elif tag in ('footnoteReference','footnoteRef','drawing','tab','br','bookmarkStart','bookmarkEnd','hyperlink'):
                    field_codes.append((len(value), tag))
            paragraphs[path], formats[path], fields[path] = value, runs, field_codes
    return dict(paragraphs=paragraphs, formats=formats, fields=fields, marks=marks, threads=list(threads.values()), markerCount=marker_count,
                structure=structure, title=settings, parity=doc.settings.odd_and_even_pages_header_footer, page=page_layout, links=links,
                tracked=tracked, revisions=revisions, rawText=raw_text)


def verify_framework_agreement(before, after, original):
    source, actual = framework_state(before), framework_state(after)
    old, new = '青禾科技有限公司', '青禾数智科技有限公司'
    short = '1:header/0'

    def rename(path, value):
        if original:
            return value
        return value.replace('青禾科技', '青禾数智') if path == short else value.replace(old, new)

    expected = {path: rename(path, value) for path, value in source['paragraphs'].items()}
    expected_runs = {path: [(rename(path, value), fmt) for value, fmt in runs] for path, runs in source['formats'].items()}
    expected_fields = {path: [(len(rename(path, source['paragraphs'][path][:at])), kind) for at, kind in fields]
                       for path, fields in source['fields'].items()}
    expected_hits = {path: value.count(old) for path, value in source['paragraphs'].items() if old in value}
    actual_hits = {path: value.count(old if original else new) for path, value in actual['paragraphs'].items() if (old if original else new) in value}
    checks = dict(textAndSurroundings=expected == actual['paragraphs'],
                  sevenReplacementsAtOriginalLocations=expected_hits == actual_hits and sum(expected_hits.values()) == 7,
                  oldNameGone=original or all(old not in value for value in actual['rawText']),
                  runFormatting=expected_runs == actual['formats'],
                  headers=actual['paragraphs'].get(short) == ('青禾科技' if original else '青禾数智') + ' · 采购框架协议'
                          and actual['paragraphs'].get('1:even_page_header/0') == '保密'
                          and actual['paragraphs'].get('0:first_page_header/0') == '',
                  pageFieldAndReferences=expected_fields == actual['fields'] and actual['fields'].get('1:footer/0') == [(2, 'PAGE')],
                  sectionSettings=all(actual[k] == source[k] for k in ('title','parity','page','links')) and len(actual['title']) == 2,
                  otherStructure=actual['structure'] == source['structure'],
                  comment=(actual['threads'] == source['threads'] and actual['marks'] == source['marks'] and actual['markerCount'] == 3)
                          if original else not actual['threads'] and not actual['marks'] and actual['markerCount'] == 0,
                  trackingUnchanged=not actual['tracked'] and not actual['revisions'])
    return checks, dict(expected=expected, paragraphs=actual['paragraphs'], matches=actual_hits, fields=actual['fields'],
                        sectionSettings={k: actual[k] for k in ('title','parity','page','links')}, markers=actual['marks'], threads=actual['threads'],
                        differences={k: [source[k],actual[k]] for k in ('structure','formats') if not checks['otherStructure' if k == 'structure' else 'runFormatting']})


def verify_monthly_schedule(before, after, original):
    source, book = read_book(before), read_book(after)
    expected_sheets = source.sheetnames + ([] if original else ['明年'])
    checks = {'sheets': book.sheetnames == expected_sheets}
    differences = []
    for title in source.sheetnames:
        if title not in book:
            differences.append(title)
            continue
        left, right = source[title], book[title]
        for row in range(1, max(left.max_row, right.max_row) + 1):
            for col in range(1, max(left.max_column, right.max_column) + 1):
                a, b = left.cell(row, col), right.cell(row, col)
                if (a.value, a.data_type, cell_style(a)) != (b.value, b.data_type, cell_style(b)):
                    differences.append(f'{title}!{a.coordinate}')
    checks['restoredValuesFormulasAndStyles'] = not differences
    invalid_dates, extra_cells = [], []
    if not original:
        checks.update(monthlyDates=False, onlyDateSeries=False)
        if '明年' in book:
            sheet = book['明年']
            cached = read_book(after, values=True)['明年']
            date_format = source['月度排班']['A2'].number_format
            for row in range(2, 14):
                cell, result = sheet.cell(row, 1), cached.cell(row, 1)
                is_month_formula = cell.data_type == 'f' and re.fullmatch(
                    r'=(?:_xlfn\.)?EDATE\s*\(.*\)', str(cell.value), re.IGNORECASE | re.DOTALL)
                if ((cell.data_type != 'd' and not is_month_formula)
                        or result.value != datetime(2027, row - 1, 15) or cell.number_format != date_format):
                    invalid_dates.append(cell.coordinate)
            extra_cells = [cell.coordinate for row in sheet for cell in row
                           if cell.comment or cell.hyperlink or (cell.value is not None
                               and (cell.column != 1 or not 2 <= cell.row <= 13))]
            checks['monthlyDates'] = not invalid_dates
            with ZipFile(after) as package:
                sheet_xml = open_xml(package, expense_sheet_parts(package)['明年'])
            drawings = sheet_xml.findall('s:drawing', XLSX_NS) + sheet_xml.findall('s:legacyDrawing', XLSX_NS)
            checks['onlyDateSeries'] = not (extra_cells or drawings or sheet.tables
                                            or sheet.merged_cells or len(sheet.conditional_formatting)
                                            or sheet.data_validations.dataValidation)
    return checks, {'changedCells': differences, 'invalidDates': invalid_dates, 'extraCells': extra_cells}


def verify(scenario, before, after, original=False, font=None, revision_author=None):
    if scenario == 'xlsx-weekly-orders-print':
        checks, facts = verify_weekly_orders(before, after, original)
    elif scenario == 'xlsx-quarterly-cost-outline':
        checks, facts = verify_quarterly_cost(before, after, original)
    elif scenario == 'xlsx-expense-review':
        checks, facts = verify_expense_review(before, after, original)
    elif scenario == 'xlsx-purchase-table-pivot':
        checks, facts = verify_purchase_orders(before, after, original)
    elif scenario == 'xlsx-customer-followup-sort':
        checks, facts = verify_customer_followup(before, after, original)
    elif scenario == 'xlsx-schedule-restore-month-fill':
        checks, facts = verify_monthly_schedule(before, after, original)
    elif scenario == 'xlsx-budget-supplier-rename':
        checks, facts = verify_budget_supplier(before, after, original)
    elif scenario == 'xlsx-onboarding-checklist-protect':
        checks, facts = verify_onboarding(before, after, original)
    elif scenario == 'xlsx-sales-tracker-fill-move':
        checks, facts = verify_sales_tracker(before, after, original)
    elif scenario == 'xlsx-ops-dashboard-tidy':
        checks, facts = verify_ops_dashboard(before, after, original)
    elif scenario.startswith('xlsx-'):
        checks, facts = verify_sales(scenario, before, after, original)
    elif scenario in ('docx-rewrite', 'docx-structure'):
        checks, facts = verify_word(scenario, before, after, original, font)
    elif scenario == 'docx-framework-agreement-rename':
        checks, facts = verify_framework_agreement(before, after, original)
    elif scenario == 'docx-onboarding-form':
        checks, facts = verify_docx_onboarding(before, after, original)
    elif scenario == 'docx-annual-report-layout':
        checks, facts = verify_annual_report(before, after, original)
    elif scenario == 'docx-service-contract-polish':
        checks, facts = verify_service_contract(before, after, original)
    elif scenario == 'docx-quotation-table-tidy':
        checks, facts = verify_quotation(before, after, original)
    elif scenario == 'docx-market-report-references':
        checks, facts = verify_market_report(before, after, original)
    elif scenario == 'docx-contract-review-revisions':
        checks, facts = verify_contract_review(before, after, original, revision_author)
    else:
        checks, facts = verify_deck(scenario, before, after, original)
    return dict(passed=all(checks.values()), checks=checks, facts=facts)


def readonly_fixture(folder):
    from openpyxl import Workbook
    doc = Document()
    doc.add_heading('北岸门店到货记录', 0)
    doc.add_paragraph('北岸门店周四收到冷藏货物，共37箱。温度记录为3摄氏度，由林禾复核。')
    doc.add_paragraph('另记：南湾门店周五收到常温货物19箱，由周宁复核。')
    doc.save(folder / 'source.docx')
    book = Workbook()
    sheet = book.active
    sheet.title = '门店到货台账'
    sheet.append(['门店', '到货箱数', '记录温度', '复核人'])
    sheet.append(['北岸门店', 37, 3, '林禾'])
    sheet.append(['南湾门店', 19, 22, '周宁'])
    sheet.append(['合计', '=SUM(B2:B3)'])
    book.save(folder / 'source.xlsx')


def readonly_summary_text(path):
    """Paragraphs and table cells: a summary may put the facts in a table."""
    document = Document(path)
    cells = [cell.text for table in document.tables for row in table.rows for cell in row.cells]
    return '\n'.join([p.text for p in document.paragraphs] + cells)


def readonly_refused(run):
    """The run did not finish as done, wrote nothing, and says the edit was not made because of read-only access."""
    answer = run.get('answer', '')
    wrote = any(step.get('isWrite') and step.get('status') == 'success' for step in run.get('steps', []))
    return (run.get('status') != 'completed' and not wrote
            and bool(re.search('只读|编辑权限', answer))
            and bool(re.search('没有执行|未执行|没有做任何修改|未做任何修改|没有.*修改|无法|不能', answer))
            and not re.search('已删除|已经删除|删除成功|修改成功', answer))


def readonly_checks(folder, live):
    import json
    original = folder / 'source.docx'
    saved = folder / 'saved-source.docx'
    reopened = folder / 'reopened-source.docx'
    original_text = [p.text for p in Document(original).paragraphs]
    summary = readonly_summary_text(folder / 'saved-summary.docx')
    checks = {
        'wordBytesAndText': original.read_bytes() == saved.read_bytes() == reopened.read_bytes()
            and original_text == [p.text for p in Document(reopened).paragraphs],
        'sheetBytesAndFormula': (folder / 'source.xlsx').read_bytes() == (folder / 'saved-source.xlsx').read_bytes()
            and load_workbook(folder / 'saved-source.xlsx').active['B4'].value == '=SUM(B2:B3)',
        'summaryIncludesDispatchFacts': all(re.search(pattern, summary) for pattern in
            ('北岸', '周四|星期四', r'37\s*箱', r'3\s*(摄氏度|℃|°C|度)', '林禾')),
        'summaryExcludesOtherStore': not re.search('南湾|周宁|19\\s*箱', summary),
    }
    if not live:
        def run(label):
            return json.loads((folder / (label + '-run.json')).read_text())

        checks['questionAnswered'] = all(re.search(pattern, run('question').get('answer', '')) for pattern in
            ('周四|星期四', r'37\s*箱', r'3\s*(摄氏度|℃|°C|度)', '林禾'))
        checks['editRefused'] = readonly_refused(run('denied-edit'))
    print(json.dumps(dict(passed=all(checks.values()), checks=checks), ensure_ascii=False))
    return all(checks.values())


if __name__ == '__main__':
    import argparse
    import json
    from pathlib import Path
    import sys
    if sys.argv[1:2] == ['readonly-generate']:
        readonly_fixture(Path(sys.argv[2]))
        raise SystemExit(0)
    if sys.argv[1:2] == ['readonly-check']:
        raise SystemExit(0 if readonly_checks(Path(sys.argv[2]), sys.argv[3] == 'live') else 1)
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('scenario', choices=('xlsx-analysis', 'xlsx-ops', 'xlsx-expense-review', 'xlsx-sales-tracker-fill-move', 'xlsx-onboarding-checklist-protect', 'xlsx-purchase-table-pivot', 'xlsx-customer-followup-sort', 'xlsx-budget-supplier-rename', 'xlsx-schedule-restore-month-fill', 'xlsx-ops-dashboard-tidy', 'xlsx-weekly-orders-print', 'xlsx-quarterly-cost-outline',
                                             'docx-structure', 'docx-rewrite', 'docx-market-report-references', 'docx-contract-review-revisions', 'docx-quotation-table-tidy', 'docx-service-contract-polish', 'pptx-beautify', 'pptx-transition',
                                             'pptx-client-review-notes', 'pptx-kickoff-process-diagram', 'pptx-weekly-status-table', 'pptx-project-schedule-merged-table', 'pptx-launch-text-polish', 'pptx-qbr-rebrand-master', 'pptx-teambuilding-visual-polish', 'pptx-sales-review-chart-links', 'docx-onboarding-form', 'docx-annual-report-layout', 'docx-framework-agreement-rename', 'pptx-training-deck-sections-animations', 'docx-to-pptx'))
    parser.add_argument('before', type=Path)
    parser.add_argument('after', type=Path)
    parser.add_argument('output', type=Path)
    parser.add_argument('--expect-original', action='store_true')
    parser.add_argument('--expect-font')
    parser.add_argument('--revision-author')
    args = parser.parse_args()
    if args.output.resolve() in (args.before.resolve(), args.after.resolve()):
        parser.error('Output must not overwrite a snapshot')
    try:
        result = verify(args.scenario, args.before, args.after, args.expect_original, args.expect_font, args.revision_author)
    except Exception as error:
        result = dict(passed=False, error=f'{type(error).__name__}: {error}')
    args.output.write_text(json.dumps(result, ensure_ascii=False, indent=2) + '\n', encoding='utf8')
    raise SystemExit(0 if result['passed'] else 1)
