#!/usr/bin/env python3
"""Real-model Office acceptance on disposable fixtures; never deploys or changes models.

Run only after deployment confirmation:
  python3 scripts/acceptance/office-complete-agent.py --format xlsx --source fixture --instance /tmp/office-evidence

Unknown writes remain pending. Unknown edit receipts stop without retry. Copies,
chats, redacted reports, snapshots and PNGs remain for inspection.
"""
import argparse
import base64
import collections
import copy
import hashlib
import http.cookiejar
import io
import json
import os
from pathlib import Path
import posixpath
import re
import secrets
import struct
import subprocess
import sys
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
import xml.etree.ElementTree as ET
import zipfile

ROOT = Path(__file__).resolve().parents[2]
TERMINAL = {'completed', 'partial', 'failed', 'interrupted', 'cancelled', 'rejected'}
NS = {'w': 'http://schemas.openxmlformats.org/wordprocessingml/2006/main',
      'a': 'http://schemas.openxmlformats.org/drawingml/2006/main',
      'p': 'http://schemas.openxmlformats.org/presentationml/2006/main',
      's': 'http://schemas.openxmlformats.org/spreadsheetml/2006/main',
      'r': 'http://schemas.openxmlformats.org/officeDocument/2006/relationships'}
ALLOWED = {
    'docx': {'insert_table_column', 'set_table_column_widths', 'delete_image', 'set_table_format'},
    'xlsx': {'set_range_values', 'set_range_format', 'set_cell_format', 'set_row_height', 'set_column_width'},
    'pptx': {'duplicate_shape', 'reorder_shape', 'set_shape_rotation', 'insert_slide_table',
             'set_slide_table_cell', 'set_shape_text_format', 'set_shape_style', 'set_shape_geometry'},
}
REQUIRED = {
    'docx': {'insert_table_column', 'set_table_column_widths', 'delete_image'},
    'xlsx': {'set_range_values', 'set_row_height', 'set_column_width'},
    'pptx': {'duplicate_shape', 'reorder_shape', 'set_shape_rotation', 'insert_slide_table', 'set_slide_table_cell'},
}
PROMPTS = {
    'docx': '在唯一的2行2列表格最后插入一列空列，原两列文字顺序不变；将三列宽度依次设为2000、3000、2500 twips。'
            '删除正文中唯一的蓝色图片，保留图片所在段落与所有其他段落、文字。最后office_verify核验并office_screenshot查看第1页。',
    'xlsx': '在Data工作表用范围批量写入A1:B2，values为[["WRAP-TEXT-ACCEPTANCE",42],["Second row",true]]，'
            '这4格全部启用wrapText、verticalAlignment=top，四边边框都用thin、颜色#123456；'
            '第1行高度42磅，第1列宽27字符。保留A1:B2以外所有单元格、所有工作表。'
            '最后office_verify必须指定Data工作表和精确区域A1:B2，office_screenshot也必须定向Data的A1:B2。',
    'pptx': '在第1页将文字为SOURCE-SHAPE的矩形复制一份，复制件放在x=350,y=60（磅），'
            '复制件顺时针旋转25度，原矩形保持不变。'
            '在第1页x=40,y=250,width=600,height=140磅处插入2行2列原生可编辑表格，初始文字为'
            '[["Metric","Value"],["Score","0"]]；用表格单元格编辑将第2行第2列改为42、加粗、20磅、文字颜色#123456。'
            '所有对象添加完后，将复制的矩形调到本页最顶层（对象最终层级从0起）。'
            '保留原有两页、原矩形以及第2页全部内容。最后office_verify核验并office_screenshot查看第1页。',
}


def require(condition, message):
    if not condition:
        raise RuntimeError(message)


def digest(data):
    return hashlib.sha256(data).hexdigest()


def clean(value, hidden):
    if isinstance(value, dict):
        return {k: ('[REDACTED]' if re.search(r'password|api.?key|token|cookie|authorization|snapshotBase64|dataUrl|^png$|endpoint', k, re.I)
                    else clean(v, hidden)) for k, v in value.items()}
    if isinstance(value, list):
        return [clean(v, hidden) for v in value]
    if isinstance(value, str):
        for secret in hidden:
            if secret:
                value = value.replace(secret, '[REDACTED]')
        value = re.sub(r'data:image/[^;]+;base64,[A-Za-z0-9+/=]+', '[REDACTED_IMAGE]', value)
        return re.sub(r'(https?://[^\s"<>?]+)\?[^\s"<>]*', r'?[REDACTED]', value)
    return value


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        raise RuntimeError('HTTP redirect refused')


