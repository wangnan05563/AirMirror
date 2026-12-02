#!/usr/bin/env python3
"""设备标识防回归守卫（T06906 / SLO v2.0 §06 门禁）。

扫描纳入版本库的证据与文档，命中「真机序列号样式 / 机型串 / 局域网 IP /
网卡 MAC / 系统账号名」即失败退出，禁止把可关联到用户设备的硬件标识提交进公开仓库。
本脚本**不含任何真实标识值**，只做样式判定；口径来自 docs/validation/AirMirror-规范-性能SLO-v2.0.md §04。

用法：
  python tools/check-device-pii.py [仓库目录]            # 扫描 git 跟踪文件
  python tools/check-device-pii.py --staged            # 只扫 git diff --cached（pre-commit 用）
  python tools/check-device-pii.py --self-test           # 断言守卫本身有效
  python tools/check-device-pii.py --allow tools/device-pii-allow.txt
退出码：0 通过 / 1 命中 / 2 用法或环境错误
"""
import argparse, hashlib, json, os, re, subprocess, sys, tempfile, time

# ACCOUNT 规则里的通用管理员账号写法；单独成行是为了让守卫自检能把自己的规则字面量
# 与真实泄漏区分开（标记见 FIXTURE_MARK）。
_ADMIN_USER = r"\\administrator"  # PII-GUARD-FIXTURE 规则字面量，非真实账号

RULES = [
    ("ADB_SERIAL",
     re.compile(r"\b[A-Z0-9]{9,16}\b"),
     re.compile(r"(?i)(adb\s+devices|adb\s+-s|-Serial\b|序列号|serial)")),
    ("MODEL",
     re.compile(r"\b(?:SM|GT|SAMSUNG)[-_ ][A-Z][0-9]{3,4}[A-Z0-9]{0,2}\b", re.I),
     None),
    ("PRODUCT_BOARD",
     re.compile(r"(?i)\b(product|device):p3q[a-z0-9]*\b"),
     None),
    ("LAN_IPV4",
     re.compile(r"\b(?:192\.168|172\.(?:1[6-9]|2\d|3[01])|10\.(?!0\.2\.)\d{1,3})\.\d{1,3}\.\d{1,3}\b"),
     None),
    ("MAC",
     re.compile(r"\b(?:[0-9A-Fa-f]{2}[:-]){5}[0-9A-Fa-f]{2}\b"),
     None),
    ("ACCOUNT",
     re.compile(r"(?:C:\\+Users\\+(?!\.)(?!Public)(?!Default)(?!<)[A-Za-z0-9._-]{3,}"
                r"|[A-Za-z0-9._-]*" + _ADMIN_USER + r"\b"
                r"|\bwhoami\s*=\s*[A-Za-z0-9._-]+\\[A-Za-z0-9._-]{3,})", re.I),
     None),
]
BENIGN = {
    "ADB_SERIAL": {"EMULATOR00", "BUILD SUCCESS", "SDK_GPHONE64"},
    "MAC": {"00:00:00:00:00:00", "ff:ff:ff:ff:ff:ff", "FF:FF:FF:FF:FF:FF",
            "02:00:00:00:00:00"},
}
SCOPE = ("docs/", "tools/", "release/", "scripts/", "README.md", "pc-client/README.md")
SELF_REL = "tools/check-device-pii.py"
PNG_MAGIC = b"\x89PNG\r\n\x1a\n"
# 硬件标识类规则全仓生效（源码里本就不该出现）；网络/账号类只管证据与文档，
# 避免把 app/src/test 里的合成夹具判成泄漏。
ALWAYS = {"ADB_SERIAL", "MODEL", "PRODUCT_BOARD"}
# 守卫自己的检测用例（SELF）与规则字面量天然含有「像真机标识」的合成串，
# 带这个标记的行按设计跳过；正文/证据文件不该出现该标记，出现即说明是被抄过去的。
FIXTURE_MARK = "PII-GUARD-FIXTURE"
# T06913：sidecar 占位代号前缀；后缀固定取 SHA-256(原值) 前 8 位，
# 正文只出现代号，原值只进不入库的 .mapping.json。
PLACEHOLDER_PREFIX = {
    "ADB_SERIAL": "A1",
    "MODEL": "A2",
    "PRODUCT_BOARD": "A3",
    "LAN_IPV4": "IP",
    "MAC": "MAC",
    "ACCOUNT": "ACCT",
}
MAPPING_SCHEMA = "airmirror-pii-map/v1"


