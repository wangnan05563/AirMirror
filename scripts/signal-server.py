#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""AirMirror 跨网参考信令服务（PRD FS-04 第 3 步）。

职责只有一件事：按投屏码哈希把发送端与接收端配到一起，并在会话内转发两端的候选地址。
媒体不经过这里——这是 Q-4「不自建中继」的边界：服务端只看到 8 字节码哈希与候选地址，
看不到投屏码原文、画面、音频或文件名。

部署：默认监听 0.0.0.0:8787，Android 端在「跨网信令」设置里填 http://<主机>:8787。
生产使用必须放在 TLS 反向代理之后，并对公网做限流；本文件是参考实现，不内置鉴权。

用法：python scripts/signal-server.py --host 0.0.0.0 --port 8787
协议：与 app/src/main/java/.../crossnet/CrossNetProtocol.kt 保持一致。
"""
import argparse
import hashlib
import hmac
import json
import os
import socketserver
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

MAGIC = b"AMCX"
VERSION = 1
SESSION_BYTES = 16
TYPE_MATCH = 1
TYPE_MATCHED = 2
TYPE_CANDIDATES = 3
TYPE_ABORT = 5
ROLE_SENDER = 1
ROLE_RECEIVER = 2
SESSION_TTL_SECONDS = 90


def now():
    return time.monotonic()


class Store:
    def __init__(self):
        self.lock = threading.Lock()
        self.waiting = {}      # code_hash(hex) -> (session_id(bytes), created)
        self.sessions = {}     # session_id(hex) -> created
        self.candidates = {}   # (session_id(hex), role) -> raw body
        self.tokens = {}       # (session_id(hex), role) -> capability token
        self.auth_denied = 0

    def prune(self):
        cutoff = now() - SESSION_TTL_SECONDS
        with self.lock:
            for key in [k for k, (_, created) in self.waiting.items() if created < cutoff]:
                self.waiting.pop(key, None)
            for key in [k for k, created in self.sessions.items() if created < cutoff]:
                self.sessions.pop(key, None)
                for role in (ROLE_SENDER, ROLE_RECEIVER):
                    self.candidates.pop((key, role), None)
                    self.tokens.pop((key, role), None)

    def issue_token(self, session, role):
        token = os.urandom(16).hex()
        with self.lock:
            if session not in self.sessions:
                return None
            self.tokens[(session, role)] = token
            return token

    def check_token(self, session, role, token):
        """候选上报必须持有「本角色」配对回执下发的一次性 token。"""
        with self.lock:
            expected = self.tokens.get((session, role))
        if not expected or not token:
            return False
        return hmac.compare_digest(expected, token)

    def check_session_token(self, session, token):
        """查询对端候选/放弃会话：任一角色 token 都证明是本会话参与者。"""
        if not token:
            return False
        with self.lock:
            expected = [self.tokens.get((session, role)) for role in (ROLE_SENDER, ROLE_RECEIVER)]
        return any(item and hmac.compare_digest(item, token) for item in expected)


STORE = Store()


def parse_message(body):
    """只解析信令头与码哈希；候选载荷保持不透明，服务端不解释 IP/端口语义。"""
    if len(body) < 25 or body[:4] != MAGIC or body[4] != VERSION:
        return None
    type_code = body[5] & 0xFF
    role = body[6] & 0xFF
    session = body[8:8 + SESSION_BYTES]
    hash_length = body[24] & 0xFF
    if hash_length not in (0, 8) or len(body) < 25 + hash_length:
        return None
    return {
        "type": type_code,
        "role": role,
        "session": session,
        "hash": body[25:25 + hash_length],
    }


def matched_message(session):
    body = bytearray()
    body += MAGIC
    body += bytes([VERSION, TYPE_MATCHED, ROLE_RECEIVER, 0])
    body += session
    body += bytes([0, 0, 0])  # 无码哈希、无候选、无原因
    return bytes(body)


def new_session_id():
    return os.urandom(SESSION_BYTES)


class LocalThreadingHTTPServer(ThreadingHTTPServer):
    """跳过 HTTPServer 默认的 getfqdn 反查。

    离线/受限网络里 getfqdn("127.0.0.1") 可能卡住几十秒，测试就表现为
    「服务进程活着但一直没监听」。服务端不需要 FQDN，直接用绑定地址即可。
    """

    def server_bind(self):
        socketserver.TCPServer.server_bind(self)
        host, port = self.server_address[:2]
        self.server_name = host
        self.server_port = port


class Handler(BaseHTTPRequestHandler):
    server_version = "AirMirrorSignal/1"
    # ThreadingHTTPServer 每个请求一条线程：连上不发字节的客户端会永久占住一条线程。
    # 信令请求体只有几百字节，15 秒足够；超时由 BaseHTTPRequestHandler 自行收口并关连接。
    timeout = 15

    def log_message(self, fmt, *args):
        # 只记方法/路径与错误原因，不记请求体；码哈希与候选地址也不进日志。
        # 读请求行就超时的连接没有 command/path，直接取值会抛 AttributeError 把日志本身弄挂。
        command = getattr(self, "command", None) or "-"
        # 只记路由，不记 query/request-line：候选查询 URL 里带 sessionId，反代会长期留存
        path = (getattr(self, "path", None) or "-").split("?", 1)[0]
        print("[%s] %s" % (command, path), flush=True)

    def reply(self, code, body=b"", headers=None):
        self.send_response(code)
        self.send_header("Content-Type", "application/octet-stream")
        self.send_header("Content-Length", str(len(body)))
        for name, value in (headers or {}).items():
            self.send_header(name, value)
        self.end_headers()
        if body:
            self.wfile.write(body)

    def read_body(self):
        length = int(self.headers.get("Content-Length", "0") or "0")
        if length <= 0 or length > 4096:
            return b""
        return self.rfile.read(length)

    def deny(self):
        with STORE.lock:
            STORE.auth_denied += 1
        print("[AUTH] candidates rejected without session capability token", flush=True)
        return self.reply(403)

    def do_POST(self):
        STORE.prune()
        path = self.path.split("?", 1)[0]
        body = self.read_body()
        message = parse_message(body)
        if path == "/v1/match":
            if message is None:
                return self.reply(400)
            return self.handle_match(message)
        if path == "/v1/candidates":
            if message is None or message["type"] != TYPE_CANDIDATES:
                return self.reply(400)
            session = message["session"].hex()
            if not STORE.check_token(session, message["role"], self.headers.get("X-AirMirror-Session-Token")):
                return self.deny()
            with STORE.lock:
                if session not in STORE.sessions:
                    return self.reply(404)
                STORE.candidates[(session, message["role"])] = body
            return self.reply(200)
        if path == "/v1/abort":
            if message is not None:
                session = message["session"].hex()
                if not STORE.check_session_token(session, self.headers.get("X-AirMirror-Session-Token")):
                    return self.deny()
                with STORE.lock:
                    STORE.sessions.pop(session, None)
                    for role in (ROLE_SENDER, ROLE_RECEIVER):
                        STORE.candidates.pop((session, role), None)
            return self.reply(200)
        return self.reply(404)

    def handle_match(self, message):
        code_hash = message["hash"]
        if message["role"] == ROLE_RECEIVER:
            if not code_hash:
                return self.reply(400)
            session = new_session_id()
            key = code_hash.hex()
            with STORE.lock:
                STORE.waiting[key] = (session, now())
                STORE.sessions[session.hex()] = now()
            token = STORE.issue_token(session.hex(), ROLE_RECEIVER)
            return self.reply(200, matched_message(session), {"X-AirMirror-Session-Token": token})
        if message["role"] == ROLE_SENDER:
            key = code_hash.hex()
            with STORE.lock:
                # 一次配对：取走即失效，避免两个发送端复用同一会话抢同一条隧道
                found = STORE.waiting.pop(key, None)
            if not found:
                # 202 表示「大屏还没登记这个码」，客户端按正常等待继续轮询
                return self.reply(202)
            session = found[0].hex()
            token = STORE.issue_token(session, ROLE_SENDER)
            return self.reply(200, matched_message(found[0]), {"X-AirMirror-Session-Token": token})
        return self.reply(400)

    def do_GET(self):
        STORE.prune()
        if not self.path.startswith("/v1/candidates"):
            return self.reply(404)
        from urllib.parse import parse_qs, urlparse
        query = parse_qs(urlparse(self.path).query)
        session = (query.get("session") or [""])[0]
        try:
            role = int((query.get("role") or ["0"])[0])
        except ValueError:
            return self.reply(400)
        if not STORE.check_session_token(session, self.headers.get("X-AirMirror-Session-Token")):
            return self.deny()
        with STORE.lock:
            found = STORE.candidates.get((session, role))
        if not found:
            return self.reply(204)
        return self.reply(200, found)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--host", default="0.0.0.0")
    parser.add_argument("--port", type=int, default=8787)
    args = parser.parse_args()
    server = LocalThreadingHTTPServer((args.host, args.port), Handler)
    server.daemon_threads = True
    print("AirMirror signaling on http://%s:%d (reference only)" % (args.host, args.port), flush=True)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        server.server_close()


if __name__ == "__main__":
    main()
