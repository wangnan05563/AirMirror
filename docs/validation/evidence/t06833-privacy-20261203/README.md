# T06833 隐私守卫 CI 与 JVM 测试取证（2026-12-03）

## 结论

本单的 CI 子项已落地：新增 `.github/workflows/privacy-guard.yml`，提交 `7ec45a8`；工作流在 push/PR/main 与手动触发时执行设备 PII 守卫与 `:app:testDebugUnitTest`，并上传测试报告。

隐私相关 5 个测试类已在本地按同一命令跑通：27 tests / 0 failures / 0 errors。设备 PII 守卫同样通过：0 命中、allow=0。

## 未闭环（任务仍为 todo）

1. `LogHygieneTest` 的「脱敏接线」仍是计数式断言（`Redactor.throwable(` 出现次数 ≥25），重命名或重构可能假绿。
2. `dlna-thumbnails` 只在 `DiagnosticPolicyTest` 断言可删除，main 侧该键未见生产代码命中，仍是空判据风险。
3. API 31/32/34 的通知/前台服务/精确闹钟分支未补；兼容矩阵正文仍是 `4ca2932` 历史版本，恢复或按 T06830 重写需 Owner 裁决。
4. GitHub Actions 尚未实际运行；本地只做了 YAML 语法解析。

## 证据

- `privacy-tests.txt`：27 个测试的套件级结果。
- `workflow-yaml.txt`：PyYAML 解析出的触发条件。
- `.github/workflows/privacy-guard.yml`（commit `7ec45a8`）。

## 环境

- 构建在 `ACCT-sha256-79e8b1ee\AppData\Local\Temp\airmirror-t06971`（HEAD `7ec45a8`）执行，避免占用已满的 D 盘。
- 设备型号/序列号/内网地址未入库。
