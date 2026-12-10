#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""AirMirror 跨网参考信令服务（PRD FS-04 第 3 步）。

职责只有一件事：按投屏码哈希把发送端与接收端配到一起，并在会话内转发两端的候选地址。
媒体不经过这里——这是 Q-4「不自建中继」的边界：服务端只看到 8 字节码哈希与候选地址，
看不到投屏码原文、画面、音频或文件名。

部署：默认监听 0.0.0.0:8787，Android 端在「跨网信令」设置里填 http://<主机>:8787。
生产使用必须放在 TLS 反向代理之后，并对公网做限流。

鉴权：配对成功的 200 回执通过 X-AirMirror-Session-Token 下发 128 位一次性会话 token；
候选上报必须带「本角色」的 token，候选查询/放弃可带任一角色 token，缺失或不匹配一律 403。
访问日志只记方法+路由，不记 query/请求行，避免 sessionId 与候选地址进入日志。

用法：python scripts/signal-server.py --host 0.0.0.0 --port 8787
协议：与 app/src/main/java/.../crossnet/CrossNetProtocol.kt 保持一致。
"""
import argparse
import hashlib
import hmac
import json
import logging
import logging.handlers
import os
import queue
import socketserver
import sys
import threading
import time
from concurrent.futures import ThreadPoolExecutor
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

# 定时清理间隔：请求路径不再做全量扫描，避免会话越多单请求固定成本越高
PRUNE_INTERVAL_SECONDS = 5
# 等待登记与活跃会话的硬上限：满了先清过期项，仍满则回 503，防止内存随 RPS×TTL 无界增长
MAX_WAITING = 10000
MAX_SESSIONS = 20000
# 固定工作线程与排队上限：超过「池 + 队列」总容量的连接立即 503，不再无限建线程
MAX_WORKERS = 64
MAX_QUEUE = 128


def setup_logging():
    """访问日志由后台线程落盘，请求线程不再被同步 stdout 写入拖住。"""
    log_queue = queue.Queue()
    logger = logging.getLogger("airmirror.signal")
    logger.setLevel(logging.INFO)
    logger.propagate = False
    logger.addHandler(logging.handlers.QueueHandler(log_queue))
    stream = logging.StreamHandler(sys.stdout)
    stream.setFormatter(logging.Formatter("%(message)s"))
    listener = logging.handlers.QueueListener(log_queue, stream, respect_handler_level=True)
    listener.start()
    return logger, listener


LOGGER, LOG_LISTENER = setup_logging()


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

    def _prune_locked(self, cutoff):
        for key in [k for k, (_, created) in self.waiting.items() if created < cutoff]:
            self.waiting.pop(key, None)
        for key in [k for k, created in self.sessions.items() if created < cutoff]:
            self.sessions.pop(key, None)
            for role in (ROLE_SENDER, ROLE_RECEIVER):
                self.candidates.pop((key, role), None)
                self.tokens.pop((key, role), None)

    def prune(self):
        with self.lock:
            self._prune_locked(now() - SESSION_TTL_SECONDS)

    def register_receiver(self, key, session):
        """登记接收端会话；容量满返回 False，由调用方回 503。

        容量检查与过期清理放在同一次持锁内：否则队列里全是过期项时也会拒绝新登记。
        """
        created = now()
        cutoff = created - SESSION_TTL_SECONDS
        with self.lock:
            if len(self.waiting) >= MAX_WAITING or len(self.sessions) >= MAX_SESSIONS:
                self._prune_locked(cutoff)
            if len(self.waiting) >= MAX_WAITING or len(self.sessions) >= MAX_SESSIONS:
                return False
            self.waiting[key] = (session, created)
            self.sessions[session.hex()] = created
            return True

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
    """固定工作线程池 + 有界排队，替代「每请求一条线程」。

    线程池保证并发上限可预期；「池 + 队列」也满时直接回 503，而不是继续 accept 后无限堆线程。
    同时跳过 HTTPServer 默认的 getfqdn 反查：离线/受限网络里 getfqdn 可能卡住几十秒。
    """

    def __init__(self, *args, **kwargs):
        super().__init__(*args, **kwargs)
        self._pool = ThreadPoolExecutor(max_workers=MAX_WORKERS, thread_name_prefix="signal")
        self._slots = threading.BoundedSemaphore(MAX_WORKERS + MAX_QUEUE)

    def process_request(self, request, client_address):
        if not self._slots.acquire(blocking=False):
            self._reject_overloaded(request)
            return
        self._pool.submit(self._serve, request, client_address)

    def _serve(self, request, client_address):
        try:
            self.finish_request(request, client_address)
        except Exception:
            self.handle_error(request, client_address)
        finally:
            self.shutdown_request(request)
            self._slots.release()

    def _reject_overloaded(self, request):
        try:
            request.sendall(
                b"HTTP/1.1 503 Service Unavailable\r\n"
                b"Content-Length: 0\r\n"
                b"Retry-After: 1\r\n"
                b"Connection: close\r\n\r\n"
            )
        except OSError:
            pass
        finally:
            self.shutdown_request(request)

    def server_bind(self):
        socketserver.TCPServer.server_bind(self)
        host, port = self.server_address[:2]
        self.server_name = host
        self.server_port = port

    def server_close(self):
        self._pool.shutdown(wait=False)
        super().server_close()


class Handler(BaseHTTPRequestHandler):
    server_version = "AirMirrorSignal/1"
    # 客户端按 400ms 轮询；HTTP/1.0 的短连接会让每次轮询都付出一次 TCP 握手 +
    # 一条服务端线程，实测 4 并发后吞吐就不再增长。HTTP/1.1 + 正确的 Content-Length
    # 允许连接复用；空闲连接由 timeout 兜底回收，不会无限占线程。
    protocol_version = "HTTP/1.1"
    # ThreadingHTTPServer 每个请求一条线程：连上不发字节的客户端会永久占住一条线程。
    # 信令请求体只有几百字节，15 秒足够；超时由 BaseHTTPRequestHandler 自行收口并关连接。
    timeout = 15

    def log_message(self, fmt, *args):
        # 只记方法/路径与错误原因，不记请求体；码哈希与候选地址也不进日志。
        # 读请求行就超时的连接没有 command/path，直接取值会抛 AttributeError 把日志本身弄挂。
        command = getattr(self, "command", None) or "-"
        # 只记路由，不记 query：候选查询 URL 里曾带 sessionId，反代/访问日志会长期留存
        path = (getattr(self, "path", None) or "-").split("?", 1)[0]
        # 不落 fmt/args：BaseHTTPRequestHandler 的 args 含完整 request-line（带 query），
        # 会把 sessionId 重新写回日志。
        LOGGER.info("[%s] %s", command, path)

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
        LOGGER.warning("[AUTH] candidates rejected without session capability token")
        return self.reply(403)

    def do_POST(self):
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
            # 容量满时回 503：客户端按「连续失败」收口，比把内存撑爆或静默丢会话更可预期
            if not STORE.register_receiver(code_hash.hex(), session):
                return self.reply(503, headers={"Retry-After": "1"})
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


def prune_loop():
    """定时清理过期会话：把「随会话数增长的单请求成本」移出请求路径。"""
    while True:
        time.sleep(PRUNE_INTERVAL_SECONDS)
        try:
            STORE.prune()
        except Exception:
            LOGGER.exception("prune failed")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--host", default="0.0.0.0")
    parser.add_argument("--port", type=int, default=8787)
    args = parser.parse_args()
    threading.Thread(target=prune_loop, name="signal-prune", daemon=True).start()
    server = LocalThreadingHTTPServer((args.host, args.port), Handler)
    server.daemon_threads = True
    print("AirMirror signaling on http://%s:%d (reference only)" % (args.host, args.port), flush=True)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        server.server_close()
        LOG_LISTENER.stop()


if __name__ == "__main__":
    main()

