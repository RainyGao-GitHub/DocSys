#!/usr/bin/env python3
"""Offline checkpoint/restore drill on an isolated acceptance-owned 8102 instance."""
import argparse
import base64
import hashlib
import json
import os
from pathlib import Path
import secrets
import sqlite3
import subprocess
import traceback
import urllib.request

from isolated import BASE, Client, free_port, start, state, stop, write_json
from http_acceptance import agent, confirm, start_stream, wait_run


def main(instance):
    info = state(instance)
    if not info.get('initialized'): raise RuntimeError('Initialized isolated instance required')
    report = {'modelKind': 'SCRIPTED_FAKE_OPENAI', 'passed': False, 'checks': [],
              'scope': 'offline same-version restore of an isolated local SQLite instance'}
    namespace = 'restore-' + secrets.token_hex(6)
    checkpoint = instance / 'private' / namespace
    checkpoint.mkdir(mode=0o700)
    users = json.loads((instance / 'private/credentials.json').read_text())
    models = json.loads((instance / 'private/test-models.json').read_text())
    stage = 'login'

    def check(name, condition):
        report['checks'].append({'name': name, 'passed': bool(condition)})
        if not condition: raise AssertionError(name)

    def login(role):
        client = Client()
        user = users[role]
        code, response = client.request('/User/login.do', {'userName': user['name'],
            'pwd': base64.b64encode(user['password'].encode()).decode(), 'rememberMe': '0'}, form=True)
        check(role + ' login', code == 200 and response.get('status') == 'ok')
        return client

    def raw(client, route, body=None, method=None):
        code, result = client.request(route, body, method=method)
        if code != 200: raise RuntimeError('Management request failed')
        return result

    def upload(client, route, filename, content, fields):
        boundary = 'restore-' + secrets.token_hex(8)
        body = bytearray()
        for key, value in fields.items():
            body.extend(('--' + boundary + '\r\nContent-Disposition: form-data; name="' + key + '"\r\n\r\n' + value + '\r\n').encode())
        body.extend(('--' + boundary + '\r\nContent-Disposition: form-data; name="file"; filename="' + filename
                     + '"\r\nContent-Type: application/octet-stream\r\n\r\n').encode())
        body.extend(content); body.extend(('\r\n--' + boundary + '--\r\n').encode())
        request = urllib.request.Request(BASE + route, data=bytes(body),
            headers={'Content-Type': 'multipart/form-data; boundary=' + boundary})
        with client.opener.open(request, timeout=20) as response:
            result = json.loads(response.read())
            check('uploaded ' + filename, response.status == 200 and result.get('success'))
            return result['data']

    def execute(client, chat, content, learn=False):
        steps = [{'name': 'write_file', 'arguments': {'vid': 1, 'path': '', 'name': namespace + '.txt', 'content': content}},
                 {'name': 'get_doc', 'arguments': {'vid': 1, 'path': '', 'name': namespace + '.txt'}}]
        write_json(instance / 'private/model-plan.json', {'name': namespace, 'steps': steps})
        stream = start_stream(client, chat, models['admin'], 'Write the restore fixture and verify it', auto_learn=learn)
        confirm(client, stream.wait_event('confirm')['confirmToken'])
        stream.finish()
        return wait_run(client, chat, 'completed')

    def document(client):
        code, result = client.request('/Doc/getDoc.do', {'reposId': 1, 'path': '', 'name': namespace + '.txt', 'docType': 1}, form=True)
        check('fixture readable over normal HTTP', code == 200 and result.get('status') == 'ok')
        return result['data'].get('docText')

    def manifest(runtime):
        files = []
        for name in ['acceptance.sqlite', 'acceptance.sqlite-wal', 'acceptance.sqlite-shm']:
            file = runtime / name
            if file.exists(): files.append(file)
        for name in ['data', 'tmp/DocSysAgentUpload', 'browser-artifacts', 'tomcat/webapps/docSys.ini', 'tomcat/conf']:
            folder = runtime / name
            if folder.exists(): files.extend(p for p in folder.rglob('*') if p.is_file())
        return {str(p.relative_to(runtime)): hashlib.sha256(p.read_bytes()).hexdigest() for p in files}

    try:
        admin, ordinary = login('admin'), login('user')
        metrics = raw(admin, '/agent/metrics')
        active = [m for m in metrics['meters'] if m['name'] == 'agent.active.runs'][0]['measurements'][0]['value']
        check('no other active run at checkpoint setup', active == 0)
        chat = agent(admin, '/agent/sessions', {'title': namespace})['sessionId']
        baseline = 'RESTORED_BASELINE_' + namespace
        changed = 'POST_CHECKPOINT_' + namespace
        run = execute(admin, chat, baseline, learn=True)
        check('baseline written and verified', document(admin) == baseline and run['steps'][0]['verification']['status'] == 'VERIFIED')
        workflow = run['learning']['draftId']
        if raw(admin, '/agent/api/workflows/' + workflow)['state'] == 'DRAFT':
            raw(admin, '/agent/api/workflows/' + workflow + '/approve', method='POST')
        raw(admin, '/agent/api/workflows/' + workflow + '/enabled', {'enabled': True}, method='PUT')
        raw(admin, '/agent/api/memory/' + namespace, {'value': baseline}, method='PUT')
        skill = upload(admin, '/agent/skills/upload', namespace + '.md',
            ('---\nname: ' + namespace + '\ndescription: Restore fixture\nrisk: safe\n---\nProvide test guidance.\n').encode(), {'visibility': 'PRIVATE'})
        attachment = upload(admin, '/agent/attachment', namespace + '-attachment.txt', baseline.encode(), {'sessionId': chat})
        screenshot_fixture = json.loads((instance / 'evidence/browser-http-run.json').read_text())
        screenshot = next(s['data']['url'] for s in screenshot_fixture['steps'] if s['name'] == 'browser_screenshot')
        screenshot_url = 'http://127.0.0.1:8102' + screenshot
        with admin.opener.open(screenshot_url) as response: image_before = hashlib.sha256(response.read()).hexdigest()
        before_models = agent(admin, '/agent/models/list')['userModels']
        stage = 'offline-backup'
        stop(instance)
        free_port(8102)
        runtime = instance / 'runtime'
        before = manifest(runtime)
        subprocess.run(['/bin/cp', '-cR', str(runtime), str(checkpoint / 'runtime')], check=True)
        check('offline checkpoint copies every selected data/config file', before == manifest(checkpoint / 'runtime'))
        report['checkpointFileCount'] = len(before)
        report['checkpointManifestSha256'] = hashlib.sha256(json.dumps(before, sort_keys=True).encode()).hexdigest()
        stage = 'negative-control'
        start(instance)
        admin = login('admin')
        changed_chat = agent(admin, '/agent/sessions', {'title': namespace + '-after-checkpoint'})['sessionId']
        execute(admin, changed_chat, changed)
        raw(admin, '/agent/api/memory/' + namespace, {'value': changed}, method='PUT')
        raw(admin, '/agent/api/workflows/' + workflow + '/enabled', {'enabled': False}, method='PUT')
        agent(admin, '/agent/skills/toggle', {'skillId': skill['id'], 'enabled': False})
        agent(admin, '/agent/attachment/delete', {'sessionId': chat, 'id': attachment['id']})
        check('negative control changed persisted document and memory', document(admin) == changed
              and raw(admin, '/agent/api/memory/' + namespace)['value'] == changed)
        stage = 'offline-restore'
        stop(instance)
        free_port(8102)
        runtime.rename(checkpoint / 'post-checkpoint-runtime')
        subprocess.run(['/bin/cp', '-cR', str(checkpoint / 'runtime'), str(runtime)], check=True)
        check('restored bytes equal checkpoint before startup', manifest(runtime) == before)
        with sqlite3.connect((runtime / 'acceptance.sqlite').as_uri() + '?mode=ro', uri=True) as database:
            check('restored SQLite integrity check', database.execute('PRAGMA integrity_check').fetchone()[0] == 'ok')
        stage = 'restored-service'
        start(instance)
        admin, ordinary = login('admin'), login('user')
        check('document restored to checkpoint content', document(admin) == baseline)
        check('personal memory restored', raw(admin, '/agent/api/memory/' + namespace)['value'] == baseline)
        check('workflow approval and enable state restored', raw(admin, '/agent/api/workflows/' + workflow)['state'] == 'ENABLED')
        check('private skill files and enable state restored', agent(admin, '/agent/skills/metadata?skillId=' + skill['id'])['enabled'] is True)
        check('attachment restored', any(a['id'] == attachment['id'] for a in agent(admin, '/agent/attachments?sessionId=' + chat)))
        check('completed run and history restored', agent(admin, '/agent/sessions/' + chat + '/run')['id'] == run['id']
              and any(m['role'] == 'assistant' for m in agent(admin, '/agent/sessions/' + chat + '/messages')))
        check('post-checkpoint chat absent', all(s['sessionId'] != changed_chat for s in agent(admin, '/agent/sessions')))
        restored_models = agent(admin, '/agent/models/list')['userModels']
        check('personal model selectors restored', [m['selector'] for m in restored_models] == [m['selector'] for m in before_models])
        with admin.opener.open(screenshot_url) as response:
            check('authenticated screenshot restored byte-for-byte', response.status == 200 and hashlib.sha256(response.read()).hexdigest() == image_before)
        code, denied = ordinary.request('/agent/sessions/' + chat + '/messages')
        check('user isolation survives restoration', code == 200 and denied.get('success') is False and denied.get('errorCode') == 'NO_PERMISSION')
        current = raw(admin, '/agent/metrics')
        active = [m for m in current['meters'] if m['name'] == 'agent.active.runs'][0]['measurements'][0]['value']
        check('restoration does not restart completed tasks', active == 0)
        stage = 'post-restore-write'
        final_chat = agent(admin, '/agent/sessions', {'title': namespace + '-after-restore'})['sessionId']
        execute(admin, final_chat, 'POST_RESTORE_' + namespace)
        check('new approved task can write after restoration', document(admin) == 'POST_RESTORE_' + namespace)
        report['passed'] = True
    except Exception as error:
        report['failure'] = {'stage': stage, 'type': type(error).__name__}
        if isinstance(error, OSError): report['failure']['errno'] = error.errno
        report['failure']['frames'] = [{'file': Path(frame.filename).name, 'line': frame.lineno}
                                       for frame in traceback.extract_tb(error.__traceback__)]
        if isinstance(error, AssertionError): report['failure']['check'] = str(error)
    finally:
        report['backupLocation'] = 'private/' + namespace
        report['scopeExcludes'] = ['live backup', 'different-version schema migration', 'user 8100 database', 'cross-platform restore']
        write_json(instance / 'evidence/restore-http.json', report)
    print(json.dumps(report, ensure_ascii=False))
    return 0 if report['passed'] else 1


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--instance', type=Path, required=True)
    os.umask(0o077)
    raise SystemExit(main(parser.parse_args().instance.resolve()))

