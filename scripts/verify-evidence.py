"""验收证据守卫（T06830）：校验 docs/validation/evidence/ 的 INDEX 清单完整性。

只管「登记的字节数/SHA256 与实际文件是否一致、文件是否缺失、行格式是否可解析」。
标识符脱敏由 T06906 已落地的 tools/check-device-pii.py 负责，发布前两条都要跑，不在此重复实现。

用法：
    python scripts/verify-evidence.py [证据根目录]
默认根目录为仓库内 docs/validation/evidence。返回 0 表示全部通过。
"""
import hashlib
import os
import re
import subprocess
import sys

LINE = re.compile(r'^(?P<name>\S+)\s+(?P<size>\d+)\s+sha256=(?P<sha>[0-9a-f]{64})\s+来源=(?P<src>\S+)\s+证明=(?P<note>.+)$')


def git_tracked(repo, path):
    """证据文件必须真的入库：`git ls-files` 命中且不被 .gitignore 忽略。

    T06830 实测坑：`.log` 被 `.gitignore` 全局排除，文件在本地看着存在、提交时静默漏掉，
    换会话就失证。只看 os.path.isfile 不够，必须查 git 索引。
    """
    rel = os.path.relpath(path, repo)
    if subprocess.run(['git', '-C', repo, 'check-ignore', '-q', '--', rel]).returncode == 0:
        return '被 .gitignore 忽略'
    if subprocess.run(['git', '-C', repo, 'ls-files', '--error-unmatch', '--', rel],
                      stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL).returncode != 0:
        return '未纳入 git 索引'
    return None


def scan(root):
    repo = subprocess.check_output(['git', '-C', root, 'rev-parse', '--show-toplevel'],
                                   text=True).strip()
    fails, checked = [], 0
    for bucket in sorted(os.listdir(root)):
        bdir = os.path.join(root, bucket)
        idx = os.path.join(bdir, 'INDEX.txt')
        if not os.path.isfile(idx):
            continue
        why = git_tracked(repo, idx)
        if why:
            fails.append(f'{bucket}/INDEX.txt {why}')
        for lineno, line in enumerate(open(idx, encoding='utf-8').read().splitlines(), 1):
            if not line.strip() or line.lstrip().startswith('#'):
                continue
            m = LINE.match(line)
            if not m:
                fails.append(f'{bucket}/INDEX.txt:{lineno} 行格式不可解析')
                continue
            p = os.path.join(bdir, m['name'])
            if not os.path.isfile(p):
                fails.append(f'{bucket}/{m["name"]} 文件缺失')
                continue
            why = git_tracked(repo, p)
            if why:
                fails.append(f'{bucket}/{m["name"]} {why}')
            raw = open(p, 'rb').read()
            checked += 1
            if len(raw) != int(m['size']):
                fails.append(f'{bucket}/{m["name"]} 字节数不符：实际 {len(raw)} / 登记 {m["size"]}')
            if hashlib.sha256(raw).hexdigest() != m['sha']:
                fails.append(f'{bucket}/{m["name"]} SHA256 不符（内容被改过）')
            if not os.path.basename(p).lower().endswith(('.png', '.jpg', '.jpeg', '.webp', '.xml',
                                                         '.txt', '.log', '.json', '.csv', '.md',
                                                         '.py', '.sh')):
                fails.append(f'{bucket}/{m["name"]} 扩展名不在证据白名单内')
    return checked, len(fails), fails



def main():
    root = sys.argv[1] if len(sys.argv) > 1 else os.path.join(
        os.path.dirname(os.path.dirname(os.path.abspath(__file__))), 'docs', 'validation', 'evidence')
    if not os.path.isdir(root):
        print(f'证据根目录不存在：{root}')
        return 1
    buckets = [d for d in os.listdir(root) if os.path.isfile(os.path.join(root, d, 'INDEX.txt'))]
    checked, nfail, fails = scan(root)
    for f in fails:
        print('FAIL', f)
    print(f'buckets={len(buckets)} files={checked} failures={nfail}')
    return 0 if nfail == 0 else 1


if __name__ == '__main__':
    sys.exit(main())
