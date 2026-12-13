#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""T06919 信令会话鉴权冒烟：不依赖 Android/手机，直接按线协议打服务端。

覆盖两种模式：
1) 默认（兼容）模式：旧客户端不带 token、但会话存在时仍可上报/查询候选，放行计入 legacy_auth；
   带错 token 一律 403。
2) --require-token（严格）模式：任何不带 token 的候选上报/查询都回 403。

另覆盖：请求体超限不再「读一半就返回」，而是 413 + 关连接（避免 keep-alive 串包）。
两种模式都校验：日志里既没有 sessionId，也没有候选内网地址。

用法：python scripts/test-signal-auth.py
退出码 0 表示全部通过。
"""
import os
import socket
import subprocess
import sys
import tempfile
import time
import urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))
SERVER = os.path.join(HERE, "signal-server.py")
TOKEN_HEADER = "X-AirMirror-Session-Token"
MAGIC = b"AMCX"
VERSION = 1
MATCH, MATCHED, CANDIDATES, ABORT = 1, 2, 3, 5
SENDER, RECEIVER = 1, 2


def free_port():
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


def message(type_code, role, session=b"\0" * 16, code_hash=b"", candidates=()):
    body = bytearray(MAGIC)
    body += bytes([VERSION, type_code, role, 0])
    body += session
    body += bytes([len(code_hash)] + list(code_hash))
    body += bytes([len(candidates)])
    for host, port in candidates:
        # CandidateKind=HOST(0) + IPv4 + port + 明文标记
        body += bytes([0, 4]) + bytes(int(part) for part in host.split(".")) + port.to_bytes(2, "big") + b"\x00"
    return bytes(body)


def post(url, body, token=None):
    headers = {"Content-Type": "application/octet-stream"}
    if token:
        headers[TOKEN_HEADER] = token
    request = urllib.request.Request(url, data=body, headers=headers, method="POST")
    try:
        with urllib.request.urlopen(request, timeout=3) as response:
            return response.status, response.read(), response.headers.get(TOKEN_HEADER)
    except urllib.error.HTTPError as error:
        return error.code, error.read(), error.headers.get(TOKEN_HEADER)


def get(url, token=None):
    headers = {}
    if token:
        headers[TOKEN_HEADER] = token
    request = urllib.request.Request(url, headers=headers, method="GET")
    try:
        with urllib.request.urlopen(request, timeout=3) as response:
            return response.status, response.read()
    except urllib.error.HTTPError as error:
        return error.code, error.read()


def oversized_body_is_rejected(port):
    """超限请求体：必须回 413，并且服务端主动关连接（不把剩余 body 当下一请求）。"""
    with socket.create_connection(("127.0.0.1", port), timeout=3) as client:
        client.sendall(
            b"POST /v1/match HTTP/1.1\r\n"
            b"Host: localhost\r\n"
            b"Content-Length: 5000\r\n"
            b"\r\n" + b"A" * 32
        )
        line = client.recv(256).decode("latin-1")
    assert " 413 " in line.splitlines()[0], line
    return line.splitlines()[0].strip()


def exercise(port, base, strict):
    code = bytes(range(8))
    status, body, receiver_token = post(base + "/v1/match", message(MATCH, RECEIVER, code_hash=code))
    assert status == 200 and body and receiver_token, (status, receiver_token)
    status, _, sender_token = post(base + "/v1/match", message(MATCH, SENDER, code_hash=code))
    assert status == 200 and sender_token, (status, sender_token)
    session = body[8:24]
    session_hex = session.hex()

    host, host_port = "198.51.100.7", 4567
    status, _, _ = post(
        base + "/v1/candidates",
        message(CANDIDATES, SENDER, session=session, candidates=[(host, host_port)]),
        sender_token,
    )
    assert status == 200, status

    status, body = get(base + "/v1/candidates?session=%s&role=%d" % (session_hex, SENDER), sender_token)
    assert status == 200 and body and bytes([198, 51, 100, 7]) in body, status

    status, _ = get(base + "/v1/candidates?session=%s&role=%d" % (session_hex, SENDER))
    if strict:
        assert status == 403, status
        status, _, _ = post(
            base + "/v1/candidates",
            message(CANDIDATES, SENDER, session=session, candidates=[(host, host_port)]),
        )
        assert status == 403, status
    else:
        # 兼容模式：旧客户端没有 token，只要会话存在就放行（与加固前语义一致）
        assert status == 200, status
        status, _, _ = post(
            base + "/v1/candidates",
            message(CANDIDATES, SENDER, session=session, candidates=[(host, host_port)]),
        )
        assert status == 200, status

    status, _ = get(
        base + "/v1/candidates?session=%s&role=%d" % (session_hex, SENDER),
        "0" * 32,
    )
    assert status == 403, status
    status, _, _ = post(
        base + "/v1/candidates",
        message(CANDIDATES, SENDER, session=session, candidates=[(host, host_port)]),
        "0" * 32,
    )
    assert status == 403, status

    reject_line = oversized_body_is_rejected(port)

    status, _, _ = post(base + "/v1/abort", message(ABORT, SENDER, session=session), sender_token)
    assert status == 200, status
    # M4：abort 必须同时回收 token，否则已放弃会话的凭据仍被 check_session_token 认合法
    status, _ = get(base + "/v1/candidates?session=%s&role=%d" % (session_hex, SENDER), sender_token)
    assert status == 403, status
    return session_hex, host, reject_line


def run_mode(strict):
    port = free_port()
    base = "http://127.0.0.1:%d" % port
    log_path = os.path.join(tempfile.mkdtemp(prefix="signal-auth-"), "server.log")
    log_file = open(log_path, "w", encoding="utf-8")
    args = [sys.executable, SERVER, "--host", "127.0.0.1", "--port", str(port)]
    if strict:
        args.append("--require-token")
    server = subprocess.Popen(args, stdout=log_file, stderr=subprocess.STDOUT)
    try:
        for _ in range(50):
            try:
                get(base + "/v1/candidates?session=00&role=1")
                break
            except Exception:
                time.sleep(0.1)
        session_hex, host, reject_line = exercise(port, base, strict)

        log_file.flush()
        with open(log_path, encoding="utf-8") as handle:
            log = handle.read()
        assert session_hex not in log, "sessionId 出现在日志"
        assert host not in log, "候选地址出现在日志"
        return session_hex, log_path, reject_line
    finally:
        server.terminate()
        server.wait(timeout=5)
        log_file.close()


def main():
    session_hex, log_path, reject_line = run_mode(strict=False)
    print("PASS legacy mode: session=%s... log=%s (%s)" % (session_hex[:8], log_path, reject_line))
    run_mode(strict=True)
    print("PASS strict mode (--require-token): no-token candidates -> 403")


if __name__ == "__main__":
    main()
