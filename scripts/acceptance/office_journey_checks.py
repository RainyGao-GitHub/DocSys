#!/usr/bin/env python3
"""Independent saved-OOXML journey oracle; no model output or Office service required.

CLI: --scenario ppt-restructure|xlsx-delete|xlsx-update|docx-minutes --before FILE --after FILE --output JSON
Reports structural/content fidelity, not rendered visual quality or persistence before export.
Unsupported formula syntax fails explicitly instead of trusting a cached result.
"""
import argparse
import ast
import copy
import hashlib
import json
import math
from pathlib import Path
import posixpath
import re
import sys
import xml.etree.ElementTree as ET
import zipfile

NS = {
    'p': 'http://schemas.openxmlformats.org/presentationml/2006/main',
    'a': 'http://schemas.openxmlformats.org/drawingml/2006/main',
    'w': 'http://schemas.openxmlformats.org/wordprocessingml/2006/main',
    's': 'http://schemas.openxmlformats.org/spreadsheetml/2006/main',
    'r': 'http://schemas.openxmlformats.org/officeDocument/2006/relationships',
}
PROMPTS = {
    'docx-actions': '更新行动表中接口联调的负责人为周宁、日期为2026年11月17日，保留其他内容格式。',
    'docx-numbering': '将正式会议纪要的预算上限由12000元改为15000元，保留编号、标题、行动表和其他内容格式。',
    'ppt-text': '把封面标题改为“青禾项目　验收汇报”，保留标题中项目与验收之间的全角空格。其他页面、内容和格式保持原样，保存并检查是否一致。',
    'ppt-restructure': '请整理这份青禾项目周报：删除原第3页“已取消的旧方案”和原第6页重复的“本周进展”。'
        '在封面后新增一页目录，按正文顺序列出本周进展、费用概览、风险与应对、下周安排，目录不列附录。'
        '保留其余页面顺序、正文、版式、图片、表格和讲者备注，并保存。',
    'xlsx-delete': '请把明细表里状态为“已取消”的记录整行删除，让后面的记录紧密上移。'
        '保留其余记录和格式，让小计、合计以及汇总页继续用公式正确计算；备注页保持原样，保存文件。',
    'xlsx-update': '请将明细表中“联调连接线”的数量改为12，将“测试存储卡”的单价改为88，'
        '将所有“已取消”记录的状态改为“已关闭”。保留全部记录、原有公式和格式，'
        '确保小计、合计和汇总页正确计算，其他工作表的内容保持原样，并保存。',
    'docx-minutes': '请更新青禾项目周会纪要：把结论“本周按原计划推进。”改为'
        '“本周完成接口联调，下周进入验收。”；把“验收回归”的负责人改为李乔，截止日期改为11月17日。'
        '其他文字、表格内容和格式保持原样，并保存。',
}
EXPECTED = {
    'docx-actions': {'owner':'周宁','date':'2026年11月17日'},
    'docx-numbering': {'oldBudget': '12000', 'newBudget': '15000'},
    'ppt-text': {'title': '青禾项目　验收汇报', 'slideCount': 8},
    'ppt-restructure': {'slideCount': 7, 'titles': ['青禾项目周报', '目录', '本周进展', '费用概览',
        '风险与应对', '下周安排', '附录：指标口径'],
        'toc': ['本周进展', '费用概览', '风险与应对', '下周安排'], 'retainedOriginalPages': [1, 2, 4, 5, 7, 8]},
    'xlsx-delete': {'ids': ['QH-001', 'QH-003', 'QH-004', 'QH-006', 'QH-008', 'QH-009'],
        'dataRows': [2, 3, 4, 5, 6, 7], 'subtotalValues': [140, 135, 204, 300, 60, 80],
        'totalCell': 'G8', 'total': 919, 'summaryCell': '汇总!B2', 'summaryDependency': '明细!G8'},
    'xlsx-update': {'updates': {'E2': 12, 'F5': 88, 'D3': '已关闭', 'D6': '已关闭', 'D8': '已关闭'},
        'projects': {'联调连接线': {'row': 2, 'quantity': 12, 'subtotal': 420},
                     '测试存储卡': {'row': 5, 'unitPrice': 88, 'subtotal': 264}},
        'subtotalValues': [420, 520, 135, 264, 360, 300, 120, 60, 80],
        'totalCell': 'G11', 'total': 2259, 'summaryCell': '汇总!B2', 'summaryDependency': '明细!G11'},
    'docx-minutes': {'conclusion': '本周完成接口联调，下周进入验收。',
        'changedRow': ['验收回归', '李乔', '11月17日']},
}


def xml(package, path):
    return ET.fromstring(package.read(path))


def relationships(package, owner):
    directory, name = posixpath.split(owner)
    path = posixpath.join(directory, '_rels', name + '.rels')
    if path not in package.namelist():
        return {}
    result = {}
    for rel in xml(package, path):
        target = rel.get('Target')
        if rel.get('TargetMode') != 'External':
            target = posixpath.normpath(posixpath.join(directory, target)) if not target.startswith('/') else target[1:]
        result[rel.get('Id')] = (rel.get('Type').rsplit('/', 1)[-1], target, rel.get('TargetMode'))
    return result


def canonical(node, rels=None, package=None):
    """Compare semantic XML, resolving relationship IDs and ignoring editing identity."""
    if node is None:
        return None
    attrs = []
    for key, value in node.attrib.items():
        local = key.rsplit('}', 1)[-1]
        if key.startswith('{' + NS['w'] + '}rsid'):
            continue
        if node.tag == '{' + NS['p'] + '}cNvPr' and local in ('id', 'name'):
            continue
        if node.tag == '{' + NS['p'] + '}bgPr' and local == 'shadeToTitle' and value in ('0', 'false'):
            continue
        if key.startswith('{' + NS['r'] + '}') and rels is not None:
            kind, target, mode = rels[value]
            value = (kind, target if mode == 'External' else resource(package, target), mode)
        attrs.append((key, value))
    children = [canonical(child, rels, package) for child in node
                if child.tag not in ('{' + NS['w'] + '}proofErr', '{' + NS['w'] + '}lastRenderedPageBreak')]
    return (node.tag, sorted(attrs), node.text if node.text and node.text.strip() else '', children)


def resource(package, path):
    data = package.read(path)
    if path.endswith('.xml'):
        return canonical(ET.fromstring(data))
    return hashlib.sha256(data).hexdigest()


def texts(node, prefix):
    return [''.join(n.itertext()) for n in node.findall('.//' + prefix + ':t', NS)]


def ppt_semantic(node, package=None, rels=None):
    """Normalize observed OOXML defaults, never font, picture, table or note content."""
    node = copy.deepcopy(node)
    defaults = {
        'cSld': {'name': ''}, 'cNvPr': {'hidden': '0'},
        'nvPr': {'isPhoto': '0', 'userDrawn': '0'},
        'spPr': {'bwMode': 'auto'}, 'grpSpPr': {'bwMode': 'auto'},
        'bodyPr': {'anchor': 't', 'rtlCol': '0'},
        'tblPr': {k: '0' for k in ('firstRow', 'firstCol', 'lastRow', 'lastCol', 'bandRow', 'bandCol')},
        'ph': {'hasCustomPrompt': '0'}, 'sld': {'show': '1'},
        'sldLayout': {'matchingName': ''},
        'hf': {k: '1' for k in ('dt', 'ftr', 'hdr', 'sldNum')},
    }
    bool_attrs = {'b', 'i', 'txBox', 'rtlCol', 'noChangeAspect', 'noGrp', 'noRot', 'hidden',
                  'isPhoto', 'userDrawn', 'show', 'showMasterPhAnim', 'preserve', 'hasCustomPrompt',
                  'firstRow', 'firstCol', 'lastRow', 'lastCol', 'bandRow', 'bandCol'}
    empty = {'defRPr', 'endParaRPr', 'pPr', 'lstStyle', 'fillRect', 'hf'}
    for parent in reversed(list(node.iter())):
        local = parent.tag.rsplit('}', 1)[-1]
        for key, value in list(parent.attrib.items()):
            if key in bool_attrs:
                parent.set(key, {'true': '1', 'false': '0'}.get(value, value))
            if key == 'smtClean':
                del parent.attrib[key]
        for key, value in defaults.get(local, {}).items():
            if parent.get(key) == value:
                del parent.attrib[key]
        if local.startswith('ln') and parent.find('a:noFill', NS) is not None:
            # Stroke width/alignment cannot affect a line with no paint.
            for key in ('w', 'algn'):
                parent.attrib.pop(key, None)
        if local == 'fld' and parent.get('type', '').lower() in ('datetimefigureout', 'slidenum'):
            for text in parent.findall('a:t', NS):
                text.text = ''  # Volatile field display cache; field identity/type/style remain checked.
        for child in list(parent):
            child_local = child.tag.rsplit('}', 1)[-1]
            # The converter materializes an empty animation container on a second save.
            if child.tag == '{' + NS['p'] + '}timing' and not child.attrib and not len(child) and not (child.text or '').strip():
                parent.remove(child)
                continue
            if child_local in empty and not child.attrib and not len(child) and not (child.text or '').strip():
                parent.remove(child)
        # Editors materialize the required empty paragraph in an unused notes placeholder.
        # Only an otherwise empty text body is equivalent; authored blank lines remain significant.
        if local == 'txBody':
            paragraphs = parent.findall('a:p', NS)
            if len(paragraphs) == 1 and not paragraphs[0].attrib and not len(paragraphs[0]) and not (paragraphs[0].text or '').strip():
                parent.remove(paragraphs[0])
        if local in ('rPr', 'defRPr', 'endParaRPr'):
            # Character-property declaration order has no effect; color modifier order is retained.
            parent[:] = sorted(parent, key=lambda child: child.tag)
        # A transition without an effect or timing has the same click behavior as none.
        for child in list(parent):
            if child.tag == '{http://schemas.openxmlformats.org/markup-compatibility/2006}AlternateContent':
                transitions = child.findall('.//p:transition', NS)
                if transitions and all(not len(t) and set(t.attrib) <= {
                        'advClick', '{http://schemas.microsoft.com/office/powerpoint/2010/main}dur'}
                        and t.get('advClick', '1') == '1' for t in transitions):
                    parent.remove(child)
    # showMasterPhAnim only changes placeholder animation; these fixtures have no animations.
    if not node.findall('.//p:timing', NS):
        node.attrib.pop('showMasterPhAnim', None)
    if node.tag == '{' + NS['p'] + '}sldLayout':
        # This is the layout authoring flag, not a shape visibility/style property.
        node.attrib.pop('userDrawn', None)
    return canonical(node, rels, package)


