# AirMirror SonarQube 修复前报告（2026-11-26）

## 1. 扫描环境与范围

| 项 | 值 |
| --- | --- |
| SonarQube | 26.1.0.118079，`http://127.0.0.1:9000`，状态 UP |
| 项目 Key | `AirMirror` |
| 扫描器 | sonar-scanner 8.0.1.6346（Windows x64），JDK 17（zulu17.0.12） |
| 扫描任务 | CE `58529b00-56f1-43ef-8424-b44f9ba9fc13`，SUCCESS，Total 6:09 |
| 源码范围 | `app/src/main/java`、`protocol-core/src/main/kotlin`、`pc-client/src/main/kotlin`（三模块 146 个文件参与 CPD） |
| 测试范围 | 三模块 `src/test`，Kotlin/Java 二进制目录三路指向 `release/build/...` |
| 代码规模 | 21,676 行（ncloc，修复前基线同量级） |

> 本轮配置变更：`sonar-project.properties` 从单模块扩展为 `:app` + `:protocol-core` + `:pc-client` 三模块，`working.directory=release/scannerwork`，`scm.disabled=true`。

## 2. 问题总览

| 维度 | 数量 |
| --- | --- |
| 问题总数 | **45** |
| CRITICAL | 21 |
| MAJOR | 10 |
| MINOR | 14 |
| BUG | 4 |
| CODE_SMELL | 41 |
| SECURITY VULNERABILITY | 0 |

级别分布与规则严重度一致：18 条认知复杂度为 CRITICAL，其余为 MAJOR/MINOR。4 条 BUG 均为 `S899`（`File.delete()` 返回值未消费，位于扫码临时照片清理路径）。

## 3. 规则分布

| 规则 | 数量 | 级别 | 含义 |
| --- | --- | --- | --- |
| `kotlin:S3776` | 18 | CRITICAL | 函数认知复杂度 16–32，超过 15 上限 |
| `kotlin:S117` | 7 | MINOR | 参数名不符合 `^[_a-z][a-zA-Z0-9]*$`（`ink950_40` 一类下划线色名） |
| `kotlin:S1192` | 3 | MAJOR | 字符串字面量重复（`not found`、`-pix_fmt`、`AirMirror PC`） |
| `kotlin:S6518` | 3 | MAJOR | `ByteBuffer.get(int)` 被误判为集合索引访问 |
| `kotlin:S6619` | 3 | MAJOR | `!!` 被判定为恒成功（前置判空已保证非空） |
| `kotlin:S899` | 3 | MINOR/BUG | `File.delete()` 返回值未使用 |
| `kotlin:S1066` | 2 | MAJOR | 可合并的嵌套 `if` |
| `kotlin:S1481` | 2 | MINOR | 未使用的局部变量 |
| `kotlin:S1125` | 1 | MINOR | 布尔字面量可简化 |
| `kotlin:S1128` | 1 | MINOR | 未使用的 import（疑似误报） |
| `kotlin:S2116` | 1 | MINOR | `ByteArray.toString(Charset)` 被误判为数组 `toString` |
| `kotlin:S4144` | 1 | MINOR | 两个函数实现完全相同 |

## 4. 文件分布

| 文件 | 数量 |
| --- | --- |
| `app/.../ui/ThemeTokens.kt` | 7 |
| `app/.../ui/SenderActivity.kt` | 6 |
| `pc-client/.../FfmpegCaptureEncoder.kt` | 5 |
| `pc-client/.../audio/WasapiLoopbackCapture.kt` | 3 |
| `pc-client/.../audio/PcmConverter.kt` | 3 |
| `app/.../ui/ReceiverActivity.kt` | 3 |
| `app/.../dlna/Ssdp.kt` | 2 |
| `pc-client/.../MdnsDiscovery.kt` | 2 |
| `pc-client/.../Onboarding.kt` | 2 |
| `pc-client/.../SenderEngine.kt` | 2 |
| `app/.../perf/PerfSummary.kt` | 2 |
| 其余 9 个文件各 1 条 | 9 |

## 5. 重点问题研判

1. **S3776 ×18 是本轮主线**：集中在 Android 两个 Activity（`showPinEditor`、`refreshPinArea`、`refreshEntryVisibility`、`deviceHeader`、`renderEmptyState`）、PC 端采集/发现/向导（`runLoop`、`splitAnnexB`、`decodeData`、`readName`、`scanNetwork`、`startDiscovery`、`runFfmpeg`）以及 `AudioOut.pump`、`Ssdp.localIpv4`、`PerfSummary` 两个聚合函数。多数是历史长方法叠加 UI 分支，需要结构性拆函数而非改条件。
2. **S117 ×7 是命名规则冲突**：Raw 色板用 `ink950_40` 表达「ink950 + 40% alpha」，语义清晰但不符合 Kotlin 参数命名正则；改为 `ink950A40` 等 camelCase，保留 alpha 语义与全部调用点。
3. **S6518 ×3 为规则误报**：`ByteBuffer.get(offset)` 是绝对位置读，不是索引访问；按技能 NOSONAR 规范就地注明理由，不改运行代码。
4. **S1128 ×1 疑似误报**：`WasapiLoopbackCapture.kt` 第 3 行 `import com.sun.jna.Function`，同文件第 224 行 `Function.getFunction(...)` 确实使用；就地 NOSONAR 注明。
5. **S2116 / S1125 用等价写法消除**：`ByteArray.toString(Charset)` 改为 `String(bytes, Charsets.UTF_8)`；布尔字面量改为直接表达式。

## 6. 修复策略

按严重度排序执行：CRITICAL（S3776×18）→ MAJOR（S1192/S6518/S6619/S1066）→ MINOR/BUG（S117/S899/S1481/S1125/S1128/S2116/S4144）。

- 能通过结构重构消除的，一律改代码（18 条 S3776 全部拆出私有 helper，未使用 NOSONAR 规避）。
- 规则误报（S6518、S1128）按 NOSONAR 规范就地注明，理由必须可复核。
- 命名类（S117）改标识符并同步全部引用与测试。
- 行为等价类（S2116/S1125/S4144/S6619）改为更明确的等价写法，不引入语义变化。

## 7. 结论

基线 45 条问题全部纳入修复清单，无 SECURITY 漏洞；其中 41 条 CODE_SMELL、4 条 BUG。修复前质量门禁为 ERROR（`new_coverage=0`，未接 JaCoCo；`new_security_hotspots_reviewed=0`，2 个硬编码组播地址热点待复核）。

原始问题清单：`docs/sonar-reports/before-issues-20261126.json`（45 条，SonarQube API 原样导出）。
