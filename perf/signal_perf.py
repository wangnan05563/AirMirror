#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""信令服务压测器（配置驱动，二进制 AMCX 协议）。

为什么不用技能自带的 JMX 回放：
  信令请求体是二进制帧（AMCX + 会话 id + 码哈希），JMX 的 HTTP Sampler 体是文本字段，
  技能文档已明确「二进制体不在解析覆盖范围内」。这里用 stdlib 等价回放，
  但沿用技能的口径：原始样本逐条落 JSONL、错误率从响应码重算、报告区分断言错误与真实缺陷。

用法：
  python perf/signal_perf.py --config perf/config.yml --scenario baseline --threads 1 --duration 30
  python perf/signal_perf.py --config perf/config.yml --scenario negative --label negative
  python perf/signal_perf.py --config perf/config.yml --report perf/results/stress_32.jsonl
"""

import argparse
import http.client
import json
import os
import random
import socket
import statistics
import threading
import time
import urllib.parse
from datetime import datetime

MAGIC = b"AMCX"
VERSION = 1
TYPE_MATCH = 1
TYPE_CANDIDATES = 3
TYPE_ABORT = 5
ROLE_SENDER = 1
ROLE_RECEIVER = 2
SESSION_BYTES = 16
CODE_HASH_BYTES = 8


def load_config(path):
    import yaml
    with open(path, "r", encoding="utf-8") as f:
        return yaml.safe_load(f) or {}


def build_body(type_code, role, session=b"\x00" * SESSION_BYTES, code_hash=b"",
               candidate_count=0, reason=0):
    """按 CrossNetProtocol.encode 的最小合法布局拼帧。

    服务端 parse_message 只读取前 25+hashLen 字节，候选与原因字段保留为 0，
    但字段顺序仍按协议写全，避免「压测体与客户端真实体不同构」导致结论失真。
    """
    if len(code_hash) not in (0, CODE_HASH_BYTES):
        raise ValueError("code hash must be 8 bytes")
    return (MAGIC
            + bytes([VERSION, type_code, role, 0])
            + session
            + bytes([len(code_hash)]) + code_hash
            + bytes([candidate_count])
            + bytes([reason]))


def session_from_reply(body):
    # MATCHED 帧：MAGIC(4) VERSION TYPE ROLE RESERVED(4) + session(16)
    if len(body) < 24 or not body.startswith(MAGIC):
        return None
    return body[8:24]


class Recorder:
    # 稳定性测试会长跑，样本不能全留在内存：按批刷盘，压测进程本身不成为被测变量
    FLUSH_EVERY = 2000

    def __init__(self, path):
        self.path = path
        self.lock = threading.Lock()
        self.lines = []

    def add(self, sample):
        with self.lock:
            self.lines.append(sample)
            if len(self.lines) >= self.FLUSH_EVERY:
                self._flush_locked()

    def _flush_locked(self):
        with open(self.path, "a", encoding="utf-8") as f:
            for line in self.lines:
                f.write(json.dumps(line, ensure_ascii=False) + "\n")
        self.lines = []

    def flush(self):
        with self.lock:
            self._flush_locked()


class Client:
    def __init__(self, base_url, timeout, keepalive, events):
        parsed = urllib.parse.urlparse(base_url)
        self.host = parsed.hostname or "127.0.0.1"
        self.port = parsed.port or 80
        self.timeout = timeout
        self.keepalive = keepalive
        self.conn = None
        self.lock = threading.Lock()
        self.events = events

    def _connection(self):
        if self.conn is None:
            self.conn = http.client.HTTPConnection(self.host, self.port, timeout=self.timeout)
        return self.conn

    def request(self, scenario, step, method, path, body=None, expected=(200,), headers=None):
        start = time.perf_counter()
        code = "000"
        detail = ""
        payload = b""
        try:
            conn = self._connection()
            hdrs = {"Content-Type": "application/octet-stream",
                    "Content-Length": str(len(body) if body else 0)}
            if not self.keepalive:
                hdrs["Connection"] = "close"
            if headers:
                hdrs.update(headers)
            conn.request(method, path, body=body or b"", headers=hdrs)
            resp = conn.getresponse()
            payload = resp.read()
            code = str(resp.status)
            detail = payload[:32].hex()
            if not self.keepalive:
                conn.close()
                self.conn = None
        except (socket.timeout, ConnectionError, OSError, http.client.HTTPException) as exc:
            detail = type(exc).__name__
            try:
                if self.conn:
                    self.conn.close()
            except Exception:
                pass
            self.conn = None
        latency_ms = (time.perf_counter() - start) * 1000.0
        sample = {
            "ts": time.time(),
            "iso": datetime.now().isoformat(timespec="milliseconds"),
            "scenario": scenario,
            "step": step,
            "method": method,
            "path": path.split("?", 1)[0],
            "code": code,
            "latency_ms": round(latency_ms, 3),
            "expected": code in {str(c) for c in expected},
            "detail": detail,
        }
        self.events.add(sample)
        return code, payload


def unique_hash():
    return os.urandom(CODE_HASH_BYTES)


def open_session(client, scenario, hash_bytes=None):
    """接收端登记，返回 session 字节；失败返回 None。"""
    h = hash_bytes or unique_hash()
    code, reply = client.request(scenario, "match_receiver", "POST", PATHS["match"],
                                 build_body(TYPE_MATCH, ROLE_RECEIVER, code_hash=h), (200,))
    if code != "200":
        return None
    session = session_from_reply(reply)
    if session is None:
        return None
    client.request(scenario, "match_sender", "POST", PATHS["match"],
                   build_body(TYPE_MATCH, ROLE_SENDER, code_hash=h), (200,))
    return session


def step_candidates(client, scenario, session, role, expect=(200, 204)):
    hex_session = session.hex()
    if role == ROLE_RECEIVER:
        client.request(scenario, "publish_candidates", "POST", PATHS["candidates"],
                       build_body(TYPE_CANDIDATES, ROLE_RECEIVER, session=session), (200,))
        # 204 = 对端还没上报候选，客户端按正常等待继续轮询（Signaling.kt awaitPeerCandidates）
        client.request(scenario, "get_candidates_peer", "GET",
                       PATHS["candidates"] + "?session=" + hex_session + "&role=1", None, expect)
    else:
        client.request(scenario, "publish_candidates", "POST", PATHS["candidates"],
                       build_body(TYPE_CANDIDATES, ROLE_SENDER, session=session), (200,))
        client.request(scenario, "get_candidates_peer", "GET",
                       PATHS["candidates"] + "?session=" + hex_session + "&role=2", None, expect)


def run_pair_flow(client):
    hash_bytes = unique_hash()
    session = open_session(client, "pair_flow", hash_bytes)
    if session is None:
        return
    step_candidates(client, "pair_flow", session, ROLE_RECEIVER)
    step_candidates(client, "pair_flow", session, ROLE_SENDER)
    client.request("pair_flow", "abort", "POST", PATHS["abort"],
                   build_body(TYPE_ABORT, ROLE_SENDER, session=session), (200,))


def run_sender_poll(client):
    client.request("sender_poll", "match_sender_poll", "POST", PATHS["match"],
                   build_body(TYPE_MATCH, ROLE_SENDER, code_hash=unique_hash()), (202,))


def run_receiver_register(client):
    client.request("receiver_register", "match_receiver", "POST", PATHS["match"],
                   build_body(TYPE_MATCH, ROLE_RECEIVER, code_hash=unique_hash()), (200,))


def run_candidates_poll(client):
    # 每个 worker 先建好会话并让对端有候选，循环拉取走 200 路径；
    # 真实的「对端还没上报」走 204，属于正常等待，不混进主指标。
    session = open_session(client, "candidates_poll")
    if session is None:
        return
    client.request("candidates_poll", "publish_candidates", "POST", PATHS["candidates"],
                   build_body(TYPE_CANDIDATES, ROLE_RECEIVER, session=session), (200,))
    client.request("candidates_poll", "get_candidates_peer", "GET",
                   PATHS["candidates"] + "?session=" + session.hex() + "&role=1", None, (200, 204))


def run_candidates_publish(client):
    session = open_session(client, "candidates_publish")
    if session is None:
        return
    client.request("candidates_publish", "publish_candidates", "POST", PATHS["candidates"],
                   build_body(TYPE_CANDIDATES, ROLE_SENDER, session=session), (200,))


SCENARIOS = {
    "pair_flow": run_pair_flow,
    "sender_poll": run_sender_poll,
    "receiver_register": run_receiver_register,
    "candidates_poll": run_candidates_poll,
    "candidates_publish": run_candidates_publish,
}


def worker(scenario, client, deadline):
    run = SCENARIOS[scenario]
    while time.time() < deadline:
        run(client)


def run_mixed(cfg, threads, duration, events, keepalive, timeout):
    weights = {k: v["weight"] for k, v in cfg["scenarios"].items() if k in SCENARIOS}
    names = list(weights)
    w = [weights[n] for n in names]
    deadline = time.time() + duration

    def one():
        client = Client(cfg["base_url"], timeout, keepalive, events)
        while time.time() < deadline:
            run = SCENARIOS[random.choices(names, weights=w, k=1)[0]]
            run(client)

    ts = [threading.Thread(target=one, daemon=True) for _ in range(threads)]
    for t in ts:
        t.start()
    for t in ts:
        t.join()


def run_negative(cfg, events, timeout):
    client = Client(cfg["base_url"], timeout, True, events)
    for check in cfg["negative_checks"]:
        body = check.get("body", "")
        if body.startswith("raw:"):
            raw = body[4:].encode("utf-8")
        else:
            raw = None
        client.request("negative", check["name"], check["method"], check["path"], raw,
                       (check["expect"],))


def percentile(values, p):
    if not values:
        return 0.0
    ordered = sorted(values)
    # 最近秩法：与技能报告口径一致
    idx = max(0, min(len(ordered) - 1, int(round(p / 100.0 * len(ordered) + 0.5)) - 1))
    return ordered[idx]


def summarize(path, out_md, label):
    # 流式聚合：soak 可产生数十万样本，全量读成 dict 列表会把压测机内存拖进结论
    total = 0
    first_ts = None
    last_ts = None
    errors = 0
    defects = 0
    codes = {}
    lat = []
    by_step = {}
    with open(path, "r", encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if not line:
                continue
            r = json.loads(line)
            total += 1
            first_ts = r["ts"] if first_ts is None else min(first_ts, r["ts"])
            last_ts = r["ts"] if last_ts is None else max(last_ts, r["ts"])
            code = r["code"]
            codes[code] = codes.get(code, 0) + 1
            if not r["expected"]:
                errors += 1
            if code == "000" or code.startswith("5"):
                defects += 1
            lat.append(r["latency_ms"])
            item = by_step.setdefault(r["step"], {"n": 0, "err": 0, "lat": []})
            item["n"] += 1
            item["lat"].append(r["latency_ms"])
            if not r["expected"]:
                item["err"] += 1
    if total == 0:
        raise SystemExit("no samples: " + path)
    span = (last_ts - first_ts) if first_ts is not None else 0
    lines = []
    lines.append("# AirMirror 信令服务压测结果：%s" % label)
    lines.append("")
    lines.append("| 指标 | 值 |")
    lines.append("| --- | --- |")
    lines.append("| 样本数 | %d |" % total)
    lines.append("| 有效时长 | %.2f s |" % span)
    lines.append("| 吞吐 | %.1f req/s |" % (total / span if span > 0 else 0))
    lines.append("| 断言错误率 | %.2f%% |" % (100.0 * errors / total))
    lines.append("| 真实缺陷率（000/5xx） | %.2f%% |" % (100.0 * defects / total))
    lines.append("| 平均延迟 | %.2f ms |" % statistics.mean(lat))
    for p in (50, 90, 95, 99):
        lines.append("| P%d | %.2f ms |" % (p, percentile(lat, p)))
    lines.append("")
    lines.append("## 分步骤")
    lines.append("")
    lines.append("| 步骤 | 样本 | 错误率 | P50 | P95 | P99 | 平均 |")
    lines.append("| --- | ---: | ---: | ---: | ---: | ---: | ---: |")
    for step, item in sorted(by_step.items()):
        vals = item["lat"]
        lines.append("| %s | %d | %.2f%% | %.2f | %.2f | %.2f | %.2f |" % (
            step, item["n"], 100.0 * item["err"] / item["n"],
            percentile(vals, 50), percentile(vals, 95), percentile(vals, 99),
            statistics.mean(vals)))
    lines.append("")
    lines.append("响应码分布：" + "，".join("%s=%d" % (k, v) for k, v in sorted(codes.items())))
    with open(out_md, "w", encoding="utf-8") as f:
        f.write("\n".join(lines) + "\n")
    print("\n".join(lines))


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--config", default="perf/config.yml")
    parser.add_argument("--scenario", default="baseline",
                        help="baseline | mixed | pair_flow | sender_poll | receiver_register | "
                             "candidates_poll | candidates_publish | negative")
    parser.add_argument("--threads", type=int, default=1)
    parser.add_argument("--duration", type=int, default=30)
    parser.add_argument("--keepalive", action="store_true", default=None)
    parser.add_argument("--no-keepalive", dest="keepalive", action="store_false")
    parser.add_argument("--label", default="")
    parser.add_argument("--base-url", default="", help="覆盖配置中的 base_url（对照实验用）")
    parser.add_argument("--report", default="", help="仅聚合已有 JSONL，不发起请求")
    args = parser.parse_args()

    global PATHS
    config = load_config(args.config)
    cfg = config["signal_perf"]
    if args.base_url:
        cfg["base_url"] = args.base_url
    PATHS = cfg["paths"]
    timeout = cfg.get("timeout_sec", 2)
    keepalive = cfg.get("keepalive", True) if args.keepalive is None else args.keepalive
    label = args.label or args.scenario

    if args.report:
        out_md = os.path.splitext(args.report)[0] + ".md"
        summarize(args.report, out_md, label)
        return

    out_dir = os.path.join(config["report"]["output_dir"])
    os.makedirs(out_dir, exist_ok=True)
    jsonl = os.path.join(out_dir, "%s.jsonl" % label)
    if os.path.exists(jsonl):
        os.remove(jsonl)  # 同名重跑必须清空，避免与历史样本拼接
    events = Recorder(jsonl)

    started = time.time()
    if args.scenario == "negative":
        run_negative(cfg, events, timeout)
    elif args.scenario == "mixed":
        run_mixed(cfg, args.threads, args.duration, events, keepalive, timeout)
    else:
        deadline = time.time() + args.duration
        ts = [threading.Thread(target=worker, args=(args.scenario,
                                                    Client(cfg["base_url"], timeout, keepalive, events),
                                                    deadline), daemon=True)
              for _ in range(args.threads)]
        for t in ts:
            t.start()
        for t in ts:
            t.join()
    events.flush()
    elapsed = time.time() - started
    out_md = os.path.join(out_dir, "%s.md" % label)
    summarize(jsonl, out_md, label)
    print("elapsed=%.1fs file=%s" % (elapsed, jsonl))


if __name__ == "__main__":
    PATHS = {}
    main()