def opener(cookies):
    return urllib.request.build_opener(urllib.request.ProxyHandler({}), NoRedirect(),
                                      urllib.request.HTTPCookieProcessor(cookies))


def fixture(ext, private):
    java_home = Path(subprocess.check_output(['/usr/libexec/java_home', '-v', '1.8'], text=True).strip())
    classes = private / 'classes'
    classes.mkdir()
    cp = str(ROOT / 'WebRoot/WEB-INF/lib/*')
    with (private / 'fixture-build.log').open('w') as output:
        result = subprocess.run([str(java_home / 'bin/javac'), '-encoding', 'UTF-8', '-source', '8', '-target', '8',
            '-cp', cp, '-d', str(classes), str(Path(__file__).with_name('OfficeCompleteAgentFixture.java'))],
            stdout=output, stderr=subprocess.STDOUT, timeout=60)
        require(result.returncode == 0, 'Fixture compilation failed; see private fixture-build.log')
        path = private / ('source.' + ext)
        result = subprocess.run([str(java_home / 'bin/java'), '-Djava.awt.headless=true', '-cp',
            str(classes) + os.pathsep + cp, 'OfficeCompleteAgentFixture', ext, str(path)],
            stdout=output, stderr=subprocess.STDOUT, timeout=60)
        require(result.returncode == 0 and path.is_file(), 'Fixture generation failed; see private fixture-build.log')
    return path


def related(package, owner, rid):
    directory, name = posixpath.split(owner)
    rels = ET.fromstring(package.read(posixpath.join(directory, '_rels', name + '.rels')))
    node = next(n for n in rels if n.get('Id') == rid)
    require(node.get('TargetMode') != 'External', 'Unexpected external relationship')
    target = node.get('Target')
    return posixpath.normpath(posixpath.join(directory, target)) if not target.startswith('/') else target.lstrip('/')


def inspect_docx(content):
    with zipfile.ZipFile(io.BytesIO(content)) as package:
        root = ET.fromstring(package.read('word/document.xml'))
        body = root.find('w:body', NS)
        text = lambda node: ''.join(t.text or '' for t in node.findall('.//w:t', NS))
        tables = body.findall('w:tbl', NS)
        return {'paragraphs': [text(p) for p in body.findall('w:p', NS)],
                'tables': [[[text(c) for c in row.findall('w:tc', NS)] for row in t.findall('w:tr', NS)] for t in tables],
                'grids': [[float(c.get('{' + NS['w'] + '}w')) for c in t.findall('w:tblGrid/w:gridCol', NS)] for t in tables],
                'imageCount': len(root.findall('.//a:blip', NS))}


def inspect_xlsx(content):
    with zipfile.ZipFile(io.BytesIO(content)) as package:
        book = ET.fromstring(package.read('xl/workbook.xml'))
        strings = []
        if 'xl/sharedStrings.xml' in package.namelist():
            strings = [''.join(t.text or '' for t in item.findall('.//s:t', NS))
                       for item in ET.fromstring(package.read('xl/sharedStrings.xml'))]
        styles = ET.fromstring(package.read('xl/styles.xml'))
        sheets = []
        for sheet in book.findall('s:sheets/s:sheet', NS):
            path = related(package, 'xl/workbook.xml', sheet.get('{' + NS['r'] + '}id'))
            root = ET.fromstring(package.read(path))
            cells = {}
            for cell in root.findall('.//s:sheetData/s:row/s:c', NS):
                kind, val = cell.get('t'), cell.findtext('s:v', '', NS)
                if kind == 's': val = strings[int(val)]
                elif kind == 'inlineStr': val = ''.join(t.text or '' for t in cell.findall('.//s:t', NS))
                elif kind == 'b': val = val == '1'
                elif val and kind not in ('str', 'e'): val = float(val)
                xf = styles.find('s:cellXfs', NS)[int(cell.get('s', '0'))]
                alignment = xf.find('s:alignment', NS)
                border = styles.find('s:borders', NS)[int(xf.get('borderId', '0'))]
                edges = {}
                for side in ('left', 'right', 'top', 'bottom'):
                    edge = border.find('s:' + side, NS)
                    color = edge.find('s:color', NS) if edge is not None else None
                    edges[side] = {'style': edge.get('style') if edge is not None else None,
                                   'color': color.get('rgb', '')[-6:].upper() if color is not None else None}
                cells[cell.get('r')] = {'value': val, 'formula': cell.findtext('s:f', None, NS),
                    'wrapText': alignment is not None and alignment.get('wrapText') in ('1', 'true'),
                    'verticalAlignment': alignment.get('vertical') if alignment is not None else None, 'borders': edges}
            sheets.append({'name': sheet.get('name'), 'cells': cells,
                'rows': {r.get('r'): dict(r.attrib) for r in root.findall('s:sheetData/s:row', NS)},
                'columns': [dict(c.attrib) for c in root.findall('s:cols/s:col', NS)]})
        return {'sheets': sheets}


