#!/usr/bin/env python3
"""Disposable DocSys/Tomcat HTTP acceptance with a scripted, explicitly fake model.

No access to the development instance on port 8100. Credentials stay in a 0700
temporary instance and are removed with its runtime by cleanup.
"""

import argparse
import base64
import hashlib
import http.cookiejar
import http.server
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import signal
import socket
import sqlite3
import subprocess
import sys
import tempfile
import threading
import time
import urllib.error
import urllib.parse
import urllib.request


ROOT = Path(__file__).resolve().parents[2]
PORT = 8102
BASE = "http://127.0.0.1:8102/DocSystem"


def write_json(path, value):
    temporary = path.with_suffix(path.suffix + ".new")
    temporary.write_text(json.dumps(value, ensure_ascii=False, indent=2), encoding="utf-8")
    temporary.chmod(0o600)
    temporary.replace(path)


def state(instance):
    instance = instance.resolve()
    if not instance.name.startswith("docsys-acceptance-8102-") or not (instance / "instance.json").is_file():
        raise ValueError("Not an acceptance-owned temporary instance")
    info = json.loads((instance / "instance.json").read_text())
    if info["base_url"] != BASE or info["instance"] != str(instance):
        raise ValueError("Unexpected instance identity")
    return info


def free_port(port):
    with socket.socket() as sock:
        sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        sock.bind(("127.0.0.1", port))
        return sock.getsockname()[1]


