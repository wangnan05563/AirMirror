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
# 固定工作线程：HTTP/1.1 keep-alive 下每条连接会长期独占一个 worker（不是每个请求一个），
# 所以这个数就是「同时在线客户端」的上限——必须按预期并发规模配，而不是随手给个小值。
# 因此不再设排队：排队中的连接既不服务又占着 socket，不如立刻 503 让客户端退避重试。
MAX_WORKERS = 128
# 兼容开关：旧客户端不带 X-AirMirror-Session-Token 时，默认仍按「会话存在」放行，
# 避免服务端先上线就把老 APK 的整条跨网链路打成 403。需要严格时用 --require-token 打开。
STRICT_TOKEN = False
# 请求体硬上限：信令消息本身只有几十字节，超过它的一律按超限关连接（见 read_body）。
MAX_BODY_BYTES = 4096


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
        self.legacy_auth = 0   # 无 token 但会话存在（旧客户端）的放行次数

    def has_session(self, session):
        with self.lock:
            return session in self.sessions

    def note_legacy_auth(self):
        """兼容放行只计数：用来判断旧客户端还有多少，方便决定何时开严格模式。"""
        with self.lock:
            self.legacy_auth += 1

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
    """固定工作线程池，替代「每请求一条线程」。

    HTTP/1.1 keep-alive 让一条连接长期占用一个 worker，所以「worker 数 == 同时在线连接数上限」：
    超过就直接回 503，不做排队——排队的连接既不服务又占着 fd，客户端等 2s 只会白超时。
    同时跳过 HTTPServer 默认的 getfqdn 反查：离线/受限网络里 getfqdn 可能卡住几十秒。
    """

    def __init__(self, *args, **kwargs):
        super().__init__(*args, **kwargs)
        self._pool = ThreadPoolExecutor(max_workers=MAX_WORKERS, thread_name_prefix="signal")
        self._slots = threading.BoundedSemaphore(MAX_WORKERS)

    def process_request(self, request, client_address):
        if not self._slots.acquire(blocking=False):
            self._reject_overloaded(request)
            return
        try:
            self._pool.submit(self._serve, request, client_address)
        except RuntimeError:
            # 池已在收尾（进程退出中）：不再对外承诺，直接收口并归还名额
            self._slots.release()
            self.shutdown_request(request)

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
    # 允许连接复用。
    protocol_version = "HTTP/1.1"
    # 关键：keep-alive 期间这条连接会一直占用 worker，所以 idle 超时必须短。
    # 过去沿用 15s，等于「客户端停投 15s 才释放线程」，64 个 worker 很容易被占满。
    # 5s 足够覆盖 400ms 轮询的正常抖动，也能在进程退出时迅速收口。
    timeout = 5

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
        """读请求体；超限或头部非法时返回 None 表示「这条连接必须关掉」。

        不能像旧实现那样「超限就返回 b''」：HTTP/1.1 keep-alive 下未消费的 body 会留在
        socket 里，被当成本连接的下一条请求首行（轻则 400，反代场景可被拼成请求走私）。
        """
        try:
            length = int(self.headers.get("Content-Length", "0") or "0")
        except ValueError:
            self.close_connection = True
            return None
        if length < 0:
            self.close_connection = True
            return None
        if length == 0:
            return b""
        if length > MAX_BODY_BYTES:
            self.close_connection = True
            return None
        return self.rfile.read(length)

    def deny(self):
        with STORE.lock:
            STORE.auth_denied += 1
        LOGGER.warning("[AUTH] candidates rejected without session capability token")
        return self.reply(403)

    def _legacy_ok(self, session, token):
        """旧客户端不带 token 时按「会话存在」放行——与本次加固之前的语义一致。

        会话 id 是 16 字节随机值，知道它就等于持有凭据；严格模式用 --require-token 打开。
        放行次数单独计数，便于判断什么时候可以要求全量升级。
        """
        if STRICT_TOKEN or token or not session:
            return False
        if not STORE.has_session(session):
            return False
        STORE.note_legacy_auth()
        return True

    def auth_candidates(self, session, role, token):
        return STORE.check_token(session, role, token) or self._legacy_ok(session, token)

    def auth_session(self, session, token):
        return STORE.check_session_token(session, token) or self._legacy_ok(session, token)

    def do_POST(self):
        path = self.path.split("?", 1)[0]
        body = self.read_body()
        if body is None:
            # 超限/畸形 body：这条连接已标记为关，回 413 并带 Connection: close 明说原因
            return self.reply(413, headers={"Connection": "close"})
        message = parse_message(body)
        if path == "/v1/match":
            if message is None:
                return self.reply(400)
            return self.handle_match(message)
        if path == "/v1/candidates":
            if message is None or message["type"] != TYPE_CANDIDATES:
                return self.reply(400)
            session = message["session"].hex()
            token = self.headers.get("X-AirMirror-Session-Token")
            if not self.auth_candidates(session, message["role"], token):
                return self.deny()
            with STORE.lock:
                if session not in STORE.sessions:
                    return self.reply(404)
                STORE.candidates[(session, message["role"])] = body
            return self.reply(200)
        if path == "/v1/abort":
            if message is not None:
                session = message["session"].hex()
                if not self.auth_session(session, self.headers.get("X-AirMirror-Session-Token")):
                    return self.deny()
                with STORE.lock:
                    STORE.sessions.pop(session, None)
                    for role in (ROLE_SENDER, ROLE_RECEIVER):
                        STORE.candidates.pop((session, role), None)
                        # token 必须一起回收：只删会话会让 tokens 永久残留，
                        # 而且已放弃会话的 token 仍会被 check_session_token 认作合法。
                        STORE.tokens.pop((session, role), None)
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
        if not self.auth_session(session, self.headers.get("X-AirMirror-Session-Token")):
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
    global MAX_WORKERS, STRICT_TOKEN
    parser = argparse.ArgumentParser()
    parser.add_argument("--host", default="0.0.0.0")
    parser.add_argument("--port", type=int, default=8787)
    parser.add_argument(
        "--workers",
        type=int,
        default=MAX_WORKERS,
        help="并发连接上限（HTTP/1.1 下一条 keep-alive 连接独占一个线程，按在线客户端规模配）",
    )
    parser.add_argument(
        "--idle-timeout",
        type=int,
        default=Handler.timeout,
        help="keep-alive 空闲多少秒后释放连接（必须显著小于客户端重连周期造成的堆积）",
    )
    parser.add_argument(
        "--require-token",
        action="store_true",
        help="严格模式：候选上报/查询必须带会话 token，不再兼容旧客户端",
    )
    args = parser.parse_args()
    MAX_WORKERS = max(1, args.workers)
    STRICT_TOKEN = args.require_token
    Handler.timeout = max(1, args.idle_timeout)
    threading.Thread(target=prune_loop, name="signal-prune", daemon=True).start()
    server = LocalThreadingHTTPServer((args.host, args.port), Handler)
    server.daemon_threads = True
    print(
        "AirMirror signaling on http://%s:%d (reference only, workers=%d, idle=%ss, strict_token=%s)"
        % (args.host, args.port, MAX_WORKERS, Handler.timeout, STRICT_TOKEN),
        flush=True,
    )
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        server.server_close()
        LOG_LISTENER.stop()


if __name__ == "__main__":
    main()

