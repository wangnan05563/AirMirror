import re
import statistics
import sys
from datetime import datetime


def pct(xs, p):
    if not xs:
        return None
    ys = sorted(xs)
    k = max(0, min(len(ys) - 1, int(round((p / 100.0) * (len(ys) - 1)))))
    return ys[k]


def ts(line):
    m = re.match(r"(\d\d)-(\d\d) (\d\d):(\d\d):(\d\d\.\d+)", line)
    if not m:
        return None
    mo, d, h, mi, s = m.groups()
    return datetime(2026, int(mo), int(d), int(h), int(mi), int(float(s)))


def analyze(path):
    text = open(path, encoding="utf-8", errors="replace").read()
    rows, times, pts = [], [], []
    for line in text.splitlines():
        m = re.search(r"缓冲 (\d+)ms.*?钟领先发声=(\d+|UNKNOWN)ms.*?欠载=(\d+)", line)
        if m and m.group(2) != "UNKNOWN":
            rows.append((int(m.group(2)), int(m.group(1)), int(m.group(3))))
            t = ts(line)
            if t:
                times.append(t)
        m2 = re.search(r"画面PTS (\d+)ms 音频时钟 (\d+)ms", line)
        if m2:
            pts.append((int(m2.group(1)), int(m2.group(2))))

    leads = [r[0] for r in rows]
    bufs = [r[1] for r in rows]
    ur = [r[2] for r in rows]
    corr = None
    if len(rows) > 2:
        ml, mb = statistics.mean(leads), statistics.mean(bufs)
        num = sum((a - ml) * (b - mb) for a, b in zip(leads, bufs))
        den = (sum((a - ml) ** 2 for a in leads) * sum((b - mb) ** 2 for b in bufs)) ** 0.5
        corr = num / den if den else None
    duration = (max(times) - min(times)).total_seconds() if len(times) > 1 else None
    if pts and len(pts) > 1:
        duration = (pts[-1][0] - pts[0][0]) / 1000.0
    last = None
    for line in text.splitlines():
        m = re.search(r"received=(\d+) decoded=(\d+) rendered=(\d+).*?音帧 (\d+)/已播 (\d+)", line)
        if m:
            last = tuple(int(x) for x in m.groups())

    print(path)
    print("samples", len(rows), "duration_s", None if duration is None else round(duration, 1))
    if leads:
        print("lead p50", pct(leads, 50), "p90", pct(leads, 90), "max", max(leads),
              "min", min(leads), "mean", round(statistics.mean(leads), 1))
        print("buffer p50", pct(bufs, 50), "p90", pct(bufs, 90), "max", max(bufs),
              "min", min(bufs), "mean", round(statistics.mean(bufs), 1))
    if ur:
        d = ur[-1] - ur[0]
        print("underrun first", ur[0], "last", ur[-1], "delta", d,
              "per_s", None if not duration else round(d / duration, 2),
              "per_min", None if not duration else round(d / duration * 60, 1))
    if last:
        print("received decoded rendered audio_frames audio_played =", last)
        if last[0]:
            print("rendered/received", round(last[2] / last[0], 4))
    if pts:
        print("video_pts_range_ms", pts[0][0], pts[-1][0], "span", pts[-1][0] - pts[0][0])
    print("corr(lead,buffer)", None if corr is None else round(corr, 3))
    for key, pat in [
        ("audio_up", "audio pipeline up"),
        ("lowlatency_rejected", "low-latency mode rejected"),
        ("track_rejected", "audio track rejected"),
        ("queue_full", "audio queue full"),
        ("dropped_busy", "audio decoder busy"),
        ("audio_gone", "audio interrupted"),
        ("ceiling", "ceiling "),
        ("bandwidth", "bandwidth "),
        ("mode", "lowLatencyDefault="),
    ]:
        n = text.count(pat)
        if n:
            print(key, n)
    drift = [l for l in text.splitlines() if "钟领先发声" in l]
    for line in drift[:1] + drift[-1:]:
        print("DRIFT", re.sub(r"^\d\d-\d\d \d\d:\d\d:\d\d\.\d+ ", "", line))


if __name__ == "__main__":
    for p in sys.argv[1:]:
        analyze(p)