def prepare(instance, compile_base=False):
    free_port(PORT)
    instance.mkdir(parents=True, exist_ok=True)
    if list(instance.iterdir()):
        raise ValueError("Prepare requires an empty directory")
    instance.chmod(0o700)
    java = subprocess.check_output(["/usr/libexec/java_home", "-v", "1.8"], text=True).strip()
    source_tomcat = Path.home() / ".local/share/docsys-dev/apache-tomcat-9.0.123"
    tomcat = instance / "runtime/tomcat"
    app = tomcat / "webapps/DocSystem"
    for relative in ["bin", "conf", "logs", "temp", "work", "webapps/docSys.ini"]:
        (tomcat / relative).mkdir(parents=True)
    for relative in ["evidence", "private", "runtime/home", "runtime/tmp", "runtime/data"]:
        (instance / relative).mkdir(parents=True)
    # APFS clones are independent files, unlike hard links; no writes reach source assets.
    subprocess.run(["/bin/cp", "-cR", str(source_tomcat / "lib"), str(tomcat / "lib")], check=True)
    for name in ["bootstrap.jar", "tomcat-juli.jar"]:
        shutil.copy2(source_tomcat / "bin" / name, tomcat / "bin" / name)
    for name in ["catalina.properties", "web.xml", "jaspic-providers.xml", "jaspic-providers.xsd"]:
        shutil.copy2(source_tomcat / "conf" / name, tomcat / "conf" / name)
    subprocess.run(["/bin/cp", "-cR", str(ROOT / "WebRoot"), str(app)], check=True)
    (tomcat / "conf/server.xml").write_text('''<Server port="-1">
<Service name="Catalina"><Connector address="127.0.0.1" port="8102" protocol="HTTP/1.1"
 connectionTimeout="20000" URIEncoding="ISO-8859-1" maxParameterCount="10000"/>
<Engine name="Catalina" defaultHost="localhost"><Host name="localhost" appBase="webapps"
 unpackWARs="false" autoDeploy="false" deployIgnore="docSys\\.ini"/></Engine></Service></Server>
''')
    (tomcat / "conf/context.xml").write_text('<Context><Manager pathname=""/></Context>\n')
    (tomcat / "conf/logging.properties").write_text(
        'handlers=java.util.logging.ConsoleHandler\n.level=INFO\njava.util.logging.ConsoleHandler.level=INFO\n')
    classes = app / "WEB-INF/classes"
    if compile_base:
        source = ROOT / "src/com/DocSystem/controller/BaseController.java"
        empty_sourcepath = instance / "private/empty-sourcepath"
        empty_sourcepath.mkdir()
        classpath = os.pathsep.join([str(classes), str(tomcat / "lib/servlet-api.jar"), str(app / "WEB-INF/lib/*"), str(tomcat / "lib/*")])
        with (instance / "evidence/base-controller-compile.log").open("w") as log:
            subprocess.run([str(Path(java) / "bin/javac"), "-g", "-encoding", "UTF-8", "-source", "8", "-target", "8",
                            "-sourcepath", str(empty_sourcepath), "-cp", classpath, "-d", str(classes), str(source)],
                           cwd=instance, stdout=log, stderr=subprocess.STDOUT, check=True)
        write_json(instance / "evidence/base-controller-override.json", {
            "source": str(source), "source_sha256": hashlib.sha256(source.read_bytes()).hexdigest(),
            "target": str(classes / "com/DocSystem/controller/BaseController.class"), "scope": "isolated runtime only"})
    database = instance / "runtime/acceptance.sqlite"
    jdbc = "db.type=sqlite\ndb.driver=org.sqlite.JDBC\ndb.url=jdbc:sqlite:" + str(database) + "\ndb.username=\ndb.password=\n"
    data = instance / "runtime/data"
    config = {
        "MxsDocDataRoot": str(data), "defaultReposStorePath": str(data / "DocSysReposes") + "/",
        "DBStorePath": str(data / "DocSysDB") + "/", "SalesDataStorePath": str(data / "DocSysSales") + "/",
        "SystemLogStorePath": str(data / "DocSysLog/SystemLog") + "/",
        "AgentSkillStorePath": str(data / "DocSysReposes/skills") + "/",
        "OfficeAutoGenerateFonts": "false", "OfficeUseSystemFonts": "false",
        "language": "en", "redisEn": "false", "serverHost": BASE,
        "mail.smtp.host": "", "fromuser": "", "frompwd": "", "sms_userId": "", "sms_pwd": "",
    }
    for path in [data / "DocSysReposes/skills", data / "DocSysDB", data / "DocSysSales", data / "DocSysLog/SystemLog"]:
        path.mkdir(parents=True, exist_ok=True)
    for folder in [classes, tomcat / "webapps/docSys.ini"]:
        (folder / "jdbc.properties").write_text(jdbc)
        (folder / "docSysConfig.properties").write_text("".join(k + "=" + v + "\n" for k, v in config.items()))
    (classes / "log4j.properties").write_text(
        'log4j.rootLogger=INFO,stdout\nlog4j.appender.stdout=org.apache.log4j.ConsoleAppender\n'
        'log4j.appender.stdout.layout=org.apache.log4j.PatternLayout\nlog4j.appender.stdout.layout.ConversionPattern=%p %c %m%n\n')
    users = {role: {"name": "accept_" + role + "_" + secrets.token_hex(4), "password": secrets.token_urlsafe(24)}
             for role in ["admin", "user"]}
    for user in users.values():
        user["pwd"] = hashlib.md5(user["password"].encode()).hexdigest()
    write_json(instance / "private/credentials.json", users)
    info = {"instance": str(instance), "base_url": BASE, "port": PORT, "model_kind": "SCRIPTED_FAKE_OPENAI",
            "fake_port": free_port(0), "java_home": java, "source_tomcat": str(source_tomcat), "source_webroot": str(ROOT / "WebRoot"),
            "phase": "prepared", "base_controller_recompiled": compile_base, "created_at": time.strftime("%Y-%m-%dT%H:%M:%S%z")}
    write_json(instance / "instance.json", info)
    manifest = {str(p.relative_to(ROOT / "WebRoot")): hashlib.sha256(p.read_bytes()).hexdigest()
                for p in (ROOT / "WebRoot/WEB-INF/classes").rglob("*") if p.is_file()}
    write_json(instance / "evidence/build-manifest.json", manifest)
    print(json.dumps({k: info[k] for k in ["instance", "base_url", "fake_port", "phase", "model_kind"]}), flush=True)


