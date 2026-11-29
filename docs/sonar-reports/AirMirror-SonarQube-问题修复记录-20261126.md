# AirMirror SonarQube 问题修复记录（2026-11-26）

## 1. 修复总览

| 项 | 值 |
| --- | --- |
| 基线问题 | 45（CRITICAL 21 / MAJOR 10 / MINOR 14；CODE_SMELL 41 / BUG 4） |
| 修复方式 | 代码重构 43 处、NOSONAR 2 处（均为已复核误报） |
| 复扫结果 | **0 问题**（`violations=0`、`bugs=0`、`code_smells=0`、`vulnerabilities=0`） |
| 编译验证 | `:app:compileDebugKotlin`、`:protocol-core:compileKotlin`、`:pc-client:compileKotlin` 全部成功 |

## 2. 逐规则修复明细

### 2.1 `kotlin:S3776` ×18（CRITICAL，认知复杂度）

全部通过拆私有 helper / 提前返回 / 合并同源分支降低到 15 以下，未使用 NOSONAR。

| # | 文件:行 | 函数 | 主要拆分 |
| --- | --- | --- | --- |
| 1 | `app/.../dlna/Ssdp.kt:353` | `localIpv4()` | 抽出 `siteLocalHost(address)`；保持「命中 LAN 立即返回、否则记回退」的原有短路行为 |
| 2 | `app/.../media/AudioOut.kt:139` | `pump()` | 抽出 `writeLocked(pcm, generation)` 与 `anchorAt(pcm)`，写/计数/锚定仍同锁 |
| 3 | `app/.../perf/PerfSummary.kt:56` | `PerfSummaryReader.latest()` | 抽出 `lastSessionId()`、`applyEvent()`、`dropEvent()` |
| 4 | `app/.../perf/PerfSummary.kt:141` | `DiagnosticReport.summaryText()` | 抽出 `durationOf/codecDetail/latencyDetail/dropLabel/dropDetail/audioDetail` |
| 5 | `app/.../ui/ErrorStateCard.kt:103` | `renderActions()` | 抽出 `actionButton()`、`actionLayout()`、`actionDescription()`、`applyCompactPadding()` |
| 6 | `app/.../ui/ReceiverActivity.kt:1136` | `showPinEditor()` | 抽出 `pinEntryText()`、`pinEditorContent()`、`addPinKeypad()`、`pinKey()`、`applyPinKey()`、`renderPinEntry()` |
| 7 | `app/.../ui/ReceiverActivity.kt:2144` | `refreshPinArea()` | 抽出 `renderPinMode()`、`describePin()`、`renderTrustedOnlyMode()` |
| 8 | `app/.../ui/SenderActivity.kt:556` | `refreshEntryVisibility()` | 抽出 `applyEntryRows()`、`visibleIf()`、`entryHint()` |
| 9 | `app/.../ui/SenderActivity.kt:852` | `deviceHeader()` | 抽出 `deviceNameLabel()`、`deviceTagChip()`、`handleHeaderClick()` |
| 10 | `app/.../ui/SenderActivity.kt:967` | `renderEmptyState()` | 抽出 `checkEmptyNetwork()`、`showNetworkProblem()`、`renderNoCause()`、`bindDiagnosis()`、`bindDiagnosisWith()` |
| 11 | `pc-client/.../FfmpegCaptureEncoder.kt:81` | `runLoop()` | 抽出 `handleEarlyExit()`、`finishProcess()`；`ddagrabFallbackDone` 提升为字段 |
| 12 | `pc-client/.../H264VideoEncoder.kt:90` | `splitAnnexB()` | 抽出 `startCodeLength()`，起始码 3/4 字节判定单点化 |
| 13 | `pc-client/.../MdnsDiscovery.kt:237` | `decodeData()` | PTR/SRV/TXT/A/AAAA 各自 `decodeXxx()` + `ipv4Text()`/`ipv6Text()` |
| 14 | `pc-client/.../MdnsDiscovery.kt:307` | `readName()` | 抽出 `pointerTarget()`、`labelText()`，压缩指针与标签边界分离 |
| 15 | `pc-client/.../Onboarding.kt:471` | `scanNetwork()` | 抽出 `collectNetChoices()`、`isVpn()`、`renderNoNetwork()`、`renderNetworks()` |
| 16 | `pc-client/.../Onboarding.kt:593` | `startDiscovery()` | 抽出 `addFoundDevice()`、`removeLostDevice()`、`tickDiscovery()` |
| 17 | `pc-client/.../SenderEngine.kt:183` | `runFfmpeg()` | 抽出 `transmit()`、`canSendFrames()` |
| 18 | `pc-client/.../audio/WasapiLoopbackCapture.kt:67` | `runLoop()` | 抽出 `startCapture()`、`captureLoop()`、`drainPacket()`；新增 `CaptureSetup` |

