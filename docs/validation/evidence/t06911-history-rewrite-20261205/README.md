# T06911 已推送历史脱敏（路线 2：重写 + force-push）

日期：2026-12-05　决策：Owner 选择路线 2（重写已推送历史后 force-push）

## 执行方式

1. 备份：`git bundle create D:\code\backups\AirMirror-pre-rewrite-20261205.bundle --all`（仅本机，不分发）。
2. 裸镜像：`git clone --no-local --mirror D:\code\otherProjects\AirMirror D:\code\otherProjects\AirMirror-rewrite.git`，
   在镜像内执行 `git filter-repo --force --replace-text <表达式文件>`，不在主工作树跑 filter-repo。
3. 表达式：由 T06913/T07196 的 `.scratch/pii/*.mapping.json` 去重得到 32 个唯一标识值
   （机型 3、账号 4、局域网 IPv4 16、MAC 6、ADB 序列号 1、产品代号 2），逐行 `regex:` + 边界断言，
   统一替换为 `A1/A2/A3` / `IP` / `MAC` / `ACCT-sha256-<sha8>` 代号。
4. 远端 `t06129-tv-focus-fix` 分支单独 fetch 进镜像后再次过滤，保证所有远端 ref 均为脱敏历史。
5. force-push：`main`、`t06129-tv-focus-fix`、7 个 `v0.1.0-m0.2026*` tag。
6. 本地主仓 `reset --mixed` 到新 `main`、还原被改写文件；`reflog expire` + `gc --prune=now` 清理旧对象。

## 结果

| 项 | 值 |
| --- | --- |
| main（旧 → 新） | `7d116c1` → `6e33ce6`（后续 SLO 记录提交 `19fb012`） |
| t06129-tv-focus-fix | `1d3f915` → `cdd02c4` |
| v0.1.0-m0.20261205-001 | `adc7f22` → `217d214` |
| 全 refs 提交数 | 358（含 5 个重写修复提交） |
| 全量 blob 边界扫描 | 0 命中（7223–7246 对象） |
| 守卫自测 / 全仓扫描 | 22/22 通过 / 0 命中 |
| 新旧 HEAD 树差异 | 仅 2 个文件（t05761 logcat、`tools/check-device-pii.py` 夹具） |

守卫夹具同步改为合成值（`SM-X0000` / `device:p3qdummy` / `192.168.254.254` / `02:00:00:00:00:01` 等），
避免过滤后自测失败；合成序列号 `ZX9Y8W7V6U5T` 不在 needle 表内。

## 残余风险（按 SHA 复核）

- force-push 只移动 ref；GitHub 对不可达对象按 SHA 仍可访问。2026-12-05 实测
  `GET /repos/wangnan05563/AirMirror/commits/7d116c1…` 仍返回 200，说明旧提交及其树可按 SHA 取回。
- GitHub 事件、Fork/PR 引用与 CDN 缓存不会随 force-push 消失；彻底清除需 GitHub Support 处理。
- 执行时仓库 0 star / 0 fork / 0 issue，无外部 Fork/PR 引用。
- 重写前历史完整保留在本机 bundle，不随仓库分发；本地 `.git` 已 gc，旧对象不再可达。

## 回滚口径

需要回看旧历史时，从备份 bundle 克隆到临时目录；不将 bundle 上传或推送到任何远端。