def is_binary(raw):
    """PNG 在文件头就有 NUL，文本扫描必须显式跳过；不能靠「恰好有 NUL」的隐式行为。"""
    return raw.startswith(PNG_MAGIC) or b"\0" in raw


def mask(tok):
    """门禁日志只留可定位的掩码，绝不打印硬件标识真值。"""
    if len(tok) <= 4:
        return "*" * len(tok)
    return tok[:2] + "*" * (len(tok) - 4) + tok[-2:]


def fixture_allowed(rel, line):
    """PII-GUARD-FIXTURE 只豁免守卫自身的合成夹具；正文/证据抄用一律不放行。"""
    return FIXTURE_MARK in line and rel == SELF_REL


def benign(kind, tok, line):
    norm = tok.lower().replace("-", ":")
    if norm in {b.lower().replace("-", ":") for b in BENIGN.get(kind, set())}:
        return True
    if kind == "MAC" and norm.startswith("01:00:5e"):
        return True
    if kind == "ADB_SERIAL":
        core = tok.replace("-", "")
        if len(core) < 9 or sum(c.isdigit() for c in core) < 2 or sum(c.isalpha() for c in core) < 2:
            return True
        if not re.search(r"[A-Z]", tok) or re.search(r"[a-z]", tok):
            return True
    if kind == "LAN_IPV4" and re.search(r"\b192\.0\.2\.\d+", line):
        return True
    return False


def placeholder(kind, tok):
    """稳定占位代号：正文只用它，原值只进 sidecar。"""
    h = hashlib.sha256(tok.encode("utf-8")).hexdigest()
    return "%s-sha256-%s" % (PLACEHOLDER_PREFIX.get(kind, "PII"), h[:8]), h[:8]


def build_mapping(findings):
    """findings -> {占位代号: {kind, sha8, original}}；同一代号只保留一次。"""
    out = {}
    for _rel, _i, kind, tok in findings:
        if kind == "FIXTURE_MARK":
            continue
        code, sha8 = placeholder(kind, tok)
        out[code] = {"kind": kind, "sha8": sha8, "original": tok}
    return out


def write_mapping(path, mapping):
    """原子写 sidecar；已存在时合并，避免重复脱敏把旧条目冲掉。"""
    target = os.path.abspath(path)
    d = os.path.dirname(target)
    os.makedirs(d, exist_ok=True)
    entries = {}
    if os.path.isfile(target):
        try:
            old = json.load(open(target, encoding="utf-8"))
            entries = old.get("entries", {})
        except (ValueError, OSError) as exc:
            raise ValueError("已有 sidecar 不是合法 JSON：%s" % exc)
    entries.update(mapping)
    doc = {"schema": MAPPING_SCHEMA,
           "generated_at": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()),
           "entries": entries}
    fd, tmp = tempfile.mkstemp(prefix=".pii-map-", dir=d, text=True)
    try:
        with os.fdopen(fd, "w", encoding="utf-8") as fh:
            json.dump(doc, fh, ensure_ascii=False, indent=2, sort_keys=True)
            fh.write("\n")
        if os.name != "nt":
            os.chmod(tmp, 0o600)
        os.replace(tmp, target)
    finally:
        if os.path.exists(tmp):
            os.unlink(tmp)
    return len(entries)


def ensure_untracked(root, path):
    """sidecar 含原值，禁止落在未被 gitignore 的仓库路径里。"""
    target = os.path.abspath(path)
    try:
        rel = os.path.relpath(target, root)
    except ValueError:
        return
    if rel.startswith(".."):
        return
    r = subprocess.run(["git", "-C", root, "check-ignore", "-q", rel], capture_output=True)
    if r.returncode != 0:
        raise ValueError("sidecar 必须落在 gitignore 路径（如 .scratch/pii/）：%s" % rel)


def load_allow(path):
    out = []
    if path and os.path.isfile(path):
        for line in open(path, encoding="utf-8"):
            line = line.split("#", 1)[0].strip()
            if line:
                out.append(re.compile(line))
    return out