### 2.2 `kotlin:S117` ×7（MINOR，参数命名）

`app/.../ui/ThemeTokens.kt` 的 Raw 色板参数由下划线 alpha 后缀改为 camelCase：

| 原 | 新 |
| --- | --- |
| `ink950_40` | `ink950A40` |
| `ink950_80` | `ink950A80` |
| `ink950_90` | `ink950A90` |
| `ink900_20` | `ink900A20` |
| `ink900_90` | `ink900A90` |
| `teal500_20` | `teal500A20` |
| `teal500_12` | `teal500A12` |

同步更新：`RawPalette.midnight` 命名参数、`app/src/debug/.../ThemePreviewActivity.kt`、`app/src/test/.../ThemeTokensTest.kt`。语义（色值 + alpha 百分比）不变。

### 2.3 `kotlin:S1192` ×3（MAJOR，重复字面量）

| 文件 | 常量 | 替换处 |
| --- | --- | --- |
| `app/.../web/BrowserCastServer.kt` | `NOT_FOUND = "not found"` | 404 的三条拒绝路径 |
| `pc-client/.../FfmpegCaptureEncoder.kt` | `PIX_FMT_ARG = "-pix_fmt"` | ddagrab/gdigrab 四条命令 |
| `pc-client/.../Main.kt` | `DEFAULT_DEVICE_NAME = "AirMirror PC"` | 输入框初值、空名兜底、命令行缺省 |

### 2.4 `kotlin:S6619` ×3（MAJOR，`!!` 恒成功）

| 文件 | 修法 |
| --- | --- |
| `pc-client/.../FfmpegCaptureEncoder.kt:255/259` | 引入 `goodConfig = config?.takeIf { it.size >= 16 }`；CONFIG 打包改为 `packChangedConfig(goodConfig, changed)`，消除两处 `!!` |
| `pc-client/.../SenderEngine.kt:135` | 引入 `audioTool = ffmpeg?.takeIf { WasapiLoopbackCapture.isSupported() }`，`startAudio(conn, audioTool)` 用智能转换，去掉 `ffmpeg!!` |

### 2.5 `kotlin:S899` ×3（MINOR/BUG，`File.delete()` 返回值）

`app/.../ui/SenderActivity.kt` 新增：

```kotlin
private fun discardCapture(file: File?) {
    if (file != null && !file.delete()) Log.w(TAG, "临时扫码照片删除失败：${file.name}")
}
```

三处（扫码取消、识别后清理、`onDestroy`）改为调用 `discardCapture(...)`，删除失败只记日志，不阻断主流程。

### 2.6 `kotlin:S1066` ×2（MAJOR，嵌套 if）

| 文件 | 修法 |
| --- | --- |
| `app/.../ui/ReceiverActivity.kt:1731` | `onBackPressed` 的首启引导判断合并为单个 `if (... && onboardStep > 1)` |
| `pc-client/.../FfmpegCaptureEncoder.kt:249` | 短 CONFIG 告警合并为 `config != null && config.size < 16 && lastConfig == null && !invalidConfig` |

### 2.7 `kotlin:S1481` ×2（MINOR，未使用变量）

| 文件 | 修法 |
| --- | --- |
| `app/.../dlna/Ssdp.kt:247` | `for ((target, payload) in replies)` → `for ((_, payload) in replies)` |
| `pc-client/.../audio/WasapiLoopbackCapture.kt:89` | 删除未使用的 `val formatPtr = mixFormat`（直接使用 `format.blockAlign`） |