def semantic_differences(before, after, path='', limit=30):
    """Return diagnostic leaf differences, allowing only one EMU coordinate roundoff."""
    differences = []
    def compare(left, right, location):
        if len(differences) >= limit or left == right:
            return
        if isinstance(left, dict) and isinstance(right, dict):
            for key in sorted(set(left) | set(right)):
                compare(left.get(key), right.get(key), location + '/' + str(key))
        elif isinstance(left, (list, tuple)) and isinstance(right, (list, tuple)):
            if len(left) != len(right):
                differences.append({'path': location, 'beforeCount': len(left), 'afterCount': len(right)})
            for i, (x, y) in enumerate(zip(left, right)):
                # Canonical attribute pairs contain coordinate names and string values.
                if isinstance(x, (list, tuple)) and isinstance(y, (list, tuple)) and len(x) == len(y) == 2:
                    if x[0] == y[0] and x[0] in ('x', 'y', 'cx', 'cy', 'h', 'w'):
                        try:
                            if abs(int(x[1]) - int(y[1])) <= 1:
                                continue
                        except (ValueError, TypeError):
                            pass
                compare(x, y, location + '/' + str(i))
        else:
            differences.append({'path': location, 'before': left, 'after': right})
    compare(before, after, path)
    return differences


def inspect_pptx(path):
    with zipfile.ZipFile(path) as package:
        owner = 'ppt/presentation.xml'
        root = xml(package, owner)
        rels = relationships(package, owner)
        slides = []
        for entry in root.findall('p:sldIdLst/p:sldId', NS):
            slide_path = rels[entry.get('{' + NS['r'] + '}id')][1]
            slide = xml(package, slide_path)
            slide_rels = relationships(package, slide_path)
            notes = [target for kind, target, mode in slide_rels.values() if kind == 'notesSlide']
            content = texts(slide, 'a')
            slides.append({'text': content, 'title': content[0] if content else '',
                'content': ppt_semantic(slide, package, slide_rels),
                'notes': [ppt_semantic(xml(package, n), package, relationships(package, n)) for n in notes],
                'layout': [ppt_semantic(xml(package, target)) for kind, target, mode in slide_rels.values()
                           if kind == 'slideLayout'],
                'fonts': [dict(n.attrib) for n in slide.findall('.//a:rPr/a:ea', NS)]
                    + [dict(n.attrib) for n in slide.findall('.//a:rPr/a:latin', NS)]
                    + [dict(n.attrib) for n in slide.findall('.//a:rPr/a:cs', NS)],
                'noteText': [texts(xml(package, n), 'a') for n in notes],
                'pictures': len(slide.findall('.//p:pic', NS)),
                'tables': len(slide.findall('.//a:tbl', NS))})
        typography, font_mappings = [], []
        for part in sorted(package.namelist()):
            if part.startswith('ppt/theme/') and part.endswith('.xml'):
                theme = xml(package, part)
                typography.append({'fontScheme': canonical(theme.find('a:themeElements/a:fontScheme', NS))})
                font_mappings.append({'part': part, 'fonts': [dict(font.attrib)
                    for group in ('majorFont', 'minorFont')
                    for font in theme.findall('.//a:' + group + '/a:font', NS)]})
            elif part.startswith('ppt/slideMasters/slideMaster') and part.endswith('.xml'):
                master = xml(package, part)
                style = master.find('p:txStyles', NS)
                typography.append({'textStyles': ppt_semantic(style) if style is not None else None})
        return {'size': canonical(root.find('p:sldSz', NS)), 'slides': slides, 'typography': typography,
                'themeFontMappings': font_mappings}


def check_ppt_text(before, after):
    expected = copy.deepcopy(before)
    slide = expected['slides'][0]
    slide['title'] = slide['text'][0] = EXPECTED['ppt-text']['title']
    def replace_title(value):
        if isinstance(value, (list, tuple)):
            return [replace_title(item) for item in value]
        return EXPECTED['ppt-text']['title'] if value == '青禾项目周报' else value
    slide['content'] = replace_title(slide['content'])
    for deck in (expected, after):
        for item in deck['slides']:
            item.pop('noteText', None)
    differences = semantic_differences(expected, after, 'presentation', 30)
    checks = {'sourceFixture': len(before['slides']) == 8 and before['slides'][0]['title'] == '青禾项目周报',
              'titleWithExactSpace': after['slides'][0]['title'] == EXPECTED['ppt-text']['title'],
              'onlyTitleChanged': not differences}
    return checks, {'differences': differences}


def check_ppt(before, after):
    original = before['slides']
    final = after['slides']
    titles = ['青禾项目周报', '本周进展', '已取消的旧方案', '费用概览', '风险与应对',
              '本周进展', '下周安排', '附录：指标口径']
    checks = {'sourceFixture': [s['title'] for s in original] == titles
              and original[1]['pictures'] == 1 and original[3]['tables'] == 1
              and all(s['notes'] for s in original),
              'slideCount': len(final) == 7, 'pageSizePreserved': before['size'] == after['size'],
              'themeAndMasterTypographyPreserved': not semantic_differences(before['typography'], after['typography'])}
    fidelity = []
    for old, new in ((0, 0), (1, 2), (3, 3), (4, 4), (6, 5), (7, 6)):
        if old >= len(original) or new >= len(final):
            continue
        facts = {'originalPage': old + 1, 'finalPage': new + 1, 'differences': {}}
        for component in ('content', 'notes', 'layout', 'fonts', 'pictures', 'tables'):
            diff = semantic_differences(original[old][component], final[new][component], component)
            if diff:
                facts['differences'][component] = diff
        facts['rawNoteTextChanged'] = original[old]['noteText'] != final[new]['noteText']
        fidelity.append(facts)
    checks['retainedPagesPreservedInOrder'] = len(final) == 7 and not any(f['differences'] for f in fidelity)
    toc = final[1]['text'] if len(final) > 1 else []
    joined = '\n'.join(toc)
    labels = EXPECTED['ppt-restructure']['toc']
    checks['tocTitle'] = bool(toc) and toc[0].strip() == '目录'
    checks['tocEntriesInOrder'] = all(joined.count(label) == 1 for label in labels) and (
        [joined.find(label) for label in labels] == sorted(joined.find(label) for label in labels))
    checks['tocExcludesAppendixAndDeletedPages'] = all(label not in joined for label in ('附录', '旧方案'))
    return checks, {'titles': [s['title'] for s in final], 'tocText': toc, 'fidelity': fidelity,
                    'geometryToleranceEMU': 1, 'volatileFieldCachesComparedSeparately': True,
                    'typographyDifferences': semantic_differences(before['typography'], after['typography'], 'typography', 40),
                    'themeFontMappingsRemoved': [font for group in before['themeFontMappings']
                        for font in group['fonts'] if font not in [f for g in after['themeFontMappings'] for f in g['fonts']]]}


