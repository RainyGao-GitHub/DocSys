#!/usr/bin/env python3
"""Real-model editing of fresh XLSX/PPTX fixtures in the isolated instance."""
import argparse
import base64
import json
from pathlib import Path
import secrets
import time
import urllib.request

from http_acceptance import TERMINAL, agent, confirm, guarded, require, start_stream
from isolated import Client, state, write_json


def main(instance, fixtures):
    state(instance)
    model = json.loads((instance / 'private/real-office-model.json').read_text())
    user = json.loads((instance / 'private/credentials.json').read_text())['admin']
    prior = json.loads((instance / 'evidence/p1-identity.json').read_text())
    namespace = 'real-formats-' + secrets.token_hex(5)
    private = instance / 'private' / namespace
    private.mkdir(mode=0o700)
    report = {'scope': 'REAL_MODEL_REAL_AGENT_TOOLS', 'model': model['modelName'],
              'modelVisionVerified': False, 'samples': [], 'passed': False}
    report_path = instance / 'evidence' / (namespace + '.json')
    client = guarded(Client())
    chats, streams = [], []

    def upload(ext):
        name = namespace + '.' + ext
        content = (fixtures / ('fixture.' + ext)).read_bytes()
        boundary = 'office-' + secrets.token_hex(16)
        fields = {'reposId': prior['repositoryId'], 'path': '', 'name': name, 'type': 1, 'size': len(content)}
        parts = []
        for key, value in fields.items():
            parts.append(('--' + boundary + '\r\nContent-Disposition: form-data; name="' + key
                          + '"\r\n\r\n' + str(value) + '\r\n').encode())
        parts += [('--' + boundary + '\r\nContent-Disposition: form-data; name="uploadFile"; filename="'
                   + name + '"\r\nContent-Type: application/octet-stream\r\n\r\n').encode(), content,
                  ('\r\n--' + boundary + '--\r\n').encode()]
        request = urllib.request.Request('http://127.0.0.1:8102/DocSystem/Doc/uploadDoc.do', data=b''.join(parts),
            headers={'Content-Type': 'multipart/form-data; boundary=' + boundary, 'X-Requested-With': 'XMLHttpRequest'})
        with client.opener.open(request, timeout=45) as response:
            require(json.load(response).get('status') == 'ok', 'Fixture upload failed')
        return {'vid': prior['repositoryId'], 'path': '', 'name': name}

    try:
        code, logged = client.request('/User/login.do', {'userName': user['name'],
            'pwd': base64.b64encode(user['password'].encode()).decode(), 'rememberMe': '0'}, form=True)
        require(code == 200 and logged.get('status') == 'ok', 'Login failed')
        for ext in ['xlsx', 'pptx']:
            target = upload(ext)
            sample = {'format': ext, 'name': target['name'], 'checks': {}, 'passed': False}
            report['samples'].append(sample)
            chat = agent(client, '/agent/sessions', {'title': namespace + '-' + ext})['sessionId']
            chats.append(chat)
            agent(client, '/agent/permission/mode', {'sessionId': chat, 'mode': 'manual'}, form=True)
            change = ('把 Data 工作表 A1 改成“真实模型协作验收”，把 B2 改为数值 88，B3 公式改成 =B2*3，'
                      '并把 B2 加粗、蓝色 #123456，显示为两位小数。' if ext == 'xlsx' else
                      '把第1页标题“Original title 中文 😀”改成“真实模型协作验收”，并设置为加粗、居中、28磅、蓝色 #123456。')
            prompt = ('请直接编辑已有 Office 文件，仓库ID=' + str(target['vid']) + '，path=""，name="' + target['name']
                      + '"。' + change + '保留其余内容。先 office_read，再修改；expected 原样使用，'
                      '同一目标修改后要重新读取 expected 再改格式。完成后再 office_read 核对。')
            stream = start_stream(client, chat, model['selector'], prompt, False)
            streams.append(stream)
            started = stream.wait_event('start', timeout=30)
            approved = set()
            deadline = time.monotonic() + 240
            while time.monotonic() < deadline:
                run = agent(client, '/agent/sessions/' + chat + '/run')
                require(run and run['id'] == started['runId'], 'Run identity changed')
                if run['status'] == 'waiting_confirmation':
                    token = run['confirmation']['confirmToken']
                    if token not in approved:
                        step = run['steps'][-1]
                        require(step['name'] == 'office_edit' and all(step['arguments'].get(k) == v for k, v in target.items()),
                                'Unexpected real-model write target')
                        confirm(client, token)
                        approved.add(token)
                if run['status'] in TERMINAL:
                    break
                time.sleep(.25)
            else:
                raise AssertionError('Real model exceeded acceptance deadline')
            stream.finish(timeout=15)
            write_json(private / (ext + '-run.json'), run)
            sample['status'] = run['status']
            sample['tools'] = [{'name': s['name'], 'status': s['status']} for s in run['steps']]
            edits = [s for s in run['steps'] if s['name'] == 'office_edit']
            reads = [s for s in run['steps'] if s['name'] == 'office_read' and s['status'] == 'success']
            sample['checks']['realModelReadAndEdited'] = bool(approved) and bool(edits) and bool(reads)
            sample['checks']['allEditsConfirmedApplied'] = all(s['status'] == 'success' and s['data'].get('complete') for s in edits)
            require(sample['checks']['realModelReadAndEdited'] and sample['checks']['allEditsConfirmedApplied'], 'Real model edit failed')
            final = reads[-1]['data']
            if ext == 'xlsx':
                cells = {c['address']: c for c in final['cells']}
                sample['checks']['liveValuesAndFormula'] = cells['A1']['value'] == '真实模型协作验收' and cells['B2']['value'] == 88 and cells['B3']['formula'] == '=B2*3' and cells['B3']['value'] == 264
                sample['checks']['liveFormatting'] = cells['B2']['format']['bold'] is True and cells['B2']['format']['color'].lower() == '#123456' and cells['B2']['format']['numberFormat'] == '0.00'
            else:
                title = next(s for s in final['slides'][0]['shapes'] if s.get('text') == '真实模型协作验收')
                sample['checks']['liveTitle'] = True
                sample['checks']['liveFormatting'] = all(p['alignment'] == 'center' and all(r['format']['bold'] is True
                    and r['format']['size'] == 28 and r['format']['color'].lower() == '#123456' for r in p['runs'] if r['text']) for p in title['paragraphs'])
            require(all(sample['checks'].values()), 'Real model final state mismatch')
            sample['passed'] = True
            agent(client, '/agent/sessions/' + chat, method='DELETE')
            chats.remove(chat)
            write_json(report_path, report)
        report['passed'] = all(s['passed'] for s in report['samples'])
    finally:
        for chat in chats:
            agent(client, '/agent/sessions/' + chat, method='DELETE')
        for stream in streams:
            stream.finish(timeout=15)
        write_json(report_path, report)
    print(json.dumps({'passed': report['passed'], 'report': str(report_path), 'samples': report['samples']}, ensure_ascii=False))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('instance', type=Path)
    parser.add_argument('fixtures', type=Path)
    args = parser.parse_args()
    main(args.instance.resolve(), args.fixtures.resolve())
