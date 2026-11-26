#!/usr/bin/env python3
"""Install an isolated, pinned browser runtime; never called by application requests."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import shlex
import shutil
import subprocess

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--runtime', type=Path, default=Path.home() / '.local/share/docsys-dev/browser-runtime')
parser.add_argument('--node', type=Path, default=Path(shutil.which('node') or 'node'))
args = parser.parse_args()
source = Path(__file__).resolve().parent
runtime = args.runtime.expanduser().resolve()
node = args.node.resolve()
version = subprocess.check_output([str(node), '--version'], text=True).strip()
if version != 'v22.22.3':
    raise SystemExit('Expected Node v22.22.3, found ' + version)
npm = Path(shutil.which('npm') or '').resolve()
if not npm.is_file():
    raise SystemExit('npm is required only while installing the runtime')
runtime.mkdir(parents=True, exist_ok=True)
(runtime / 'bin').mkdir(exist_ok=True)
installed_node = runtime / 'bin/node'
if installed_node != node:
    shutil.copy2(node, installed_node)
license_file = node.parent.parent / 'LICENSE'
if license_file.is_file():
    shutil.copy2(license_file, runtime / 'NODE-LICENSE')
for name in ['package.json', 'package-lock.json', 'worker.mjs', 'office-worker.mjs']:
    shutil.copy2(source / name, runtime / name)
env = {key: value for key, value in os.environ.items()
       if not key.lower().startswith('npm_config_') and key not in ['NODE_OPTIONS', 'NODE_PATH']}
env['PATH'] = str(runtime / 'bin') + os.pathsep + env.get('PATH', '')
env['PLAYWRIGHT_BROWSERS_PATH'] = str(runtime / 'browsers')
for name in ['npm-user.conf', 'npm-global.conf']:
    (runtime / name).write_text('')
subprocess.run([
    str(installed_node), str(npm), 'ci', '--omit=dev', '--ignore-scripts', '--no-audit', '--no-fund',
    '--registry=https://registry.npmjs.org', '--userconfig=' + str(runtime / 'npm-user.conf'),
    '--globalconfig=' + str(runtime / 'npm-global.conf')
], cwd=runtime, env=env, check=True)
subprocess.run([
    str(installed_node), str(runtime / 'node_modules/playwright-core/cli.js'),
    'install', 'chromium', '--only-shell'
], cwd=runtime, env=env, check=True)
manifest = {
    'node': version, 'playwrightCore': '1.65.0',
    'platform': os.uname().sysname, 'architecture': os.uname().machine,
    'browsers': json.loads((runtime / 'node_modules/playwright-core/browsers.json').read_text())['browsers'],
    'sha256': {name: hashlib.sha256((runtime / name).read_bytes()).hexdigest()
               for name in ['bin/node', 'package-lock.json', 'worker.mjs', 'office-worker.mjs']}
}
(runtime / 'manifest.json').write_text(json.dumps(manifest, indent=2) + '\n')
print('浏览器运行环境已安装：' + str(runtime))
print('下一步：在 Tomcat 的 $CATALINA_BASE/bin/setenv.sh 末尾增加以下配置（已有该项时更新原值）：')
jvm_option = shlex.quote('-Ddocsys.browser.runtime=' + str(runtime))
print('export CATALINA_OPTS="${CATALINA_OPTS:-}"' + shlex.quote(' ' + jvm_option))
print('缺少此配置时浏览器工具保持不可用。配置在下次启动 Tomcat 时生效。')
print('安装器不会修改 Tomcat 配置，不会部署或重启 DocSys。')
