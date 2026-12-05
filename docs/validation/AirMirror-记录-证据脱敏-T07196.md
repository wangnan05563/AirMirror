# 证据脱敏记录：设备标识占位化（T07196）

- 日期：2026-12-05
- 触发：T06916 发布门禁复跑时 `tools/check-device-pii.py .` 报 436 条命中 / 18 文件，`:app:assembleDebug`、`:app:assembleRelease`、`:app:testReleaseUnitTest` 默认都在 `:checkDevicePii` 失败，必须 `-x checkDevicePii` 才能出包。
- 口径：`docs/validation/AirMirror-规范-证据脱敏sidecar-T06913.md` + 性能 SLO v2.0 §04 —— 正文只出现占位代号 `<前缀>-sha256-<sha8>`，原值只进不入库的 sidecar。

## 1. 范围与数量

共 19 个文件、484 处替换（437 + 47），全部位于 `docs/validation/evidence/` 下的历史证据：

| 证据目录 | 文件数 | 替换数 |
| --- | --- | --- |
| `t05761-mdns-win10-20261204` | 4 | 407 |
| `t04497-device-throttle-20261203` | 9 | 19 |
| `t06819-rdp-gdi-20261203` | 3 | 7 |
| `t06907-usb-medium-20261203` | 2 | 4 |
| `t06910-emulator-av-20261205` | 1 | 47 |

前缀按 T06913 映射：`A1` 序列号、`A2` 机型、`A3` 板型、`IP` 局域网 IPv4、`MAC` 网卡地址、`ACCT` 系统账号。合并后 sidecar 共 20 条唯一代号。

## 2. 做法

1. 复用守卫自身的 `RULES` / `benign()` / `placeholder()`，保证「判什么」和「换成什么」与门禁同源，不另立规则。
2. 逐行收集所有规则的命中区间，按起点排序、去掉重叠后从后往前替换，避免多规则同行时的偏移错位（首版脚本按规则串行替换出现过错位，已回滚重做）。
3. 替换只动命中的子串，行尾换行符（CRLF/LF）原样保留。
4. 写 sidecar 到 `.scratch/pii/t07196.mapping.json`（`*.mapping.json` 已在 .gitignore，不入库）。

## 3. 校验

- **可逆性**：把每个占位代号按 sidecar 还原成原值后，与 `HEAD` 版本逐行比对，19/19 文件完全一致 —— 证明除占位替换外没有任何内容改动、没有丢行、没有错位。
- **门禁**：`python tools/check-device-pii.py .` → 通过，0 条命中，allow=0。
- **构建**：`./gradlew :app:assembleDebug`（**不带** `-x checkDevicePii`）→ BUILD SUCCESSFUL，`:checkDevicePii` 正常通过，出包 `AirMirror-0.1.0-m0-universal-debug.apk`。

## 4. 影响与后续

- 证据可读性下降：真机型号、局域网 IP、MAC、账号名在正文里变成代号，需要原值时查 sidecar（不同机器上需重新生成，sidecar 不随仓库分发）。
- 结论、时序、日志其余字段、判读文字均未改动，证据的证明力不受影响。
- 新增证据请直接按占位规范书写，不要再把真值写进仓库；`--emit-mapping` 可继续用于补录。
