"""Reproduce the diagnosed control-state failures without a model or live server."""
from pathlib import Path
import subprocess
import tempfile

evidence = Path(__file__).resolve().parent
root = evidence.parents[2]
output = Path(tempfile.mkdtemp(prefix="docsys-ppt-diagnosis-"))
classes = output / "classes"
classes.mkdir()
java = Path(subprocess.check_output(["/usr/libexec/java_home", "-v", "1.8"], text=True).strip()) / "bin"
tomcat = Path.home() / ".local/share/docsys-dev/apache-tomcat-9.0.123"
classpath = ":".join(map(str, [classes, root / "WebRoot/WEB-INF/classes",
                               root / "WebRoot/WEB-INF/lib/*", tomcat / "lib/*"]))
sources = [
    "orchestrator/ToolUseLoop.java", "orchestrator/TranscriptCompactor.java",
    "run/AgentRunService.java", "run/TaskCompletionReview.java",
    "run/TestAgentRunService.java", "tool/OfficeToolFactory.java",
]
command = [str(java / "javac"), "-proc:none", "-encoding", "UTF-8", "-source", "8",
           "-target", "8", "-sourcepath", "", "-cp", classpath, "-d", str(classes)]
command += [str(root / "src/com/DocSystem/agent" / source) for source in sources]
command += [str(evidence / name) for name in ["ControlStateProbe.java", "TruncatedToolProbe.java"]]
compiled = subprocess.run(command, cwd=output, text=True, stdout=subprocess.PIPE,
                          stderr=subprocess.STDOUT, timeout=180)
(output / "compile.log").write_text(compiled.stdout)
print("Evidence directory:", output, flush=True)
compiled.check_returncode()
config = output / "log4j.properties"
config.write_text("log4j.rootLogger=OFF\n")
for name in ["ControlStateProbe", "TruncatedToolProbe"]:
    result = subprocess.run([str(java / "java"), "-Dlog4j.configuration=" + config.as_uri(),
                             "-cp", classpath, "com.DocSystem.agent.orchestrator." + name],
                            cwd=output, text=True, stdout=subprocess.PIPE,
                            stderr=subprocess.STDOUT, timeout=60)
    (output / (name + ".txt")).write_text(result.stdout)
    print(result.stdout, end="", flush=True)
    result.check_returncode()
