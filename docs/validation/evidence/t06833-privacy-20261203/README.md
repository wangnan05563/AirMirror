# T06833 隐私守卫、测试判据与兼容矩阵取证（2026-12-03）

## 结论

本单五个未闭环项已全部落地，最终定向测试 129 tests / 0 failures / 0 errors，设备 PII 守卫 0 命中、allow=0，`:app:assembleDebug` 成功。

1. CI 子项已落地：`.github/workflows/privacy-guard.yml`（提交 `7ec45a8`），push/PR/main 与手动触发时执行 PII 守卫与 `:app:testDebugUnitTest`。
2. `LogHygieneTest` 删除“`Redactor.throwable(` 出现次数 ≥25”的计数判据，改为关键错误链路逐文件接线断言，并新增结构守卫：`Log.*` 末尾直接传 `it/e/error/...` 的裸 Throwable 一律判红。
3. `DiagnosticPolicyTest` 删除 main 侧 0 命中的 `dlna-thumbnails` / `http-cache` 空判据，改为断言生产 cacheDir 子项 `browser-cast`、`qr-capture`、`updates` 可删、受保护名单不可删。
4. `PerfSinkTest` 新增字段脱敏锁定：`device_name`、`deviceId`、`path`、`ip` 的值必须变成 `redacted`，`p95_ms` 数值保留；`PerfTrace.FORBIDDEN_KEYS` 补 `deviceid`，敏感字段值不再进入 JSONL。
5. `ApiCompatContractTest` 锁定 Manifest 的 `POST_NOTIFICATIONS`、`FOREGROUND_SERVICE`、`FOREGROUND_SERVICE_MEDIA_PROJECTION`、`FOREGROUND_SERVICE_CONNECTED_DEVICE`，锁定 `CaptureService` 的 `mediaProjection`、`ReceiverService` 的 `connectedDevice`，锁定 `P2AForegroundService` 的 `SDK_INT >= 33` 通知拒绝与 `SDK_INT >= 26` 渠道分支，并断言未声明 `SCHEDULE_EXACT_ALARM`。
6. API 兼容矩阵正文从 `4ca2932` 恢复到 HEAD：`docs/validation/AirMirror-矩阵-API兼容-20261128.md`，配套截图仍在 `docs/assets/t06666-api-matrix-20261128/`。

## 验证

- `privacy-tests-final.txt`：privacy + perf + compat 共 15 个套件、129 tests、0 failures、0 errors。
- `build-final.txt`：`:checkDevicePii :app:assembleDebug` 成功，PII 守卫 0 命中。
- `api-matrix-restore.txt`：兼容矩阵来源提交与 SHA256。
- `privacy-tests.txt`、`workflow-yaml.txt`：上一轮 CI 子项取证，保留不动。

## 未闭环 / 边界

- GitHub Actions 仍未在 GitHub 平台真实跑过；本地只验证 YAML 可解析与同一命令可跑通，不能宣称线上已绿。
- 兼容矩阵采用“恢复 `4ca2932` 旧版正文”，未按 T06830 新证据约定重写；该选择待 Owner 确认。
- 设备型号、序列号、内网地址未写入本目录。

## 环境

- 构建与测试在 `ACCT-sha256-79e8b1ee\AppData\Local\Temp\airmirror-t06971` 执行，避免继续占用已满的 D 盘。