def inspect_pptx(content):
    with zipfile.ZipFile(io.BytesIO(content)) as package:
        deck = ET.fromstring(package.read('ppt/presentation.xml'))
        slides = []
        for slide in deck.findall('p:sldIdLst/p:sldId', NS):
            path = related(package, 'ppt/presentation.xml', slide.get('{' + NS['r'] + '}id'))
            root = ET.fromstring(package.read(path))
            shapes = []
            for shape in root.find('p:cSld/p:spTree', NS):
                if shape.tag not in ('{' + NS['p'] + '}sp', '{' + NS['p'] + '}graphicFrame'):
                    continue
                xfrm = shape.find('p:spPr/a:xfrm', NS)
                item = {'text': ''.join(t.text or '' for t in shape.findall('.//a:t', NS)),
                        'rotation': float(xfrm.get('rot', '0')) / 60000 if xfrm is not None else 0}
                if xfrm is not None:
                    off, ext = xfrm.find('a:off', NS), xfrm.find('a:ext', NS)
                    item['geometry'] = [float(off.get(k)) / 12700 for k in ('x', 'y')] + [float(ext.get(k)) / 12700 for k in ('cx', 'cy')]
                table = shape.find('.//a:tbl', NS)
                if table is not None:
                    item['table'] = [[''.join(t.text or '' for t in cell.findall('.//a:t', NS))
                                      for cell in row.findall('a:tc', NS)] for row in table.findall('a:tr', NS)]
                    item['cellRuns'] = [[dict(r.attrib) for r in cell.findall('.//a:rPr', NS)]
                                        for row in table.findall('a:tr', NS) for cell in row.findall('a:tc', NS)]
                    item['cellColors'] = [[n.get('val', '').upper() for n in cell.findall('.//a:rPr/a:solidFill/a:srgbClr', NS)]
                                          for row in table.findall('a:tr', NS) for cell in row.findall('a:tc', NS)]
                shapes.append(item)
            slides.append(shapes)
        return {'slides': slides}


