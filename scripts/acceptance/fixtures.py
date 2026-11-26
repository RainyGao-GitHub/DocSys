#!/usr/bin/env python3
"""Prepare only generated test models, a private repository and memory for UI probes."""
import argparse
import base64
import json
from pathlib import Path
from isolated import Client, state, write_json


def main(instance):
    info = state(instance)
    if not info.get('initialized'):
        raise RuntimeError('Run initialize first')
    users = json.loads((instance / 'private/credentials.json').read_text())
    selectors = {}
    for role in ['admin', 'user']:
        client = Client(instance / ('private/' + role + '.cookies'))
        user = users[role]
        code, result = client.request('/User/login.do', {'userName': user['name'],
            'pwd': base64.b64encode(user['password'].encode()).decode(), 'rememberMe': '0'}, form=True)
        if code != 200 or result.get('status') != 'ok': raise RuntimeError('Isolated login failed')
        code, result = client.request('/agent/models/list')
        if code != 200 or not result.get('success'): raise RuntimeError('Cannot list own models')
        name = 'Acceptance scripted model'
        matches = [m for m in result['data']['userModels'] if m.get('name') == name]
        if len(matches) > 1: raise RuntimeError('Ambiguous fixture models')
        if matches:
            selectors[role] = matches[0]['selector']
        else:
            code, result = client.request('/agent/models/custom', {'name': name, 'modelName': 'acceptance-fake',
                'endpoint': 'http://127.0.0.1:' + str(info['fake_port']) + '/v1'})
            if code != 200 or not result.get('success'): raise RuntimeError('Test model creation was not confirmed')
            selectors[role] = result['data']['selector']
        if role == 'admin':
            admin = client
    write_json(instance / 'private/test-models.json', selectors)
    code, result = admin.request('/Repos/getReposList.do')
    if code != 200 or result.get('status') != 'ok': raise RuntimeError('Cannot list repositories')
    repos = result.get('data') or []
    fixture = [r for r in repos if r.get('id') == 1 and r.get('name') == 'Acceptance Repository']
    if not fixture:
        if repos: raise RuntimeError('UI fixtures require a fresh isolated instance with repository ID 1')
        store = instance / 'runtime/data/ui-fixture'
        store.mkdir(parents=True, exist_ok=True)
        code, result = admin.request('/Repos/addRepos.do', {'name': 'Acceptance Repository', 'type': 1,
            'path': str(store) + '/', 'verCtrl': 0, 'verCtrl1': 0, 'isRemote': 0, 'isRemote1': 0, 'encryptType': 0}, form=True)
        if code != 200 or result.get('status') != 'ok': raise RuntimeError('Repository creation was not confirmed')
        code, result = admin.request('/Repos/getReposList.do')
        if not any(r.get('id') == 1 and r.get('name') == 'Acceptance Repository' for r in result.get('data', [])):
            raise RuntimeError('Repository ID reconciliation failed')
    code, result = admin.request('/agent/api/memory/report-style')
    if code == 404:
        code, result = admin.request('/agent/api/memory/report-style', {'value': 'Use short test summaries'}, method='PUT')
    if code != 200: raise RuntimeError('Test memory fixture unavailable')
    print(json.dumps({'modelKind': 'SCRIPTED_FAKE_OPENAI', 'repositoryId': 1, 'testAccounts': 2, 'fixtures': 'ready'}))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--instance', type=Path, required=True)
    main(parser.parse_args().instance.resolve())

