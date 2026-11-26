#!/usr/bin/env python3
"""Exercise XLSX/PPTX tools and round undo through the real Agent HTTP service."""
import argparse
import base64
import json
from pathlib import Path
import secrets
import time

from http_acceptance import ModelPlan, TERMINAL, agent, confirm, guarded, require, start_stream
from isolated import Client, state, write_json


def main(instance, fixture_report):
    info = state(instance)
    fixtures = json.loads(fixture_report.read_text())
    namespace = 'office-formats-agent-' + secrets.token_hex(5)
    private = instance / 'private' / namespace
    private.mkdir(mode=0o700)
    report_path = instance / 'evidence' / (namespace + '.json')
    report = {'scope': 'REAL_AGENT_HTTP_AND_PRODUCT_WORKER', 'modelKind': 'SCRIPTED_FAKE_OPENAI',
              'checks': [], 'passed': False}
    clients, chats, streams = {}, [], []
    plan, model = None, None

    def check(label, condition):
        report['checks'].append({'name': label, 'passed': bool(condition)})
        write_json(report_path, report)
        require(condition, label)

    def drive(chat, label, steps):
        plan.set(namespace + '-' + label, steps)
        stream = start_stream(clients['admin'], chat, model['selector'], label, False)
        streams.append(stream)
        started = stream.wait_event('start', timeout=30)
        approved = set()
        deadline = time.monotonic() + 150
        while time.monotonic() < deadline:
            run = agent(clients['admin'], '/agent/sessions/' + chat + '/run')
            require(run and run['id'] == started['runId'], 'Unexpected run identity')
            if run['status'] == 'waiting_confirmation':
                token = run['confirmation']['confirmToken']
                if token not in approved:
                    index = len(run['steps']) - 1
                    check(label + ' exact edit approval', steps[index]['name'] == 'office_edit'
                          and run['steps'][index]['arguments'] == steps[index]['arguments'])
                    confirm(clients['admin'], token)
                    approved.add(token)
            if run['status'] in TERMINAL:
                stream.finish(timeout=15)
                check(label + ' exact successful tool sequence',
                      [s['name'] for s in run['steps']] == [s['name'] for s in steps]
                      and all(s['status'] == 'success' for s in run['steps']))
                return run
            time.sleep(.2)
        raise AssertionError('Agent tool run timed out')

    try:
        users = json.loads((instance / 'private/credentials.json').read_text())
        for role in ['admin', 'user']:
            client = guarded(Client())
            code, result = client.request('/User/login.do', {'userName': users[role]['name'],
                'pwd': base64.b64encode(users[role]['password'].encode()).decode(), 'rememberMe': '0'}, form=True)
            check(role + ' login', code == 200 and result.get('status') == 'ok')
            clients[role] = client
        plan = ModelPlan(instance, private)
        model = agent(clients['admin'], '/agent/models/custom', {'name': namespace, 'modelName': 'acceptance-fake',
            'endpoint': 'http://127.0.0.1:' + str(info['fake_port']) + '/v1', 'supportsVision': 'false'})
        for fixture in fixtures['samples']:
            ext = fixture['format']
            if ext not in ['xlsx', 'pptx']:
                continue
            target = {'vid': fixtures['repositoryId'], 'path': '', 'name': fixture['name']}
            ticket_target = {'reposId': target['vid'], 'path': '', 'name': target['name']}
            code, anonymous = guarded(Client()).request('/Bussiness/getAIOfficeTicket.do', ticket_target, form=True)
            check(ext + ' anonymous ticket denied', anonymous.get('status') != 'ok')
            code, denied = clients['user'].request('/Bussiness/getAIOfficeTicket.do', ticket_target, form=True)
            check(ext + ' user without repository permission denied', denied.get('status') != 'ok')
            chat = agent(clients['admin'], '/agent/sessions', {'title': namespace + '-' + ext})['sessionId']
            chats.append(chat)
            agent(clients['admin'], '/agent/permission/mode', {'sessionId': chat, 'mode': 'manual'}, form=True)
            read_args = {**target, **({'sheet': 'Data', 'range': 'A1:D5'} if ext == 'xlsx' else {})}
            read_step = {'name': 'office_read', 'arguments': read_args}
            current = drive(chat, ext + '-read', [read_step])['steps'][0]['data']
            if ext == 'xlsx':
                selected = next(c for c in current['cells'] if c['address'] == 'A1')
                op = {'op': 'set_cell_value', 'sheet': 'Data', 'cell': 'A1',
                      'expected': selected['expected'], 'value': 'Agent HTTP cell ' + namespace}
            else:
                slide = next(s for s in current['slides'] if any('expected' in shape for shape in s['shapes']))
                selected = next(s for s in slide['shapes'] if 'expected' in s)
                op = {'op': 'set_shape_text', 'slide': slide['index'], 'shapeId': selected['id'],
                      'expected': selected['expected'], 'text': 'Agent HTTP title ' + namespace}
            run = drive(chat, ext + '-edit', [{'name': 'office_edit', 'arguments': {**target, 'ops': [op]}}, read_step])
            receipt = run['steps'][0]['data']
            check(ext + ' live receipt', receipt['complete'] is True and receipt['applied'] == 1)
            rounds = agent(clients['admin'], '/agent/sessions/' + chat + '/office/undo')
            check(ext + ' round recorded', any(r['runId'] == run['id'] and r['status'] == 'ready' for r in rounds))
            code, denied = clients['user'].request('/agent/sessions/' + chat + '/office/undo/' + run['id'], {}, method='POST')
            check(ext + ' foreign chat undo denied', code == 403 or not denied.get('success'))
            code, undo_reply = clients['admin'].request('/agent/sessions/' + chat + '/office/undo/' + run['id'], {}, method='POST', timeout=45)
            report[ext + 'UndoResponse'] = undo_reply
            check(ext + ' undo HTTP response', code == 200 and undo_reply.get('success') is True)
            undone = undo_reply['data']
            check(ext + ' round undo succeeds', undone['undoneBatches'] == 1)
            repeated = agent(clients['admin'], '/agent/sessions/' + chat + '/office/undo/' + run['id'], {})
            check(ext + ' duplicate undo does not replay', repeated['undoneBatches'] == 0)
            restored = drive(chat, ext + '-restored', [read_step])['steps'][0]['data']
            if ext == 'xlsx':
                check(ext + ' restored original value', next(c for c in restored['cells'] if c['address'] == 'A1')['value'] == selected['value'])
            else:
                check(ext + ' restored original text', any(s.get('text') == selected['text']
                      for slide in restored['slides'] for s in slide['shapes']))
            agent(clients['admin'], '/agent/sessions/' + chat, method='DELETE')
            chats.remove(chat)
        check('both formats exercised', len(fixtures['samples']) == 2)
        report['passed'] = True
    finally:
        for chat in chats:
            agent(clients['admin'], '/agent/sessions/' + chat, method='DELETE')
        for stream in streams:
            stream.finish(timeout=15)
        if model:
            agent(clients['admin'], '/agent/models/custom/' + str(model['id']), method='DELETE')
        if plan:
            plan.restore()
        write_json(report_path, report)
    print(json.dumps({'passed': report['passed'], 'checks': len(report['checks']), 'report': str(report_path)}))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('instance', type=Path)
    parser.add_argument('fixture_report', type=Path)
    args = parser.parse_args()
    main(args.instance.resolve(), args.fixture_report.resolve())