def snapshot_checks(ext, before, after, document):
    if ext == 'docx':
        return {'originalParagraphsPreserved': after['paragraphs'] == before['paragraphs'],
                'columnInserted': after['tables'] == [[['One', 'Two', ''], ['Three', 'Four', '']]],
                'columnWidths': len(after['grids']) == 1 and len(after['grids'][0]) == 3
                    and all(abs(a - b) < 1 for a, b in zip(after['grids'][0], [2000, 3000, 2500])),
                'imageDeleted': before['imageCount'] == 1 and after['imageCount'] == 0}
    if ext == 'xlsx':
        data = next((s for s in after['sheets'] if s['name'] == 'Data'), {})
        cells = data.get('cells', {})
        expected = {'A1': 'WRAP-TEXT-ACCEPTANCE', 'B1': 42, 'A2': 'Second row', 'B2': True}
        live_row = next((r for r in document.get('rows', []) if r.get('row') == 1), {})
        live_col = next((c for c in document.get('columns', []) if c.get('column') == 1), {})
        saved_col = next((c for c in data.get('columns', []) if int(c['min']) <= 1 <= int(c['max'])), {})
        return {'typedRangeValues': all(cells.get(a, {}).get('value') == v and
                    (type(cells[a]['value']) == type(v) or type(v) == int and type(cells[a]['value']) == float) for a, v in expected.items()),
                'wrapAndBorders': all(cells.get(a, {}).get('wrapText') and cells[a].get('verticalAlignment') == 'top'
                    and all(e == {'style': 'thin', 'color': '123456'} for e in cells[a]['borders'].values()) for a in expected),
                'rowHeight': abs(float(data.get('rows', {}).get('1', {}).get('ht', 0)) - 42) < .1 and abs(live_row.get('height', 0) - 42) < .1,
                'columnWidth': abs(live_col.get('width', 0) - 27) < .15 and live_col.get('nativeWidth') is not None
                    and abs(float(saved_col.get('width', 0)) - live_col['nativeWidth']) < 1 / 256,
                'sheetInventoryPreserved': [s['name'] for s in before['sheets']] == [s['name'] for s in after['sheets']],
                'outsideCellsPreserved': all({a: c for a, c in b['cells'].items() if b['name'] != 'Data' or a not in expected}
                    == {a: c for a, c in n['cells'].items() if n['name'] != 'Data' or a not in expected}
                    for b, n in zip(before['sheets'], after['sheets']))}
    slides = after['slides']
    first = slides[0] if slides else []
    copies = [s for s in first if s['text'] == 'SOURCE-SHAPE' and abs(s['rotation'] - 25) < .01]
    tables = [s for s in first if 'table' in s]
    table = tables[0] if len(tables) == 1 else {}
    return {'originalPagesPreserved': len(slides) == 2 and slides[1:] == before['slides'][1:],
            'originalShapePreserved': len(first) == 3 and first[0] == before['slides'][0][0],
            'copyRotatedAndOnTop': len(copies) == 1 and first[-1] == copies[0]
                and len(copies[0].get('geometry', [])) == 4
                and all(abs(a-b) < .1 for a, b in zip(copies[0]['geometry'], [350, 60, 260, 70])),
            'nativeTableEdited': table.get('table') == [['Metric', 'Value'], ['Score', '42']],
            'tableCellFormatted': bool(table.get('cellRuns')) and any(r.get('b') in ('1', 'true')
                and int(r.get('sz', 0)) == 2000 for r in table['cellRuns'][-1])
                and '123456' in table.get('cellColors', [[]])[-1]}


