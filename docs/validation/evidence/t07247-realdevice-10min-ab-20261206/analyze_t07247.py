import csv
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


def corr(xs, ys):
    if len(xs) < 3:
        return None
    mx, my = statistics.mean(xs), statistics.mean(ys)
    num = sum((a - mx) * (b - my) for a, b in zip(xs, ys))
    den = (sum((a - mx) ** 2 for a in xs) * sum((b - my) ** 2 for b in ys)) ** 0.5
    return num / den if den else None


def max_run(xs, pred):
    best = cur = 0
    for x in xs:
        cur = cur + 1 if pred(x) else 0
        best = max(best, cur)
    return best


def analyze(path):
    text = open(path, encoding="utf-8", errors="replace").read()
    rows, times, pts = [], [], []
    audio_frames = []
    csv_rows = []
    for line in text.splitlines():
        m = re.search(r"缓冲 (\d+)ms.*?钟领先发声=(\d+)ms.*?对耳=(-?\d+)ms 欠载=(\d+) -> (\S+)", line)
        if m:
            rows.append((int(m.group(2)), int(m.group(1)), int(m.group(3)), int(m.group(4)), m.group(5)))
            t = ts(line)
            if t:
                times.append(t)
            mpts = re.search(r"画面PTS (-?\d+)ms 音频时钟 (-?\d+)ms", line)
            csv_rows.append((
                line[:18],
                mpts.group(1) if mpts else "",
                mpts.group(2) if mpts else "",
                m.group(2), m.group(1), m.group(3), m.group(4), m.group(5).split("/")[0],
            ))
        m2 = re.search(r"画面PTS (\d+)ms 音频时钟 (\d+)ms", line)
        if m2:
            pts.append((int(m2.group(1)), int(m2.group(2))))
        m3 = re.search(r"音帧 (\d+)/已播 (\d+)", line)
        if m3:
            audio_frames.append((int(m3.group(1)), int(m3.group(2))))

    leads = [r[0] for r in rows]
    bufs = [r[1] for r in rows]
    ears = [r[2] for r in rows]
    ur = [r[3] for r in rows]
    states = [r[4] for r in rows]

    duration = None
    if pts and len(pts) > 1:
        duration = (pts[-1][0] - pts[0][0]) / 1000.0
    wall = (max(times) - min(times)).total_seconds() if len(times) > 1 else None

    last = None
    for line in text.splitlines():
        m = re.search(r"received=(\d+) decoded=(\d+) rendered=(\d+).*?音帧 (\d+)/已播 (\d+)", line)
        if m:
            last = tuple(int(x) for x in m.groups())

    print(path)
    print("samples", len(rows), "wall_s", None if wall is None else round(wall, 1),
          "media_pts_s", None if duration is None else round(duration, 1))
    if leads:
        print("lead p50/p90/max", pct(leads, 50), pct(leads, 90), max(leads),
              "mean", round(statistics.mean(leads), 1))
        print("buffer p50/p90/max", pct(bufs, 50), pct(bufs, 90), max(bufs),
              "mean", round(statistics.mean(bufs), 1))
    if ears:
        ae = [abs(x) for x in ears]
        print("ear_abs p50/p90/max", pct(ae, 50), pct(ae, 90), max(ae),
              "ear_signed p50/p90/min/max", pct(ears, 50), pct(ears, 90), min(ears), max(ears))
        print("ear_over_300", sum(1 for x in ae if x > 300),
              "max_consecutive_over_300", max_run(ae, lambda x: x > 300),
              "over_100", sum(1 for x in ae if x > 100))
    if ur:
        d = ur[-1] - ur[0]
        print("underrun first/last/delta", ur[0], ur[-1], d,
              "per_s", None if not duration else round(d / duration, 2),
              "per_min", None if not duration else round(d / duration * 60, 1))
    if last:
        print("received decoded rendered audio_frames audio_played =", last)
        if last[0]:
            print("rendered/received", round(last[2] / last[0], 4))
    if audio_frames:
        print("audio_frames/played first", audio_frames[0], "last", audio_frames[-1],
              "frame_delta", audio_frames[-1][0] - audio_frames[0][0],
              "played_delta", audio_frames[-1][1] - audio_frames[0][1])
    if pts:
        print("video_pts_range_ms", pts[0][0], pts[-1][0], "span", pts[-1][0] - pts[0][0])
    if len(rows) > 7:
        print("corr(lead,buffer) all", round(corr(leads, bufs), 3),
              "skip5", round(corr(leads[5:], bufs[5:]), 3))
    for key, pat in [
        ("audio_up", "audio pipeline up"),
        ("track_false", "audio track lowLatency=false"),
        ("track_true", "audio track lowLatency=true"),
        ("mode_false", "lowLatencyDefault=false"),
        ("mode_true", "lowLatencyDefault=true"),
        ("lowlatency_rejected", "low-latency mode rejected"),
        ("track_rejected", "audio track rejected"),
        ("queue_full", "audio queue full"),
        ("dropped_busy", "audio decoder busy"),
        ("audio_gone", "audio interrupted"),
        ("ceiling", "ceiling "),
        ("bandwidth", "bandwidth "),
    ]:
        n = text.count(pat)
        if n:
            print(key, n)
    for st in ("HARD_ALIGN", "MICRO_ADJUST", "NONE"):
        print("state", st, sum(1 for s in states if s.split("/")[0] == st))
    out = path + ".samples.csv"
    with open(out, "w", encoding="utf-8", newline="") as f:
        w = csv.writer(f)
        w.writerow(["wall_time", "media_pts_ms", "audio_clock_ms", "lead_ms", "buffer_ms",
                    "ear_ms", "underrun", "state"])
        w.writerows(csv_rows)
    print("csv", out, "rows", len(csv_rows))
    drift = [l for l in text.splitlines() if "钟领先发声" in l]
    for line in drift[:1] + drift[-1:]:
        print("DRIFT", re.sub(r"^\d\d-\d\d \d\d:\d\d:\d\d\.\d+ ", "", line))


if __name__ == "__main__":
    for p in sys.argv[1:]:
        analyze(p)