def start(instance):
    info = state(instance)
    free_port(PORT)
    free_port(info["fake_port"])
    tomcat = instance / "runtime/tomcat"
    env = {"PATH": info["java_home"] + "/bin:/usr/bin:/bin:/usr/sbin:/sbin", "HOME": str(instance / "runtime/home"),
           "TMPDIR": str(instance / "runtime/tmp"), "LANG": "en_US.UTF-8"}
    with (instance / "private/model.log").open("ab") as log:
        model = subprocess.Popen([sys.executable, str(Path(__file__).resolve()), "_fake", "--instance", str(instance)],
                                 cwd=instance, env=env, stdout=log, stderr=subprocess.STDOUT, start_new_session=True)
    command = [str(Path(info["java_home"]) / "bin/java"), "-Xms128m", "-Xmx1536m", "-Dfile.encoding=UTF-8",
               "-Djava.awt.headless=true", "-Duser.home=" + str(instance / "runtime/home"),
               "-Djava.io.tmpdir=" + str(instance / "runtime/tmp"), "-Dcatalina.home=" + str(tomcat),
               "-Dcatalina.base=" + str(tomcat), "-Ddocsys.url=" + BASE,
               "-Ddocsys.browser.runtime=" + str(Path.home() / ".local/share/docsys-dev/browser-runtime"),
               "-Ddocsys.browser.artifacts=" + str(instance / "runtime/browser-artifacts"),
               "-Dllm.endpoint=http://127.0.0.1:" + str(info["fake_port"]) + "/v1",
               "-Dllm.api-key=", "-Dagent.sse-timeout=120", "-Drate-limit.requests-per-minute=300",
               "-Djava.util.logging.config.file=" + str(tomcat / "conf/logging.properties"),
               "-cp", os.pathsep.join([str(tomcat / "bin/bootstrap.jar"), str(tomcat / "bin/tomcat-juli.jar")]),
               "org.apache.catalina.startup.Bootstrap", "start"]
    with (instance / "private/tomcat-console.log").open("ab") as log:
        process = subprocess.Popen(command, cwd=tomcat, env=env, stdout=log, stderr=subprocess.STDOUT, start_new_session=True)
    info.update({"tomcat_pid": process.pid, "fake_pid": model.pid, "phase": "starting"})
    write_json(instance / "instance.json", info)
    print(json.dumps({k: info[k] for k in ["instance", "base_url", "tomcat_pid", "fake_pid", "fake_port", "phase"]}), flush=True)
    deadline = time.monotonic() + 180
    while time.monotonic() < deadline:
        try:
            with urllib.request.build_opener(urllib.request.ProxyHandler({})).open(BASE + "/agent/health", timeout=2) as response:
                body = json.loads(response.read())
                info["phase"] = "health_reachable"
                write_json(instance / "instance.json", info)
                write_json(instance / "evidence/startup-health.json", body)
                print(json.dumps({"health_http": response.status, "model_kind": "SCRIPTED_FAKE_OPENAI", "report": str(instance / "evidence/startup-health.json")}), flush=True)
                return
        except urllib.error.HTTPError as error:
            if error.code == 503:
                body = json.loads(error.read())
                if isinstance(body.get("data"), dict) and "components" in body["data"]:
                    info["phase"] = "health_reachable"
                    write_json(instance / "instance.json", info)
                    write_json(instance / "evidence/startup-health.json", body)
                    print(json.dumps({"health_http": 503, "ready": False, "reason": "empty isolated database not initialized",
                                      "report": str(instance / "evidence/startup-health.json")}), flush=True)
                    return
        except (OSError, ValueError):
            if process.poll() is not None: raise RuntimeError("Isolated Tomcat exited; inspect private local log")
            time.sleep(1)
    raise RuntimeError("Isolated health did not become reachable within 180 seconds")


