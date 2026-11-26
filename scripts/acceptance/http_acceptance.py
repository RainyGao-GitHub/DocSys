#!/usr/bin/env python3
"""Real HTTP acceptance on an existing isolated 8102 instance; scripted fake LLM.

Run only after all UI/restart work has relinquished the global fake-model plan:
    python3 scripts/acceptance/http_acceptance.py --instance INSTANCE --exclusive-model-plan

No prepare/start/stop, browser, real model, API key, or database writes here.
Credentials are read only from INSTANCE/private/credentials.json; cookies and raw
SSE events remain in memory. Each invocation creates its own repository, sessions,
model, documents, memory key and skill. Evidence contains selected facts only.

Runtime writes: private/http-<id>/ (plan backups), evidence/http-<id>/report.json,
runtime/data/http-<id>/ (repository), and the application's isolated storage via
HTTP. private/model-plan.json and private/release-model are temporarily controlled
and restored byte for byte. Keep backups if interrupted before restoration.
Repositories/sessions and disabled private workflows/skills remain for inspection;
temporary memory entries and the custom fake model are removed on normal exit.

Reusable helpers: start_stream, Stream.wait_event/finish, wait_run and confirm.
Importing this module performs no HTTP requests or filesystem writes. Callers of
the helpers must validate their instance with isolated.state before starting work.
"""

from __future__ import annotations

import argparse
import base64
import copy
import hashlib
import itertools
import json
import os
from pathlib import Path
import secrets
import sys
import threading
import time
import urllib.error
import urllib.parse
import urllib.request

import isolated
from isolated import Client, state, write_json


BASE = "http://127.0.0.1:8102/DocSystem"
ACTIVE = {"running", "waiting_confirmation", "cancelling"}
TERMINAL = {"completed", "rejected", "cancelled", "failed", "partial", "interrupted"}


class AcceptanceFailure(RuntimeError):
    """Only constant, non-sensitive diagnostic messages belong in this exception."""


def require(condition, message):
    if not condition:
        raise AcceptanceFailure(message)


class NoRedirect(urllib.request.HTTPRedirectHandler):
    handler_order = 100

    def redirect_request(self, req, fp, code, msg, headers, newurl):
        raise AcceptanceFailure("HTTP redirect refused; acceptance is restricted to 8102")


def guarded(client):
    require(isolated.BASE == BASE and isolated.PORT == 8102, "Unexpected isolated client target")
    if not any(isinstance(handler, NoRedirect) for handler in client.opener.handlers):
        client.opener.add_handler(NoRedirect())
    return client


def agent(client, path, data=None, method=None, form=False, timeout=30):
    code, body = guarded(client).request(path, data, method=method, form=form, timeout=timeout)
    require(code == 200 and isinstance(body, dict) and body.get("success") is True,
            "Agent HTTP request did not succeed")
    return body.get("data")


def confirm(client: Client, token: str, approve: bool = True) -> dict:
    """Confirm exactly once; never log the token or retry an unknown write result."""
    action = "approve" if approve else "reject"
    result = agent(client, "/agent/confirm", {"confirmToken": token, "action": action})
    require(isinstance(result, dict) and result.get("action") == ("approved" if approve else "rejected")
            and result.get("confirmToken") == token, "Confirmation receipt did not match")
    return result


def wait_run(client: Client, session_id: str, statuses, timeout: float = 30,
             run_id: str | None = None) -> dict:
    """Poll a known session; an unexpected terminal outcome fails immediately."""
    wanted = {statuses} if isinstance(statuses, str) else set(statuses)
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        result = agent(client, "/agent/sessions/" + session_id + "/run",
                       timeout=max(0.1, min(5, deadline - time.monotonic())))
        if result is not None:
            require(isinstance(result, dict), "Unexpected run snapshot shape")
            if run_id is not None:
                require(result.get("id") == run_id, "Run changed while waiting")
            if result.get("status") in wanted:
                return result
            require(result.get("status") not in TERMINAL, "Unexpected terminal run outcome")
        time.sleep(0.25)
    raise AcceptanceFailure("Timed out waiting for run state")