def tracked(root):
    r = subprocess.run(["git", "-C", root, "ls-files", "-z"], capture_output=True)
    if r.returncode != 0:
        return None
    return [x.decode("utf-8", "replace") for x in r.stdout.split(b"\0") if x]


def staged(root):
    r = subprocess.run(["git", "-C", root, "diff", "--cached", "--name-only", "--diff-filter=ACMR", "-z"],
                       capture_output=True)
    if r.returncode != 0:
        return None
    return [x.decode("utf-8", "replace") for x in r.stdout.split(b"\0") if x]


def scan(root, allow, files=None):
    if files is None:
        files = tracked(root)
    if files is None:
        print("错误：不是 git 仓库，无法枚举跟踪文件：%s" % root)
        return None
    findings = []
    for rel in files:
        fp = os.path.join(root, rel)
        if not os.path.isfile(fp):
            continue
        in_scope = rel.startswith(SCOPE)
        raw = open(fp, "rb").read()
        if is_binary(raw):
            continue
        text = raw.decode("utf-8", "ignore")
        for i, line in enumerate(text.splitlines(), 1):
            for kind, pat, ctx in RULES:
                if kind not in ALWAYS and not in_scope:
                    continue
                if ctx and not ctx.search(line):
                    continue
                for m in pat.finditer(line):
                    tok = m.group(0)
                    if benign(kind, tok, line) or any(a.search(line) for a in allow):
                        continue
                    if fixture_allowed(rel, line):
                        continue
                    if FIXTURE_MARK in line:
                        findings.append((rel, i, "FIXTURE_MARK", "<标记仅限守卫自身夹具>"))
                        continue
                    findings.append((rel, i, kind, tok))
    return findings


SELF = [
    ("adb -s A1-sha256-8ec2ba71 install -r app.apk", "ADB_SERIAL"),  # PII-GUARD-FIXTURE 合成序列号
    ("-Serial A1-sha256-8ec2ba71", "ADB_SERIAL"),  # PII-GUARD-FIXTURE 合成序列号
    ("model:A2-sha256-31a63415 A3-sha256-6abf7aad transport_id:4", "MODEL"),  # PII-GUARD-FIXTURE 合成机型/板名
    ("ro.product.model=A2-sha256-3bdc2fc2", "MODEL"),  # PII-GUARD-FIXTURE 合成机型
    ("A3-sha256-ee2208e3", "PRODUCT_BOARD"),  # PII-GUARD-FIXTURE 合成产品代号
    ("peer IP-sha256-4ec9ddb1 accepted", "LAN_IPV4"),  # PII-GUARD-FIXTURE 合成内网地址
    ("route IP-sha256-d6173554 dynamic", "LAN_IPV4"),  # PII-GUARD-FIXTURE 合成容器网段
    ("adapter MAC-sha256-5c80253a", "MAC"),  # PII-GUARD-FIXTURE 合成网卡地址
    ("shortcut ACCT-sha256-eafa0dce\\x.lnk", "ACCOUNT"),  # PII-GUARD-FIXTURE 合成账号路径
    ("ACCT-sha256-71d43189 OS=x", "ACCOUNT"),  # PII-GUARD-FIXTURE 合成 whoami
    ("adb -s A1-sha256-8ec2ba71 install -r app.apk  # PII-GUARD-FIXTURE 抄进正文", "ADB_SERIAL"),
]
NEG = [
    "emulator-5554 device product:sdk_gphone64_x86_64 model:sdk_gphone64_x86_64",
    "A1-sha256-395146c8 device:a-board 档位代号",
    "manual IP: 192.0.2.240 documented sample",
    "gateway 10.0.2.2 (QEMU emulator)",
    "adapter <MAC> removed by T06906",
    "shortcut C:\\Users\\<DEV-ACCOUNT>\\x.lnk",
    "ff-ff-ff-ff-ff-ff broadcast",
    "BUILD SUCCESSFUL in 7m 8s",
]


def kinds_for(line):
    out = set()
    for k, p, c in RULES:
        if c and not c.search(line):
            continue
        for m in p.finditer(line):
            if not benign(k, m.group(0), line):
                out.add((k, m.group(0)))
    return out