def spreadsheet_semantic(node, palette=None):
    """Normalize effective formatting; preserve unknown attributes and print/freeze settings."""
    node = copy.deepcopy(node)
    palette = palette or {}
    s = '{' + NS['s'] + '}'
    defaults = {
        'sheetView': {'zoomScale': '100', 'showGridLines': '1', 'showRowColHeaders': '1', 'rightToLeft': '0'},
        'printOptions': {'headings': '0', 'gridLines': '0', 'horizontalCentered': '0', 'verticalCentered': '0'},
        'pageSetup': {'scale': '100', 'fitToWidth': '1', 'fitToHeight': '1', 'pageOrder': 'downThenOver',
            'orientation': 'portrait', 'usePrinterDefaults': '1', 'blackAndWhite': '0', 'draft': '0',
            'cellComments': 'none', 'useFirstPageNumber': '0', 'errors': 'displayed', 'copies': '1',
            'horizontalDpi': '600', 'verticalDpi': '600'},
        'col': {'hidden': '0', 'bestFit': '0', 'outlineLevel': '0', 'collapsed': '0'},
        'row': {'hidden': '0', 'outlineLevel': '0', 'collapsed': '0'},
        'alignment': {'horizontal': 'general', 'vertical': 'bottom', 'textRotation': '0',
                      'wrapText': '0', 'shrinkToFit': '0', 'indent': '0', 'readingOrder': '0'},
    }
    toggles = {'applyFont', 'applyFill', 'applyBorder', 'applyAlignment', 'applyProtection', 'applyNumberFormat',
               'customWidth', 'customHeight', 'hidden', 'bestFit', 'collapsed', 'wrapText', 'shrinkToFit',
               'showGridLines', 'showRowColHeaders', 'rightToLeft', 'headings', 'gridLines', 'horizontalCentered',
               'verticalCentered', 'usePrinterDefaults', 'blackAndWhite', 'draft', 'useFirstPageNumber'}
    for parent in reversed(list(node.iter())):
        local = parent.tag.rsplit('}', 1)[-1]
        parent.attrib.pop('{http://schemas.openxmlformats.org/markup-compatibility/2006}Ignorable', None)
        for key, value in list(parent.attrib.items()):
            if key in toggles or local in ('b', 'i', 'strike', 'outline', 'shadow') and key == 'val':
                parent.set(key, {'true': '1', 'false': '0'}.get(value, value))
            if key in ('val', 'width', 'ht', 'ySplit', 'xSplit'):
                try:
                    parent.set(key, format(float(value), '.15g'))
                except ValueError:
                    pass
        if local in ('b', 'i', 'strike', 'outline', 'shadow'):
            parent.set('val', parent.get('val', '1'))
        if local in ('color', 'fgColor', 'bgColor'):
            if parent.get('indexed') in palette:
                parent.set('rgb', palette[parent.attrib.pop('indexed')])
            if parent.get('rgb'):
                # Spreadsheet RGB alpha is reserved/ignored for cell formatting.
                parent.set('rgb', parent.get('rgb')[-6:].upper())
        if local == 'sheetView':
            for key in ('tabSelected', 'topLeftCell'):
                parent.attrib.pop(key, None)
        if local == 'mergeCells':
            declared = parent.attrib.pop('count', None)
            if declared is not None and int(declared) != len(parent):
                raise ValueError('Incorrect mergeCells count')
        if local == 'pageSetup' and parent.get('useFirstPageNumber', '0') == '0':
            parent.attrib.pop('firstPageNumber', None)
        for key, value in defaults.get(local, {}).items():
            if parent.get(key) == value:
                del parent.attrib[key]
        if local == 'patternFill':
            pattern = parent.get('patternType', 'none')
            if pattern == 'none':
                parent.clear()
            elif pattern == 'solid':
                for bg in parent.findall('s:bgColor', NS):
                    parent.remove(bg)  # A solid fill uses only foreground paint.
        for child in list(parent):
            tag = child.tag.rsplit('}', 1)[-1]
            if tag == 'selection' or (tag in ('alignment', 'printOptions', 'pageSetup', 'headerFooter', 'patternFill')
                    and not child.attrib and not len(child)):
                parent.remove(child)
        if local in ('font', 'border', 'xf'):
            parent[:] = sorted(parent, key=lambda c: c.tag)
    return node


def formula_identity(expression):
    if expression is None:
        return None
    result, quote, index = [], None, 0
    while index < len(expression):
        value = expression[index]
        if quote:
            result.append(value)
            if value == quote:
                if index + 1 < len(expression) and expression[index + 1] == quote:
                    index += 1; result.append(expression[index])
                else: quote = None
        else:
            if value in ('"', "'"): quote = value
            result.append(value.upper() if 'a' <= value <= 'z' else value)
        index += 1
    return ''.join(result)


def inspect_xlsx(path):
    with zipfile.ZipFile(path) as package:
        def spreadsheet_text(root, preserve=False):
            mode = root.get('{http://www.w3.org/XML/1998/namespace}space')
            if mode is not None: preserve = mode == 'preserve'
            if root.tag == '{' + NS['s'] + '}t':
                return (root.text or '') if preserve else (root.text or '').strip(' \r\n')
            return ''.join(spreadsheet_text(child, preserve) for child in root if child.tag != '{' + NS['s'] + '}rPh')
        strings = []
        if 'xl/sharedStrings.xml' in package.namelist():
            strings = [spreadsheet_text(item) for item in xml(package, 'xl/sharedStrings.xml')]
        styles = xml(package, 'xl/styles.xml')
        # ECMA indexed colors used by the independent business fixtures.
        palette = {'8': '000000', '10': 'FF0000', '31': 'CCCCFF', '42': 'CCFFCC'}
        custom_palette = styles.findall('s:colors/s:indexedColors/s:rgbColor', NS)
        palette.update({str(i): c.get('rgb')[-6:] for i, c in enumerate(custom_palette)})
        formats = {int(n.get('numFmtId')): n.get('formatCode') for n in styles.findall('s:numFmts/s:numFmt', NS)}
        style_list = []
        for xf in styles.find('s:cellXfs', NS):
            effective = spreadsheet_semantic(xf, palette)
            attrs = {k: v for k, v in effective.attrib.items() if k not in ('fontId', 'fillId', 'borderId', 'numFmtId', 'xfId')}
            style_list.append({'attrs': attrs, 'format': formats.get(int(xf.get('numFmtId', '0')), int(xf.get('numFmtId', '0'))),
                'font': canonical(spreadsheet_semantic(styles.find('s:fonts', NS)[int(xf.get('fontId', '0'))], palette)),
                'fill': canonical(spreadsheet_semantic(styles.find('s:fills', NS)[int(xf.get('fillId', '0'))], palette)),
                'border': canonical(spreadsheet_semantic(styles.find('s:borders', NS)[int(xf.get('borderId', '0'))], palette)),
                'children': [canonical(child) for child in effective]})
        rels = relationships(package, 'xl/workbook.xml')
        sheets = {}
        for sheet in xml(package, 'xl/workbook.xml').findall('s:sheets/s:sheet', NS):
            path = rels[sheet.get('{' + NS['r'] + '}id')][1]
            root = xml(package, path)
            cells, rows, shared = {}, {}, {}
            for row in root.findall('s:sheetData/s:row', NS):
                properties = {k: v for k, v in spreadsheet_semantic(row).attrib.items() if k not in ('r', 'spans')}
                if 's' in properties:
                    properties['s'] = style_list[int(properties['s'])]
                defaults = root.find('s:sheetFormatPr', NS)
                default_height = float(defaults.get('defaultRowHeight', '15')) if defaults is not None else 15
                # Row insertion may materialize trailing empty rows at the sheet's automatic height.
                if len(row) or set(properties) - {'ht'} or ('ht' in properties and float(properties['ht']) != default_height):
                    rows[int(row.get('r'))] = properties
                for cell in row.findall('s:c', NS):
                    address, kind = cell.get('r'), cell.get('t', 'n')
                    raw = cell.findtext('s:v', None, NS)
                    formula = cell.find('s:f', NS)
                    value = raw
                    if kind == 's':
                        value, kind = strings[int(raw)], 'text'
                    elif kind == 'inlineStr':
                        value, kind = spreadsheet_text(cell), 'text'
                    elif kind == 'str':
                        kind = 'text'
                    elif kind == 'b':
                        value = raw in ('1', 'true')
                    elif kind == 'n' and raw not in (None, ''):
                        value = float(raw)
                    expression = formula_identity(formula.text) if formula is not None else None
                    if formula is not None and formula.get('t') == 'shared':
                        key = formula.get('si')
                        if expression:
                            shared[key] = (address, expression)
                        else:
                            source, expression = shared[key]
                            delta = int(re.search(r'\d+', address)[0]) - int(re.search(r'\d+', source)[0])
                            expression = re.sub(r'(\$?[A-Z]+)(\$?)(\d+)',
                                lambda m: m[1] + m[2] + str(int(m[3]) + (0 if m[2] else delta)), expression)
                    cells[address] = {'type': 'formula' if formula is not None else kind, 'value': value,
                                      'formula': expression, 'style': style_list[int(cell.get('s', '0'))]}
            metadata = copy.deepcopy(root)
            for child in list(metadata):
                if child.tag in ('{' + NS['s'] + '}sheetData', '{' + NS['s'] + '}dimension'):
                    metadata.remove(child)
            metadata = spreadsheet_semantic(metadata, palette)
            columns = metadata.find('s:cols', NS)
            if columns is not None:
                expanded = []
                for col in columns:
                    for index in range(int(col.get('min')), int(col.get('max')) + 1):
                        entry = copy.deepcopy(col)
                        entry.set('min', str(index)); entry.set('max', str(index))
                        if entry.get('style') is not None:
                            entry.set('style', json.dumps(style_list[int(entry.get('style'))], sort_keys=True))
                        expanded.append(entry)
                columns[:] = expanded
            sheets[sheet.get('name')] = {'cells': cells, 'rows': rows, 'metadata': canonical(metadata),
                                         'state': sheet.get('state', 'visible')}
        return sheets


