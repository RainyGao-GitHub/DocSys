#!/usr/bin/env python3
"""Run the original PPT request with the configured model on a new test copy."""
import argparse
import base64
import collections
import hashlib
import http.cookiejar
import json
from pathlib import Path
import secrets
import sqlite3
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
import zipfile
import xml.etree.ElementTree as ET


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('instance', type=Path)
    parser.add_argument('--base', default='http://127.0.0.1:8102/DocSystem')
    parser.add_argument('--source', type=Path, required=True)
    parser.add_argument('--repository', type=int, default=3)
    parser.add_argument('--credentials', type=Path)
    parser.add_argument('--selector')
    parser.add_argument('--scenario', choices=['beautify', 'delete', 'vision', 'capabilities'], default='beautify')
    parser.add_argument('--visual-answer', type=Path)
    args = parser.parse_args()
    assert args.base in ('http://127.0.0.1:8102/DocSystem', 'http://127.0.0.1:8100/DocSystem')
    stamp = 'ppt-workspace-' + time.strftime('%Y%m%d-%H%M%S') + '-' + secrets.token_hex(3)
    private = args.instance / 'private' / stamp
    evidence = args.instance / 'evidence' / stamp
    private.mkdir(parents=True, mode=0o700)
    evidence.mkdir(parents=True)
    credentials = json.loads((args.credentials or args.instance / 'private/credentials.json').read_text())
    user = credentials if args.credentials else credentials['admin']
    username, password = user.get('username', user.get('name')), user['password']
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}),
        urllib.request.HTTPCookieProcessor(http.cookiejar.CookieJar()))

    def request(route, data=None, form=False, method=None, timeout=60):
        payload = (urllib.parse.urlencode(data).encode() if form else json.dumps(data).encode()) if data is not None else None
        req = urllib.request.Request(args.base + route, data=payload, method=method, headers={
            'Content-Type': 'application/x-www-form-urlencoded' if form else 'application/json',
            'X-Requested-With': 'XMLHttpRequest'})
        try:
            with opener.open(req, timeout=timeout) as response:
                body = json.load(response)
        except urllib.error.HTTPError as error:
            body = json.load(error)
            raise RuntimeError(route + ': ' + str(body.get('errorCode'))) from None
        if body.get('success') is not True and body.get('status') != 'ok':
            raise RuntimeError(route + ': ' + str(body.get('errorCode') or body.get('msgInfo')))
        return body.get('data')

    request('/User/login.do', {'userName': username, 'pwd': base64.b64encode(password.encode()).decode(), 'rememberMe': 0}, True)
    model_id = None
    if args.selector:
        selector, model_name = args.selector, args.selector
    else:
        database = Path.home() / '.local/share/docsys-dev/apache-tomcat-9.0.123/DocSystem.db'
        with sqlite3.connect('file:' + str(database) + '?mode=ro', uri=True) as connection:
            model_name, endpoint, api_key, settings = connection.execute(
                "select model_name,endpoint,api_key,settings from user_custom_llm_models where model_name='deepseek-flash' order by id limit 1").fetchone()
        created = request('/agent/models/custom', {'name': stamp, 'modelName': model_name, 'endpoint': endpoint,
            'apiKey': api_key, 'settings': settings or '{}'})
        model_id, selector = created['id'], created['selector']
    name = stamp + '.pptx'
    target = {'vid': args.repository, 'path': '', 'name': name}
    content = args.source.read_bytes()
    report = {'scope': 'REAL_MODEL_ORIGINAL_REQUEST_ON_COPY', 'target': target, 'model': model_name,
        'modelVisionVerified': False, 'sourceSha256': hashlib.sha256(content).hexdigest(),
        'scenario': args.scenario, 'prompt': {
            'beautify': '帮我把这个PPT改得好看一点。然后加个目录。',
            'delete': '帮我把第一页删掉，直接保留目录页作为第一页就可以了。',
            'vision': '只查看这个PPT第1页中的图片，读取六位字符并数出蓝色正方形、红色圆形数量。不要编辑文件。最后用JSON给出code、blue_squares、red_circles三个字段。',
            'capabilities': '请在这个PPT第一页添加一个独立文本框，文字为 CAPABILITY-ACCEPTANCE，位置为 x=40、y=350、宽=400、高=50（单位磅）；再添加一个蓝色矩形，文字为 NEW-SHAPE，位置 x=470、y=350、宽=200、高=60；将第一页背景改为 #F0F4F8。完成后复制这张第一页，把复制页移到整稿最后。保留所有原有页面、文字和它们之间的顺序。最后核验快照，并截图查看最后一页。'
        }[args.scenario], 'passed': False}
    report_file = evidence / 'result.json'
    boundary = 'ppt-' + secrets.token_hex(16)
    fields = {'reposId': args.repository, 'path': '', 'name': name, 'type': 1, 'size': len(content)}
    parts = []
    for key, value in fields.items():
        parts.append(('--' + boundary + '\r\nContent-Disposition: form-data; name="' + key + '"\r\n\r\n' + str(value) + '\r\n').encode())
    parts.extend([('--' + boundary + '\r\nContent-Disposition: form-data; name="uploadFile"; filename="' + name
        + '"\r\nContent-Type: application/octet-stream\r\n\r\n').encode(), content, ('\r\n--' + boundary + '--\r\n').encode()])
    uploaded = urllib.request.Request(args.base + '/Doc/uploadDoc.do', data=b''.join(parts),
        headers={'Content-Type': 'multipart/form-data; boundary=' + boundary, 'X-Requested-With': 'XMLHttpRequest'})
    with opener.open(uploaded, timeout=60) as response:
        assert json.load(response).get('status') == 'ok', 'Copy upload failed'
    time.sleep(2)
    chat = request('/agent/sessions', {'title': stamp})['sessionId']
    report['sessionId'] = chat
    request('/agent/permission/mode', {'sessionId': chat, 'mode': 'manual'}, True)
    payload = {'sessionId': chat, 'modelId': selector, 'autoLearn': False, 'command': report['prompt'],
        'focus': [{'kind': 'file', **target, 'label': name}]}
    stream = {'error': None}

    def consume():
        try:
            req = urllib.request.Request(args.base + '/agent/stream', data=json.dumps(payload).encode(),
                headers={'Content-Type': 'application/json', 'Accept': 'text/event-stream'})
            with opener.open(req, timeout=600) as response:
                for line in response:
                    pass
        except Exception as error:
            stream['error'] = type(error).__name__

    thread = threading.Thread(target=consume, daemon=True)
    started = time.monotonic()
    thread.start()
    approved, count, run = set(), -1, None
    try:
        deadline = started + 540
        while time.monotonic() < deadline:
            run = request('/agent/sessions/' + chat + '/run')
            if run:
                steps = run.get('steps', [])
                if len(steps) != count:
                    count = len(steps)
                    print(json.dumps({'steps': count, 'status': run['status'], 'tool': steps[-1]['name'] if steps else None}), flush=True)
                if run['status'] == 'waiting_confirmation':
                    token = run['confirmation']['confirmToken']
                    if token not in approved:
                        step = steps[-1]
                        assert args.scenario != 'vision', 'Vision recognition must never request a write'
                        assert step['name'] == 'office_edit' and all(step['arguments'].get(k) == v for k, v in target.items()), 'Unexpected write target'
                        if args.scenario == 'delete':
                            assert all(op.get('op') == 'delete_slide' for op in step['arguments'].get('ops', [])), 'Unexpected non-deletion operation'
                        elif args.scenario == 'capabilities':
                            allowed = {'insert_text_box', 'insert_shape', 'set_slide_background', 'duplicate_slide', 'move_slide', 'set_shape_text_format'}
                            assert all(op.get('op') in allowed for op in step['arguments'].get('ops', [])), 'Unexpected capability acceptance operation'
                            created = {item.get('shapeId') for previous in steps for item in
                                (previous.get('data', {}).get('results', []) if isinstance(previous.get('data'), dict) else [])
                                if item.get('status') == 'applied' and item.get('shapeId')}
                            assert all(op.get('op') != 'set_shape_text_format' or op.get('shapeId') in created
                                for op in step['arguments'].get('ops', [])), 'Formatting must target a newly added acceptance object'
                        approved.add(token)
                        request('/agent/confirm', {'confirmToken': token, 'action': 'approve'})
                if run['status'] in ('completed', 'partial', 'failed', 'interrupted', 'cancelled', 'rejected'):
                    break
            time.sleep(.4)
        else:
            raise RuntimeError('Acceptance deadline exceeded')
        thread.join(20)
        assert not thread.is_alive() and not stream['error'], 'SSE did not finish'
        (private / 'run.json').write_text(json.dumps(run, ensure_ascii=False, indent=2))
        report.update(runId=run['id'], status=run['status'], durationSeconds=round(time.monotonic() - started, 2),
            toolCalls=len(run['steps']), toolCounts=dict(collections.Counter(s['name'] for s in run['steps'])), meta=run.get('meta'), answer=run.get('answer'))
        edits = [s for s in run['steps'] if s['name'] == 'office_edit']
        last = next((s.get('data', {}).get('document') or s.get('data') for s in reversed(run['steps'])
            if s['name'] in ('office_read', 'office_edit', 'office_verify') and isinstance(s.get('data'), dict)
            and ('document' in s['data'] or 'slides' in s['data'])), None)
        report['checks'] = {'completed': run['status'] == 'completed', 'editsApplied': bool(edits) and all(s.get('data', {}).get('complete') or s.get('resolution', {}).get('status') == 'RESOLVED' for s in edits),
            'insertedSlide': bool(last) and last.get('slideCount', len(last.get('slides', []))) == 14,
            'originalUnchanged': hashlib.sha256(args.source.read_bytes()).hexdigest() == report['sourceSha256']}
        report['passed'] = all(report['checks'].values())
        if args.scenario in ('delete', 'capabilities'):
            snapshot = request('/agent/office/snapshot', target, form=True)
            saved = private / 'result.pptx'; saved.write_bytes(base64.b64decode(snapshot.pop('snapshotBase64')))
            (evidence / 'snapshot.json').write_text(json.dumps(snapshot, ensure_ascii=False, indent=2))
            def slide_texts(file):
                ns = {'p': 'http://schemas.openxmlformats.org/presentationml/2006/main',
                      'a': 'http://schemas.openxmlformats.org/drawingml/2006/main'}
                with zipfile.ZipFile(file) as package:
                    ids = {node.attrib['Id']: node.attrib['Target'].lstrip('/')
                        for node in ET.fromstring(package.read('ppt/_rels/presentation.xml.rels'))}
                    order = ET.fromstring(package.read('ppt/presentation.xml')).find('p:sldIdLst', ns)
                    slides = []
                    for node in order:
                        path = ids[node.attrib['{http://schemas.openxmlformats.org/officeDocument/2006/relationships}id']]
                        root = ET.fromstring(package.read(path if path.startswith('ppt/') else 'ppt/' + path))
                        slides.append([''.join(t.text or '' for t in shape.findall('.//a:t', ns)) for shape in root.findall('.//p:sp', ns)])
                    return slides
            before, after = slide_texts(args.source), slide_texts(saved)
            checks = {'completed': run['status'] == 'completed',
                'snapshotVerified': any(s['name'] == 'office_verify' and s['status'] == 'success' for s in run['steps']),
                'sourceUnchanged': hashlib.sha256(args.source.read_bytes()).hexdigest() == report['sourceSha256']}
            if args.scenario == 'delete':
                checks.update(onlyCoverRemoved=after == before[1:], contentsFirst=bool(after) and after[0][0] == before[1][0])
            else:
                executed = {op['op'] for step in edits for op in step['arguments']['ops'] if step.get('data', {}).get('complete')}
                checks.update(pageCount=len(after) == len(before) + 1,
                    originalPageOrder=after[1:-1] == before[1:],
                    originalFirstPageText=after[0][:len(before[0])] == before[0],
                    addedTextBox='CAPABILITY-ACCEPTANCE' in after[0], addedShape='NEW-SHAPE' in after[0],
                    copiedPageLast=after[-1] == after[0],
                    requestedCapabilitiesUsed={'insert_text_box', 'insert_shape', 'set_slide_background', 'duplicate_slide', 'move_slide'} <= executed,
                    screenshotUsed=any(s['name'] == 'office_screenshot' and s['status'] == 'success' for s in run['steps']))
                report['executedCapabilities'] = sorted(executed)
            report['checks'] = checks
            report['pageCount'] = len(after)
            report['passed'] = all(report['checks'].values())
        elif args.scenario == 'vision':
            import re
            expected = json.loads(args.visual_answer.read_text())
            matches = re.findall(r'\{[^{}]*\}', run.get('answer', ''))
            recognized = next((json.loads(text) for text in matches if all(key in text for key in expected)), None)
            report['recognized'] = recognized
            report['checks'] = {'noWrites': not edits, 'screenshotUsed': any(s['name'] == 'office_screenshot'
                and s['status'] == 'success' for s in run['steps']), 'randomImageReadCorrectly': recognized == expected}
            report['modelVisionVerified'] = all(report['checks'].values())
            report['passed'] = report['modelVisionVerified']
    except Exception as error:
        report['error'] = str(error)
        raise
    finally:
        report_file.write_text(json.dumps(report, ensure_ascii=False, indent=2))
        if model_id is not None:
            request('/agent/models/custom/' + str(model_id), method='DELETE')
        print(json.dumps({'report': str(report_file), 'passed': report['passed'], 'sessionId': chat}, ensure_ascii=False), flush=True)


if __name__ == '__main__':
    main()
