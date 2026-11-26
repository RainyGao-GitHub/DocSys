#!/usr/bin/env python3
"""Upgrade an isolated database from candidate 869240b74 to the current build."""
import argparse
import base64
import hashlib
import io
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tarfile

from isolated import ROOT, Client, initialize, start, state, stop, write_json
from http_acceptance import agent, confirm, start_stream, wait_run

BASELINE = '869240b74'


def main(instance):
    info = state(instance)
    if info['phase'] != 'prepared': raise RuntimeError('A fresh prepared isolated instance is required')
    report = {'modelKind': 'SCRIPTED_FAKE_OPENAI', 'passed': False, 'checks': [],
              'fromCommit': subprocess.check_output(['git', 'rev-parse', BASELINE], cwd=ROOT, text=True).strip(),
              'toCommit': subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip(),
              'scope': 'concrete candidate-to-current upgrade with existing SQLite state'}
    stage = 'baseline-build'
    app = instance / 'runtime/tomcat/webapps/DocSystem'
    classes = app / 'WEB-INF/classes'
    private = instance / 'private/upgrade'
    private.mkdir(mode=0o700)
    source = private / 'baseline-source'
    source.mkdir()
    def check(name, condition):
        report['checks'].append({'name': name, 'passed': bool(condition)})
        if not condition: raise AssertionError(name)
    def login(role):
        users = json.loads((instance / 'private/credentials.json').read_text())
        user = users[role]; client = Client()
        code, result = client.request('/User/login.do', {'userName': user['name'],
            'pwd': base64.b64encode(user['password'].encode()).decode(), 'rememberMe': '0'}, form=True)
        check(role + ' login', code == 200 and result.get('status') == 'ok')
        return client
    def document(client):
        code, result = client.request('/Doc/getDoc.do', {'reposId': 1, 'path': '', 'name': 'upgrade-retained.txt', 'docType': 1}, form=True)
        check('document readable', code == 200 and result.get('status') == 'ok')
        return result['data']['docText']
    def execute(client, model, content):
        chat = agent(client, '/agent/sessions', {'title': 'Upgrade fixture'})['sessionId']
        write_json(instance / 'private/model-plan.json', {'name': 'upgrade', 'steps': [
            {'name': 'write_file', 'arguments': {'vid': 1, 'path': '', 'name': 'upgrade-retained.txt', 'content': content}},
            {'name': 'get_doc', 'arguments': {'vid': 1, 'path': '', 'name': 'upgrade-retained.txt'}}]})
        stream = start_stream(client, chat, model, 'Write the upgrade test document and verify it', auto_learn=False)
        confirm(client, stream.wait_event('confirm')['confirmToken']); stream.finish()
        return chat, wait_run(client, chat, 'completed')
    try:
        delta = subprocess.check_output(['git', 'diff', '--name-only', BASELINE, '--',
            'src/spring-mybatis.xml', 'src/spring-mvc.xml', 'src/mybatis-config.xml', 'src/mapper',
            'WebRoot/WEB-INF/web.xml', 'src/com/DocSystem/agent/config/DatabaseInitializer.java'], cwd=ROOT, text=True)
        check('fixture versions share database and Spring resource schema', not delta.strip())
        archive = subprocess.check_output(['git', 'archive', BASELINE, 'src'], cwd=ROOT)
        with tarfile.open(fileobj=io.BytesIO(archive)) as contents:
            for member in contents.getmembers():
                target = source / member.name
                if not target.resolve().is_relative_to(source) or member.issym() or member.islnk(): raise RuntimeError('Invalid source archive path')
                if member.isdir(): target.mkdir(parents=True, exist_ok=True)
                elif member.isfile():
                    target.parent.mkdir(parents=True, exist_ok=True)
                    target.write_bytes(contents.extractfile(member).read())
        subprocess.run(['/bin/cp', '-cR', str(classes), str(private / 'current-classes')], check=True)
        current_page = (app / 'web/agent/index.html').read_bytes()
        for file in classes.rglob('*.class'): file.unlink()
        java = Path(info['java_home'])
        sources = sorted(p for p in (source / 'src').rglob('*.java') if 'test' not in p.relative_to(source / 'src').parts
                         and not p.name.startswith('Test') and not p.name.endswith('Test.java'))
        classpath = os.pathsep.join([str(classes), str(app / 'WEB-INF/lib/*'), str(instance / 'runtime/tomcat/lib/*')])
        with (instance / 'evidence/upgrade-baseline-compile.log').open('w') as log:
            completed = subprocess.run([str(java / 'bin/javac'), '-g', '-encoding', 'UTF-8', '-source', '8', '-target', '8',
                '-cp', classpath, '-d', str(classes), *map(str, sources)], cwd=source, stdout=log, stderr=subprocess.STDOUT)
        check('baseline production sources compile', completed.returncode == 0)
        report['baselineSourceCount'] = len(sources)
        old_page = subprocess.check_output(['git', 'show', BASELINE + ':WebRoot/web/agent/index.html'], cwd=ROOT)
        (app / 'web/agent/index.html').write_bytes(old_page)
        stage = 'baseline-runtime'
        start(instance); initialize(instance)
        subprocess.run([sys.executable, str(ROOT / 'scripts/acceptance/fixtures.py'), '--instance', str(instance)], check=True)
        admin, ordinary = login('admin'), login('user')
        model = json.loads((instance / 'private/test-models.json').read_text())['admin']
        chat, run = execute(admin, model, 'PRE_UPGRADE_BASELINE')
        check('baseline task writes verified data', document(admin) == 'PRE_UPGRADE_BASELINE' and run['steps'][0]['verification']['status'] == 'VERIFIED')
        agent(admin, '/agent/permission/mode', {'sessionId': chat, 'mode': 'plan'}, form=True)
        code, _ = admin.request('/agent/api/memory/upgrade-preference', {'value': 'KEEP_PREFERENCE'}, method='PUT')
        check('baseline personal preference saved', code == 200)
        history = agent(admin, '/agent/sessions/' + chat + '/messages')
        models = agent(admin, '/agent/models/list')['userModels']
        stage = 'offline-upgrade'
        stop(instance)
        database = instance / 'runtime/acceptance.sqlite'
        before = hashlib.sha256(database.read_bytes()).hexdigest()
        configs = {p.name: hashlib.sha256(p.read_bytes()).hexdigest() for p in (instance / 'runtime/tomcat/webapps/docSys.ini').iterdir() if p.is_file()}
        for file in classes.rglob('*.class'): file.unlink()
        for file in (private / 'current-classes').rglob('*.class'):
            target = classes / file.relative_to(private / 'current-classes');target.parent.mkdir(parents=True, exist_ok=True);shutil.copy2(file,target)
        (app / 'web/agent/index.html').write_bytes(current_page)
        check('deploying current classes does not alter existing database', hashlib.sha256(database.read_bytes()).hexdigest() == before)
        check('external configurations preserved', configs == {p.name: hashlib.sha256(p.read_bytes()).hexdigest() for p in (instance / 'runtime/tomcat/webapps/docSys.ini').iterdir() if p.is_file()})
        stage = 'current-runtime'
        start(instance)
        admin, ordinary = login('admin'), login('user')
        health = agent(admin, '/agent/health')
        check('current Agent initializes against existing database', health['components']['initialization']['ready'] is True)
        check('pre-upgrade document retained', document(admin) == 'PRE_UPGRADE_BASELINE')
        check('pre-upgrade history retained exactly', agent(admin, '/agent/sessions/' + chat + '/messages') == history)
        check('pre-upgrade run identity and status retained', agent(admin, '/agent/sessions/' + chat + '/run')['id'] == run['id']
              and agent(admin, '/agent/sessions/' + chat + '/run')['status'] == 'completed')
        check('pre-upgrade permission mode retained', agent(admin, '/agent/permission?sessionId=' + chat)['mode'] == 'plan')
        code, value = admin.request('/agent/api/memory/upgrade-preference')
        check('pre-upgrade preference retained', code == 200 and value.get('value') == 'KEEP_PREFERENCE')
        check('pre-upgrade model selectors retained', [m['selector'] for m in agent(admin, '/agent/models/list')['userModels']] == [m['selector'] for m in models])
        _, denied = ordinary.request('/agent/sessions/' + chat + '/messages')
        check('cross-user access stays denied after upgrade', denied.get('success') is False and denied.get('errorCode') == 'NO_PERMISSION')
        _, current_run = execute(admin, model, 'POST_UPGRADE_WRITE')
        check('new task succeeds through current code', document(admin) == 'POST_UPGRADE_WRITE'
              and current_run['meta']['completionReview']['status'] == 'MODEL_REVIEWED')
        report['passed'] = True
    except Exception as error:
        report['failure'] = {'stage': stage, 'type': type(error).__name__}
        if isinstance(error, AssertionError): report['failure']['check'] = str(error)
    finally:
        report['scopeExcludes'] = ['arbitrary historical schema migration', 'MySQL', 'user development database', 'real model inference']
        write_json(instance / 'evidence/upgrade-http.json', report)
    print(json.dumps(report, ensure_ascii=False))
    return 0 if report['passed'] else 1


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--instance', type=Path, required=True)
    os.umask(0o077)
    raise SystemExit(main(parser.parse_args().instance.resolve()))