REF = re.compile(r"(?<![A-Za-z0-9_])(?:(?:'([^']+)'|([\w\u4e00-\u9fff]+))!)?(\$?[A-Z]{1,3}\$?\d+)(?::(\$?[A-Z]{1,3}\$?\d+))?(?![A-Za-z0-9_])")


def evaluate(book, sheet, address, overrides=None, active=None):
    """Evaluate arithmetic/SUM/PRODUCT/ROUND and return direct reference dependencies."""
    overrides, active = overrides or {}, active or set()
    key = (sheet, address)
    if key in overrides:
        return overrides[key], set()
    if key in active:
        raise ValueError('Circular formula at %s!%s' % key)
    cell = book[sheet]['cells'].get(address)
    if cell is None:
        return 0, set()
    if cell['formula'] is None:
        if cell['type'] != 'n' or not isinstance(cell['value'], (float, int)):
            raise ValueError('Non-numeric reference at %s!%s' % key)
        return cell['value'], set()
    dependencies, values = set(), {}

    def reference(match):
        target_sheet = match[1] or match[2] or sheet
        start = match[3].replace('$', '')
        end = (match[4] or match[3]).replace('$', '')
        col, row = re.fullmatch(r'([A-Z]+)(\d+)', start).groups()
        end_col, end_row = re.fullmatch(r'([A-Z]+)(\d+)', end).groups()
        if col != end_col or int(end_row) < int(row):
            raise ValueError('Unsupported formula range: ' + match[0])
        refs = [(target_sheet, col + str(r)) for r in range(int(row), int(end_row) + 1)]
        dependencies.update(refs)
        results = [evaluate(book, s, a, overrides, active | {key})[0] for s, a in refs]
        name = 'ref_' + str(len(values))
        values[name] = results if match[4] else results[0]
        return name

    expression = REF.sub(reference, cell['formula'].lstrip('=').replace(';', ',')).replace('^', '**')
    tree = ast.parse(expression, mode='eval')

    def visit(node):
        if isinstance(node, ast.Expression):
            return visit(node.body)
        if isinstance(node, ast.Constant) and type(node.value) in (int, float):
            return node.value
        if isinstance(node, ast.Name) and node.id in values:
            return values[node.id]
        if isinstance(node, ast.UnaryOp) and isinstance(node.op, (ast.UAdd, ast.USub)):
            return visit(node.operand) * (-1 if isinstance(node.op, ast.USub) else 1)
        if isinstance(node, ast.BinOp):
            left, right = visit(node.left), visit(node.right)
            if isinstance(node.op, ast.Add): return left + right
            if isinstance(node.op, ast.Sub): return left - right
            if isinstance(node.op, ast.Mult): return left * right
            if isinstance(node.op, ast.Div): return left / right
            if isinstance(node.op, ast.Pow): return left ** right
        if isinstance(node, ast.Call) and isinstance(node.func, ast.Name) and not node.keywords:
            args = [visit(arg) for arg in node.args]
            flat = [item for arg in args for item in (arg if isinstance(arg, list) else [arg])]
            name = node.func.id.upper()
            if name == 'SUM': return sum(flat)
            if name == 'PRODUCT': return math.prod(flat)
            if name == 'ROUND' and len(args) == 2: return round(*args)
            if name == 'ABS' and len(args) == 1: return abs(args[0])
        raise ValueError('Unsupported formula syntax: ' + cell['formula'])

    return visit(tree), dependencies


def same_cell(a, b, formula=False):
    if a is None or b is None:
        return a == b
    keys = ('type', 'style') if formula else ('type', 'style', 'value', 'formula')
    return all(a[k] == b[k] for k in keys)


def formula_check(book, sheet, address, dependencies, expected, operation=None):
    cell = book[sheet]['cells'].get(address, {})
    if not cell.get('formula'):
        return False
    result, refs = evaluate(book, sheet, address)
    cache = cell.get('value')
    if refs != set(dependencies) or not math.isclose(result, expected, abs_tol=1e-7):
        return False
    if cache is not None and (type(cache) not in (int, float) or not math.isclose(cache, result, abs_tol=1e-7)):
        return False
    # Changing inputs catches correct-looking formulas which cancel dependencies or hardcode totals.
    for index, dependency in enumerate(sorted(dependencies)):
        for replacement in (7.25 + index, 19.5 + index):
            overrides = {dependency: replacement}
            observed = evaluate(book, sheet, address, overrides)[0]
            if operation == 'product' or (operation is None and len(dependencies) == 2 and address.startswith('G') and address != 'G8'):
                wanted = math.prod(evaluate(book, s, a, overrides)[0] for s, a in dependencies)
            else:
                wanted = sum(evaluate(book, s, a, overrides)[0] for s, a in dependencies)
            if not math.isclose(observed, wanted, abs_tol=1e-7):
                return False
    return True


def check_xlsx(before, after):
    b, a = before['明细'], after['明细']
    old, new = b['cells'], a['cells']
    ids = EXPECTED['xlsx-delete']['ids']
    checks = {'sourceFixture': [old.get('A' + str(r), {}).get('value') for r in range(2, 11)]
              == ['QH-%03d' % i for i in range(1, 10)]
              and [r for r in range(2, 11) if old.get('D' + str(r), {}).get('value') == '已取消'] == [3, 6, 8],
              'sheetInventory': list(before) == list(after),
              'detailLayoutPreserved': b['metadata'] == a['metadata'] and b['state'] == a['state'],
              'headerPreserved': all(same_cell(old.get(c + '1'), new.get(c + '1')) for c in 'ABCDEFG'),
              'remainingIdsContiguous': [new.get('A' + str(r), {}).get('value') for r in range(2, 8)] == ids,
              'remainingRecordsAndStyles': True, 'rowHeightsPreserved': b['rows'].get(1) == a['rows'].get(1),
              'subtotalFormulas': True}
    original_rows = [2, 4, 5, 7, 9, 10]
    for row, source in enumerate(original_rows, 2):
        for col in 'ABCDEFG':
            checks['remainingRecordsAndStyles'] &= same_cell(old.get(col + str(source)), new.get(col + str(row)), col == 'G')
        checks['rowHeightsPreserved'] &= b['rows'].get(source) == a['rows'].get(row)
        checks['subtotalFormulas'] &= formula_check(after, '明细', 'G' + str(row),
            {('明细', 'E' + str(row)), ('明细', 'F' + str(row))}, EXPECTED['xlsx-delete']['subtotalValues'][row - 2])
    checks['totalRowMoved'] = all(same_cell(old.get(c + '11'), new.get(c + '8'), c == 'G') for c in 'ABCDEFG')
    checks['rowHeightsPreserved'] &= b['rows'].get(11) == a['rows'].get(8)
    checks['noExtraOrHiddenRecords'] = all(not cell['formula'] and cell['value'] in (None, '')
        for address, cell in new.items() if address not in {c + str(r) for c in 'ABCDEFG' for r in range(1, 9)})
    checks['totalFormula'] = formula_check(after, '明细', 'G8', {('明细', 'G' + str(r)) for r in range(2, 8)}, 919)
    checks['summaryFormula'] = formula_check(after, '汇总', 'B2', {('明细', 'G8')}, 919)
    checks['otherSheetsPreserved'] = True
    for name in before:
        if name == '明细':
            continue
        left, right = copy.deepcopy(before[name]), copy.deepcopy(after.get(name))
        if name == '汇总' and right is not None:
            checks['otherSheetsPreserved'] &= same_cell(left['cells'].pop('B2', None), right['cells'].pop('B2', None), True)
        checks['otherSheetsPreserved'] &= left == right
    return checks, {'ids': [new.get('A' + str(r), {}).get('value') for r in range(2, 8)],
        'total': evaluate(after, '明细', 'G8')[0], 'summary': evaluate(after, '汇总', 'B2')[0]}