def fake_model(instance):
    info = state(instance)
    class Handler(http.server.BaseHTTPRequestHandler):
        def log_message(self, *args):
            pass

        def do_GET(self):
            self.send_response(200); self.send_header("Content-Type", "application/json"); self.end_headers()
            self.wfile.write(b'{"object":"list","data":[{"id":"acceptance-fake","object":"model"}]}')

        def do_POST(self):
            request = json.loads(self.rfile.read(int(self.headers.get("Content-Length", "0"))))
            plan_path = instance / "private/model-plan.json"
            plan = json.loads(plan_path.read_text()) if plan_path.exists() else {"steps": []}
            messages = request.get("messages", [])
            completion_review = any(m.get("role") == "system" and str(m.get("content", "")).startswith(
                "You are the read-only DocSys task completion reviewer.") for m in messages)
            tool_count = sum(m.get("role") == "tool" or str(m.get("content", "")).startswith("[TOOL_RESULT") for m in messages)
            step = plan.get("steps", [])[tool_count] if tool_count < len(plan.get("steps", [])) else None
            if plan.get("guidanceResponse") and not request.get("stream") and not request.get("tools"):
                step = None
            if completion_review:
                step = None
            images = []
            for message_item in messages:
                encoded = list(message_item.get("images", []))
                content = message_item.get("content")
                if isinstance(content, list):
                    encoded.extend(part["image_url"]["url"].split(",", 1)[1] for part in content
                                   if isinstance(part, dict) and part.get("type") == "image_url")
                for value in encoded:
                    raw = base64.b64decode(value, validate=True)
                    images.append({"role": message_item.get("role"), "bytes": len(raw), "sha256": hashlib.sha256(raw).hexdigest()})
            with (instance / "evidence/model-calls.jsonl").open("a") as log:
                log.write(json.dumps({"time": time.time(), "scenario": plan.get("name"), "step": tool_count,
                                      "completionReview": completion_review, "images": images,
                                      "noVisionNotice": any("当前接入未启用图片输入" in str(m.get("content", "")) for m in messages),
                                      "stream": request.get("stream", False), "tool": step.get("name") if step else None}) + "\n")
            if ((plan.get("block") and tool_count >= plan.get("blockAfter", 0)) or (plan.get("blockReview") and completion_review)) and not (instance / "private/release-model").exists():
                deadline = time.monotonic() + 90
                while time.monotonic() < deadline and not (instance / "private/release-model").exists():
                    time.sleep(0.1)
            text = "FAKE_MODEL_ACCEPTANCE_DONE"
            if completion_review:
                text = json.dumps(plan.get("completionReview", {"complete": True, "missing": []}), ensure_ascii=False)
            message = {"role": "assistant", "content": text}
            if step:
                message = {"role": "assistant", "content": "", "tool_calls": [{"id": "fake_call_" + str(tool_count),
                           "type": "function", "function": {"name": step["name"], "arguments": json.dumps(step.get("arguments", {}), ensure_ascii=False)}}]}
            try:
                self.send_response(200)
                ollama = self.path == "/api/chat"
                self.send_header("Content-Type", "application/x-ndjson" if ollama and request.get("stream") else "text/event-stream" if request.get("stream") else "application/json")
                self.end_headers()
                if ollama:
                    self.wfile.write((json.dumps({"model": request.get("model"), "message": message, "done": True}) + "\n").encode())
                elif request.get("stream"):
                    delta = dict(message); delta.pop("role", None)
                    if step: delta["tool_calls"][0]["index"] = 0
                    chunk = {"id": "fake", "object": "chat.completion.chunk", "choices": [{"index": 0, "delta": delta, "finish_reason": None}]}
                    self.wfile.write(("data: " + json.dumps(chunk) + "\n\n").encode())
                    self.wfile.write(("data: " + json.dumps({"choices": [{"index": 0, "delta": {}, "finish_reason": "tool_calls" if step else "stop"}]}) + "\n\ndata: [DONE]\n\n").encode())
                else:
                    self.wfile.write(json.dumps({"id": "fake", "object": "chat.completion", "choices": [{"index": 0, "message": message, "finish_reason": "tool_calls" if step else "stop"}]}).encode())
                self.wfile.flush()
            except (BrokenPipeError, ConnectionResetError):
                pass
    http.server.ThreadingHTTPServer(("127.0.0.1", info["fake_port"]), Handler).serve_forever()