class Stream:
    """Background SSE reader. Raw events are memory-only; never persist this object.

    wait_event consumes each matching event once per event type. finish waits for
    EOF and returns all raw events, or raises a sanitized transport failure.
    """

    def __init__(self, client, payload):
        self.events = []
        self.http_status = None
        self.error = None
        self.ended = False
        self._positions = {}
        self._condition = threading.Condition()
        # Use a separate opener/cookie jar while confirmations use the original.
        self._client = guarded(Client())
        for cookie in client.cookies:
            self._client.cookies.set_cookie(copy.copy(cookie))
        self._thread = threading.Thread(target=self._read, args=(payload,), daemon=True)
        self._thread.start()

    def _read(self, payload):
        request = urllib.request.Request(BASE + "/agent/stream",
            data=json.dumps(payload).encode(), method="POST",
            headers={"Content-Type": "application/json", "Accept": "text/event-stream",
                     "X-Requested-With": "XMLHttpRequest"})
        try:
            with self._client.opener.open(request, timeout=60) as response:
                self.http_status = response.status
                require(response.status == 200 and response.headers.get_content_type() == "text/event-stream",
                        "Unexpected SSE response")
                data = []
                for raw in response:
                    line = raw.decode("utf-8").rstrip("\r\n")
                    if line.startswith("data:"):
                        data.append(line[5:].lstrip(" "))
                    elif not line and data:
                        event = json.loads("\n".join(data))
                        require(isinstance(event, dict), "Unexpected SSE event shape")
                        with self._condition:
                            self.events.append(event)
                            self._condition.notify_all()
                        data = []
                require(not data, "SSE ended with an incomplete event")
        except Exception as error:
            if isinstance(error, urllib.error.HTTPError):
                self.http_status = error.code
                error.close()
            self.error = type(error).__name__
        finally:
            with self._condition:
                self.ended = True
                self._condition.notify_all()

    def wait_event(self, event_type: str, timeout: float = 30) -> dict:
        deadline = time.monotonic() + timeout
        with self._condition:
            while True:
                start = self._positions.get(event_type, 0)
                for index in range(start, len(self.events)):
                    event = self.events[index]
                    if event.get("type") == event_type:
                        self._positions[event_type] = index + 1
                        return event
                    require(event.get("type") != "error", "SSE reported an error")
                require(not self.ended, "SSE ended before the requested event")
                remaining = deadline - time.monotonic()
                require(remaining > 0, "Timed out waiting for SSE event")
                self._condition.wait(remaining)

    def finish(self, timeout: float = 30) -> list[dict]:
        self._thread.join(timeout)
        require(not self._thread.is_alive(), "Timed out waiting for SSE EOF")
        require(self.error is None, "SSE transport failed")
        return list(self.events)


def start_stream(client: Client, session_id: str, model_id: str, command: str,
                 auto_learn: bool = True) -> Stream:
    require(bool(session_id) and bool(model_id), "Explicit session and model selectors are required")
    return Stream(client, {"sessionId": session_id, "modelId": model_id,
                           "command": command, "autoLearn": auto_learn})


class ModelPlan:
    """Exclusive fake-model control, with exact restoration and private backups."""

    def __init__(self, instance, private):
        self.paths = [instance / "private/model-plan.json", instance / "private/release-model"]
        self.original = []
        for path in self.paths:
            require(not path.is_symlink(), "Fake-model control must not be a symlink")
            value = path.read_bytes() if path.exists() else None
            self.original.append(value)
            if value is not None:
                (private / (path.name + ".before")).write_bytes(value)
        write_json(private / "restore.json", {"existed": [v is not None for v in self.original]})
        self.expected = list(self.original)

    def unchanged(self):
        require(all((path.read_bytes() if path.exists() else None) == expected
                    for path, expected in zip(self.paths, self.expected)),
                "Fake-model control changed externally; stop and reconcile private backups")

    def set(self, name, steps, block=False):
        self.unchanged()
        if block:
            self.paths[1].unlink(missing_ok=True)
            self.expected[1] = None
        write_json(self.paths[0], {"name": name, "steps": steps, "block": block, "blockAfter": 0, "guidanceResponse": True})
        self.expected[0] = self.paths[0].read_bytes()

    def release(self):
        self.unchanged()
        self.paths[1].write_bytes(b"released by HTTP acceptance\n")
        self.expected[1] = self.paths[1].read_bytes()
        # The fake handler checks the marker every 100 ms; no completion claim.
        time.sleep(0.3)

    def restore(self):
        self.unchanged()
        for path, value in zip(self.paths, self.original):
            if value is None:
                path.unlink(missing_ok=True)
            else:
                temporary = path.with_name(path.name + ".http-restore")
                temporary.write_bytes(value)
                temporary.replace(path)
        require(all((path.read_bytes() if path.exists() else None) == original
                    for path, original in zip(self.paths, self.original)), "Fake-model restoration failed")


