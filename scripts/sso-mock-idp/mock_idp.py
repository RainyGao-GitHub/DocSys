#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
MxsDoc 单点登录联调用的本地模拟认证中心（正方 CAS 系风格），仅用 Python 标准库。

模拟的接口（与正方「统一身份认证系统 V5.0」接入文档一致）：
  OAuth2.0:
    GET  /cas/oauth2.0/authorize?response_type=code&client_id=..&redirect_uri=..&state=..
    GET|POST /cas/oauth2.0/accessToken  (GET+query / POST+form / POST+Basic 三种都支持)
    GET  /cas/oauth2.0/profile?access_token=..  (也接受 Authorization: Bearer)
  CAS:
    GET  /cas/login?service=..
    GET  /cas/serviceValidate?service=..&ticket=..   与 /cas/p3/serviceValidate
  注销:
    GET  /cas/logout?service=..

用法：
  python mock_idp.py [--port 9090] [--app-key mock_app_key] [--app-secret mock_app_secret]
                     [--attr-shape zf|plain|cas] [--auto]
  --attr-shape  profile 里 attributes 的形态：zf=正方对象数组（默认）/ plain=普通对象 / cas=值为数组的对象
  --auto        已登录判定：加上后首次授权直接放行（不弹登录页）；默认弹一个最简登录页
  调试账号：testuser / test      teacher1 / test
  任何请求都会在控制台打印一行，方便在 MxsDoc 后台「测试连通性」时对照。