class Client:
    def __init__(self, cookie_file=None):
        self.cookie_file = cookie_file
        self.cookies = http.cookiejar.LWPCookieJar(str(cookie_file)) if cookie_file else http.cookiejar.CookieJar()
        if cookie_file and cookie_file.exists(): self.cookies.load(ignore_discard=True, ignore_expires=True)
        self.opener = urllib.request.build_opener(urllib.request.ProxyHandler({}), urllib.request.HTTPCookieProcessor(self.cookies))

    def request(self, path, data=None, method=None, form=False, timeout=30):
        if not path.startswith("/"): raise ValueError("Relative application path required")
        headers = {"X-Requested-With": "XMLHttpRequest"}
        if data is not None:
            data = urllib.parse.urlencode(data).encode() if form else json.dumps(data).encode()
            headers["Content-Type"] = "application/x-www-form-urlencoded" if form else "application/json"
        request = urllib.request.Request(BASE + path, data=data, headers=headers, method=method)
        try:
            with self.opener.open(request, timeout=timeout) as response:
                body = json.loads(response.read())
                if self.cookie_file: self.cookies.save(ignore_discard=True, ignore_expires=True)
                return response.status, body
        except urllib.error.HTTPError as error:
            raw = error.read()
            try: body = json.loads(raw)
            except ValueError: body = {"error": "non-JSON HTTP error", "length": len(raw)}
            return error.code, body


def sanitized(instance, text):
    if (instance / "private/credentials.json").exists():
        users = json.loads((instance / "private/credentials.json").read_text())
        for user in users.values():
            for value in user.values():
                if isinstance(value, str) and value: text = text.replace(value, "[TEST_CREDENTIAL]")
    text = re.sub(r'(?i)(JSESSIONID[=: ]+|session id[:= ]+|authcode[:= ]+|confirmToken[:= ]+)[^\s,;"}]+', r'\1[REDACTED]', text)
    return text


def initialize(instance):
    info = state(instance)
    users = json.loads((instance / "private/credentials.json").read_text())
    if info.get("initialized"):
        print("Isolated users already initialized")
        return
    client = Client(instance / "private/admin.cookies")
    code, initial = client.request("/Manage/getDocSysInitConfig.do")
    if code != 200 or initial.get("status") != "ok": raise RuntimeError("Cannot obtain isolated initialization state")
    auth = initial.get("data", {}).get("docSysInitAuthCode")
    if auth:
        code, result = client.request("/Manage/docSysInit.do", {"authCode": auth}, form=True, timeout=90)
        write_json(instance / "evidence/initialization.json", {"http": code, "status": result.get("status"), "data": result.get("data"), "message": sanitized(instance, str(result.get("msgInfo", "")))})
        if code != 200 or result.get("status") != "ok" or result.get("data") != "ok":
            raise RuntimeError("Normal isolated docSysInit did not finish; inspect initialization.json")
    with sqlite3.connect((instance / "runtime/acceptance.sqlite").as_uri() + "?mode=ro", uri=True) as database:
        database.execute("PRAGMA query_only=ON")
        tables = [row[0] for row in database.execute("SELECT name FROM sqlite_master WHERE type='table' ORDER BY name")]
    missing = sorted(set(["user", "repos", "doc", "system_setting"]) - set(tables))
    write_json(instance / "evidence/initialized-schema.json", {"tables": tables, "missing_required": missing,
                                                              "schema_assistance": False})
    if missing: raise RuntimeError("docSysInit reported completion but base tables are missing: " + ", ".join(missing))
    admin = users["admin"]
    code, result = client.request("/Manage/addFirstAdminUser.do",
                                  {"name": admin["name"], "pwd": admin["pwd"], "pwd2": admin["pwd"],
                                   "dataRoot": str(instance / "runtime/data")}, form=True)
    if code != 200 or result.get("status") != "ok":
        write_json(instance / "evidence/first-admin-failure.json", {"http": code, "status": result.get("status"), "message": sanitized(instance, str(result.get("msgInfo", "")))})
        raise RuntimeError("First administrator creation failed; do not auto-retry")
    code, result = client.request("/User/login.do", {"userName": admin["name"], "pwd": base64.b64encode(admin["password"].encode()).decode(), "rememberMe": "0"}, form=True)
    if code != 200 or result.get("status") != "ok": raise RuntimeError("Isolated admin login failed")
    ordinary = users["user"]
    code, result = client.request("/Manage/addUser.do", {"name": ordinary["name"], "pwd": ordinary["pwd"], "type": 0}, form=True)
    if code != 200 or result.get("status") != "ok": raise RuntimeError("Normal isolated user creation failed")
    user_client = Client(instance / "private/user.cookies")
    code, result = user_client.request("/User/login.do", {"userName": ordinary["name"], "pwd": base64.b64encode(ordinary["password"].encode()).decode(), "rememberMe": "0"}, form=True)
    if code != 200 or result.get("status") != "ok": raise RuntimeError("Isolated user login failed")
    info["initialized"] = True
    info["phase"] = "users_initialized"
    write_json(instance / "instance.json", info)
    write_json(instance / "evidence/users.json", {"created_via": ["Manage/addFirstAdminUser", "Manage/addUser"],
                                                "admin_login": "PASS", "ordinary_user_login": "PASS", "credentials": "private ephemeral only"})
    code, health = client.request("/agent/health")
    write_json(instance / "evidence/initialized-health.json", health)
    print(json.dumps({"phase": info["phase"], "health_http": code, "components": health.get("data", {}).get("components")}))


