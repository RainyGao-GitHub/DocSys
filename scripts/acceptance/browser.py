#!/usr/bin/env python3
"""Real browser tools against a local fixture, driven by a scripted fake model."""
import argparse
import base64
import http.server
import json
from pathlib import Path
import threading
import time
import urllib.parse
import urllib.request

from isolated import BASE, Client, state, write_json
from http_acceptance import start_stream, wait_run, confirm


def main(instance):
    state(instance)
    users = json.loads((instance / 'private/credentials.json').read_text())
    models = json.loads((instance / 'private/test-models.json').read_text())
    client = Client(instance / 'private/admin.cookies')
    user = users['admin']
    code, login = client.request('/User/login.do', {'userName': user['name'],
        'pwd': base64.b64encode(user['password'].encode()).decode(), 'rememberMe': '0'}, form=True)
    if code != 200 or login.get('status') != 'ok': raise RuntimeError('Isolated login failed')
    marker = 'BROWSER_' + str(time.time_ns())
    note = 'Applied ' + marker
    submissions = []
    class Site(http.server.BaseHTTPRequestHandler):
        def log_message(self, *args): pass
        def do_GET(self):
            route = urllib.parse.urlsplit(self.path)
            if route.path == '/submit':
                value = urllib.parse.parse_qs(route.query).get('note', [''])[0]
                submissions.append(value)
                body = '<h1>' + marker + '</h1><p>' + value + '</p>'
            else:
                body = '<h1>' + marker + '</h1><form action="/submit"><label>Note<input name="note"></label><button type="submit">Apply</button></form>'
            body = ('<!doctype html><html><head><title>Isolated browser acceptance</title></head><body>' + body + '</body></html>').encode()
            self.send_response(200); self.send_header('Content-Type', 'text/html; charset=utf-8'); self.send_header('Content-Length', str(len(body))); self.end_headers(); self.wfile.write(body)
    site = http.server.ThreadingHTTPServer(('127.0.0.1', 0), Site)
    threading.Thread(target=site.serve_forever, daemon=True).start()
    report = {'modelKind': 'SCRIPTED_FAKE_OPENAI', 'passed': False}
    chat = None
    try:
        _, created = client.request('/agent/sessions', {'title': 'Browser acceptance ' + marker})
        chat = created['data']['sessionId']
        steps = [
            {'name': 'browser_open', 'arguments': {'url': 'http://127.0.0.1:' + str(site.server_port) + '/'}},
            {'name': 'browser_read', 'arguments': {}},
            {'name': 'browser_fill', 'arguments': {'label': 'Note', 'value': note}},
            {'name': 'browser_click', 'arguments': {'role': 'button', 'name': 'Apply'}},
            {'name': 'browser_read', 'arguments': {}},
            {'name': 'browser_screenshot', 'arguments': {}},
            {'name': 'browser_close', 'arguments': {}}]
        write_json(instance / 'private/model-plan.json', {'name': 'browser-http', 'steps': steps})
        stream = start_stream(client, chat, models['admin'], '打开受控测试网页，读取、填写、提交并截图', auto_learn=False)
        approved = set()
        for _ in range(300):
            _, response = client.request('/agent/sessions/' + chat + '/run')
            run = response.get('data') or {}
            if run.get('status') not in [None, 'running', 'waiting_confirmation', 'cancelling']: break
            token = run.get('confirmation', {}).get('confirmToken')
            if token and token not in approved:
                confirm(client, token); approved.add(token)
            time.sleep(.1)
        events = stream.finish()
        run = wait_run(client, chat, 'completed')
        if len(approved) != 3 or len(run['steps']) != 7 or not all(s['status'] == 'success' for s in run['steps']):
            raise RuntimeError('Browser tool sequence failed')
        if submissions != [note]: raise RuntimeError('Form was not submitted exactly once')
        if note not in run['steps'][4]['data'].get('text', ''): raise RuntimeError('Submitted text not observed')
        artifact = run['steps'][5]['data']
        url = urllib.parse.urlsplit(BASE)._replace(path=artifact['url']).geturl()
        with client.opener.open(urllib.request.Request(url), timeout=15) as response:
            png = response.read()
            if response.status != 200 or not png.startswith(b'\x89PNG\r\n\x1a\n'): raise RuntimeError('Screenshot unavailable')
        (instance / 'evidence/browser-http.png').write_bytes(png)
        write_json(instance / 'evidence/browser-http-run.json', run)
        report.update({'passed': True, 'steps': 7, 'confirmations': len(approved), 'actualSubmissions': len(submissions),
                       'pngBytes': len(png), 'markerObserved': True, 'browserClosed': True})
    except Exception as error:
        report['failure'] = type(error).__name__ + ': ' + str(error)
    finally:
        site.shutdown(); site.server_close()
        if chat:
            _, result = client.request('/agent/sessions/' + chat + '/run')
            run = result.get('data') or {}
            if run.get('status') in ['running', 'waiting_confirmation', 'cancelling']:
                client.request('/agent/sessions/' + chat + '/run/cancel', {'runId': run['id']})
        write_json(instance / 'evidence/browser-http-report.json', report)
    print(json.dumps(report))
    return 0 if report['passed'] else 1


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--instance', type=Path, required=True)
    raise SystemExit(main(parser.parse_args().instance.resolve()))

