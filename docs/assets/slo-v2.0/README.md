# SLO v2.0 release 门禁证据（T06824 / 规范 §06 G3）

- 汇编时间：2026-12-01（Asia/Shanghai）
- 口径来源：`docs/validation/AirMirror-规范-性能SLO-v2.0.md` §04（事件字段）、§05（测试矩阵）、§06（G3 记录）
- 候选包：`ebff2c9` 的 `:app:assembleRelease` 未签名产物，2,353,862 B（见 `report.json` 的 `release_candidate`）

## 目录内容

| 文件 | 内容 | 来源 |
| --- | --- | --- |
| `report.json` | 门禁快照：候选包指纹（`release_candidate`）、G1 双变体单测与 `:pc-client:test`（`unit_tests`）、体积口径对照（`size_baseline_note`）、SLO-01/04/06/08/10/11/12 判定（`gates`）、诊断项、事件明细（字段名对齐 §04） | 人工汇编，逐事件标 `source` |
| `soak-30min-analysis-20261201.txt` | 30 分钟 A 档轮逐段统计（画质上限轨迹、921 行统计、丢帧、AC-03、p90 读数） | `.scratch/t06121-m3-1080p60-analysis.txt` |
| `soak-30min-resource-20261201.csv` | 同轮 PSS / 电量 / 温度 / frames_sent 采样 | `.scratch/t06121-m3-1080p60-resource.csv` |
| `soak-15min-30fps-analysis-20261201.txt` | 15 分钟修复验证轮（30fps 档）同构统计 | `.scratch/t06121-t06820-60-analysis.txt` |

## 脱敏

`report.json` 的 `session_id` 为随机 UUID，每事件独立；本目录不含设备型号、USB 序列号、IP/端口、投屏码/PIN、账号。
上游 `.scratch/` 原始 logcat **未**拷入本目录（含设备侧标识与大体积噪声），只拷入已脱敏的分析产物。

## 未覆盖（诚实缺口）

1. **soak 截图**：需真机现场连拍，A 档手机当前被其它前台占用，未采集 → §06 G3 的「截图」项仍缺。
2. **B/C 档与有线 Windows 接收端**：无物理设备。
3. **原始 logcat 归档**：体积与脱敏成本，留在 `.scratch/`，按路径引用。
4. **正式签名包**：签名密钥归属待用户授权（T04593），本轮产物为 unsigned，`apksigner verify` rc=1。