def approval_problem(step, steps, target, ext):
    args = step.get('arguments', {})
    if step.get('name') != 'office_edit' or any(args.get(k) != v for k, v in target.items()):
        return 'Unexpected write tool or target'
    ops = args.get('ops')
    if not isinstance(ops, list) or not 1 <= len(ops) <= 50:
        return 'Missing edit operations'
    docs = [s['data'].get('document', s['data']) for s in steps[:-1]
            if isinstance(s.get('data'), dict) and s.get('name') in ('office_read', 'office_edit', 'office_verify')]
    field = 'elements' if ext == 'docx' else 'sheet' if ext == 'xlsx' else 'slides'
    first = next((d for d in docs if field in d), {})
    created = {r.get('shapeId') for s in steps[:-1] if s.get('name') == 'office_edit'
               for r in (s.get('data') or {}).get('results', []) if r.get('status') == 'applied' and r.get('shapeId')
               and r.get('op') in ('duplicate_shape', 'insert_slide_table')}
    tables = {e['index'] for e in first.get('elements', []) if e.get('type') == 'table'}
    images = {i.get('imageId') for i in first.get('images', [])}
    shapes = {s.get('id') for slide in first.get('slides', [])[:1] for s in slide.get('shapes', []) if s.get('text') == 'SOURCE-SHAPE'}
    for op in ops:
        kind = op.get('op')
        if kind not in ALLOWED[ext]: return 'Operation outside explicit allowlist'
        if ext == 'docx':
            if kind == 'delete_image':
                if op.get('imageId') not in images: return 'Unknown image target'
            elif op.get('table') not in tables: return 'Unknown table target'
            if kind == 'insert_table_column' and (op.get('col') != 1 or op.get('position') != 'after'): return 'Unexpected inserted column'
            if kind == 'set_table_column_widths' and op.get('widths') != [2000, 3000, 2500]: return 'Unexpected table widths'
        elif ext == 'xlsx':
            if op.get('sheetId', first.get('sheet', {}).get('id')) != first.get('sheet', {}).get('id') or op.get('sheet', 'Data') != 'Data':
                return 'Unexpected worksheet'
            if kind.startswith('set_range_') and op.get('range', '').replace('$', '').upper() != 'A1:B2': return 'Unexpected range'
            if kind == 'set_cell_format' and op.get('cell', '').replace('$', '').upper() not in ('A1', 'B1', 'A2', 'B2'): return 'Unexpected formatting cell'
            if kind == 'set_row_height' and (op.get('row') != 1 or op.get('height') != 42): return 'Unexpected row dimension'
            if kind == 'set_column_width' and (op.get('column') != 1 or op.get('width') != 27): return 'Unexpected column dimension'
        else:
            if kind == 'insert_slide_table':
                if op.get('slideId') != (first.get('slides') or [{}])[0].get('id'): return 'Unexpected table slide'
            else:
                if op.get('slide') != 0: return 'Unexpected slide'
                if kind == 'duplicate_shape':
                    if op.get('shapeId') not in shapes: return 'Unexpected duplication source'
                elif op.get('shapeId') not in created: return 'Editing must target a newly created object'
    return None


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('output', type=Path, nargs='?')
    parser.add_argument('--instance', type=Path)
    parser.add_argument('--format', choices=sorted(ALLOWED), required=True)
    parser.add_argument('--source', choices=['fixture'], required=True)
    parser.add_argument('--base', default='http://127.0.0.1:8100/DocSystem')
    parser.add_argument('--credentials', type=Path, default=Path.home() / '.local/share/docsys-dev/credentials.json')
    parser.add_argument('--selector', default='user:2')
    parser.add_argument('--repository', type=int, default=1)
    parser.add_argument('--timeout', type=int, default=900)
    args = parser.parse_args()
    require(bool(args.instance or args.output) and not (args.instance and args.output), 'Specify one output instance directory')
    require(args.base in ('http://127.0.0.1:8100/DocSystem', 'http://127.0.0.1:8102/DocSystem'), 'Only local DocSys endpoints are allowed')
    require(args.timeout > 0 and args.repository > 0, 'Timeout and repository must be positive')
    instance = (args.instance or args.output).resolve()
    stamp = 'office-complete-' + args.format + '-' + time.strftime('%Y%m%d-%H%M%S') + '-' + secrets.token_hex(3)
    private, evidence = instance / 'private' / stamp, instance / 'evidence' / stamp
    private.mkdir(parents=True, mode=0o700)
    evidence.mkdir(parents=True)
    os.chmod(private, 0o700)
    report_file = evidence / 'result.json'
    report = {'scope': 'REAL_MODEL_DISPOSABLE_FIXTURE_RECEIPTS_AND_INDEPENDENT_SNAPSHOT',
              'format': args.format, 'modelSelector': args.selector, 'model': 'deepseek-flash',
              'passed': False, 'checks': {}, 'visualReview': 'PNG_SAVED_NOT_HUMAN_REVIEWED',
              'repositoryVersionVerified': False, 'allowedOperations': sorted(ALLOWED[args.format])}
    hidden, source, source_hash, run, chat = [], None, None, None, None
    target, model_before, snapshot_saved = None, None, False
    cookies = http.cookiejar.CookieJar()
    client = opener(cookies)

    def save(path, value):
        path.write_text(json.dumps(clean(value, hidden), ensure_ascii=False, indent=2) + '\n')

    def raw(route, data=None, form=False, binary=False):
        payload = (urllib.parse.urlencode(data).encode() if form else json.dumps(data).encode()) if data is not None else None
        req = urllib.request.Request(args.base + route, data=payload, headers={
            'Content-Type': 'application/x-www-form-urlencoded' if form else 'application/json',
            'X-Requested-With': 'XMLHttpRequest'})
        try:
            with client.open(req, timeout=60) as response:
                return response.read() if binary else json.load(response)
        except urllib.error.HTTPError as error:
            code = error.code
            error.close()
            raise RuntimeError('HTTP request failed: ' + route.split('?')[0] + ' (' + str(code) + ')') from None

    def api(route, data=None, form=False):
        body = raw(route, data, form)
        require(isinstance(body, dict) and (body.get('success') is True or body.get('status') == 'ok'),
                'API request not confirmed: ' + route.split('?')[0])
        return body.get('data')

    try:
        credentials = json.loads(args.credentials.read_text())
        user = credentials.get('admin', credentials)
        username, password = user.get('username', user.get('name')), user['password']
        hidden.extend([password, base64.b64encode(password.encode()).decode()])
        api('/User/login.do', {'userName': username, 'pwd': hidden[1], 'rememberMe': 0}, True)
        models = api('/agent/models/list')
        model = next((m for m in models.get('userModels', []) if m.get('selector') == args.selector), None)
        require(model is not None and model.get('modelName') == 'deepseek-flash', 'Existing personal deepseek-flash selector unavailable')
        model_before = copy.deepcopy(model)
        deployed = {}
        for name in {'plugin.js', {'docx': 'plugin.js', 'xlsx': 'spreadsheet.js', 'pptx': 'presentation.js'}[args.format]}:
            content = raw('/web/static/office-editor/sdkjs-plugins/docsys-ai/' + name, binary=True)
            require(content == (ROOT / 'scripts/office/docsys-ai' / name).read_bytes(), 'Deployed Office adapter differs from checkout; wait for deployment')
            deployed[name] = digest(content)
        if args.base.endswith(':8100/DocSystem'):
            installed = Path.home() / '.local/share/docsys-dev/browser-runtime/office-worker.mjs'
            require(installed.read_bytes() == (ROOT / 'scripts/browser/office-worker.mjs').read_bytes(), 'Deployed worker differs from checkout; wait for deployment')
            deployed['worker'] = digest(installed.read_bytes())
        report['deployedSourceHashes'] = deployed
        source = fixture(args.format, private)
        content = source.read_bytes()
        source_hash = digest(content)
        inspector = {'docx': inspect_docx, 'xlsx': inspect_xlsx, 'pptx': inspect_pptx}[args.format]
        before = inspector(content)
        save(evidence / 'source-state.json', before)
        name = stamp + '.' + args.format
        target = {'vid': args.repository, 'path': '', 'name': name}
        report.update(target=target, sourceSha256=source_hash)
        boundary = 'office-' + secrets.token_hex(16)
        fields = {'reposId': args.repository, 'path': '', 'name': name, 'type': 1, 'size': len(content)}
        parts = [('--' + boundary + '\r\nContent-Disposition: form-data; name="' + k + '"\r\n\r\n' + str(v) + '\r\n').encode() for k, v in fields.items()]
        parts += [('--' + boundary + '\r\nContent-Disposition: form-data; name="uploadFile"; filename="' + name + '"\r\nContent-Type: application/octet-stream\r\n\r\n').encode(), content,
                  ('\r\n--' + boundary + '--\r\n').encode()]
        req = urllib.request.Request(args.base + '/Doc/uploadDoc.do', data=b''.join(parts), headers={
            'Content-Type': 'multipart/form-data; boundary=' + boundary, 'X-Requested-With': 'XMLHttpRequest'})
        with client.open(req, timeout=60) as response:
            require(json.load(response).get('status') == 'ok', 'Fixture upload not confirmed; do not retry')
        chat = api('/agent/sessions', {'title': stamp})['sessionId']
        report['sessionId'] = chat
        api('/agent/permission/mode', {'sessionId': chat, 'mode': 'manual'}, True)
        prompt = ('只编辑本聊天聚焦的测试副本，先读取当前能力、对象和expected，合理合批，后续直接用最新回执。'
                  + PROMPTS[args.format] + '只进行此任务所需的局部编辑；如有失败或未知写回执，停止写入并报告，不重试。')
        report['prompt'] = prompt
        payload = {'sessionId': chat, 'modelId': args.selector, 'autoLearn': False, 'command': prompt,
                   'focus': [{'kind': 'file', **target, 'label': name}]}
        stream = {'ended': False, 'error': None}
        stream_cookies = http.cookiejar.CookieJar()
        for cookie in cookies:
            stream_cookies.set_cookie(copy.copy(cookie))

        def consume():
            req = urllib.request.Request(args.base + '/agent/stream', data=json.dumps(payload).encode(),
                headers={'Content-Type': 'application/json', 'Accept': 'text/event-stream'})
            try:
                with opener(stream_cookies).open(req, timeout=args.timeout + 60) as response:
                    require(response.status == 200 and response.headers.get_content_type() == 'text/event-stream', 'Invalid SSE response')
                    for line in response:
                        pass
            except Exception as error:
                stream['error'] = type(error).__name__
            finally:
                stream['ended'] = True

        thread = threading.Thread(target=consume, daemon=True)
        started = time.monotonic()
        thread.start()
        approved, count, run_id = set(), -1, None
        while time.monotonic() - started < args.timeout:
            run = api('/agent/sessions/' + chat + '/run')
            if run:
                if run_id is None: run_id = run['id']
                require(run['id'] == run_id, 'Run identity changed')
                steps = run.get('steps', [])
                save(evidence / 'run.json', run)
                if len(steps) != count:
                    count = len(steps)
                    print(json.dumps({'steps': count, 'status': run['status'], 'tool': steps[-1]['name'] if steps else None}), flush=True)
                broken = [s for s in steps if s.get('name') == 'office_edit' and
                          (s.get('status') in ('error', 'failed') or s.get('status') == 'success' and not (s.get('data') or {}).get('complete'))]
                if broken:
                    report['stopReason'] = 'FAILED_OR_UNKNOWN_WRITE_RECEIPT_NO_RETRY'
                    if run['status'] not in TERMINAL:
                        api('/agent/sessions/' + chat + '/run/cancel', {'runId': run_id})
                    raise RuntimeError('Edit receipt incomplete; test stopped without retry')
                if run['status'] == 'waiting_confirmation':
                    token = run['confirmation']['confirmToken']
                    if token not in approved:
                        problem = approval_problem(steps[-1], steps, target, args.format)
                        if problem:
                            report.update(stopReason='UNKNOWN_WRITE_PENDING_MANUAL_REVIEW', pendingReason=problem)
                            raise RuntimeError('Write left pending for manual inspection; no confirmation sent')
                        approved.add(token)
                        confirmed = api('/agent/confirm', {'confirmToken': token, 'action': 'approve'})
                        require(confirmed.get('action') == 'approved' and confirmed.get('confirmToken') == token, 'Confirmation receipt unknown; do not retry')
                if run['status'] in TERMINAL:
                    break
            if stream['ended'] and stream['error']:
                raise RuntimeError('SSE transport failed; do not restart the run')
            time.sleep(.4)
        else:
            if run_id: api('/agent/sessions/' + chat + '/run/cancel', {'runId': run_id})
            raise RuntimeError('Acceptance deadline exceeded; cancellation requested')
        thread.join(20)
        require(stream['ended'] and not stream['error'], 'SSE did not finish cleanly')
        steps = run.get('steps', [])
        edits = [s for s in steps if s['name'] == 'office_edit']
        executed = {op.get('op') for s in edits if (s.get('data') or {}).get('complete') for op in s['arguments']['ops']}
        last_edit = max((i for i, s in enumerate(steps) if s['name'] == 'office_edit'), default=-1)
        verified = [s for i, s in enumerate(steps) if i > last_edit and s['name'] == 'office_verify' and s.get('status') == 'success'
                    and (s.get('data') or {}).get('saveAcknowledged') is True
                    and (s.get('data') or {}).get('verification', {}).get('status') == 'VERIFIED'
                    and all(s.get('arguments', {}).get(k) == v for k, v in target.items())]
        if args.format == 'xlsx':
            verified = [s for s in verified if s['arguments'].get('range', '').replace('$', '').upper() == 'A1:B2'
                        and s['data'].get('document', {}).get('sheet', {}).get('name') == 'Data'
                        and s['data']['verification'].get('range', '').replace('$', '').upper() == 'A1:B2'
                        and not s['data']['document'].get('truncated', True)]
        document = verified[-1]['data'].get('document', {}) if verified else {}
        save(evidence / 'verified-document.json', document)
        shots = [s for i, s in enumerate(steps) if i > last_edit and s['name'] == 'office_screenshot' and s.get('status') == 'success'
                 and all(s.get('arguments', {}).get(k) == v for k, v in target.items())]
        if args.format == 'xlsx':
            shots = [s for s in shots if s['arguments'].get('range', '').replace('$', '').upper() == 'A1:B2'
                     and (s['arguments'].get('sheet') == 'Data' or s['arguments'].get('sheetId') == document.get('sheet', {}).get('id'))
                     and (s.get('data') or {}).get('sheet', {}).get('name') == 'Data'
                     and s['data'].get('range', '').replace('$', '').upper() == 'A1:B2']
        else:
            shots = [s for s in shots if (s.get('data') or {}).get('page') == 1]
        screenshots = []
        for index, step in enumerate(shots):
            artifact = (step.get('data') or {}).get('artifactId', '')
            require(re.fullmatch(r'[0-9a-f-]{36}', artifact), 'Missing screenshot artifact receipt')
            png = raw('/agent/office/artifacts/' + urllib.parse.quote(chat, safe='') + '/' + artifact, binary=True)
            require(png[:8] == b'\x89PNG\r\n\x1a\n' and len(png) >= 24, 'Screenshot is not PNG')
            width, height = struct.unpack('!II', png[16:24])
            require(width > 0 and height > 0 and step['data'].get('width') == width and step['data'].get('height') == height, 'Screenshot dimensions differ from receipt')
            path = evidence / ('screenshot-' + str(index + 1) + '.png')
            path.write_bytes(png)
            screenshots.append({'file': path.name, 'sha256': digest(png), 'width': width, 'height': height})
        report['screenshots'] = screenshots
        snapshot = api('/agent/office/snapshot', target, True)
        snapshot_bytes = base64.b64decode(snapshot.pop('snapshotBase64'), validate=True)
        require(snapshot.get('sha256') == digest(snapshot_bytes) and snapshot.get('bytes') == len(snapshot_bytes), 'Snapshot integrity receipt mismatch')
        (evidence / ('snapshot.' + args.format)).write_bytes(snapshot_bytes)
        save(evidence / 'snapshot.json', snapshot)
        snapshot_saved = True
        after = inspector(snapshot_bytes)
        save(evidence / 'snapshot-state.json', after)
        checks = {'completed': run['status'] == 'completed', 'allToolsSuccessful': bool(steps) and all(s.get('status') == 'success' for s in steps),
                  'allEditReceiptsComplete': bool(edits) and all(s.get('status') == 'success' and (s.get('data') or {}).get('complete') is True
                      and len(s['data'].get('results', [])) == len(s['arguments']['ops'])
                      and all(r.get('status') == 'applied' for r in s['data']['results']) for s in edits),
                  'requiredOperationsUsed': REQUIRED[args.format] <= executed,
                  'independentToolVerificationAfterLastEdit': bool(verified),
                  'snapshotUsesVerifiedSaveWatermark': bool(verified)
                      and verified[-1]['data'].get('documentKey') is not None
                      and verified[-1]['data'].get('changesIndex') is not None
                      and all(verified[-1]['data'].get(k) == snapshot.get(k) for k in ('documentKey', 'changesIndex')),
                  'targetedScreenshotAfterLastEdit': bool(screenshots)}
        checks.update(snapshot_checks(args.format, before, after, document))
        report.update(checks=checks, executedOperations=sorted(executed), runId=run_id, status=run['status'],
            durationSeconds=round(time.monotonic() - started, 2), toolCounts=dict(collections.Counter(s['name'] for s in steps)))
        report['passed'] = all(checks.values())
    except Exception as error:
        report['error'] = str(error) if isinstance(error, RuntimeError) else type(error).__name__
    finally:
        if model_before is not None:
            try:
                model_after = next((m for m in api('/agent/models/list').get('userModels', []) if m.get('selector') == args.selector), None)
                unchanged = model_before == model_after
                report['checks']['modelConfigurationUnchanged'] = unchanged
                report['passed'] = report['passed'] and unchanged
            except Exception:
                report['checks']['modelConfigurationUnchanged'] = False
                report['passed'] = False
        if run is not None and target is not None and not snapshot_saved:
            try:
                observed = api('/agent/office/snapshot', target, True)
                data = base64.b64decode(observed.pop('snapshotBase64'), validate=True)
                require(observed.get('sha256') == digest(data) and observed.get('bytes') == len(data), 'Snapshot integrity mismatch')
                (evidence / ('failure-snapshot.' + args.format)).write_bytes(data)
                save(evidence / 'failure-snapshot.json', observed)
                report['failureSnapshotScope'] = 'READ_ONLY_OBSERVATION_NOT_A_SUCCESS_RECEIPT'
            except Exception as error:
                report['failureSnapshotError'] = type(error).__name__
        if source is not None and source_hash is not None:
            unchanged = digest(source.read_bytes()) == source_hash
            report['checks']['sourceUnchanged'] = unchanged
            report['sourceSha256After'] = digest(source.read_bytes())
            report['passed'] = report['passed'] and unchanged
        if run is not None:
            save(evidence / 'run.json', run)
        save(report_file, report)
        print(json.dumps({'report': str(report_file), 'passed': report['passed'], 'sessionId': chat,
                          'stopReason': report.get('stopReason')}, ensure_ascii=False), flush=True)
    return 0 if report['passed'] else 2


if __name__ == '__main__':
    sys.exit(main())
