#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Android 接收端内置 HTTP 服务压测器（BrowserCast / DLNA）。

为什么单独写：
  这两个服务跑在 Android 应用进程内（端口随机、BrowserCast 还带 5 分钟轮换的 token），
  不是常驻可部署服务，无法用固定 base_url 的 JMX 直接复跑；端口与 token 由 adb 从
  设备侧注入，本脚本只负责按注入后的地址回放并记录原始样本。

用法：
  python perf/android_http_perf.py --base-url http://127.0.0.1:18080 --scenario dlna_read \
      --threads 4 --duration 30 --label android_dlna_read_t4
  python perf/android_http_perf.py --base-url http://127.0.0.1:18081 --token abc123 \
      --scenario browser_page --threads 8 --duration 30 --label android_web_t8
"""

import argparse
import http.client
import json
import os
import statistics
import threading
import time
import urllib.parse
from datetime import datetime

SOAP_GET_TRANSPORT_INFO = (
    '<?xml version="1.0" encoding="utf-8"?>'
    '<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" '
    's:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">'
    '<s:Body><u:GetTransportInfo xmlns:u="urn:schemas-upnp-org:service:AVTransport:1"/>'
    '</s:Body></s:Envelope>'
)


class Recorder:
    FLUSH_EVERY = 1000

    def __init__(self, path):
        self.path = path
        self.lines = []
        self.lock = threading.Lock()

    def add(self, sample):
        with self.lock:
            self.lines.append(sample)
            if len(self.lines) >= self.FLUSH_EVERY:
                self.flush()

    def flush(self):
        with open(self.path, "a", encoding="utf-8") as f:
            for line in self.lines:
                f.write(json.dumps(line, ensure_ascii=False) + "\n")
        self.lines = []


def request(host, port, timeout, method, path, body=b"", headers=None, expected=(200,)):
    start = time.perf_counter()
    code = "000"
    try:
        conn = http.client.HTTPConnection(host, port, timeout=timeout)
        hdrs = {"Content-Length": str(len(body))}
        if headers:
            hdrs.update(headers)
        conn.request(method, path, body=body, headers=hdrs)
        resp = conn.getresponse()
        resp.read()
        code = str(resp.status)
        conn.close()
    except Exception:
        # 过载保护（达到 MAX_CLIENTS 后服务端直接关 socket）也走这里，记为 000，
        # 报告中单独归类为「设计内拒绝」而不是服务缺陷。
        code = "000"
    latency = (time.perf_counter() - start) * 1000.0
    return {
        "ts": time.time(),
        "iso": datetime.now().isoformat(timespec="milliseconds"),
        "code": code,
        "latency_ms": round(latency, 3),
        "expected": code in {str(c) for c in expected},
    }


def scenario_once(name, host, port, timeout, token, rec):
    if name == "dlna_read":
        rec.add(request(host, port, timeout, "GET", "/description.xml",
                        headers={"Accept": "text/xml"}))
    elif name == "dlna_scpd":
        rec.add(request(host, port, timeout, "GET", "/scpd/AVTransport.xml"))
    elif name == "dlna_soap":
        rec.add(request(host, port, timeout, "POST", "/ctl/AVTransport",
                        body=SOAP_GET_TRANSPORT_INFO.encode("utf-8"),
                        headers={"Content-Type": 'text/xml; charset="utf-8"',
                                 "SOAPAction": '"urn:schemas-upnp-org:service:AVTransport:1#GetTransportInfo"'}))
    elif name == "browser_page":
        rec.add(request(host, port, timeout, "GET", "/w/%s/" % token))
    elif name == "browser_upload":
        payload = b"perf" * 256  # 1KB，验证并发上传路径，不制造磁盘压力
        rec.add(request(host, port, timeout, "POST", "/w/%s/upload" % token, body=payload,
                        headers={"X-File-Name": "perf-%d.mp4" % (time.time() * 1000),
                                 "Content-Type": "video/mp4"}))
    else:
        raise SystemExit("unknown scenario: " + name)


def percentile(values, p):
    if not values:
        return 0.0
    ordered = sorted(values)
    idx = max(0, min(len(ordered) - 1, int(round(p / 100.0 * len(ordered) + 0.5)) - 1))
    return ordered[idx]


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--base-url", required=True)
    parser.add_argument("--token", default="")
    parser.add_argument("--scenario", required=True)
    parser.add_argument("--threads", type=int, default=1)
    parser.add_argument("--duration", type=int, default=30)
    parser.add_argument("--timeout", type=float, default=3)
    parser.add_argument("--label", required=True)
    parser.add_argument("--out-dir", default="perf/results")
    args = parser.parse_args()

    parsed = urllib.parse.urlparse(args.base_url)
    host, port = parsed.hostname, parsed.port or 80
    os.makedirs(args.out_dir, exist_ok=True)
    jsonl = os.path.join(args.out_dir, args.label + ".jsonl")
    if os.path.exists(jsonl):
        os.remove(jsonl)
    rec = Recorder(jsonl)
    deadline = time.time() + args.duration

    def worker():
        while time.time() < deadline:
            scenario_once(args.scenario, host, port, args.timeout, args.token, rec)

    ts = [threading.Thread(target=worker, daemon=True) for _ in range(args.threads)]
    for t in ts:
        t.start()
    for t in ts:
        t.join()
    rec.flush()

    rows = [json.loads(x) for x in open(jsonl, encoding="utf-8") if x.strip()]
    lat = [r["latency_ms"] for r in rows]
    err = sum(1 for r in rows if not r["expected"])
    span = max(r["ts"] for r in rows) - min(r["ts"] for r in rows) if rows else 0
    codes = {}
    for r in rows:
        codes[r["code"]] = codes.get(r["code"], 0) + 1
    lines = [
        "# AirMirror Android 内置服务压测结果：%s" % args.label,
        "",
        "| 指标 | 值 |",
        "| --- | --- |",
        "| 场景 | %s |" % args.scenario,
        "| 并发 | %d |" % args.threads,
        "| 样本数 | %d |" % len(rows),
        "| 有效时长 | %.2f s |" % span,
        "| 吞吐 | %.1f req/s |" % (len(rows) / span if span else 0),
        "| 错误率（含设计内拒绝） | %.2f%% |" % (100.0 * err / len(rows) if rows else 0),
        "| 平均延迟 | %.2f ms |" % (statistics.mean(lat) if lat else 0),
        "| P50 | %.2f ms |" % percentile(lat, 50),
        "| P95 | %.2f ms |" % percentile(lat, 95),
        "| P99 | %.2f ms |" % percentile(lat, 99),
        "",
        "响应码分布：" + "，".join("%s=%d" % (k, v) for k, v in sorted(codes.items())),
    ]
    md = os.path.join(args.out_dir, args.label + ".md")
    open(md, "w", encoding="utf-8").write("\n".join(lines) + "\n")
    print("\n".join(lines))


if __name__ == "__main__":
    main()
