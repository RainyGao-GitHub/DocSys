#!/usr/bin/env python3
"""Exercise completion review responses through the real Agent SSE endpoint."""
import argparse
import base64
import json
import time
from pathlib import Path
from isolated import Client, state, write_json
from http_acceptance import start_stream, wait_run


def main(instance):
    state(instance)
    users = json.loads((instance / 'private/credentials.json').read_text())
    models = json.loads((instance / 'private/test-models.json').read_text())
    client = Client(instance / 'private/admin.cookies')
    user = users['admin']
    code, login = client.request('/User/login.do', {'userName': user['name'],
        'pwd': base64.b64encode(user['password'].encode()).decode(), 'rememberMe': '0'}, form=True)
    if code != 200 or login.get('status') != 'ok': raise RuntimeError('Isolated login failed')
    report = {'modelKind': 'SCRIPTED_FAKE_OPENAI', 'cases': [], 'passed': False}
    for name, review, expected, review_status in [
        ('missing-action', {'complete': False, 'missing': ['缺少两个文件的写入回执']}, 'partial', 'INCOMPLETE'),
        ('invalid-review', {'complete': 'yes'}, 'partial', 'UNVERIFIED'),
        ('pure-answer', {'complete': True, 'missing': []}, 'completed', 'MODEL_REVIEWED')]:
        write_json(instance / 'private/model-plan.json', {'name': 'completion-' + name, 'steps': [], 'completionReview': review})
        _, created = client.request('/agent/sessions', {'title': 'Completion review ' + name})
        chat = created['data']['sessionId']
        stream = start_stream(client, chat, models['admin'], '请创建两个文件' if name != 'pure-answer' else '请简单解释文档是什么', auto_learn=False)
        events = stream.finish()
        result = wait_run(client, chat, expected)
        done = [e for e in events if e.get('type') == 'done'][-1]
        passed = result['meta']['completionReview']['status'] == review_status and done['meta']['status'] == expected
        passed = passed and result['steps'] == [] and result['answer'] == done['fullContent']
        report['cases'].append({'name': name, 'status': result['status'], 'reviewStatus': review_status,
                                'toolSteps': len(result['steps']), 'passed': passed})
    (instance / 'private/release-model').unlink(missing_ok=True)
    scenario = 'completion-cancel-' + str(time.time_ns())
    write_json(instance / 'private/model-plan.json', {'name': scenario, 'steps': [], 'blockReview': True})
    _, created = client.request('/agent/sessions', {'title': 'Cancel completion review'})
    chat = created['data']['sessionId']
    stream = start_stream(client, chat, models['admin'], '请简单解释文档是什么', auto_learn=False)
    entered = False
    for _ in range(200):
        calls = [json.loads(line) for line in (instance / 'evidence/model-calls.jsonl').read_text().splitlines()]
        if any(call.get('scenario') == scenario and call.get('completionReview') for call in calls):
            entered = True; break
        time.sleep(.05)
    if not entered: raise RuntimeError('Completion review was not entered')
    _, active = client.request('/agent/sessions/' + chat + '/run')
    client.request('/agent/sessions/' + chat + '/run/cancel', {'runId': active['data']['id']})
    try:
        result = wait_run(client, chat, 'cancelled')
        events = stream.finish()
        report['cases'].append({'name': 'cancel-during-review', 'status': result['status'], 'toolSteps': len(result['steps']),
                                'passed': any(event.get('type') == 'cancelled' for event in events) and result['steps'] == []})
    finally:
        (instance / 'private/release-model').write_text('released')
    report['passed'] = all(c['passed'] for c in report['cases'])
    write_json(instance / 'evidence/completion-review-http.json', report)
    print(json.dumps(report))
    return 0 if report['passed'] else 1


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--instance', type=Path, required=True)
    raise SystemExit(main(parser.parse_args().instance.resolve()))