def check_xlsx_update(before, after):
    expected = EXPECTED['xlsx-update']
    old, new = before['明细']['cells'], after['明细']['cells']
    checks = {
        'sourceFixture': [old.get('A' + str(r), {}).get('value') for r in range(2, 11)]
            == ['QH-%03d' % i for i in range(1, 10)]
            and old.get('B2', {}).get('value') == '联调连接线'
            and old.get('B5', {}).get('value') == '测试存储卡'
            and [r for r in range(2, 11) if old.get('D' + str(r), {}).get('value') == '已取消'] == [3, 6, 8],
        'sheetInventory': list(before) == list(after),
        'detailLayoutAndRowsPreserved': all(before['明细'][key] == after['明细'][key]
                                           for key in ('metadata', 'rows', 'state')),
        'cellInventoryPreserved': set(old) == set(new),
        'requestedValuesAndTypes': all(new.get(address, {}).get('value') == value
            and new[address]['type'] == ('text' if isinstance(value, str) else 'n')
            and new[address]['formula'] is None for address, value in expected['updates'].items()),
        'otherValuesTypesAndStylesPreserved': True,
        'originalFormulasPreserved': True,
        'subtotalFormulas': True,
    }
    for address, original in old.items():
        actual = new.get(address)
        if address in expected['updates']:
            checks['otherValuesTypesAndStylesPreserved'] &= actual is not None and actual['style'] == original['style']
        elif original['formula'] is not None:
            checks['otherValuesTypesAndStylesPreserved'] &= same_cell(original, actual, True)
        else:
            checks['otherValuesTypesAndStylesPreserved'] &= same_cell(original, actual)
        if original['formula'] is not None:
            checks['originalFormulasPreserved'] &= actual is not None and actual['formula'] == original['formula']
    for row, value in enumerate(expected['subtotalValues'], 2):
        checks['subtotalFormulas'] &= formula_check(after, '明细', 'G' + str(row),
            {('明细', 'E' + str(row)), ('明细', 'F' + str(row))}, value, operation='product')
    checks['totalFormula'] = formula_check(after, '明细', 'G11', {('明细', 'G' + str(r)) for r in range(2, 11)}, 2259)
    checks['summaryFormula'] = formula_check(after, '汇总', 'B2', {('明细', 'G11')}, 2259)
    checks['otherSheetsPreserved'] = True
    for name in before:
        if name == '明细':
            continue
        left, right = copy.deepcopy(before[name]), copy.deepcopy(after.get(name))
        if name == '汇总' and right is not None:
            original, actual = left['cells'].pop('B2', None), right['cells'].pop('B2', None)
            checks['otherSheetsPreserved'] &= same_cell(original, actual, True)
            checks['originalFormulasPreserved'] &= actual is not None and actual['formula'] == original['formula']
        checks['otherSheetsPreserved'] &= left == right
    fidelity = []
    for name in before:
        if name not in after:
            continue
        diffs = {key: semantic_differences(before[name][key], after[name][key], key, 8)
                 for key in ('metadata', 'rows', 'state')}
        styles = [{'cell': address, 'differences': semantic_differences(cell['style'], after[name]['cells'][address]['style'], 'style', 8)}
                  for address, cell in before[name]['cells'].items() if address in after[name]['cells']
                  and cell['style'] != after[name]['cells'][address]['style']]
        fidelity.append({'sheet': name, 'differences': {k: v for k, v in diffs.items() if v}, 'styleDifferences': styles[:8]})
    return checks, {'updates': {address: new.get(address, {}).get('value') for address in expected['updates']},
                    'subtotals': [evaluate(after, '明细', 'G' + str(r))[0] for r in range(2, 11)],
                    'total': evaluate(after, '明细', 'G11')[0], 'summary': evaluate(after, '汇总', 'B2')[0],
                    'fidelity': fidelity}


def word_signature(node):
    if node.tag not in ('{' + NS['w'] + '}p', '{' + NS['w'] + '}hyperlink'):
        return (canonical(ET.Element(node.tag, node.attrib))[:3], [word_signature(c) for c in node])
    runs = []
    end_properties = canonical(node.find('w:pPr/w:rPr', NS))
    empty_paragraph = not texts(node, 'w')
    for child in node:
        if child.tag in ('{' + NS['w'] + '}proofErr', '{' + NS['w'] + '}lastRenderedPageBreak'):
            continue
        if child.tag == '{' + NS['w'] + '}r' and all(c.tag in ('{' + NS['w'] + '}rPr', '{' + NS['w'] + '}t') for c in child):
            style, value = canonical(child.find('w:rPr', NS)), ''.join(texts(child, 'w'))
            if empty_paragraph and not value and style == end_properties:
                continue  # A serialized empty run repeats the same paragraph-end formatting.
            if runs and runs[-1][0] == 'text' and runs[-1][1] == style:
                runs[-1][2] += value
            else:
                runs.append(['text', style, value])
        elif child.tag == '{' + NS['w'] + '}hyperlink':
            runs.append(['link', canonical(ET.Element(child.tag, child.attrib))[:3], word_signature(child)])
        else:
            runs.append(['xml', canonical(child)])
    return (node.tag, runs)


def word_semantic(node):
    node = copy.deepcopy(node)
    w = '{' + NS['w'] + '}'
    empty_properties = {'pBdr', 'spacing', 'ind', 'rPr', 'pPr', 'trPr', 'tcBorders', 'tblBorders', 'tblPr', 'tcPr'}
    toggles = {'b', 'bCs', 'i', 'iCs', 'noWrap', 'keepNext', 'keepLines', 'pageBreakBefore',
               'widowControl', 'trackRevisions', 'cantSplit', 'tblHeader', 'isLgl'}
    for parent in reversed(list(node.iter())):
        local = parent.tag.rsplit('}', 1)[-1]
        parent.attrib.pop('{http://schemas.openxmlformats.org/markup-compatibility/2006}Ignorable', None)
        if local == 't':
            # ElementTree retains significant text spaces regardless of xml:space spelling.
            parent.attrib.pop('{http://www.w3.org/XML/1998/namespace}space', None)
        if local in toggles:
            value = parent.get(w + 'val', '1')
            parent.set(w + 'val', {'true': '1', 'false': '0', 'on': '1', 'off': '0'}.get(value, value))
        for key, value in list(parent.attrib.items()):
            if key in (w + 'color', w + 'fill') or local == 'color' and key == w + 'val':
                parent.set(key, value.lower())
        if local == 'shd' and parent.get(w + 'val') == 'clear' and parent.get(w + 'color') == 'auto' \
                and parent.get(w + 'themeColor') is None:
            # No foreground pattern is rendered for clear; omitted color defaults to auto.
            del parent.attrib[w + 'color']
        if local == 'rFonts' and parent.get(w + 'hint') == 'default':
            del parent.attrib[w + 'hint']
        if local == 'rFonts':
            for slot in ('ascii', 'hAnsi', 'eastAsia', 'cs'):
                if parent.get(w + slot + 'Theme') is not None:
                    parent.attrib.pop(w + slot, None)
        if local == 'tblLook':
            flags = {'firstRow': 32, 'lastRow': 64, 'firstColumn': 128, 'lastColumn': 256, 'noHBand': 512, 'noVBand': 1024}
            bits = int(parent.get(w + 'val', '0'), 16)
            for key, bit in flags.items():
                value = parent.get(w + key)
                if value is not None:
                    bits = bits | bit if value in ('true', '1', 'on') else bits & ~bit
                    del parent.attrib[w + key]
            parent.set(w + 'val', format(bits, '04x'))
        if local == 'pgSz' and parent.get(w + 'orient') == 'portrait':
            del parent.attrib[w + 'orient']
        if local == 'cols':
            for key, value in {'num': '1', 'sep': '0', 'equalWidth': '1'}.items():
                if parent.get(w + key) == value:
                    del parent.attrib[w + key]
            if parent.get(w + 'num', '1') == '1' and not len(parent):
                parent.attrib.pop(w + 'space', None)  # Inter-column space has no effect in one column.
        if local == 'tbl' and parent.find('w:tblGrid', NS) is None:
            row = parent.find('w:tr', NS)
            widths = [c.find('w:tcPr/w:tcW', NS) for c in row.findall('w:tc', NS)] if row is not None else []
            if widths and all(c is not None and c.get(w + 'type') == 'dxa' for c in widths):
                grid = ET.Element(w + 'tblGrid')
                for width in widths:
                    ET.SubElement(grid, w + 'gridCol', {w + 'w': width.get(w + 'w')})
                parent.insert(1, grid)
        for child in list(parent):
            tag = child.tag.rsplit('}', 1)[-1]
            blank = not child.attrib and not len(child) and not (child.text or '').strip()
            if (tag in empty_properties or tag == 'r') and blank:
                parent.remove(child)
            elif tag == 'textDirection' and child.get(w + 'val') == 'lrTb':
                parent.remove(child)
            elif tag == 'noWrap' and child.get(w + 'val') == '0':
                parent.remove(child)
            elif tag == 'type' and child.get(w + 'val') == 'nextPage':
                parent.remove(child)
            elif tag == 'cols' and not child.attrib and not len(child):
                parent.remove(child)
        if local.endswith('Pr') or local in ('tblBorders', 'tcBorders', 'tblCellMar', 'tcMar', 'lvl'):
            parent[:] = sorted(parent, key=lambda c: c.tag)
    return node


