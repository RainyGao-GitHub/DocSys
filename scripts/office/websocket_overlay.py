"""Co-edit server classes newer than the pinned release jar.

The release mxsdoc.jar predates these DocSys-websocket sources at devInt 390b0e4a:
- OfficeBase / MyWebSocketHandler: per-session send serialization, null-safe Excel range locks,
  lock release after failed callbacks, reconnect-session restore and MHT format detection,
  and (655e9acf) auth honours an explicit view flag so read-only editors are not rejected as editors;
- RestoreAwareOfficeSocket / RestoreAwareOfficeConfig: moved here from DocSys; DocSys sources import them.
`build` compiles them together with DocSys sources; `deploy` also writes them into the deployed engine.
"""
import os
from pathlib import Path
import subprocess
import tempfile

REVISION = "655e9acf5274e249fcf6795a9bf50b4e79226ae1"
SOURCES = ("OfficeBase.java", "MyWebSocketHandler.java",
           "RestoreAwareOfficeSocket.java", "RestoreAwareOfficeConfig.java")


def source_root(root):
    """DOCSYS_WEBSOCKET_SOURCE, else DocSys-websocket beside the main checkout (worktrees share it)."""
    if "DOCSYS_WEBSOCKET_SOURCE" in os.environ:
        return Path(os.environ["DOCSYS_WEBSOCKET_SOURCE"])
    common = subprocess.run(["git", "-C", str(root), "rev-parse", "--path-format=absolute", "--git-common-dir"],
                            capture_output=True, text=True, check=True).stdout.strip()
    return Path(common).parent.parent / "DocSys-websocket"


def stage(source, folder):
    """Write SOURCES at REVISION from the git checkout `source` under `folder`; return their paths."""
    sources = Path(folder) / "src/com/DocSystem/websocket"
    sources.mkdir(parents=True)
    for name in SOURCES:
        shown = subprocess.run(["git", "-C", str(source), "show", f"{REVISION}:{name}"], capture_output=True)
        if shown.returncode != 0:
            raise SystemExit(f"Co-edit server source {REVISION[:9]}:{name} is not in {source}. "
                             "Fetch DocSys-websocket there or set DOCSYS_WEBSOCKET_SOURCE.")
        (sources / name).write_bytes(shown.stdout)
    return [sources / name for name in SOURCES]


def overlay(source, engine, classpath, java_home):
    """Compile SOURCES at REVISION and update `engine` in place."""
    with tempfile.TemporaryDirectory(prefix="docsys-websocket-") as folder:
        staged = stage(source, folder)
        output = Path(folder) / "classes"
        output.mkdir()
        subprocess.run([str(java_home / "bin/javac"), "-g", "-nowarn", "-encoding", "UTF-8", "-source", "8", "-target", "8",
                        "-cp", os.pathsep.join([str(engine), classpath]), "-d", str(output),
                        *map(str, staged)], check=True)
        subprocess.run([str(java_home / "bin/jar"), "uf", str(engine), "-C", str(output), "com"], check=True)
        return sorted(str(p.relative_to(output)) for p in output.rglob("*.class"))