class Acceptance:
    def __init__(self, instance, info):
        self.instance = instance
        self.info = info
        self.name = "http-" + secrets.token_hex(8)
        self.private = instance / "private" / self.name
        self.evidence = instance / "evidence" / self.name
        self.private.mkdir(mode=0o700)
        self.evidence.mkdir(mode=0o700)
        self.report_path = self.evidence / "report.json"
        self.report = {"status": "running", "namespace": self.name,
                       "base_url": BASE, "model_kind": "SCRIPTED_FAKE_OPENAI",
                       "checks": [], "runs": [], "resources": {}, "cleanup": []}
        self.clients = {}
        self.streams = []
        self.plan = None
        self.model = None
        self.workflow_id = None
        self.skill_id = None
        self.memory_written = set()
        self.body_markers = []
        self.phase = "login"
        self.save()

    def save(self):
        write_json(self.report_path, self.report)

    def check(self, name, passed, **facts):
        self.report["checks"].append({"name": name, "passed": bool(passed), **facts})
        self.save()
        require(passed, name)

    def login(self):
        credentials = json.loads((self.instance / "private/credentials.json").read_text())
        for role in ["admin", "user"]:
            client = guarded(Client())
            user = credentials[role]
            code, result = client.request("/User/login.do",
                {"userName": user["name"], "pwd": base64.b64encode(user["password"].encode()).decode(),
                 "rememberMe": "0"}, form=True)
            self.check(role + " login", code == 200 and result.get("status") == "ok", http=code)
            self.clients[role] = client
        require(credentials["admin"]["name"] != credentials["user"]["name"], "Two distinct users are required")

    def metrics(self):
        code, result = self.clients["user"].request("/agent/metrics")
        self.check("ordinary metrics forbidden", code == 403, http=code)
        code, result = self.clients["admin"].request("/agent/metrics")
        self.check("administrator metrics available", code == 200
                   and result.get("scope") == "current_process_since_start"
                   and result.get("timeUnit") == "seconds", http=code)
        gauges = [m for m in result.get("meters", []) if m.get("name") == "agent.active.runs"]
        self.check("instance has no active runs", len(gauges) == 1
                   and gauges[0].get("measurements") == [{"statistic": "VALUE", "value": 0.0}])

    def session(self, role, label):
        client = self.clients[role]
        result = agent(client, "/agent/sessions", {"title": self.name + "-" + label})
        sid = result["sessionId"]
        require(isinstance(sid, str) and bool(sid), "Session creation returned no ID")
        result = agent(client, "/agent/permission/mode", {"sessionId": sid, "mode": "manual"}, form=True)
        require(result.get("mode") == "manual", "Session must use manual confirmation")
        self.report["resources"].setdefault("session_hashes", {})[label] = hashlib.sha256(sid.encode()).hexdigest()
        self.save()
        return sid

    def ownership(self):
        sessions = {role: self.session(role, role + "-ownership") for role in ["admin", "user"]}
        for owner, other in [("admin", "user"), ("user", "admin")]:
            sid = sessions[owner]
            client = self.clients[other]
            cases = [("messages", "/agent/sessions/" + sid + "/messages", None, "GET", False),
                     ("delete", "/agent/sessions/" + sid, None, "DELETE", False),
                     ("run", "/agent/sessions/" + sid + "/run", None, "GET", False),
                     ("cancel", "/agent/sessions/" + sid + "/run/cancel", {"runId": "foreign"}, "POST", False),
                     ("pending", "/agent/confirm/pending?sessionId=" + sid, None, "GET", False),
                     ("permission", "/agent/permission?sessionId=" + sid, None, "GET", False),
                     ("mode", "/agent/permission/mode", {"sessionId": sid, "mode": "auto"}, "POST", True)]
            for label, path, body, method, form in cases:
                code, result = client.request(path, body, method=method, form=form)
                self.check(other + " foreign " + label + " denied", code == 200
                           and result.get("success") is False and result.get("errorCode") == "NO_PERMISSION", http=code)
            own = self.clients[owner]
            self.check(owner + " session remains intact", agent(own, "/agent/sessions/" + sid + "/messages") == []
                       and agent(own, "/agent/permission?sessionId=" + sid).get("mode") == "manual")
            listed = agent(client, "/agent/sessions")
            self.check(other + " session list excludes foreign session", all(x.get("sessionId") != sid for x in listed))

    def fixtures(self):
        admin = self.clients["admin"]
        self.store = self.instance / "runtime/data" / self.name
        self.store.mkdir(mode=0o700)
        code, result = admin.request("/Repos/addRepos.do",
            {"name": self.name, "info": "HTTP acceptance with scripted fake model", "type": 1,
             "path": str(self.store) + "/", "verCtrl": 0, "verCtrl1": 0, "isRemote": 0,
             "isRemote1": 0, "encryptType": 0}, form=True)
        self.check("unique repository created", code == 200 and result.get("status") == "ok", http=code)
        code, result = admin.request("/Repos/getReposList.do")
        require(code == 200 and result.get("status") == "ok", "Cannot reconcile created repository")
        matches = [r for r in (result.get("data") or []) if r.get("name") == self.name]
        require(len(matches) == 1, "Expected exactly one newly created repository")
        repo = matches[0]
        require(Path(repo["path"]).resolve() == self.store and not repo.get("realDocPath"),
                "Repository storage is outside this run")
        self.vid = repo["id"]
        self.files = self.store / str(self.vid) / "data/rdata"
        self.check("repository filesystem exists", self.files.is_dir())
        self.model = agent(admin, "/agent/models/custom", {"name": self.name + "-fake",
            "modelName": "acceptance-fake", "endpoint": "http://127.0.0.1:" + str(self.info["fake_port"]) + "/v1"})
        require(self.model.get("selector") == "user:" + str(self.model.get("id")), "Unexpected custom model selector")
        self.report["resources"].update({"repository_id": self.vid, "repository_path": str(self.store.relative_to(self.instance))})
        self.plan = ModelPlan(self.instance, self.private)
        self.save()

    def raw(self, client, path, data=None, method=None, expected=200):
        code, result = client.request(path, data, method=method)
        require(code == expected, "Unexpected management HTTP status")
        return result

    def document(self, name, content=None):
        code, result = self.clients["admin"].request("/Doc/getDoc.do",
            {"reposId": self.vid, "path": "", "name": name, "docType": 1}, form=True)
        if content is None:
            self.check("document absent over HTTP and on disk", code == 200 and result.get("status") != "ok"
                       and result.get("errorCode") == "DOC_NOT_FOUND" and not (self.files / name).exists())
        else:
            text = (result.get("data") or {}).get("docText")
            self.check("document readback and disk match exactly", code == 200 and result.get("status") == "ok"
                       and text == content and (self.files / name).read_text(encoding="utf-8") == content,
                       content_sha256=hashlib.sha256(content.encode()).hexdigest())

    def begin(self, label, steps, auto_learn=False, block=False):
        sid = self.session("admin", label)
        scenario = self.name + "-" + label
        self.plan.set(scenario, steps, block=block)
        stream = start_stream(self.clients["admin"], sid, self.model["selector"], scenario, auto_learn)
        self.streams.append((sid, stream))
        start = stream.wait_event("start")
        require(start.get("sessionId") == sid and bool(start.get("runId")), "Unexpected SSE start identity")
        return sid, stream, start["runId"]

    def approve_write(self, sid, stream, run_id, name, content, approve=True):
        event = stream.wait_event("confirm")
        self.check("write confirmation includes intended preview", event.get("operation") == "write_file"
                   and event.get("sessionId") == sid and event.get("vid") == self.vid
                   and name in event.get("message", "") and content in event.get("message", ""))
        snapshot = wait_run(self.clients["admin"], sid, "waiting_confirmation", run_id=run_id)
        token = event["confirmToken"]
        self.check("pending confirmation survives HTTP refresh", snapshot.get("confirmation", {}).get("confirmToken") == token)
        pending = agent(self.clients["admin"], "/agent/confirm/pending?sessionId=" + sid)
        items = pending.get("items", [])
        require(len(items) == 1, "Expected exactly one owned pending confirmation")
        params = json.loads(items[0]["params"])
        digest = hashlib.sha256(content.encode()).hexdigest()
        self.check("pending API retains locator and redacted body hash", items[0].get("confirmToken") == token
                   and params.get("name") == name and params.get("content") ==
                   "[REDACTED length=" + str(len(content)) + " sha256=" + digest + "]")
        code, result = self.clients["user"].request("/agent/confirm", {"confirmToken": token, "action": "approve"})
        self.check("foreign confirmation denied", code == 200 and result.get("success") is False
                   and str(result.get("message", "")).startswith("FORBIDDEN:"), http=code)
        pending = agent(self.clients["admin"], "/agent/confirm/pending?sessionId=" + sid)
        self.check("foreign approval leaves confirmation pending", any(x.get("confirmToken") == token for x in pending["items"]))
        self.document(name)
        confirm(self.clients["admin"], token, approve)

    def complete(self, label, sid, stream, run_id, status, tool_names):
        events = stream.finish()
        snapshot = wait_run(self.clients["admin"], sid, status, run_id=run_id)
        steps = snapshot.get("steps", [])
        expected_event = "cancelled" if status == "cancelled" else "done"
        self.check(label + " SSE and persisted outcome agree", any(e.get("type") == expected_event for e in events)
                   and not any(e.get("type") == "error" for e in events)
                   and [s.get("name") for s in steps] == tool_names
                   and snapshot.get("learning", {}).get("status") == status
                   and not snapshot.get("completionWarning"))
        self.report["runs"].append({"scenario": label, "status": snapshot["status"],
            "session_hash": hashlib.sha256(sid.encode()).hexdigest(),
            "events": [e.get("type") for e in events],
            "steps": [{"name": s.get("name"), "status": s.get("status"),
                       "verification": s.get("verification", {}).get("status") if s.get("verification") else None}
                      for s in steps]})
        self.save()
        return snapshot

    def write_and_workflow(self):
        admin, user = self.clients["admin"], self.clients["user"]
        previous = self.raw(admin, "/agent/api/workflows")
        old_ids = {w["id"] for w in previous}
        # Fingerprints contain tool/parameter structure, not file names or content.
        # Pick an unused read sequence; never approve an earlier caller's draft.
        used = {tuple(s["name"] for s in w["definition"]["steps"]) for w in previous}
        names = None
        for length in range(7):
            for suffix in itertools.product(["list_docs", "get_doc"], repeat=length):
                candidate = ("write_file", "get_doc") + suffix
                if candidate not in used:
                    names = candidate
                    break
            if names is not None:
                break
        require(names is not None, "No unused bounded workflow sequence; use a fresh isolated instance")
        name = self.name + "-approved.txt"
        content = "HTTP approved body " + self.name + ". Exact readback required."
        self.body_markers.append(content)
        steps = []
        for index, tool in enumerate(names):
            args = {"vid": self.vid, "path": ""}
            if tool == "list_docs":
                args.update({"offset": 0, "limit": 10 + index})
            else:
                args["name"] = name
                if tool == "write_file":
                    args["content"] = content
                elif index > 1:
                    args["offset"] = index
            steps.append({"name": tool, "arguments": args})
        sid, stream, run_id = self.begin("approved-write", steps, auto_learn=True)
        self.approve_write(sid, stream, run_id, name, content)
        result = self.complete("approved-write", sid, stream, run_id, "completed", list(names))
        self.check("approved write verified by server", all(s.get("status") == "success" for s in result["steps"])
                   and result["steps"][0].get("verification", {}).get("status") == "VERIFIED"
                   and result["steps"][0]["verification"].get("evidence") == "GET_DOC_EXACT")
        self.document(name, content)
        workflow_id = result.get("learning", {}).get("draftId")
        require(bool(workflow_id) and workflow_id not in old_ids, "Run did not create a new private workflow")
        self.workflow_id = workflow_id
        self.report["resources"]["workflow_id"] = workflow_id
        path = "/agent/api/workflows/" + workflow_id
        workflow = self.raw(admin, path)
        self.check("new workflow is a private draft", workflow.get("state") == "DRAFT" and workflow.get("visibility") == "PRIVATE")
        self.raw(admin, path + "/enabled", {"enabled": True}, method="PUT", expected=409)
        self.check("unapproved draft cannot be enabled", self.raw(admin, path).get("state") == "DRAFT")
        self.check("private workflow hidden from other user", all(w["id"] != workflow_id for w in self.raw(user, "/agent/api/workflows")))
        for suffix, body, method in [("", None, "GET"), ("/approve", None, "POST"),
                                     ("/enabled", {"enabled": True}, "PUT")]:
            self.raw(user, path + suffix, body, method=method, expected=404)
        self.check("foreign workflow reads and changes denied", self.raw(admin, path).get("state") == "DRAFT")
        self.check("workflow approval requires separate enable", self.raw(admin, path + "/approve", method="POST").get("state") == "DISABLED")
        self.check("workflow enabled", self.raw(admin, path + "/enabled", {"enabled": True}, method="PUT").get("state") == "ENABLED")
        reuse_name, reuse_content = self.name + "-reused.txt", "HTTP reused body " + self.name + ". New content only."
        self.body_markers.append(reuse_content)
        inputs = {}
        definition = workflow["definition"]
        require([s["name"] for s in definition["steps"]] == list(names), "Draft tool sequence changed")
        for template, step in zip(definition["steps"], steps):
            for key, binding in template["bindings"].items():
                value = reuse_name if key == "name" else reuse_content if key == "content" else step["arguments"][key]
                require(binding not in inputs or inputs[binding] == value, "Workflow bindings conflict")
                inputs[binding] = value
        require(set(inputs) == set(definition["inputs"]), "Workflow declarations changed")
        preview = self.raw(admin, path + "/preview", {"inputs": inputs})
        expected_steps = [{"name": s["name"], "arguments": {k: inputs[v] for k, v in s["bindings"].items()}}
                          for s in definition["steps"]]
        self.check("workflow preview binds only current inputs", preview.get("steps") == expected_steps)
        sid, stream, run_id = self.begin("workflow-reuse", [{"name": "run_workflow",
            "arguments": {"workflowId": workflow_id, "inputs": inputs}}])
        self.approve_write(sid, stream, run_id, reuse_name, reuse_content)
        result = self.complete("workflow-reuse", sid, stream, run_id, "completed", list(names))
        self.check("workflow reuse records verified child steps", result.get("workflowId") == workflow_id
                   and result["learning"].get("workflowId") == workflow_id
                   and result["learning"].get("cleanSuccess") is True
                   and result["steps"][0].get("verification", {}).get("status") == "VERIFIED")
        self.document(reuse_name, reuse_content)
        self.document(name, content)
        recommendations = self.raw(admin, "/agent/api/workflows/recommendations")
        own = [w for w in recommendations if w["id"] == workflow_id]
        self.check("new workflow has one successful reuse", len(own) == 1
                   and own[0].get("recordedUses") == 1 and own[0].get("successfulUses") == 1)
        self.report["resources"]["documents"] = [name, reuse_name]

    def rejection(self):
        name = self.name + "-rejected.txt"
        content = "This rejected body must never be written " + self.name
        sid, stream, run_id = self.begin("rejected-write", [{"name": "write_file",
            "arguments": {"vid": self.vid, "path": "", "name": name, "content": content}}])
        self.approve_write(sid, stream, run_id, name, content, approve=False)
        result = self.complete("rejected-write", sid, stream, run_id, "rejected", ["write_file"])
        self.check("rejected write has no success or draft", result["steps"][0].get("status") == "failed"
                   and result["learning"].get("cleanSuccess") is False and not result["learning"].get("draftId"))
        self.document(name)

    def cancellation(self):
        calls = self.instance / "evidence/model-calls.jsonl"
        offset = calls.stat().st_size
        sid, stream, run_id = self.begin("blocked-cancel", [], block=True)
        deadline = time.monotonic() + 15
        entered = False
        while time.monotonic() < deadline:
            with calls.open("rb") as log:
                log.seek(offset)
                lines = log.read().splitlines(keepends=True)
            records = [json.loads(line) for line in lines if line.endswith(b"\n")]
            entered = any(r.get("scenario") == self.name + "-blocked-cancel" and r.get("step") == 0 for r in records)
            if entered:
                break
            require(not stream.ended, "Stream ended before the blocked model was reached")
            time.sleep(0.1)
        self.check("request entered the blocking fake model", entered and not self.plan.paths[1].exists())
        before = wait_run(self.clients["admin"], sid, "running", run_id=run_id)
        self.check("blocked model has not executed tools", before.get("steps") == [] and not stream.ended)
        started = time.monotonic()
        agent(self.clients["admin"], "/agent/sessions/" + sid + "/run/cancel", {"runId": run_id}, timeout=10)
        result = wait_run(self.clients["admin"], sid, "cancelled", timeout=10, run_id=run_id)
        self.check("cancellation completed before fake-model release", not self.plan.paths[1].exists()
                   and time.monotonic() - started < 15 and result.get("steps") == [],
                   elapsed_seconds=round(time.monotonic() - started, 3))
        self.complete("blocked-cancel", sid, stream, run_id, "cancelled", [])
        self.plan.release()
        after = wait_run(self.clients["admin"], sid, "cancelled", run_id=run_id)
        self.check("model release does not revive cancelled run", after.get("steps") == []
                   and after.get("finishedAt") == result.get("finishedAt"))

    def memory(self):
        path = "/agent/api/memory/" + self.name
        for role in ["admin", "user"]:
            self.raw(self.clients[role], path, expected=404)
            self.memory_written.add(role)
            for suffix in ["initial", "updated"]:
                value = self.name + " " + role + " " + suffix
                saved = self.raw(self.clients[role], path, {"value": value}, method="PUT")
                self.check(role + " own memory " + suffix, saved.get("key") == self.name and saved.get("value") == value)
        for role in ["admin", "user"]:
            client = self.clients[role]
            value = self.name + " " + role + " updated"
            self.check(role + " memory get is isolated", self.raw(client, path).get("value") == value)
            items = [x for x in self.raw(client, "/agent/api/memory") if x.get("key") == self.name]
            self.check(role + " memory list is isolated", len(items) == 1 and items[0].get("value") == value)
        self.check("ordinary memory deleted", self.raw(self.clients["user"], path, method="DELETE").get("deleted") is True)
        self.memory_written.remove("user")
        self.raw(self.clients["user"], path, expected=404)
        self.check("ordinary deletion preserves administrator memory",
                   self.raw(self.clients["admin"], path).get("value") == self.name + " admin updated")

    def skill(self):
        admin, user = self.clients["admin"], self.clients["user"]
        manifest = ("---\nname: " + self.name + "-skill\ndescription: Private HTTP acceptance prompt\n"
                    "risk: safe\n---\nSummarize the supplied test text.\n")
        boundary = "docsys-" + secrets.token_hex(16)
        payload = ("--" + boundary + '\r\nContent-Disposition: form-data; name="visibility"\r\n\r\nPRIVATE\r\n'
                   + "--" + boundary + '\r\nContent-Disposition: form-data; name="file"; filename="'
                   + self.name + '.md"\r\nContent-Type: text/markdown\r\n\r\n' + manifest
                   + "\r\n--" + boundary + "--\r\n").encode()
        request = urllib.request.Request(BASE + "/agent/skills/upload", data=payload, method="POST",
            headers={"Content-Type": "multipart/form-data; boundary=" + boundary, "X-Requested-With": "XMLHttpRequest"})
        with admin.opener.open(request, timeout=30) as response:
            result = json.loads(response.read())
            require(response.status == 200 and result.get("success") is True, "Private skill upload failed")
        installed = result["data"]
        self.skill_id = installed["id"]
        self.report["resources"]["skill_id"] = self.skill_id
        self.check("skill installed privately and enabled", installed.get("visibility") == "PRIVATE"
                   and installed.get("enabled") is True and installed.get("kind") == "prompt")
        query = "/agent/skills?query=" + urllib.parse.quote(self.skill_id, safe="")
        page = agent(admin, query)
        self.check("installed skill visible to owner", page.get("total") == 1 and page["items"][0].get("id") == self.skill_id)
        self.check("private skill hidden from other user", agent(user, query).get("total") == 0)
        code, denied = user.request("/agent/skills/toggle", {"skillId": self.skill_id, "enabled": False})
        self.check("foreign skill toggle denied", code == 200 and denied.get("success") is False
                   and denied.get("message") == "Skill not found")
        metadata = "/agent/skills/metadata?skillId=" + urllib.parse.quote(self.skill_id, safe="")
        code, denied = user.request(metadata)
        self.check("foreign skill metadata denied", code == 200 and denied.get("success") is False
                   and denied.get("message") == "Skill not found")
        self.check("foreign skill mutation leaves owner state intact", agent(admin, metadata).get("enabled") is True)
        for enabled in [False, True, False]:
            result = agent(admin, "/agent/skills/toggle", {"skillId": self.skill_id, "enabled": enabled})
            self.check("private skill enable state persists", result.get("enabled") is enabled
                       and agent(admin, metadata).get("enabled") is enabled
                       and agent(admin, query)["items"][0].get("enabled") is enabled, enabled=enabled)
        for enabled, outcome in [(False, "failed"), (True, "completed")]:
            agent(admin, "/agent/skills/toggle", {"skillId": self.skill_id, "enabled": enabled})
            sid, stream, run_id = self.begin("skill-" + outcome, [{"name": "run_skill", "arguments": {
                "skillId": self.skill_id, "params": json.dumps({"input": "Guidance test " + self.name})}}])
            # run_skill may require confirmation before checking availability.
            approved = set()
            deadline = time.monotonic() + 30
            while time.monotonic() < deadline:
                snapshot = agent(admin, "/agent/sessions/" + sid + "/run")
                if snapshot and snapshot.get("status") in TERMINAL:
                    break
                token = (snapshot or {}).get("confirmation", {}).get("confirmToken")
                if token and token not in approved:
                    confirm(admin, token)
                    approved.add(token)
                time.sleep(.15)
            result = self.complete("skill-" + outcome, sid, stream, run_id, outcome, ["run_skill"])
            step = result["steps"][0]
            self.check("skill execution respects enable state", step.get("status") == ("success" if enabled else "failed"), enabled=enabled)
            if enabled:
                self.check("prompt skill explicitly reports guidance only", "技能指导（未执行操作）" in step.get("summary", ""))

    def log_privacy(self):
        source = self.instance / "private/tomcat-console.log"
        text = source.read_text(errors="replace")
        matches = sum(text.count(marker) for marker in self.body_markers)
        self.check("written body markers absent from real runtime log", matches == 0,
                   markers=len(self.body_markers), matches=matches, source="isolated Tomcat console")

    def cleanup(self):
        # Reconcile owned runs only. Never restart, replay, or approve during cleanup.
        admin = self.clients.get("admin")
        terminal = True
        for sid, stream in self.streams:
            try:
                snapshot = agent(admin, "/agent/sessions/" + sid + "/run")
                if snapshot and snapshot.get("status") in ACTIVE:
                    agent(admin, "/agent/sessions/" + sid + "/run/cancel", {"runId": snapshot["id"]})
                    wait_run(admin, sid, TERMINAL, timeout=10, run_id=snapshot["id"])
                self.report["cleanup"].append({"name": "owned run terminal", "passed": True})
            except Exception as error:
                terminal = False
                self.report["cleanup"].append({"name": "owned run terminal", "passed": False, "error_type": type(error).__name__})
        if not terminal:
            self.report["cleanup"].append({"name": "model controls preserved for manual reconciliation", "passed": False})
            self.save()
            return
        actions = []
        if self.plan is not None:
            actions.extend([("fake model released", self.plan.release), ("original model controls restored", self.plan.restore)])
        if self.workflow_id:
            actions.append(("owned workflow disabled", lambda: self.raw(admin, "/agent/api/workflows/" + self.workflow_id
                            + "/enabled", {"enabled": False}, method="PUT")))
        if self.skill_id:
            actions.append(("owned skill disabled", lambda: agent(admin, "/agent/skills/toggle", {"skillId": self.skill_id, "enabled": False})))
        for role in sorted(self.memory_written):
            actions.append((role + " memory removed", lambda role=role: self.raw(self.clients[role],
                            "/agent/api/memory/" + self.name, method="DELETE")))
        if self.model:
            actions.append(("owned fake model removed", lambda: agent(admin, "/agent/models/custom/" + str(self.model["id"]), method="DELETE")))
        for label, action in actions:
            try:
                action()
                self.report["cleanup"].append({"name": label, "passed": True})
            except Exception as error:
                self.report["cleanup"].append({"name": label, "passed": False, "error_type": type(error).__name__})
        self.save()

    def run(self):
        try:
            for name in ["login", "metrics", "ownership", "fixtures", "write_and_workflow",
                         "rejection", "cancellation", "memory", "skill", "metrics", "log_privacy"]:
                self.phase = name
                getattr(self, name)()
            self.report["status"] = "passed"
        except (Exception, KeyboardInterrupt) as error:
            self.report["status"] = "failed"
            self.report["failure"] = {"phase": self.phase, "error_type": type(error).__name__}
            if isinstance(error, AcceptanceFailure):
                self.report["failure"]["check"] = str(error)
        finally:
            self.cleanup()
            if any(not item["passed"] for item in self.report["cleanup"]):
                self.report["status"] = "failed"
            self.save()
        print(json.dumps({"status": self.report["status"], "report": str(self.report_path),
                          "model_kind": "SCRIPTED_FAKE_OPENAI"}))
        return 0 if self.report["status"] == "passed" else 1


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--instance", type=Path, required=True)
    parser.add_argument("--exclusive-model-plan", action="store_true", required=True,
                        help="Confirm that UI/restart callers have relinquished the global fake-model controls")
    args = parser.parse_args()
    os.umask(0o077)
    instance = args.instance.resolve()
    info = state(instance)
    require(info.get("port") == 8102 and info.get("base_url") == BASE
            and info.get("model_kind") == "SCRIPTED_FAKE_OPENAI" and info.get("initialized") is True
            and info.get("phase") not in {"stopped", "cleaned"}, "An initialized isolated 8102 instance is required")
    require(type(info.get("fake_port")) is int and 1024 <= info["fake_port"] <= 65535
            and info["fake_port"] not in {8100, 8102}, "Unexpected scripted fake-model port")
    for relative in ["private", "evidence", "runtime/data", "runtime/tomcat"]:
        directory = instance / relative
        require(directory.is_dir() and directory.resolve().is_relative_to(instance), "Instance directory escapes isolation")
    credentials = instance / "private/credentials.json"
    require(credentials.is_file() and not credentials.is_symlink(), "Expected private isolated credentials file")
    return Acceptance(instance, info).run()


if __name__ == "__main__":
    try:
        sys.exit(main())
    except Exception as error:
        # Do not expose response bodies, URLs with tokens, cookies or credentials.
        print(json.dumps({"status": "failed", "phase": "setup_or_report", "error_type": type(error).__name__}), file=sys.stderr)
        sys.exit(1)
