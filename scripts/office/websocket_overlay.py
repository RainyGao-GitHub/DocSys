"""Overlay co-edit server classes fixed after the pinned release jar.

The release mxsdoc.jar predates these DocSys-websocket fixes:
- f93925b1 serialize WebSocket sends per session;
- b229c964 null-safe Excel range-lock comparisons and release of a document lock left held by a failed callback.
PatchOfficeLocks only covers the two lock NullPointerExceptions, so the two classes are rebuilt from the
pinned commit and replace the release copies in the deployed engine.
"""
import os
from pathlib import Path
import subprocess
import tempfile

REVISION = "b229c964327d9ba826963c744768b87aaaf50261"
SOURCES = ("OfficeBase.java", "MyWebSocketHandler.java")


def source_root(root):
    """DOCSYS_WEBSOCKET_SOURCE, else DocSys-websocket beside the main checkout (worktrees share it)."""
    if "DOCSYS_WEBSOCKET_SOURCE" in os.environ:
        return Path(os.environ["DOCSYS_WEBSOCKET_SOURCE"])
    common = subprocess.run(["git", "-C", str(root), "rev-parse", "--path-format=absolute", "--git-common-dir"],
                            capture_output=True, text=True, check=True).stdout.strip()
    return Path(common).parent.parent / "DocSys-websocket"


def overlay(source, engine, classpath, java_home):
    """Compile SOURCES at REVISION from the git checkout `source` and update `engine` in place."""
    with tempfile.TemporaryDirectory(prefix="docsys-websocket-") as folder:
        sources = Path(folder) / "src/com/DocSystem/websocket"
        sources.mkdir(parents=True)
        for name in SOURCES:
            shown = subprocess.run(["git", "-C", str(source), "show", f"{REVISION}:{name}"], capture_output=True)
            if shown.returncode != 0:
                raise SystemExit(f"Co-edit server source {REVISION[:9]}:{name} is not in {source}. "
                                 "Fetch DocSys-websocket there or set DOCSYS_WEBSOCKET_SOURCE.")
            (sources / name).write_bytes(shown.stdout)
        output = Path(folder) / "classes"
        output.mkdir()
        subprocess.run([str(java_home / "bin/javac"), "-g", "-nowarn", "-encoding", "UTF-8", "-source", "8", "-target", "8",
                        "-cp", os.pathsep.join([str(engine), classpath]), "-d", str(output),
                        *[str(sources / name) for name in SOURCES]], check=True)
        subprocess.run([str(java_home / "bin/jar"), "uf", str(engine), "-C", str(output), "com"], check=True)
        return sorted(str(p.relative_to(output)) for p in output.rglob("*.class"))