def self_test():
    bad = 0
    for line, want in SELF:
        hit = {k for k, _ in kinds_for(line)}
        ok = want in hit
        print("  %s %-14s %s" % ("PASS" if ok else "FAIL", want, line[:56]))
        bad += 0 if ok else 1
    for line in NEG:
        hits = kinds_for(line)
        print("  %s NEGATIVE       %s%s" % ("PASS" if not hits else "FAIL", line[:56],
                                            "" if not hits else " -> 误报 %s" % sorted(hits)))
        bad += 0 if not hits else 1
    png = PNG_MAGIC + b"\x00\x00\x00\rIHDR" + b"MAC-sha256-5c80253a"  # PII-GUARD-FIXTURE 合成 MAC
    binary_ok = is_binary(png)
    print("  %s BINARY_PNG      PNG 字节序列不参与文本扫描" % ("PASS" if binary_ok else "FAIL"))
    bad += 0 if binary_ok else 1
    marker_ok = fixture_allowed(SELF_REL, "x # PII-GUARD-FIXTURE") and not fixture_allowed(
        "docs/evidence.txt", "x # PII-GUARD-FIXTURE")
    print("  %s FIXTURE_SCOPE    标记只在守卫自身夹具生效" % ("PASS" if marker_ok else "FAIL"))
    bad += 0 if marker_ok else 1
    sample = [("docs/evidence.txt", 1, "ADB_SERIAL", "A1-sha256-8ec2ba71")]  # PII-GUARD-FIXTURE 合成序列号
    m = build_mapping(sample)
    code = next(iter(m))
    sha8 = hashlib.sha256(b"A1-sha256-8ec2ba71").hexdigest()[:8]  # PII-GUARD-FIXTURE 合成序列号
    source = "adb -s A1-sha256-8ec2ba71 install -r app.apk"  # PII-GUARD-FIXTURE 合成序列号
    redacted = source.replace("A1-sha256-8ec2ba71", code)
    restored = redacted.replace(code, m[code]["original"])
    mapping_ok = (code.startswith("A1-sha256-") and code.endswith(sha8)
                  and m[code]["original"] == "A1-sha256-8ec2ba71"
                  and m[code]["sha8"] == sha8
                  and "A1-sha256-8ec2ba71" not in redacted
                  and restored == source)
    print("  %s MAPPING_ROUNDTRIP 脱敏后只剩代号，sidecar 可还原原值" % ("PASS" if mapping_ok else "FAIL"))
    bad += 0 if mapping_ok else 1
    print("self-test: %d 条断言, 失败 %d" % (len(SELF) + len(NEG) + 3, bad))
    return 1 if bad else 0


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("root", nargs="?", default=".")
    ap.add_argument("--self-test", action="store_true")
    ap.add_argument("--staged", action="store_true", help="只扫 git diff --cached 的文本文件（pre-commit 用）")
    ap.add_argument("--allow", default=os.path.join(os.path.dirname(os.path.abspath(__file__)),
                                                    "device-pii-allow.txt"))
    ap.add_argument("--emit-mapping", metavar="PATH",
                    help="把本次命中写成不入库的 sidecar（占位代号→sha8+原值）；路径必须在 gitignore 内")
    ap.add_argument("--quiet", action="store_true")
    a = ap.parse_args()
    if a.self_test:
        return self_test()
    allow = load_allow(a.allow)
    files = staged(os.path.abspath(a.root)) if a.staged else None
    f = scan(os.path.abspath(a.root), allow, files)
    if f is None:
        return 2
    if a.emit_mapping:
        root = os.path.abspath(a.root)
        mapping = build_mapping(f)
        try:
            ensure_untracked(root, a.emit_mapping)
            n = write_mapping(a.emit_mapping, mapping)
        except (ValueError, OSError) as exc:
            print("sidecar 写入失败：%s" % exc)
            return 2
        print("sidecar: %d 条（本次新增 %d，含已有）-> %s" % (n, len(mapping), os.path.abspath(a.emit_mapping)))
    if not f:
        print("device-pii 守卫：通过（%d 条命中，allow=%d 条规则）" % (0, len(allow)))
        return 0
    for rel, i, kind, tok in f:
        print("%s:%d [%s] %s" % (rel, i, kind, tok if kind == "FIXTURE_MARK" else mask(tok)))
    print("device-pii 守卫：失败，%d 条命中（脱敏口径见 SLO 规范 §04；本单 T06906）" % len(f))
    return 1


if __name__ == "__main__":
    sys.exit(main())