def stop(instance, cleanup=False):
    info = state(instance)
    for key in ["tomcat_pid", "fake_pid"]:
        pid = info.get(key)
        if not pid: continue
        check = subprocess.run(["ps", "-p", str(pid), "-o", "command="], capture_output=True, text=True)
        if str(instance) not in check.stdout: continue
        try: os.killpg(pid, signal.SIGTERM)
        except ProcessLookupError: continue
        for _ in range(30):
            try:
                if os.waitpid(pid, os.WNOHANG)[0] == pid: break
            except ChildProcessError:
                pass
            try: os.kill(pid, 0)
            except ProcessLookupError: break
            time.sleep(0.2)
        else:
            try: os.killpg(pid, signal.SIGKILL)
            except ProcessLookupError: pass
    for source in [instance / "private/tomcat-console.log", *list((instance / "runtime/tomcat/logs").glob("*.log"))]:
        if source.is_file():
            lines = source.read_text(errors="replace").splitlines()
            kept = [line for line in lines if not re.search(r'(?i)pwd|password|cookie|authcode|session id|SESSION ID|confirmToken', line)]
            (instance / "evidence" / (source.name + ".sanitized")).write_text(sanitized(instance, "\n".join(kept)))
    info["phase"] = "stopped"
    if cleanup:
        shutil.rmtree(instance / "runtime", ignore_errors=True)
        shutil.rmtree(instance / "private", ignore_errors=True)
        info["phase"] = "cleaned"
    write_json(instance / "instance.json", info)
    print(json.dumps({"instance": str(instance), "phase": info["phase"], "evidence": str(instance / "evidence")}))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("command", choices=["prepare", "start", "initialize", "status", "stop", "cleanup", "_fake"])
    parser.add_argument("--instance", type=Path)
    parser.add_argument("--compile-base-controller", action="store_true", help="Compile only current BaseController into isolated classes")
    args = parser.parse_args()
    instance = (args.instance or Path(tempfile.mkdtemp(prefix="docsys-acceptance-8102-"))).resolve()
    os.umask(0o077)
    if args.command == "prepare": prepare(instance, args.compile_base_controller)
    elif args.command == "start": start(instance)
    elif args.command == "initialize": initialize(instance)
    elif args.command == "status": print(json.dumps(state(instance), ensure_ascii=False))
    elif args.command == "_fake": fake_model(instance)
    else: stop(instance, args.command == "cleanup")


if __name__ == "__main__":
    try: main()
    except Exception as error:
        print(type(error).__name__ + ": " + str(error), file=sys.stderr)
        sys.exit(1)