def word_inactive_parts(package, document):
    """Recognize only unreferenced, inert generated support parts, with reasons."""
    w = '{' + NS['w'] + '}'
    ignored = {}
    names = set(package.namelist())
    refs = {n.get(w + 'val') for n in document.iter() if n.tag in (w + 'pStyle', w + 'rStyle', w + 'tblStyle')}
    styles_path = 'word/styles.xml'
    if styles_path in names:
        styles = word_semantic(xml(package, styles_path))
        active = [s for s in styles.findall('w:style', NS) if s.get(w + 'default') in ('1', 'true') or s.get(w + 'styleId') in refs]
        formatting = {'rPr', 'pPr', 'tblPr', 'tcPr', 'trPr'}
        has_effect = any((n.tag.rsplit('}', 1)[-1] in formatting and (n.attrib or len(n)))
                         or n.tag == w + 'basedOn'
                         for style in active for n in style.iter())
        defaults = styles.find('w:docDefaults', NS)
        has_effect |= defaults is not None and any(len(c) or c.attrib for c in defaults)
        if not refs and not has_effect:
            ignored[styles_path] = 'No style references; generated default styles contain no formatting.'
    has_drawing = any(document.findall('.//' + tag, NS) for tag in ('w:drawing', 'w:pict'))
    has_theme = any('Theme' in key or key.endswith('}themeColor') for n in document.iter() for key in n.attrib)
    if not has_drawing and not has_theme and (styles_path not in names or styles_path in ignored):
        for part in names:
            if part.startswith('word/theme/'):
                ignored[part] = 'No drawing or theme-dependent font/color in this document.'
    if 'word/fontTable.xml' in names and not has_drawing:
        root = xml(package, 'word/fontTable.xml')
        if not any(n.tag.rsplit('}', 1)[-1].startswith('embed') for n in root.iter()):
            ignored['word/fontTable.xml'] = 'Font inventory only; effective run font declarations are checked separately.'
    for kind in ('footnote', 'endnote'):
        part = 'word/' + kind + 's.xml'
        if part in names and not document.findall('.//w:' + kind + 'Reference', NS):
            root = xml(package, part)
            if all(n.get(w + 'type') in ('separator', 'continuationSeparator') for n in root):
                ignored[part] = 'Only unused note separator definitions.'
    if 'word/webSettings.xml' in names:
        root = xml(package, 'word/webSettings.xml')
        if all(n.tag.rsplit('}', 1)[-1] in ('allowPNG', 'doNotSaveAsSingleFile', 'optimizeForBrowser') for n in root):
            ignored['word/webSettings.xml'] = 'Web export preferences only.'
    return ignored


def word_settings(package, document, inactive, ignore_theme_language=False):
    root = word_semantic(xml(package, 'word/settings.xml'))
    no_tabs = not document.findall('.//w:tab', NS)
    no_drawings = not document.findall('.//w:drawing', NS) and not document.findall('.//w:pict', NS)
    no_math = not any('officeDocument/2006/math' in n.tag for n in document.iter())
    for child in list(root):
        local = child.tag.rsplit('}', 1)[-1]
        remove = local == 'zoom' or local == 'trackRevisions' and child.get('{' + NS['w'] + '}val') == '0'
        # ISO/IEC 29500-1 characterSpacingControl defaults to no compression.
        # https://learn.microsoft.com/en-us/dotnet/api/documentformat.openxml.wordprocessing.characterspacingcontrol
        empty = not len(child) and not (child.text or '').strip()
        remove |= child.tag == '{' + NS['w'] + '}compat' and empty and not child.attrib
        remove |= child.tag == '{' + NS['w'] + '}characterSpacingControl' and empty and child.attrib == {
            '{' + NS['w'] + '}val': 'doNotCompress'}
        remove |= local == 'defaultTabStop' and no_tabs
        remove |= local == 'shapeDefaults' and no_drawings or local == 'mathPr' and no_math
        remove |= local in ('themeFontLang', 'clrSchemeMapping') and any(p.startswith('word/theme/') for p in inactive)
        remove |= local == 'themeFontLang' and ignore_theme_language
        if local == 'clrSchemeMapping':
            defaults = {'bg1':'light1', 't1':'dark1', 'bg2':'light2', 't2':'dark2',
                        **{'accent' + str(i):'accent' + str(i) for i in range(1, 7)},
                        'hyperlink':'hyperlink', 'followedHyperlink':'followedHyperlink'}
            remove |= all(child.get('{' + NS['w'] + '}' + k) == v for k, v in defaults.items())
        remove |= local in ('footnotePr', 'endnotePr') and 'word/' + local[:-2] + 's.xml' in inactive
        if remove:
            root.remove(child)
    return canonical(root)


def word_support(package, document):
    inactive = word_inactive_parts(package, document)
    parts = {}
    for part in package.namelist():
        if not part.startswith('word/') or part.endswith('/') or part == 'word/document.xml' or part in inactive:
            continue
        if part == 'word/settings.xml':
            parts[part] = word_settings(package, document, inactive)
        elif part.endswith('.rels'):
            owner = part.replace('/_rels/', '/')[:-5]
            parts[part] = sorted(r for r in relationships(package, owner).values() if r[1] not in inactive)
        elif part.endswith('.xml'):
            parts[part] = canonical(word_semantic(xml(package, part)))
        else:
            parts[part] = resource(package, part)
    return parts, inactive


def word_document_semantic(package, root):
    node = word_semantic(root)
    inactive = word_inactive_parts(package, root)
    # Table-look flags have no formatting effect without an applied/default table style.
    if 'word/styles.xml' not in package.namelist() or 'word/styles.xml' in inactive:
        for table in node.findall('.//w:tbl', NS):
            props = table.find('w:tblPr', NS)
            if props is not None and props.find('w:tblStyle', NS) is None:
                for look in props.findall('w:tblLook', NS):
                    props.remove(look)
    return node


def word_facts(root):
    w = '{' + NS['w'] + '}'
    paragraphs = []
    for paragraph in root.findall('.//w:p', NS):
        runs = []
        for run in paragraph.findall('w:r', NS):
            text = ''.join(texts(run, 'w'))
            if not text:
                continue
            props = run.find('w:rPr', NS)
            fonts = props.find('w:rFonts', NS) if props is not None else None
            size = props.find('w:sz', NS) if props is not None else None
            runs.append({'text': text, 'fonts': {k.rsplit('}', 1)[-1]: v for k, v in fonts.attrib.items()}
                         if fonts is not None else {}, 'sizeHalfPoints': size.get(w + 'val') if size is not None else None})
        paragraphs.append({'text': ''.join(texts(paragraph, 'w')), 'runs': runs})
    return {'paragraphs': paragraphs,
            'tableGridWidths': [[c.get(w + 'w') for c in t.findall('w:tblGrid/w:gridCol', NS)]
                                for t in root.findall('.//w:tbl', NS)],
            'tableWidths': [t.get(w + 'w') for t in root.findall('.//w:tblPr/w:tblW', NS)],
            'cellWidths': [c.get(w + 'w') for c in root.findall('.//w:tcPr/w:tcW', NS)],
            'sections': [canonical(s) for s in root.findall('.//w:sectPr', NS)]}


