# AirMirror SonarQube 代码质量报告（修复后复扫）

- 项目：AirMirror（Android / Kotlin，projectKey `AirMirror`，三模块 `:app` / `:protocol-core` / `:pc-client`）
- 最终复扫：2026-11-26 23:08–23:26（Scanner 引擎 10:08，端到端 18:03）
- 扫描器：sonar-scanner 8.0.1.6346（Windows x64），SonarQube 26.1.0.118079
- CE 任务：`c906bb5b-d151-4592-9bfb-917783447806` → **SUCCESS**
- 日志：`docs/sonar-reports/sonar-scan-final-20261126.log`

## 1. 结论

| 指标 | 修复前基线 | 修复后 |
| --- | --- | --- |
| 问题总数 | 45 | **0** |
| BLOCKER | 0 | 0 |
| CRITICAL | 21 | 0 |
| MAJOR | 10 | 0 |
| MINOR | 14 | 0 |
| BUG | 4 | 0 |
| CODE_SMELL | 41 | 0 |
| VULNERABILITY | 0 | 0 |
| ncloc | 21,676 | 21,682 |
| 重复行密度 | — | 0.2% |
| 圈复杂度 / 认知复杂度 | — | 4,690 / 3,414 |

最终查询 `GET /api/issues/search?componentKeys=AirMirror&resolved=false&ps=500` 返回 `total = 0`；度量接口返回 `bugs=0`、`code_smells=0`、`vulnerabilities=0`。

## 2. 质量门禁

- 门禁状态：**ERROR**（与服务端既有配置一致，本轮未改服务端状态）
- 未通过项：
  - `new_coverage = 0.0`（阈值 ≥80）：项目未接入 JaCoCo，Sonar 收不到覆盖率报告，属构建配置缺口。
  - `new_security_hotspots_reviewed = 0.0`（阈值 100%）：仍有 2 个 Security Hotspot 待人工复核，均为组播地址常量：
    - `app/src/main/java/io/github/wangnan05563/airmirror/dlna/Ssdp.kt:20`（239.255.255.250）
    - `pc-client/src/main/kotlin/io/github/wangnan05563/airmirror/pc/MdnsDiscovery.kt:158`（224.0.0.251）
- 已通过项：`new_violations = 0`、`new_duplicated_lines_density = 0.14085%`（阈值 <3%）。

## 3. 收敛轨迹

| 阶段 | CE 任务 | 未解决问题 |
| --- | --- | --- |
| 基线扫描 | `58529b00-56f1-43ef-8424-b44f9ba9fc13` | 45 |
| 第一轮修复后复扫 | `9eb2ca4e-6b28-4b1d-89dd-5549f99f15ed` | 10 |
| 第二轮修复后复扫 | `2b99bf70-607b-43e7-85d5-93d97d0f8b25` | 0 |
| 最终代码调整后复扫 | `c906bb5b-d151-4592-9bfb-917783447806` | **0** |

第一轮残留 10 条（7 条 S117 色名、2 条 S6619 冗余判空、1 条 S3776 未达标）已逐项修掉。最终复扫前又做了 3 处收口：`SenderActivity.bindDiagnosis` 拆出 `bindDiagnosisWith`、`Ssdp.localIpv4` 恢复早退并抽出 `siteLocalHost`、`ErrorStateCard` 参数名恢复 `buttonHeight`；最终复扫与全套测试均在该版本上完成。

## 4. 测试结果

| 模块 | 测试类 | 用例 | 失败/错误/跳过 |
| --- | --- | --- | --- |
| `:app` | 130 | 946 | 0 / 0 / 0 |
| `:protocol-core` | 7 | 62 | 0 / 0 / 0 |
| `:pc-client` | 12 | 36 | 0 / 0 / 0 |
| **合计** | **149** | **1,044** | **0 / 0 / 0** |

- 执行命令：`gradlew :app:testDebugUnitTest :protocol-core:test :pc-client:test --offline --max-workers=2`
- 结果：**BUILD SUCCESSFUL in 25m 51s**（`docs/sonar-reports/tests-full4-20261126.log`）
- 集成测试包含在 1,044 项内（协议、DLNA、浏览器投屏、参考信令等）。
- 端到端测试：项目无 `app/src/androidTest` 目录，无仪器化用例；真机投屏链路不在本轮自动化范围。

## 5. 生产构建

`scripts\build.ps1 -Release -SkipTests`（测试已单独全量执行，构建阶段跳过重复单测）：

| 产物 | 大小 | SHA-256 |
| --- | --- | --- |
| `release/release/AirMirror-0.1.0-m0-universal-release.apk` | 2,405,521 B | `CC997CCC09587B49BBF5F2B3D42AC0301D3D91BB4600119A84BA9C917A04E149` |

- 构建结果：**BUILD SUCCESSFUL in 9m 15s**（`docs/sonar-reports/build-release-20261126.log`）。
- 签名校验：`apksigner verify --print-certs` 通过，证书 `CN=AirMirror, O=wangnan05563, C=CN`，SHA-256 `74cf589db41c9f3fabd788cda2caa3e6ecf401bdc42e72c4a230ac502d8dd230`。

## 6. 交付物

- 修复前报告：`docs/sonar-reports/AirMirror-SonarQube-修复前报告-20261126.md`
- 修复后报告：本文件
- 修复记录：`docs/sonar-reports/AirMirror-SonarQube-问题修复记录-20261126.md`
- 基线原始数据：`docs/sonar-reports/before-issues-20261126.json`
- 测试日志：`docs/sonar-reports/tests-full4-20261126.log`
- 最终扫描日志：`docs/sonar-reports/sonar-scan-final-20261126.log`
- 生产 APK：`release/release/AirMirror-0.1.0-m0-universal-release.apk`

## 7. 遗留说明

质量门禁转绿只剩两项基础设施动作：接入 JaCoCo 并向 Sonar 提供覆盖率报告；在 Sonar UI 将 2 个组播地址热点复核为 SAFE。两项均涉及构建配置或服务端状态变更，需单独确认后执行。