"""

import argparse
import base64
import html
import json
import os
import secrets
import sys
import threading
import time
import urllib.parse
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

APP_KEY = "mock_app_key"
APP_SECRET = "mock_app_secret"
ATTR_SHAPE = "zf"
AUTO_LOGIN = False
AUTO_USER = "testuser"
#模拟正方"redirect_uri/service 必须在应用登记的访问地址范围内"的校验；--allow 可追加（部署到别的服务器联调时用）
ALLOWED_REDIRECTS = ["http://localhost:8100/DocSystem/"]

USERS = {
    "testuser": {"password": "test", "CODE": "testuser", "XM": "测试用户", "DZYX": "testuser@mock.edu.cn",
                 "YHLX": "2", "DWH": "001", "DWMC": " mock学院 ", "ZJHM": "110101199001010011"},
    "teacher1": {"password": "test", "CODE": "T0001", "XM": "mock老师", "DZYX": "teacher1@mock.edu.cn",
                 "YHLX": "1", "DWH": "002", "DWMC": "mock教务处", "ZJHM": ""},
    "student9": {"password": "test", "CODE": "S0009", "XM": "mock学生", "DZYX": "student9@mock.edu.cn",
                "YHLX": "2", "DWH": "003", "DWMC": "mock学院", "ZJHM": ""},
}

LOCK = threading.Lock()
CODES = {}     # code -> {user, expires, used}
TOKENS = {}    # access_token -> {user, expires}
TICKETS = {}   # ticket -> {user, service, expires}
TGT_COOKIE = "MOCKTGT"
SESSIONS = {}  # tgt -> user

CODE_TTL = 10       # 正方文档：code 只能用一次且 10 秒有效
TOKEN_TTL = 7200
TICKET_TTL = 60


def now():
    return time.time()


def issue_code(user):
    code = "CODE-" + secrets.token_hex(8)
    with LOCK:
        CODES[code] = {"user": user, "expires": now() + CODE_TTL, "used": False}
    return code


def issue_token(user):
    token = "AT-" + secrets.token_hex(12)
    with LOCK:
        TOKENS[token] = {"user": user, "expires": now() + TOKEN_TTL}
    return token


def issue_ticket(user, service):
    ticket = "ST-" + secrets.token_hex(12)
    with LOCK:
        TICKETS[ticket] = {"user": user, "service": service, "expires": now() + TICKET_TTL}
    return ticket


def profile_for(user):
    attrs = USERS[user]
    keys = [k for k in attrs.keys() if k != "password"]
    if ATTR_SHAPE == "plain":
        # 普通对象（华东师大风格）
        return {"id": attrs["CODE"], "attributes": {k: attrs[k] for k in keys}}
    if ATTR_SHAPE == "cas":
        # 标准 Apereo CAS：值为数组
        return {"id": attrs["CODE"], "attributes": {k: [attrs[k]] for k in keys}}
    # 正方：对象数组
    return {"id": attrs["CODE"], "attributes": [{k: attrs[k]} for k in keys]}


def parse_form(body):
    return {k: v[0] for k, v in urllib.parse.parse_qs(body.decode("utf-8"), keep_blank_values=True).items()}


class Handler(BaseHTTPRequestHandler):
    server_version = "MockIdP/1.0"

    def log_message(self, fmt, *args):  # noqa: D401 - 简洁日志
        sys.stdout.write("[%s] %s %s\n" % (time.strftime("%H:%M:%S"), self.command, self.path))
        sys.stdout.flush()

    # ---------- helpers ----------
    def query(self):
        return {k: v[0] for k, v in urllib.parse.parse_qs(urllib.parse.urlsplit(self.path).query,
                                                           keep_blank_values=True).items()}

    def cookies(self):
        raw = self.headers.get("Cookie", "")
        out = {}
        for part in raw.split(";"):
            if "=" in part:
                k, v = part.strip().split("=", 1)
                out[k] = v
        return out

    def current_user(self):
        tgt = self.cookies().get(TGT_COOKIE)
        return SESSIONS.get(tgt) if tgt else None

    def send_html(self, body, status=200, headers=None):
        data = body.encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "text/html; charset=utf-8")
        self.send_header("Content-Length", str(len(data)))
        for k, v in (headers or []):
            self.send_header(k, v)
        self.end_headers()
        self.wfile.write(data)

    def send_json(self, obj, status=200):
        data = json.dumps(obj, ensure_ascii=False).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json;charset=UTF-8")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def send_xml(self, body, status=200):
        data = body.encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "text/xml;charset=UTF-8")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def redirect(self, location, headers=None):
        self.send_response(302)
        self.send_header("Location", location)
        self.send_header("Content-Length", "0")
        for k, v in (headers or []):
            self.send_header(k, v)
        self.end_headers()

    def login_page(self, back, error=""):
        error_html = ("<p style='color:red'>%s</p>" % html.escape(error)) if error else ""
        body = ("<!DOCTYPE html><html><head><meta charset='utf-8'><title>Mock 统一身份认证 - 登录</title></head>"
                "<body style='font-family:sans-serif;max-width:420px;margin:80px auto'>"
                "<h2>Mock 统一身份认证</h2>%s"
                "<form method='post' action='/cas/mockLogin'>"
                "<input type='hidden' name='back' value=\"%s\">"
                "<p><label>用户名 <input name='username' value='testuser'></label></p>"
                "<p><label>密码 <input name='password' type='password' value='test'></label></p>"
                "<p><button type='submit'>登录</button> <small>（testuser / test）</small></p>"
                "</form></body></html>") % (error_html, html.escape(back, quote=True))
        self.send_html(body)

    # ---------- GET ----------
    def do_GET(self):
        parts = urllib.parse.urlsplit(self.path)
        path, q = parts.path, self.query()

        if path == "/":
            return self.send_json({"name": "MxsDoc mock IdP", "appKey": APP_KEY, "attrShape": ATTR_SHAPE,
                                   "auto": AUTO_LOGIN})
        if path == "/mock/status":
            with LOCK:
                return self.send_json({"codes": len(CODES), "tokens": len(TOKENS), "tickets": len(TICKETS),
                                       "sessions": SESSIONS})
        if path == "/mock/logout":     # 清掉模拟登录态，便于反复测试「未登录」分支
            tgt = self.cookies().get(TGT_COOKIE)
            with LOCK:
                SESSIONS.pop(tgt, None)
            return self.redirect(q.get("service", "/"))

        if path == "/cas/oauth2.0/authorize":
            return self.oauth_authorize(q)
        if path == "/cas/oauth2.0/accessToken":
            return self.oauth_token(q)
        if path == "/cas/oauth2.0/profile":
            return self.oauth_profile(q)
        if path == "/cas/login":
            return self.cas_login(q)
        if path in ("/cas/serviceValidate", "/cas/p3/serviceValidate"):
            return self.cas_validate(q, path)
        if path == "/cas/logout":
            tgt = self.cookies().get(TGT_COOKIE)
            with LOCK:
                SESSIONS.pop(tgt, None)
            return self.redirect(q.get("service", "/"), [("Set-Cookie", "%s=; Max-Age=0; Path=/" % TGT_COOKIE)])

        self.send_html("<h1>404</h1><p>mock IdP 没有这个接口：%s</p>" % html.escape(path), 404)

    # ---------- POST ----------
    def do_POST(self):
        parts = urllib.parse.urlsplit(self.path)
        path, q = parts.path, self.query()
        length = int(self.headers.get("Content-Length") or 0)
        body = self.rfile.read(length) if length else b""
        form = parse_form(body) if body else {}
        params = dict(q)
        params.update(form)

        if path == "/cas/oauth2.0/accessToken":
            return self.oauth_token(params)
        if path == "/cas/mockLogin":
            return self.mock_login(params)
        self.send_html("<h1>404</h1>", 404)

    # ---------- OAuth2.0 ----------
    def oauth_authorize(self, q):
        client_id, redirect_uri, state = q.get("client_id", ""), q.get("redirect_uri", ""), q.get("state", "")
        if client_id != APP_KEY:
            return self.send_html("<h2>参数错误</h2><p>client_id 无效</p>", 400)
        if not any(redirect_uri.startswith(pfx) for pfx in ALLOWED_REDIRECTS):
            return self.send_html("<h2>参数错误</h2><p>redirect_uri 不在应用访问地址范围内：%s</p>"
                                  % html.escape(redirect_uri), 400)
        user = self.current_user()
        new_cookie = None
        if not user:
            if AUTO_LOGIN:
                new_cookie = self.start_session(AUTO_USER)
                user = AUTO_USER
            else:
                return self.login_page(self.path)
        code = issue_code(user)
        sep = "&" if "?" in redirect_uri else "?"
        target = redirect_uri + sep + urllib.parse.urlencode({"code": code, "state": state})
        headers = [("Set-Cookie", "%s=%s; Path=/" % (TGT_COOKIE, new_cookie))] if new_cookie else None
        return self.redirect(target, headers)

    def start_session(self, user):
        tgt = "TGT-" + secrets.token_hex(8)
        with LOCK:
            SESSIONS[tgt] = user
        return tgt

    def oauth_token(self, p):
        client_id, client_secret = p.get("client_id", ""), p.get("client_secret", "")
        auth = self.headers.get("Authorization", "")
        if auth.startswith("Basic "):
            try:
                decoded = base64.b64decode(auth[6:]).decode("utf-8")
                client_id, client_secret = (urllib.parse.unquote(x) for x in decoded.split(":", 1))
            except Exception:
                client_id, client_secret = "", ""
        if not client_id or not p.get("code") or not p.get("redirect_uri"):
            return self.send_json({"errorcode": "4000", "errormsg": "不合法的参数！"})
        if client_id != APP_KEY or client_secret != APP_SECRET:
            return self.send_json({"errorcode": "4001", "errormsg": "该应用已停用或 appkey/appsecret 有误！"})
        code = p["code"]
        with LOCK:
            entry = CODES.pop(code, None)
        if not entry or entry["used"] or now() > entry["expires"]:
            return self.send_json({"errorcode": "4003", "errormsg": "code 无效或已过期！"})
        token = issue_token(entry["user"])
        return self.send_json({"access_token": token, "expires_in": TOKEN_TTL, "token_type": "bearer"})

    def oauth_profile(self, q):
        token = q.get("access_token", "")
        auth = self.headers.get("Authorization", "")
        if not token and auth.lower().startswith("bearer "):
            token = auth[7:].strip()
        with LOCK:
            entry = TOKENS.get(token)
        if not token or not entry or now() > entry["expires"]:
            return self.send_json({"errorcode": "4005", "errormsg": "无效的 access_token！"})
        return self.send_json(profile_for(entry["user"]))

    # ---------- CAS ----------
    def cas_login(self, q):
        service = q.get("service", "")
        if not any(service.startswith(pfx) for pfx in ALLOWED_REDIRECTS):
            return self.send_html("<h2>参数错误</h2><p>service 不在应用访问地址范围内：%s</p>"
                                  % html.escape(service), 400)
        user = self.current_user()
        new_cookie = None
        if not user:
            if AUTO_LOGIN:
                new_cookie = self.start_session(AUTO_USER)
                user = AUTO_USER
            else:
                return self.login_page(self.path)
        ticket = issue_ticket(user, service)
        sep = "&" if "?" in service else "?"
        headers = [("Set-Cookie", "%s=%s; Path=/" % (TGT_COOKIE, new_cookie))] if new_cookie else None
        return self.redirect(service + sep + "ticket=" + ticket, headers)

    def cas_validate(self, q, path):
        service, ticket = q.get("service", ""), q.get("ticket", "")
        with LOCK:
            entry = TICKETS.pop(ticket, None)
        if not service or not ticket:
            return self.cas_failure("INVALID_REQUEST", "service 和 ticket 不能为空")
        if not entry or now() > entry["expires"]:
            return self.cas_failure("INVALID_TICKET", "Ticket %s not recognized" % html.escape(ticket))
        if entry["service"] != service:
            return self.cas_failure("INVALID_SERVICE", "service 与发起登录时不一致")
        user = entry["user"]
        attrs = USERS[user]
        attr_xml = "".join("<cas:%s>%s</cas:%s>" % (k, html.escape(attrs[k]), k)
                           for k in attrs if k != "password")
        body = ("<cas:serviceResponse xmlns:cas='http://www.yale.edu/tp/cas'>"
                "<cas:authenticationSuccess><cas:user>%s</cas:user>"
                "<cas:attributes>%s</cas:attributes>"
                "</cas:authenticationSuccess></cas:serviceResponse>") % (html.escape(attrs["CODE"]), attr_xml)
        if path == "/cas/serviceValidate":
            # CAS 2.0 协议不带属性（老客户端口径）
            body = ("<cas:serviceResponse xmlns:cas='http://www.yale.edu/tp/cas'>"
                    "<cas:authenticationSuccess><cas:user>%s</cas:user></cas:authenticationSuccess>"
                    "</cas:serviceResponse>") % html.escape(attrs["CODE"])
        return self.send_xml(body)

    def cas_failure(self, code, text):
        body = ("<cas:serviceResponse xmlns:cas='http://www.yale.edu/tp/cas'>"
                "<cas:authenticationFailure code=\"%s\">%s</cas:authenticationFailure></cas:serviceResponse>"
                % (code, html.escape(text)))
        return self.send_xml(body)

    # ---------- 登录页提交 ----------
    def mock_login(self, p):
        back = p.get("back", "/")
        username, password = p.get("username", ""), p.get("password", "")
        if username in USERS and USERS[username]["password"] == password:
            tgt = self.start_session(username)
            return self.redirect(back, [("Set-Cookie", "%s=%s; Path=/" % (TGT_COOKIE, tgt))])
        return self.login_page(back, "用户名或密码错误（testuser / test）")


def main():
    global APP_KEY, APP_SECRET, ATTR_SHAPE, AUTO_LOGIN, AUTO_USER, ALLOWED_REDIRECTS
    parser = argparse.ArgumentParser(description="MxsDoc 单点登录联调用的本地模拟认证中心")
    parser.add_argument("--port", type=int, default=9090)
    parser.add_argument("--host", default="127.0.0.1")
    parser.add_argument("--app-key", default=APP_KEY)
    parser.add_argument("--app-secret", default=APP_SECRET)
    parser.add_argument("--attr-shape", choices=["zf", "plain", "cas"], default="zf")
    parser.add_argument("--auto", action="store_true", help="首次授权直接放行，不弹登录页")
    parser.add_argument("--auto-user", default="testuser", help="--auto 时自动登录成哪个用户（默认 testuser）")
    parser.add_argument("--allow", action="append", default=[], metavar="PREFIX",
                        help="追加允许的 redirect_uri/service 前缀（= 给对方登记的应用访问地址），可多次")
    args = parser.parse_args()
    APP_KEY, APP_SECRET, ATTR_SHAPE, AUTO_LOGIN, AUTO_USER = args.app_key, args.app_secret, args.attr_shape, args.auto, args.auto_user
    ALLOWED_REDIRECTS = ALLOWED_REDIRECTS + list(args.allow)

    server = ThreadingHTTPServer((args.host, args.port), Handler)
    print("Mock IdP listening on http://%s:%d  appKey=%s  attrShape=%s  auto=%s autoUser=%s"
          % (args.host, args.port, APP_KEY, ATTR_SHAPE, AUTO_LOGIN, AUTO_USER))
    print("  authorize: http://%s:%d/cas/oauth2.0/authorize" % (args.host, args.port))
    print("  accessToken: http://%s:%d/cas/oauth2.0/accessToken" % (args.host, args.port))
    print("  profile: http://%s:%d/cas/oauth2.0/profile" % (args.host, args.port))
    print("  cas login: http://%s:%d/cas/login   validate: /cas/p3/serviceValidate   logout: /cas/logout" % (args.host, args.port))
    print("  allowed redirects: %s" % ", ".join(ALLOWED_REDIRECTS))
    sys.stdout.flush()
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()