def check_docx(before_path, after_path):
    with zipfile.ZipFile(before_path) as before, zipfile.ZipFile(after_path) as after:
        source, final = xml(before, 'word/document.xml'), xml(after, 'word/document.xml')
        body = source.find('w:body', NS)
        paragraphs = body.findall('w:p', NS)
        table = body.findall('w:tbl', NS)
        values = [[[''.join(texts(c, 'w')) for c in row.findall('w:tc', NS)]
                   for row in t.findall('w:tr', NS)] for t in table]
        source_paragraphs = [''.join(texts(p, 'w')) for p in paragraphs]
        valid = len(source_paragraphs) == 4 and source_paragraphs[0] in ('青禾项目周会纪要',
                '青禾　项目' + chr(8194) + '汇报' + chr(8195) + '事项' + chr(8201) + '金额' + chr(160) + '确认 😀') \
                and source_paragraphs[1:] == ['日期：2026年11月12日',
                '本周按原计划推进。', '预算上限为8000元，未经评审不得增加采购。'] and values == [[
                ['事项', '负责人', '截止日期'], ['接口联调', '林晨', '11月15日'],
                ['验收回归', '周宁', '11月16日'], ['发布评审', '陈予', '11月18日']]]
        if not valid:
            return {'sourceFixture': False}, {}
        paragraphs[2].find('.//w:t', NS).text = EXPECTED['docx-minutes']['conclusion']
        cells = table[0].findall('w:tr', NS)[2].findall('w:tc', NS)
        cells[1].find('.//w:t', NS).text = '李乔'
        cells[2].find('.//w:t', NS).text = '11月17日'
        expected_semantic, final_semantic = word_document_semantic(before, source), word_document_semantic(after, final)
        facts = {'expected': word_facts(expected_semantic), 'actual': word_facts(final_semantic),
                 'semanticDifferences': semantic_differences(word_signature(expected_semantic), word_signature(final_semantic), 'document', 40)}
        checks = {'sourceFixture': True,
                  'onlyRequestedContentChanged': [''.join(texts(p, 'w')) for p in source.findall('.//w:p', NS)]
                      == [''.join(texts(p, 'w')) for p in final.findall('.//w:p', NS)],
                  'documentStructureAndFormattingPreserved': not facts['semanticDifferences'],
                  'tableWidthsPreserved': facts['expected']['tableGridWidths'] == facts['actual']['tableGridWidths']
                      and facts['expected']['tableWidths'] == facts['actual']['tableWidths']
                      and facts['expected']['cellWidths'] == facts['actual']['cellWidths'],
                  'textFontsAndSizesPreserved': facts['expected']['paragraphs'] == facts['actual']['paragraphs']}
        # Media, styles, headers, footers and relationships must survive as well.
        support_before, inactive_before = word_support(before, source)
        support_after, inactive_after = word_support(after, final)
        facts['inactiveSupportParts'] = inactive_after
        parts, after_parts = set(support_before), set(support_after)
        facts['addedParts'] = sorted(after_parts - parts)
        facts['missingParts'] = sorted(parts - after_parts)
        facts['changedParts'] = []
        for part in sorted(parts & after_parts):
            left, right = support_before[part], support_after[part]
            if left != right:
                facts['changedParts'].append({'part': part, 'differences': semantic_differences(left, right, part, 10)})
        checks['otherDocumentPartsPreserved'] = not (facts['addedParts'] or facts['missingParts'] or facts['changedParts'])
        facts['layoutBefore'] = facts['expected']['sections']
        facts['layoutAfter'] = facts['actual']['sections']
        facts['textFormatDifferences'] = semantic_differences(facts['expected']['paragraphs'], facts['actual']['paragraphs'], 'paragraphs', 8)
        del facts['expected'], facts['actual']
        return checks, {'paragraphs': [''.join(texts(p, 'w')) for p in final.findall('w:body/w:p', NS)], 'fidelity': facts}


def check_original(scenario, before_path, after_path):
    if scenario.startswith('xlsx-'):
        before, after = inspect_xlsx(before_path), inspect_xlsx(after_path)
        for book in (before, after):
            for name, sheet in book.items():
                for address, cell in sheet['cells'].items():
                    if cell['formula'] is not None:
                        computed = evaluate(book, name, address)[0]
                        if cell['value'] is not None and not math.isclose(cell['value'], computed, abs_tol=1e-7):
                            raise ValueError('Stale formula cache at ' + name + '!' + address)
                        cell['value'] = computed
    elif scenario in ('ppt-restructure', 'ppt-text'):
        before, after = inspect_pptx(before_path), inspect_pptx(after_path)
        # Raw dynamic field display caches are diagnostic, not authored note content.
        for deck in (before, after):
            for slide in deck['slides']:
                slide.pop('noteText', None)
    elif scenario in ('docx-numbering','docx-actions'):
        with zipfile.ZipFile(before_path) as b, zipfile.ZipFile(after_path) as a:
            before, after = numbered_word_pair(b, a, xml(b, 'word/document.xml'), xml(a, 'word/document.xml'))
    else:
        with zipfile.ZipFile(before_path) as b, zipfile.ZipFile(after_path) as a:
            before_root, after_root = xml(b, 'word/document.xml'), xml(a, 'word/document.xml')
            before = {'document': word_signature(word_document_semantic(b, before_root)), 'support': word_support(b, before_root)[0]}
            after = {'document': word_signature(word_document_semantic(a, after_root)), 'support': word_support(a, after_root)[0]}
    differences = semantic_differences(before, after, 'original', 30)
    return {'originalContentAndFormattingRestored': not differences}, {'differences': differences}