### 2.8 单条规则

| 规则 | 文件:行 | 修法 |
| --- | --- | --- |
| `S1125` | `app/.../ui/TwoStepCastPolicy.kt` | `expired` 改为直接布尔表达式，去掉字面量三元 |
| `S2116` | `app/.../pairing/LastCastTarget.kt` | `bytes.toString(Charset)` → `String(bytes, Charsets.UTF_8)` |
| `S4144` | `pc-client/.../audio/AudioSilenceWatch.kt` | `reset()` 改为 `onSound()` 委托，消除同实现重复 |
| `S6518` ×3 | `pc-client/.../audio/PcmConverter.kt:53–55` | **NOSONAR**：`ByteBuffer.get(offset)` 是绝对位置读，不是索引访问（规则误报） |
| `S1128` | `pc-client/.../audio/WasapiLoopbackCapture.kt:3` | **NOSONAR**：同文件 224 行 `Function.getFunction(...)` 确有使用（规则误报） |

## 3. 复扫验证

| 项 | 值 |
| --- | --- |
| 复扫 CE | `2b99bf70-607b-43e7-85d5-93d97d0f8b25`，SUCCESS |
| OPEN 问题 | **0** |
| bugs / code_smells / vulnerabilities | 0 / 0 / 0 |
| new_violations | 0（质量门禁条件 OK） |
| 新增重复率 | 0.14096%（阈值 3%，OK） |

## 4. 质量门禁说明（未改服务端配置）

复扫后质量门禁仍为 **ERROR**，两条条件不达标，均为基础设施/待人工复核项：

1. `new_coverage = 0.0`（阈值 ≥80%）：项目未接入 JaCoCo，Sonar 收不到覆盖率报告，与本轮代码质量无关；接覆盖率插件属于构建配置变更，需要单独任务。
2. `new_security_hotspots_reviewed = 0.0`（阈值 100%）：项目存在 2 个 Security Hotspot，均为**组播地址常量**：
   - `app/.../dlna/Ssdp.kt:20`：SSDP 组播地址（239.255.255.250）
   - `pc-client/.../MdnsDiscovery.kt:158`：mDNS 组播地址（224.0.0.251）
   两者是协议规定的链路本地组播地址，不是用户输入或外连目标；建议在 Sonar UI 复核为 SAFE。按技能约定，服务端问题状态变更需用户确认后执行，本轮未擅自修改。

其余条件：`new_violations=0` OK、`new_duplicated_lines_density=0.14096%` OK。

## 5. 编译与测试

| 步骤 | 结果 |
| --- | --- |
| 三模块编译（debug + app 单测源码） | 成功（`docs/sonar-reports/tests-full4-20261126.log`） |
| 单元测试（`:app` / `:protocol-core` / `:pc-client`） | **1044 个用例全部通过**：`:app` 946、`:protocol-core` 62、`:pc-client` 36；failures=0、errors=0、skipped=0（`docs/sonar-reports/tests-full4-20261126.log`，BUILD SUCCESSFUL in 25m 51s） |
| 生产构建 | 成功：`release/release/AirMirror-0.1.0-m0-universal-release.apk`，2,405,521 B，SHA-256 `CC997CCC09587B49BBF5F2B3D42AC0301D3D91BB4600119A84BA9C917A04E149`，BUILD SUCCESSFUL in 9m 15s（`docs/sonar-reports/build-release-20261126.log`） |

## 6. 风险与后续

- 18 个 S3776 方法是**纯结构拆分**，未改业务分支与调用顺序；其中 `AudioOut.pump` 的写/计数/锚定仍在同一把 `writeLock` 内，`Wasapi.runLoop` 的 COM 生命周期与事件顺序保持不变。
- 测试覆盖以 Robolectric/JVM 单测为主；Android instrumentation 与真机投屏链路不在本轮自动化范围。
- 若要质量门禁转绿：接入 JaCoCo 并把报告喂给 Sonar（覆盖率项），并在 Sonar UI 把 2 个组播地址热点复核为 SAFE（热点项）。
