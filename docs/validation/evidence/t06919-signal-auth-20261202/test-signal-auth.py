#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""T06919 信令会话鉴权冒烟：不依赖 Android/手机，直接按线协议打服务端。

用法：python scripts/test-signal-auth.py
退出码 0 表示：配对回执下发 token；无 token/错 token 的候选查询与上报回 403；
日志里既没有 sessionId，也没有候选内网地址。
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


def main():
    port = free_port()
    base = "http://127.0.0.1:%d" % port
    log_path = os.path.join(tempfile.mkdtemp(prefix="signal-auth-"), "server.log")
    log_file = open(log_path, "w", encoding="utf-8")
    server = subprocess.Popen(
        [sys.executable, SERVER, "--host", "127.0.0.1", "--port", str(port)],
        stdout=log_file,
        stderr=subprocess.STDOUT,
    )
    try:
        for _ in range(50):
            try:
                get(base + "/v1/candidates?session=00&role=1")
                break
            except Exception:
                time.sleep(0.1)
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
        assert status == 403, status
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

        status, _, _ = post(base + "/v1/abort", message(ABORT, SENDER, session=session), sender_token)
        assert status == 200, status

        log_file.flush()
        with open(log_path, encoding="utf-8") as handle:
            log = handle.read()
        assert session_hex not in log, "sessionId 出现在日志"
        assert host not in log, "候选地址出现在日志"
        print("PASS signaling auth smoke: token=%s log=%s" % (sender_token[:8] + "...", log_path))
    finally:
        server.terminate()
        server.wait(timeout=5)
        log_file.close()


if __name__ == "__main__":
    main()