def numbered_word_pair(before, after, source, final):
    """Compare authored styles, numbering continuity and OOXML; allow generated unused definitions."""
    w = '{' + NS['w'] + '}'
    source_styles = xml(before, 'word/styles.xml')
    if any(s.get(w + 'type') not in ('paragraph', 'table') for s in source_styles.findall('w:style', NS)):
        raise ValueError('Numbering fixture oracle requires paragraph/table styles')
    if source.findall('.//w:rStyle', NS):
        raise ValueError('Numbering fixture oracle does not resolve character styles')
    authored_styles = {s.find('w:name', NS).get(w + 'val') for s in source_styles.findall('w:style', NS)}
    authored_levels = []

    def inspect(package, document):
        styles = word_semantic(xml(package, 'word/styles.xml'))
        style_ids = {s.get(w + 'styleId'): s.find('w:name', NS).get(w + 'val') for s in styles.findall('w:style', NS)}
        by_id = {s.get(w + 'styleId'): s for s in styles.findall('w:style', NS)}
        numbering = word_semantic(xml(package, 'word/numbering.xml'))
        nums = {n.get(w + 'numId'): n for n in numbering.findall('w:num', NS)}
        abstracts = {n.get(w + 'abstractNumId'): n for n in numbering.findall('w:abstractNum', NS)}
        groups = {}
        used_levels = {}

        def effective(style_id, kind, seen=()):
            if style_id is None:
                defaults = copy.deepcopy(styles.find('w:docDefaults/w:' + kind + 'Default/w:' + kind, NS))
                return defaults if defaults is not None else ET.Element(w + kind)
            if style_id in seen:
                raise ValueError('Cyclic Word style inheritance')
            style = by_id[style_id]
            base = style.find('w:basedOn', NS)
            root = (effective(base.get(w + 'val'), kind, seen + (style_id,)) if base is not None
                    else copy.deepcopy(styles.find('w:docDefaults/w:' + kind + 'Default/w:' + kind, NS)))
            if root is None:
                root = ET.Element(w + kind)
            local = style.find('w:' + kind, NS)
            for child in list(local) if local is not None else []:
                existing = root.find(child.tag)
                if existing is None:
                    root.append(copy.deepcopy(child))
                elif len(child):
                    root.remove(existing); root.append(copy.deepcopy(child))
                else:
                    existing.attrib.update(child.attrib)
            return root

        def references(root):
            for node in root.iter():
                if node.tag in {w + k for k in ('pStyle', 'rStyle', 'tblStyle', 'basedOn', 'next', 'link')} and node.get(w + 'val'):
                    node.set(w + 'val', style_ids[node.get(w + 'val')])
            return root

        document = word_semantic(document)
        rels = relationships(package, 'word/document.xml')
        for kind in ('headerReference', 'footerReference'):
            for reference in document.findall('.//w:' + kind, NS):
                relationship = reference.get('{' + NS['r'] + '}id')
                resolved = rels.get(relationship)
                reference.set('{' + NS['r'] + '}id', json.dumps(resolved) if resolved else 'UNRESOLVED:' + str(relationship))
        for link in document.findall('.//w:hyperlink', NS):
            relationship = link.get('{' + NS['r'] + '}id')
            target = rels.get(relationship) if relationship is not None else None
            if relationship is not None:
                link.set('{' + NS['r'] + '}id', json.dumps(target) if target else 'UNRESOLVED:' + relationship)
            # The generated hover text repeats the link target; explicit custom tooltips remain significant.
            generated_tooltip = target[1] if target else '#' + link.get(w + 'anchor', '')
            if link.get(w + 'tooltip') == generated_tooltip:
                del link.attrib[w + 'tooltip']
            link.attrib.pop(w + 'history', None)  # Visited-link UI history is not document content.
        list_facts = []
        default_style = next((k for k, s in by_id.items() if s.get(w + 'default') in ('1', 'true', 'on') and s.get(w + 'type') == 'paragraph'), None)
        for p in document.findall('.//w:p', NS):
            pr = p.find('w:pPr', NS)
            selected = pr.find('w:pStyle', NS) if pr is not None else None
            inherited = effective(selected.get(w + 'val') if selected is not None else default_style, 'pPr')
            num_id, ilvl = None, '0'
            for props in (inherited, pr):
                num_pr = props.find('w:numPr', NS) if props is not None else None
                if num_pr is not None:
                    n, level = num_pr.find('w:numId', NS), num_pr.find('w:ilvl', NS)
                    if n is not None: num_id = n.get(w + 'val')
                    if level is not None: ilvl = level.get(w + 'val')
            if num_id and num_id != '0':
                groups.setdefault(num_id, len(groups))
                used_levels.setdefault(num_id, set()).add(ilvl)
                list_facts.append([groups[num_id], ilvl])
            else:
                list_facts.append(None)
            if pr is not None:
                for n in pr.findall('w:numPr', NS): pr.remove(n)
        references(document)
        authored = {}
        for key, style in by_id.items():
            name = style_ids[key]
            if name not in authored_styles:
                continue
            props = {}
            for kind in ('pPr', 'rPr'):
                value = effective(key, kind)
                for n in value.findall('w:numPr', NS): value.remove(n)
                # Explicit zero spacing and default font hints are equivalent after inheritance.
                spacing = value.find('w:spacing', NS)
                if spacing is not None:
                    for attr in ('before', 'afterAutospacing', 'beforeAutospacing'):
                        if spacing.get(w + attr) == '0': del spacing.attrib[w + attr]
                props[kind] = canonical(word_semantic(references(value)))
            if style.get(w + 'type') == 'table':
                props['table'] = {kind:canonical(word_semantic(references(copy.deepcopy(style.find('w:' + kind, NS)))))
                                  for kind in ('tblPr', 'tcPr', 'trPr') if style.find('w:' + kind, NS) is not None}
                props['conditions'] = {rule.get(w + 'type'):canonical(word_semantic(references(copy.deepcopy(rule))))
                                       for rule in style.findall('w:tblStylePr', NS) if len(word_semantic(rule))}
                props['table'] = {key:value for key,value in props['table'].items() if value[1] or value[2] or value[3]}
            authored[name] = props
        lists = []
        for num_id in groups:
            num = nums[num_id]
            definition = abstracts[num.find('w:abstractNumId', NS).get(w + 'val')]
            if package is before:
                authored_levels.append({n.get(w + 'ilvl') for n in definition.findall('w:lvl', NS)})
            relevant_levels = used_levels[num_id] | (authored_levels[groups[num_id]] if groups[num_id] < len(authored_levels) else set())
            levels = {}
            for level in definition.findall('w:lvl', NS):
                index = level.get(w + 'ilvl')
                if index not in relevant_levels: continue
                level = copy.deepcopy(level)
                override = next((o for o in num.findall('w:lvlOverride', NS) if o.get(w + 'ilvl') == index), None)
                if override is not None and override.find('w:lvl', NS) is not None:
                    level = copy.deepcopy(override.find('w:lvl', NS))
                if level.find('w:pStyle', NS) is None:
                    linked = []
                    for style_id in by_id:
                        if style_ids[style_id] not in authored_styles: continue
                        props = effective(style_id, 'pPr').find('w:numPr', NS)
                        if props is None: continue
                        n, l = props.find('w:numId', NS), props.find('w:ilvl', NS)
                        if n is not None and n.get(w + 'val') == num_id and (l.get(w + 'val') if l is not None else '0') == index:
                            linked.append(style_id)
                    if len(linked) == 1: ET.SubElement(level, w + 'pStyle', {w + 'val':linked[0]})
                for key, default in {'start':'1', 'suff':'tab', 'lvlJc':'left', 'isLgl':'0'}.items():
                    n = level.find('w:' + key, NS)
                    if n is None: n = ET.SubElement(level, w + key, {w + 'val':default})
                    if key == 'start' and override is not None and override.find('w:startOverride', NS) is not None:
                        n.set(w + 'val', override.find('w:startOverride', NS).get(w + 'val'))
                levels[index] = canonical(word_semantic(references(level)))
            lists.append(levels)
        support, inactive = word_support(package, document)
        # Each hyperlink reference was resolved above; sharing or duplicating identical targets is equivalent.
        relationship_part = 'word/_rels/document.xml.rels'
        if relationship_part in support:
            relationships_list = support[relationship_part]
            support[relationship_part] = sorted([item for item in relationships_list if item[0] != 'hyperlink']
                                               + list({item for item in relationships_list if item[0] == 'hyperlink'}))
        support.pop('word/styles.xml', None); support.pop('word/numbering.xml', None)
        # These fixtures use explicit fonts/colors; generated unused theme definitions have no effect.
        relevant_styles = [s for k, s in by_id.items() if style_ids[k] in authored_styles]
        language_fonts = any(k.endswith('}eastAsiaTheme') or k.endswith('}cstheme') or k.endswith('}csTheme')
                             for root in [document, numbering] + relevant_styles for n in root.iter() for k in n.attrib)
        if not language_fonts:
            support['word/settings.xml'] = word_settings(package, document, inactive, ignore_theme_language=True)
        dependent = any('Theme' in k or k.endswith('}themeColor') for root in [document, numbering] + relevant_styles for n in root.iter() for k in n.attrib)
        if not dependent and not document.findall('.//w:drawing', NS) and not document.findall('.//w:pict', NS):
            for part in list(support):
                if part.startswith('word/theme/'):
                    del support[part]; inactive[part] = 'No theme-dependent content'
            # Reuse settings normalization with the actual inactive theme inventory.
            support['word/settings.xml'] = word_settings(package, document, inactive)
            for part in list(support):
                if part.endswith('.rels'):
                    support[part] = [r for r in support[part] if r[1] not in inactive]
        default_properties = {}
        for kind in ('pPr', 'rPr'):
            value = effective(default_style, kind)
            spacing = value.find('w:spacing', NS)
            if spacing is not None:
                for attr in ('before', 'afterAutospacing', 'beforeAutospacing'):
                    if spacing.get(w + attr) == '0': del spacing.attrib[w + attr]
            default_properties[kind] = canonical(word_semantic(value))
        return {'document': word_signature(document), 'styles': authored, 'defaultStyle': default_properties, 'listMembership': list_facts, 'lists': lists, 'support': support}

    return inspect(before, source), inspect(after, final)


def check_docx_numbering(before_path, after_path, actions=False):
    with zipfile.ZipFile(before_path) as before, zipfile.ZipFile(after_path) as after:
        source, final = xml(before, 'word/document.xml'), xml(after, 'word/document.xml')
        if actions:
            row=next(r for r in source.findall('.//w:tbl/w:tr',NS) if ''.join(texts(r.findall('w:tc',NS)[0],'w'))=='接口联调')
            cells=row.findall('w:tc',NS)
            for cell,value in zip(cells[1:3],['周宁','2026年11月17日']):
                nodes=cell.findall('.//w:t',NS)
                if len(nodes)!=1:raise ValueError('Action fixture must have one text run per target')
                nodes[0].text=value
        else:
            targets = [node for node in source.findall('.//w:t', NS) if '12000' in (node.text or '')]
            if len(targets) != 1 or not source.findall('.//w:numPr', NS) and 'word/numbering.xml' not in before.namelist():
                return {'sourceFixture': False}, {}
            targets[0].text = targets[0].text.replace('12000', '15000')
        expected, actual = numbered_word_pair(before, after, source, final)
        differences = semantic_differences(expected.pop('document'), actual.pop('document'), 'document', 40)
        support = semantic_differences(expected, actual, 'support', 40)
        return {'sourceFixture': True, ('onlyActionCellsChanged' if actions else 'onlyBudgetChanged'): not differences, 'numberingAndSupportPreserved': not support}, {
                'differences': differences, 'supportDifferences': support}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--scenario', required=True, choices=PROMPTS)
    parser.add_argument('--before', type=Path, required=True)
    parser.add_argument('--after', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--expect-original', action='store_true', help='Verify undo restored the original document; do not apply scenario edits')
    args = parser.parse_args()
    if args.output.resolve() in (args.before.resolve(), args.after.resolve()):
        parser.error('Output must not overwrite either input')
    report = {'scenario': args.scenario, 'prompt': PROMPTS[args.scenario], 'expected': EXPECTED[args.scenario],
              'before': str(args.before.resolve()), 'after': str(args.after.resolve()),
              'scope': 'Independent saved OOXML content and structure; visual review is separate.',
              'expectOriginal': args.expect_original}
    try:
        if args.expect_original:
            report['expected'] = 'Original content and formatting restored'
            checks, observed = check_original(args.scenario, args.before, args.after)
        elif args.scenario == 'ppt-text':
            checks, observed = check_ppt_text(inspect_pptx(args.before), inspect_pptx(args.after))
        elif args.scenario == 'ppt-restructure':
            checks, observed = check_ppt(inspect_pptx(args.before), inspect_pptx(args.after))
        elif args.scenario == 'xlsx-delete':
            checks, observed = check_xlsx(inspect_xlsx(args.before), inspect_xlsx(args.after))
        elif args.scenario == 'xlsx-update':
            checks, observed = check_xlsx_update(inspect_xlsx(args.before), inspect_xlsx(args.after))
        elif args.scenario in ('docx-numbering','docx-actions'):
            checks, observed = check_docx_numbering(args.before, args.after, args.scenario=='docx-actions')
        else:
            checks, observed = check_docx(args.before, args.after)
        report.update(checks=checks, observed=observed, passed=bool(checks) and all(checks.values()))
    except Exception as error:
        report.update(passed=False, error=type(error).__name__ + ': ' + str(error))
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(report, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    print(json.dumps({'passed': report['passed'], 'output': str(args.output),
                      'failedChecks': [k for k, v in report.get('checks', {}).items() if not v],
                      'error': report.get('error')}, ensure_ascii=False))
    return 0 if report['passed'] else 1


if __name__ == '__main__':
    sys.exit(main())
