#!/usr/bin/env python3
"""Crash only an acceptance-owned Tomcat and verify interruption/continuation."""
import argparse
import base64
import json
import os
from pathlib import Path
import signal
import subprocess
import threading
import time
import urllib.request

from isolated import BASE, Client, start, state, stop, write_json


def main(instance):
    info = state(instance)
    users = json.loads((instance / 'private/credentials.json').read_text())
    models = json.loads((instance / 'private/test-models.json').read_text())
    report = {'modelKind': 'SCRIPTED_FAKE_OPENAI', 'checks': [], 'passed': False}
    client = Client(instance / 'private/admin.cookies')
    def check(name, condition):
        report['checks'].append({'name': name, 'passed': bool(condition)})
        if not condition:
            raise RuntimeError(name)
    def login():
        code, result = client.request('/User/login.do', {'userName': users['admin']['name'],
            'pwd': base64.b64encode(users['admin']['password'].encode()).decode(), 'rememberMe': '0'}, form=True)
        check('Isolated admin login', code == 200 and result.get('status') == 'ok')
    def snapshot(chat):
        code, result = client.request('/agent/sessions/' + chat + '/run')
        if code != 200 or not result.get('success'):
            raise RuntimeError('Cannot read own run')
        return result.get('data') or {}
    def wait_for(chat, predicate, timeout=25):
        deadline = time.monotonic() + timeout
        while time.monotonic() < deadline:
            result = snapshot(chat)
            if predicate(result):
                return result
            time.sleep(.15)
        raise RuntimeError('Run did not reach expected state: ' + str(result.get('status')))
    def stream(chat, command):
        # A separate cookie jar avoids concurrent persistence writes.
        runner = Client(instance / 'private/admin.cookies')
        error = []
        def work():
            body = json.dumps({'sessionId': chat, 'command': command, 'modelId': models['admin']}).encode()
            req = urllib.request.Request(BASE + '/agent/stream', data=body,
                headers={'Content-Type': 'application/json', 'X-Requested-With': 'XMLHttpRequest'})
            try:
                with runner.opener.open(req, timeout=120) as response:
                    for line in response:
                        pass
            except Exception as failure:
                error.append(type(failure).__name__)
        thread = threading.Thread(target=work, daemon=True)
        thread.start()
        return thread, error
    def approve(run):
        token = run['confirmation']['confirmToken']
        code, result = client.request('/agent/confirm', {'confirmToken': token, 'action': 'approve'})
        check('Approved the current test operation', code == 200 and result.get('success'))
    def read(name):
        code, result = client.request('/Doc/getDoc.do', {'reposId': 1, 'path': '', 'name': name, 'docType': 1}, form=True)
        return result.get('data', {}).get('docText') if code == 200 and result.get('status') == 'ok' else None
    try:
        login()
        suffix = str(time.time_ns())
        first = 'restart-first-' + suffix + '.txt'
        second = 'restart-second-' + suffix + '.txt'
        steps = [{'name': 'write_file', 'arguments': {'vid': 1, 'path': '', 'name': first, 'content': 'KEEP_ONCE_' + suffix}},
                 {'name': 'write_file', 'arguments': {'vid': 1, 'path': '', 'name': second, 'content': 'AFTER_RESTART_' + suffix}}]
        write_json(instance / 'private/model-plan.json', {'name': 'restart-first-pass', 'steps': steps})
        code, created = client.request('/agent/sessions', {'title': 'Restart acceptance ' + suffix})
        check('Created isolated chat', code == 200 and created.get('success'))
        chat = created['data']['sessionId']
        thread, errors = stream(chat, '创建两个测试文件并分别核对')
        waiting = wait_for(chat, lambda run: run.get('status') == 'waiting_confirmation')
        first_token = waiting['confirmation']['confirmToken']
        approve(waiting)
        waiting = wait_for(chat, lambda run: run.get('status') == 'waiting_confirmation'
                           and run['confirmation']['confirmToken'] != first_token)
        check('First file persisted before crash', read(first) == 'KEEP_ONCE_' + suffix)
        check('Second write has not executed', read(second) is None)
        report['beforeStatus'] = waiting['status']
        report['beforeSteps'] = [{k: step.get(k) for k in ['name', 'status', 'isWrite']} for step in waiting['steps']]
        old_token = waiting['confirmation']['confirmToken']
        log = instance / 'private/tomcat-console.log'
        pattern = 'agentWriteText [' + first + ']'
        writes_before = log.read_text(errors='replace').count(pattern)
        pid = info['tomcat_pid']
        command = subprocess.check_output(['ps', '-p', str(pid), '-o', 'command='], text=True)
        if str(instance / 'runtime/tomcat') not in command:
            raise RuntimeError('Refusing to stop an unrelated process')
        os.killpg(pid, signal.SIGKILL)
        thread.join(5)
        stop(instance)
        start(instance)
        login()
        interrupted = snapshot(chat)
        check('Restart marks unfinished run interrupted', interrupted.get('status') == 'interrupted')
        check('Waiting confirmation is marked not executed', interrupted['steps'][-1].get('status') == 'not_executed')
        check('Restart did not write pending file', read(second) is None)
        code, pending = client.request('/agent/confirm/pending?sessionId=' + chat)
        report['orphanConfirmationCount'] = pending.get('data', {}).get('count')
        code, stale = client.request('/agent/confirm', {'confirmToken': old_token, 'action': 'approve'})
        report['staleConfirmationAccepted'] = bool(stale.get('success'))
        # Record both failures but continue independent deduplication verification.
        report['checks'].append({'name': 'Interrupted task has no live confirmation',
                                 'passed': report['orphanConfirmationCount'] == 0})
        report['checks'].append({'name': 'Stale approval is rejected after restart',
                                 'passed': not report['staleConfirmationAccepted']})
        write_json(instance / 'private/model-plan.json', {'name': 'restart-continuation', 'steps': steps})
        continuation, errors = stream(chat, '继续')
        waiting = wait_for(chat, lambda run: run.get('status') == 'waiting_confirmation')
        check('Continuation reuses successful write receipt',
              any('本次未重复写入' in step.get('summary', '') for step in waiting.get('steps', [])))
        approve(waiting)
        finished = wait_for(chat, lambda run: run.get('status') not in ['running', 'waiting_confirmation', 'cancelling'])
        continuation.join(5)
        check('Continuation completes', finished.get('status') == 'completed')
        check('Both contents exact', read(first) == 'KEEP_ONCE_' + suffix and read(second) == 'AFTER_RESTART_' + suffix)
        writes_after = log.read_text(errors='replace').count(pattern)
        check('No duplicate business write on continuation', writes_before > 0 and writes_after == writes_before)
        report['writesBefore'] = writes_before
        report['writesAfter'] = writes_after
        report['finalStatus'] = finished.get('status')
        report['passed'] = all(item['passed'] for item in report['checks'])
    except Exception as error:
        report['failure'] = str(error)
    finally:
        write_json(instance / 'evidence/restart-http.json', report)
    print(json.dumps(report, ensure_ascii=False))
    return 0 if report['passed'] else 1


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--instance', type=Path, required=True)
    raise SystemExit(main(parser.parse_args().instance.resolve()))

