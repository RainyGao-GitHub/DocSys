"""Build a pinned deployment copy with inline strings, font-family protocol hooks and null-safe lock checks."""
import hashlib
from pathlib import Path
import subprocess
import tempfile

BASE_SHA256 = 'da59458c15cbe4cbd629058819b225dd19fd1737768f6bd71040d4123f1bba41'

def patch(root, source, target, java_home):
    if hashlib.sha256(source.read_bytes()).hexdigest() != BASE_SHA256:
        raise ValueError('Spreadsheet engine does not match the audited release dependency')
    asm = root / 'WebRoot/WEB-INF/lib/truffle-api-21.2.0.jar'
    with tempfile.TemporaryDirectory(prefix='docsys-spreadsheet-engine-') as folder:
        subprocess.run([str(java_home/'bin/javac'), '-cp', str(asm), '-d', folder,
                        str(root/'scripts/office/PatchSpreadsheetEngine.java'),
                        str(root/'scripts/office/PatchOfficeLocks.java')], check=True)
        subprocess.run([str(java_home/'bin/java'), '-cp', folder+':'+str(asm), 'PatchSpreadsheetEngine',
                        str(source), str(Path(folder)/'engine.jar')], check=True)
        subprocess.run([str(java_home/'bin/java'), '-cp', folder+':'+str(asm), 'PatchOfficeLocks',
                        str(Path(folder)/'engine.jar'), str(Path(folder)/'patched.jar')], check=True)
        target.write_bytes((Path(folder)/'patched.jar').read_bytes())
