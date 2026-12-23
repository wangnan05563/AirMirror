# AirMirror 发布反馈报告（T06132，首周窗口收口）

> 采集时间：2026-12-24（UTC+8）｜数据源：GitHub REST API（`wangnan05563/AirMirror`，public）｜关联需求：REQ-010
> 首日基线（2026-12-05）见本单历史回传（提交 `7d116c1`；该过程稿已按 `2a50431` 文档清理策略删除，基线数值在本报告对照列保留）。

## 1. 发布面现状

| 指标 | 2026-12-05 基线 | 2026-12-24 采集 |
| --- | --- | --- |
| 公开 Release 数 | 1 | 6 |
| 最新 Release | `v0.1.0-m0.20261205-001` | `v0.1.0-m0.20261222-002`（2026-12-22 08:11 UTC） |
| Stars / Forks / Watchers | 0 / 0 / 0 | 0 / 0 / 0 |
| Issues（open + closed） | 0 | 0 |
| Pull Requests（all） | 0 | 0 |

说明：首发布 `v0.1.0-m0.20261205-001` 的 Release 记录已不在公开列表（tag 仍在）；12-10 起按版本迭代，共 6 个公开 Release。

## 2. 下载量（GitHub 资产 `download_count`，累计）

| Release | 发布（UTC） | APK | PC setup | PC ZIP | 小计 |
| --- | --- | --- | --- | --- | --- |
| `v0.1.0-m0.20261211-009` | 12-10 22:43 | 2 | 6 | 1 | 9 |
| `v0.1.0-m0.20261214-001` | 12-14 04:10 | 7 | 23 | 35 | 65 |
| `v0.1.0-m0.20261220-001` | 12-19 17:24 | 1 | 1 | 1 | 3 |
| `v0.1.0-m0.20261220-002` | 12-20 15:28 | 2 | 2 | 2 | 6 |
| `v0.1.0-m0.20261222-001` | 12-22 03:19 | 1 | 1 | 1 | 3 |
| `v0.1.0-m0.20261222-002` | 12-22 08:11 | 2 | 2 | 2 | 6 |
| **合计** | — | **15** | **35** | **42** | **92** |

判读：除 `20261214-001`（65 次，含外部访客下载）外，其余 5 个 Release 均为 1–2 次/资产，与本机装机/验证轮次一致；无成规模外部使用样本。

## 3. 仓库流量（GitHub traffic，近 14 天：12-09 ~ 12-22）

| 指标 | 次数 | 独立访客 |
| --- | --- | --- |
| Views | 36 | 11 |
| Clones | 1038 | 286 |

说明：Clones 含镜像/机器人抓取，仅作趋势参考，不单独作为使用量判据。

## 4. 首周反馈结论（D7 窗口：2026-12-05 ~ 2026-12-12，已结束）

- **P0 新异常：0**（Issues 全状态 0 条：无安装失败、连接失败、投屏中断、崩溃、安全类报告）。
- **P1 改进项：0**（无外部反馈样本，不虚构条目）。
- 分级与响应口径沿用首日基线：P0 24h 内首响、P1 7 天内结论、P2 体验建议；渠道 = GitHub Issues + Release 页 + 内部真机回归。

## 5. 收口

首周窗口已过：外部反馈样本为 0、Issue 0、Star/Fork 0；下载集中在 `20261214-001`，其余版本为本机验证流量。
本单据此收口；后续若出现外部 Issue，由 GitHub 通知承接，不另建单。

## 复核方法（可复现）

```bash
gh api "repos/wangnan05563/AirMirror/releases?per_page=100" --jq '.[] | {tag_name, published_at, assets: [.assets[] | {name, download_count}]}'
gh api repos/wangnan05563/AirMirror --jq '{stargazers_count, forks_count, subscribers_count, open_issues_count}'
gh issue list --repo wangnan05563/AirMirror --state all
gh api repos/wangnan05563/AirMirror/traffic/views
gh api repos/wangnan05563/AirMirror/traffic/clones
```