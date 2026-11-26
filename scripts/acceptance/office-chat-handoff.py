#!/usr/bin/env python3
"""After deployment: office-chat-handoff.py NEW_OUTPUT_DIRECTORY [--selector user:2].

Uses only 8100 and disposable resources. Never deploys or changes model settings.
Failed/unknown writes are never retried; failed fixtures/chats remain for diagnosis.
"""
import argparse
import base64
import copy
import http.cookiejar
import importlib.util
import json
from pathlib import Path
import secrets
import subprocess
import sys
import tempfile
import threading
import time
import urllib.error
import urllib.parse
import urllib.request

sys.dont_write_bytecode = True
spec = importlib.util.spec_from_file_location('office', Path(__file__).with_name('office-complete-agent.py'))
office = importlib.util.module_from_spec(spec)
spec.loader.exec_module(office)
require = office.require
BASE = 'http://127.0.0.1:8100/DocSystem'
VALUES = [['基本信息', '保留'], ['报考动机', '待删除']]
CELLS = ('A1', 'B1', 'A2', 'B2')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('output', type=Path)
    parser.add_argument('--selector', default='user:2')
    args = parser.parse_args()
    output = args.output.resolve()
    output.mkdir(mode=0o700, parents=True, exist_ok=False)
    report = {'passed': False, 'base': BASE, 'selector': args.selector,
              'runs': [], 'snapshots': [], 'undos': [], 'remainingChats': []}
    cookies = http.cookiejar.CookieJar()
    client = office.opener(cookies)
    chats, active, model_before = [], {}, None
    target = {'vid': 1, 'path': '', 'name': 'chat-handoff-' + secrets.token_hex(12) + '.xlsx'}
    report['target'] = target
    report['fixtureState'] = 'not_uploaded'

    def save():
        (output / 'result.json').write_text(json.dumps(report, ensure_ascii=False, indent=2) + '\n')

    def api(route, data=None, form=False, method=None):
        payload = None if data is None else (urllib.parse.urlencode(data).encode() if form else json.dumps(data).encode())
        request = urllib.request.Request(BASE + route, data=payload, method=method, headers={
            'Content-Type': 'application/x-www-form-urlencoded' if form else 'application/json',
            'X-Requested-With': 'XMLHttpRequest'})
        try:
            with client.open(request, timeout=30) as response:
                body = json.load(response)
        except urllib.error.HTTPError as error:
            code = error.code
            error.close()
            raise RuntimeError('HTTP ' + str(code) + ': ' + route.split('?')[0]) from None
        require(isinstance(body, dict) and (body.get('success') is True or body.get('status') == 'ok'),
                'Unconfirmed API receipt: ' + route.split('?')[0])
        return body.get('data')

    def workers():
        processes = subprocess.check_output(['ps', '-axo', 'pid=,ppid=,command='], text=True)
        worker = str(Path.home() / '.local/share/docsys-dev/browser-runtime/office-worker.mjs')
        return sorted(int(parts[0]) for line in processes.splitlines()
                      if len(parts := line.strip().split(None, 2)) == 3
                      and int(parts[1]) == tomcat and parts[2].split()[-1:] == [worker])

    def check_snapshot(label, expected, verify):
        snapshot = api('/agent/office/snapshot', target, True)
        content = base64.b64decode(snapshot['snapshotBase64'], validate=True)
        fact = {'label': label, 'sha256': office.digest(content), 'bytes': len(content)}
        report['snapshots'].append(fact)
        (output / (label + '.xlsx')).write_bytes(content)
        require(snapshot.get('sha256') == fact['sha256'] and snapshot.get('bytes') == len(content),
                'Snapshot integrity receipt mismatch')
        fact['verifiedSaveWatermark'] = all(verify.get(k) is not None and verify[k] == snapshot.get(k)
                                            for k in ('documentKey', 'changesIndex'))
        require(fact['verifiedSaveWatermark'], 'Snapshot does not match office_verify save watermark')
        state = office.inspect_xlsx(content)
        sheets = {s['name']: s for s in state['sheets']}
        cells = sheets['Data']['cells']
        fact['values'] = {a: cells.get(a, {}).get('value', '') for a in CELLS}
        fact['rangeMatches'] = all(fact['values'][a] == value and not cells.get(a, {}).get('formula')
                                   for a, value in zip(CELLS, expected))
        fact['sheetInventoryPreserved'] = list(sheets) == list(original)
        fact['D5Preserved'] = cells.get('D5') == original['Data']['cells']['D5']
        fact['OtherPreserved'] = sheets.get('Other', {}).get('cells') == original['Other']['cells']
        fact['outsideCellsPreserved'] = fact['sheetInventoryPreserved'] and all(
            {a: c for a, c in s['cells'].items() if name != 'Data' or a not in CELLS}
            == {a: c for a, c in original[name]['cells'].items() if name != 'Data' or a not in CELLS}
            for name, s in sheets.items())
        save()
        require(all(fact[k] for k in ('rangeMatches', 'sheetInventoryPreserved', 'D5Preserved',
                                     'OtherPreserved', 'outsideCellsPreserved')), 'Snapshot XML state mismatch: ' + label)

    def round_run(label, chat, instruction, expected, operation=None):
        previous = api('/agent/sessions/' + chat + '/run')
        previous_id = previous.get('id') if previous else None
        fact = {'label': label, 'sessionId': chat, 'tools': [], 'statuses': [], 'workersBefore': workers()}
        report['runs'].append(fact)
        prompt = ('只处理聚焦的唯一测试文件，先describe_skill(skillId=xlsx)。'
                  + instruction + ' 最后必须office_verify，sheet=Data，range=A1:B2。'
                  '保留其余单元格和所有工作表。禁止其他写工具、委派、额外编辑或模型配置变更。'
                  '任何工具失败或写回执未知立刻停止，不重试。')
        payload = {'sessionId': chat, 'modelId': args.selector, 'autoLearn': False, 'command': prompt,
                   'focus': [{'kind': 'file', **target, 'label': target['name']}]}
        stream, stream_cookies = {}, http.cookiejar.CookieJar()
        for cookie in cookies:
            stream_cookies.set_cookie(copy.copy(cookie))

        def consume():
            try:
                request = urllib.request.Request(BASE + '/agent/stream', data=json.dumps(payload).encode(),
                    headers={'Content-Type': 'application/json', 'Accept': 'text/event-stream'})
                with office.opener(stream_cookies).open(request, timeout=960) as response:
                    require(response.headers.get_content_type() == 'text/event-stream', 'Invalid SSE response')
                    for _ in response:
                        pass
            except Exception as error:
                stream['error'] = type(error).__name__
            finally:
                stream['ended'] = True

        started = time.monotonic()
        thread = threading.Thread(target=consume, daemon=True)
        active[chat] = None
        thread.start()
        approved = set()
        run_id = None
        progress = None
        prior_reads = {}
        while time.monotonic() - started < 900:
            run = api('/agent/sessions/' + chat + '/run')
            if run and run.get('id') != previous_id:
                if run_id is None:
                    run_id = run['id']
                    fact['runId'] = run_id
                    active[chat] = run_id
                require(run['id'] == run_id, 'Run identity changed')
                status = run['status']
                if fact['statuses'][-1:] != [status]:
                    fact['statuses'].append(status)
                steps = run.get('steps', [])
                current = (status, len(steps))
                if current != progress:
                    print(json.dumps({'phase': label, 'status': status, 'tools': len(steps)}, ensure_ascii=False), flush=True)
                    progress = current
                fact['status'] = status
                fact['tools'] = [{'name': s.get('name'), 'status': s.get('status'),
                                  'ops': [op.get('op') for op in s.get('arguments', {}).get('ops', [])]}
                                 for s in steps]
                problem = None
                for index, step in enumerate(steps):
                    name, tool_args, data = step.get('name'), step.get('arguments', {}), step.get('data') or {}
                    if name not in ('describe_skill', 'office_read', 'office_edit', 'office_verify'):
                        problem = 'Unexpected tool'
                    if step.get('status') in ('failed', 'error', 'unknown', 'partial'):
                        problem = 'Failed/unknown tool receipt; no retry'
                    if name == 'office_edit' and step.get('status') == 'success':
                        results = data.get('results', [])
                        if data.get('complete') is not True or len(results) != 1 or results[0].get('status') != 'applied':
                            problem = 'Failed/unknown write receipt; no retry'
                    if name in ('office_read', 'office_verify', 'office_edit') and any(tool_args.get(k) != v for k, v in target.items()):
                        problem = 'Unexpected Office target'
                    if name == 'office_read' and step.get('status') == 'success':
                        doc = data.get('document', data)
                        if doc.get('sheet', {}).get('name') != 'Data' or doc.get('truncated') is not False:
                            problem = 'Unexpected or truncated read'
                        prior_reads[index] = doc
                        if 'firstReadSeconds' not in fact:
                            fact['firstReadSeconds'] = round(time.monotonic() - started, 3)
                            fact['workersAtFirstRead'] = workers()
                            if label == 'B':
                                report['handoffReadGapSeconds'] = round(time.monotonic() - a_finished, 3)
                                require(report['handoffReadGapSeconds'] < 120, 'Handoff read exceeded 120 seconds')
                                require(fact['workersAtFirstRead'] == report['runs'][0]['workersAfter'],
                                        'Worker PID set changed at handoff')
                        if doc.get('range', '').replace('$', '').upper() == 'A1:B2' and not any(
                                s.get('name') == 'office_edit' for s in steps[:index]):
                            observed = {c['address'].replace('$', '').upper(): c.get('value') for c in doc.get('cells', [])}
                            fact['readValues'] = [observed.get(a) for a in CELLS]
                            if fact['readValues'] != expected:
                                problem = 'Initial read does not match expected handoff state'
                if run['status'] == 'waiting_confirmation':
                    token = run['confirmation']['confirmToken']
                    if token not in approved:
                        step = steps[-1]
                        tool_args = step.get('arguments', {})
                        ops = tool_args.get('ops', [])
                        valid = (not problem and operation and not approved and step.get('name') == 'office_edit'
                                 and set(tool_args) == {'vid', 'path', 'name', 'ops'} and len(ops) == 1
                                 and all(tool_args.get(k) == v for k, v in target.items())
                                 and fact.get('readValues') == expected)
                        if valid:
                            op = ops[0]
                            region = 'A1:B2' if operation == 'set_range_values' else 'A2:B2'
                            allowed = {'op', 'sheetId', 'sheet', 'range', 'expected'} | ({'values'} if operation == 'set_range_values' else set())
                            reads = [d for i, d in prior_reads.items() if i < len(steps) - 1
                                     and d.get('range', '').replace('$', '').upper() == region]
                            doc = reads[-1] if reads else {}
                            valid = (set(op) <= allowed and op.get('op') == operation
                                     and op.get('range', '').replace('$', '').upper() == region
                                     and op.get('sheet', 'Data') == 'Data' and bool(doc.get('sheet', {}).get('id'))
                                     and op.get('sheetId') == doc['sheet']['id'] and bool(doc.get('rangeExpected'))
                                     and op.get('expected') == doc['rangeExpected']
                                     and (operation != 'set_range_values' or op.get('values') == VALUES))
                        approved.add(token)
                        receipt = api('/agent/confirm', {'confirmToken': token, 'action': 'approve' if valid else 'reject'})
                        require(receipt.get('action') == ('approved' if valid else 'rejected'), 'Unknown confirmation receipt; no retry')
                        fact['confirmation'] = 'approved' if valid else 'rejected'
                        require(valid, 'Unexpected write rejected; no retry')
                        fact['approvedWrite'] = {'op': operation, 'sheet': 'Data', 'range': region}
                        if operation == 'set_range_values':
                            fact['approvedWrite']['values'] = VALUES
                require(not problem, problem or 'Tool failure')
                save()
                if status in office.TERMINAL:
                    break
            require(not stream.get('error'), 'SSE failed; no restart')
            time.sleep(.25)
        else:
            raise RuntimeError('Run deadline exceeded; no restart')
        thread.join(5)
        require(stream.get('ended') and not stream.get('error'), 'SSE did not finish cleanly')
        active.pop(chat)
        fact['workersAfter'] = workers()
        fact['durationSeconds'] = round(time.monotonic() - started, 3)
        require(status == 'completed' and steps and all(s.get('status') == 'success' for s in steps), 'Run not fully completed')
        edits = [i for i, s in enumerate(steps) if s['name'] == 'office_edit']
        require(len(edits) == (1 if operation else 0), 'Unexpected number of edits')
        verifies = [s for i, s in enumerate(steps) if s['name'] == 'office_verify' and i > max(edits, default=-1)
                    and s['arguments'].get('range', '').replace('$', '').upper() == 'A1:B2'
                    and (s.get('data') or {}).get('saveAcknowledged') is True
                    and s['data'].get('verification', {}).get('status') == 'VERIFIED'
                    and s['data']['verification'].get('range', '').replace('$', '').upper() == 'A1:B2'
                    and s['data'].get('document', {}).get('sheet', {}).get('name') == 'Data'
                    and s['data']['document'].get('range', '').replace('$', '').upper() == 'A1:B2'
                    and s['data']['document'].get('truncated') is False]
        require(verifies, 'Missing targeted verified save after edit/undo')
        if operation:
            require(fact.get('readValues') == expected and fact.get('confirmation') == 'approved', 'Missing expected read or approval')
        save()
        return run_id, verifies[-1]['data']

    try:
        credentials = json.loads((Path.home() / '.local/share/docsys-dev/credentials.json').read_text())
        user = credentials.get('admin', credentials)
        api('/User/login.do', {'userName': user.get('username', user.get('name')),
                              'pwd': base64.b64encode(user['password'].encode()).decode(), 'rememberMe': 0}, True)
        del credentials, user
        model_before = api('/agent/models/list')
        model = next((m for group in ('userModels', 'systemModels') for m in model_before.get(group, [])
                      if m.get('selector') == args.selector), None)
        require(model is not None, 'Requested existing model selector unavailable')
        report['model'] = {k: model.get(k) for k in ('selector', 'modelName', 'name')}
        listeners = subprocess.check_output(['lsof', '-t', '-iTCP:8100', '-sTCP:LISTEN'], text=True).split()
        require(len(set(listeners)) == 1, 'Expected one 8100 listener')
        tomcat = int(listeners[0])
        command = subprocess.check_output(['ps', '-p', str(tomcat), '-o', 'command='], text=True)
        require('org.apache.catalina.startup.Bootstrap' in command and 'docsys-dev' in command,
                '8100 listener is not the DocSys development Tomcat')
        report['tomcatPid'] = tomcat
        report['workersInitially'] = workers()
        with tempfile.TemporaryDirectory(prefix='chat-handoff-') as private:
            content = office.fixture('xlsx', Path(private)).read_bytes()
        (output / 'initial.xlsx').write_bytes(content)
        original = {s['name']: s for s in office.inspect_xlsx(content)['sheets']}
        initial = [original['Data']['cells'][a]['value'] for a in CELLS]
        report['initialSha256'] = office.digest(content)
        boundary = 'handoff-' + secrets.token_hex(16)
        fields = {'reposId': 1, 'path': '', 'name': target['name'], 'type': 1, 'size': len(content)}
        parts = [('--' + boundary + '\r\nContent-Disposition: form-data; name="' + k + '"\r\n\r\n' + str(v) + '\r\n').encode()
                 for k, v in fields.items()]
        parts.extend([('--' + boundary + '\r\nContent-Disposition: form-data; name="uploadFile"; filename="' + target['name']
                       + '"\r\nContent-Type: application/octet-stream\r\n\r\n').encode(), content,
                      ('\r\n--' + boundary + '--\r\n').encode()])
        report['fixtureState'] = 'upload_attempted_receipt_unknown'
        save()
        request = urllib.request.Request(BASE + '/Doc/uploadDoc.do', data=b''.join(parts), headers={
            'Content-Type': 'multipart/form-data; boundary=' + boundary, 'X-Requested-With': 'XMLHttpRequest'})
        with client.open(request, timeout=60) as response:
            require(json.load(response).get('status') == 'ok', 'Unknown upload receipt; no retry')
        report['fixtureState'] = 'uploaded'
        for label in ('A', 'B'):
            chat = api('/agent/sessions', {'title': target['name'] + '-' + label})['sessionId']
            chats.append(chat)
            report['remainingChats'] = list(chats)
            save()
            api('/agent/permission/mode', {'sessionId': chat, 'mode': 'manual'}, True)
        a_run, verified = round_run('A', chats[0], '先office_read读取Data A1:B2取得expected；只调用一次office_edit，'
            'ops仅一项set_range_values，range=A1:B2，values=[["基本信息","保留"],["报考动机","待删除"]]。', initial, 'set_range_values')
        a_finished = time.monotonic()
        check_snapshot('after-A', sum(VALUES, []), verified)
        b_run, verified = round_run('B', chats[1], '立刻office_read读取Data A1:B2确认刚写入的两行，'
            '再office_read精确读取A2:B2取得rangeExpected；只调用一次office_edit，ops仅一项clear_range，'
            'sheetId来自读取结果，range=A2:B2，仅清空内容保留格式。', sum(VALUES, []), 'clear_range')
        a, b = report['runs'][:2]
        report['instanceReused'] = (len(set(a['workersAfter']) - set(report['workersInitially'])) == 1
            and a['workersAfter'] == b['workersBefore'] == b['workersAtFirstRead'] == b['workersAfter'])
        require(report['instanceReused'], 'Worker PID sets do not prove cross-chat instance reuse')
        check_snapshot('after-B', ['基本信息', '保留', '', ''], verified)
        for label, chat, run_id, expected in [('undo-B', chats[1], b_run, sum(VALUES, [])),
                                               ('undo-A-reclaim', chats[0], a_run, initial)]:
            rounds = api('/agent/sessions/' + chat + '/office/undo')
            require(len([r for r in rounds if r.get('runId') == run_id and r.get('status') == 'ready']) == 1,
                    'Undo round not ready; no retry')
            receipt = api('/agent/sessions/' + chat + '/office/undo/' + run_id, {})
            report['undos'].append({'label': label, 'runId': run_id, 'success': receipt.get('success'),
                                    'undoneBatches': receipt.get('undoneBatches'), 'workerPids': workers()})
            save()
            require(receipt.get('success') is True and receipt.get('undoneBatches') == 1, 'Unknown/failed undo receipt; no retry')
            _, verified = round_run(label, chat, '本轮只读核验，不允许office_edit或其他写工具。'
                '先office_read读取Data A1:B2，再office_verify相同区域使撤销后的内容保存。', expected)
            check_snapshot(label, expected, verified)
        report['modelConfigurationUnchanged'] = model_before == api('/agent/models/list')
        require(report['modelConfigurationUnchanged'], 'Model configuration changed during acceptance')
        for chat in list(chats):
            api('/agent/sessions/' + chat, method='DELETE')
            chats.remove(chat)
            report['remainingChats'] = list(chats)
            save()
        deadline = time.monotonic() + 45
        while time.monotonic() < deadline:
            try:
                state = api('/agent/office/document-state', target, True)
            except RuntimeError as error:
                if str(error) != 'HTTP 409: /agent/office/document-state':
                    raise
                report['cleanupSavePending'] = True
                save()
                time.sleep(.5)
                continue
            if state.get('status') == 'REPOSITORY_CURRENT':
                break
            time.sleep(.5)
        else:
            raise RuntimeError('Save-on-leave not complete; fixture kept')
        api('/Doc/deleteDoc.do', {'reposId': target['vid'], 'path': '', 'name': target['name'], 'type': 1}, True)
        remaining = api('/Doc/getSubDocList.do', {'reposId': target['vid'], 'path': '', 'name': '', 'storageType': 'repos'}, True)
        require(not any(item.get('name') == target['name'] for item in remaining), 'Fixture deletion not verified')
        report['fixtureState'] = 'deleted'
        report['passed'] = True
    except Exception as error:
        report['error'] = str(error) if isinstance(error, RuntimeError) else type(error).__name__
    finally:
        if not report['passed']:
            report['cancellations'] = []
            for chat in active:
                try:
                    run = api('/agent/sessions/' + chat + '/run')
                    if run and run['status'] not in office.TERMINAL:
                        api('/agent/sessions/' + chat + '/run/cancel', {'runId': run['id']})
                        deadline = time.monotonic() + 15
                        while time.monotonic() < deadline:
                            run = api('/agent/sessions/' + chat + '/run')
                            if run and run['status'] in office.TERMINAL:
                                break
                            time.sleep(.25)
                        require(run and run['status'] in office.TERMINAL, 'Run cancellation not confirmed')
                    report['cancellations'].append({'sessionId': chat, 'status': run.get('status') if run else 'no_run'})
                except Exception:
                    report['cancellations'].append({'sessionId': chat, 'status': 'unconfirmed_check_manually'})
            if model_before is not None:
                try:
                    report['modelConfigurationUnchanged'] = model_before == api('/agent/models/list')
                except Exception:
                    report['modelConfigurationUnchanged'] = None
        report['remainingChats'] = list(chats)
        save()
        print(json.dumps({'passed': report['passed'], 'report': str(output / 'result.json')}, ensure_ascii=False))
    return 0 if report['passed'] else 2


if __name__ == '__main__':
    sys.exit(main())
