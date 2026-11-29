#!/usr/bin/env python3
"""Compile Java in a temporary directory and run real headless browser acceptance."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import tempfile

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--home', type=Path, required=False, help='Browser home (defaults to ~/.docsys/browser-home)')
parser.add_argument('--java-home', type=Path, required=False, default=None)
parser.add_argument('--servlet-api', type=Path, required=True)
parser.add_argument('--output', type=Path)
args = parser.parse_args()
root = Path(__file__).resolve().parents[2]
output = args.output.resolve() if args.output else Path(tempfile.mkdtemp(prefix='docsys-browser-'))
output.mkdir(parents=True, exist_ok=True)
classes = output / 'classes'
classes.mkdir(exist_ok=True)
import os as _os
java_bin = args.java_home
if java_bin is None:
    java_bin = Path(_os.environ.get('JAVA_HOME', '')) if _os.environ.get('JAVA_HOME') else None
home = args.home.resolve() if args.home else Path.home() / '.docsys/browser-home'
lib = root / 'WebRoot/WEB-INF/lib'
jars = [p for p in sorted(lib.glob('*.jar')) if not p.name.startswith(('servlet-api', 'slf4j-log4j', 'slf4j-api-1.7.5'))]
cp = os.pathsep.join([str(classes), str(args.servlet_api.resolve())] + [str(p) for p in jars]
                     + [str(root / 'WebRoot/WEB-INF/classes')])
sources = sorted((root / 'src/com/DocSystem/agent/browser').glob('*.java')) + sorted((root / 'src/com/DocSystem/agent/browser/worker').glob('*.java')) + [
    root / 'scripts/browser/java/com/DocSystem/agent/browser/BrowserAcceptance.java',
] + [
    root / ('src/com/DocSystem/' + name) for name in [
        'agent/tool/BrowserToolFactory.java', 'agent/controller/BrowserArtifactController.java',
        'agent/run/RunCancellation.java', 'agent/run/AgentRunService.java',
        'agent/skill/PrivateWorkflow.java', 'agent/skill/PrivateWorkflowService.java',
        'agent/session/ContinuationStore.java', 'agent/tool/ToolRegistry.java', 'agent/tool/ToolDefinition.java',
        'agent/tool/ToolResult.java', 'agent/tool/WriteConfirmGate.java', 'agent/audit/AuditLogSanitizer.java',
        'agent/session/SessionService.java', 'agent/session/SessionEntity.java', 'entity/User.java'
    ]
]
(output / 'source-hashes.json').write_text(json.dumps(
    {str(p.relative_to(root)): hashlib.sha256(p.read_bytes()).hexdigest() for p in sources}, indent=2) + '\n')
command = [str(java_bin / 'bin' / ('javac.exe' if _os.name == 'nt' else 'javac')), '-encoding', 'UTF-8', '-source', '8', '-target', '8',
           '-sourcepath', '', '-cp', cp, '-d', str(classes)] + [str(p) for p in sources]
result = subprocess.run(command, cwd=output, text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
(output / 'compile.log').write_text(result.stdout)
print(result.stdout, flush=True)
if result.returncode:
    raise SystemExit('Compilation failed; see ' + str(output / 'compile.log'))
for name, log in [('TestBrowserReadiness', 'readiness.log'), ('TestBrowserLifecycle', 'lifecycle.log'),
                  ('BrowserAcceptance', 'acceptance.log')]:
    result = subprocess.run([str(java_bin / 'bin' / ('java.exe' if _os.name == 'nt' else 'java')), '-Djava.awt.headless=true', '-cp', cp,
                             'com.DocSystem.agent.browser.' + name, str(home), str(output)],
                            cwd=output, text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    (output / log).write_text(result.stdout)
    print(result.stdout, flush=True)
    if result.returncode:
        raise SystemExit(name + ' failed; see ' + str(output / log))
print('Evidence: ' + str(output), flush=True)
