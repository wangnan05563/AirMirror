# AirMirror SonarQube 代码质量治理修复记录（2026-12-17）

## 1. 基线扫描

- 扫描实例：本机 SonarQube `http://localhost:9200`，项目 Key `AirMirror`
- 基线报告：`issues-before.json`、`qualitygate-before.json`（同目录）
- 基线问题总数：**89**
  - 严重级别：CRITICAL 49、MAJOR 27、MINOR 13
  - 类型：BUG 7、CODE_SMELL 82、VULNERABILITY 0
  - 质量门：OK
- 主要规则分布：`kotlin:S3776` 认知/圈复杂度过高 ×31、`kotlin:S1192` 重复字面量 ×16、`kotlin:S6619` ×10、`kotlin:S899` ×7、`kotlin:S107` 参数过多 ×4、`kotlin:S1128` ×4、`kotlin:S1186` ×2、`kotlin:S1481` ×2、`kotlin:S6615` ×2、`kotlin:S6510/S6511/S6516` 各 ×2，以及 `S6532/S4144/S1871/S6517/S1066` 各 ×1。

## 2. 修复方式摘要

按 `Blocker > Critical > Major > Minor > Info` 顺序对基线 89 条问题全部落码修复，未改业务协议与用户可见行为：

1. **复杂度治理（S3776，主要项）**：将超长函数按职责拆分为私有辅助函数/数据类型，包括 `ControlPacket.encode`、`FilePacketCodec.encode/decode`、`TextClipboardSession.handle`、`FileTransferSession`、`MdnsDiscovery.announce`、`SenderFallback`、`P2AControlPackets`、`ReceiverActivity.onCasting`、`PcUpdateMenu` 检查结果分支、`P2AControlOverlayController` 与 `P2AGestureTranslator` 的手势/路径处理等。
2. **重复字面量治理（S1192）**：抽取私有常量或配置项，覆盖 DLNA MIME 类型、协议字符串、UI 文案与更新提示等重复文本。
3. **代码坏味道与规范性修复**：消除不安全 `!!` 与冗余判空（S6619）、合并/收紧异常处理（S899）、拆分超长参数列表（S107）、清理未使用导入/局部变量/空函数（S1128/S1481/S1186/S1487 等）、修正不必要的类型判断/比较与返回结构（S6510/S6511/S6516/S6532/S4144/S1871/S6517/S1066），并对构造器及测试调用方同步适配。
4. **测试代码同步**：`SenderFallbackTest.kt` 适配 `SenderFallback` 新增 `Gear` 数据类型后的构造参数。
5. **编译回归修复**：`FilePacketCodec.putTaskId` 参数类型修正为 `MutableMap<String,String>`；`ReceiverActivity` 拆分后括号平衡修复；`P2AControlOverlayController.tick` 显式声明 `Runnable` 解决递归类型推断；`P2AGestureTranslator.finishPointer` 的 `duration` 显式声明 `Long` 以匹配 `Path.durationMs`。最终 `:app:compileDebugKotlin` 通过。

## 3. 修改范围

共修改 47 个源码/测试文件（整理后版本），覆盖三个模块：

- `app`（19）：DLNA、音频输出、P2A 无障碍/悬浮控制、性能追踪、接收会话、采集服务、接收界面、TV 焦点、APK 下载与安装。
- `pc-client`（21）：FFmpeg 编解码、文件传输窗口、主界面与主题、入口、mDNS 发现/广播、引导、桌面安全、图标、发送引擎/回退、P2A 控制包/控制器、接收引擎、更新下载/横幅/菜单。
- `protocol-core`（7）：控制审计日志、控制错误、控制包编解码、设备身份、文件包编解码、文件传输会话、文本剪贴板会话。
- `tests`：`pc-client` 的 `SenderFallbackTest` 同步适配。

> 说明：仓库中另有并行开发任务（T09022 提示框避让）的改动，与本治理无关；本记录仅统计上述 Sonar 修复涉及文件。

## 4. 验证结果

- **复扫（修复后）**：2026-12-17 14:51:41 +0800 提交分析（analysis `415644fc-0ef2-4127-8601-dc58974a7ed4`，CE 任务 `18155d48-7ec6-4981-8903-dadfc921dfa7` SUCCESS）。未解决问题 **89 → 0**（BUG 0、CODE_SMELL 0、VULNERABILITY 0），质量门 `OK`（4 条件全部 OK）；3 条安全热点（`kotlin:S1313`）已评审为 SAFE。数据见 `issues-after.json`、`qualitygate-after.json`、`measures-after.json`、`hotspots-after.json`，可读报告见 `scan-report-before.md` / `scan-report-after.md`。
- **测试（全套）**：`:app:testDebugUnitTest` 1224 通过、`:protocol-core:test` 212 通过、`:pc-client:test` 230 通过（8 条既有条件跳过），合计 1666 条 / 0 失败 / 0 错误；首轮全量中 `TvFocusUiTest.promptFocusesDenyAndBackDenies` 偶发 1 次失败，孤立重跑与全量重跑均通过（详见 `test-report.md`）。跨语言协议向量 `scripts/verify-protocol-vectors.py`：`ALL VECTORS PASS`。
- **生产构建**：`scripts\build.ps1 -Release -SkipTests`（Zulu 17）`BUILD SUCCESSFUL`，`lintVitalRelease` / R8 混淆打包通过；产物 `release\release\AirMirror-0.1.0-m0-universal-release.apk`（3,203,887 字节，SHA-256 `F9BF32CA94AA6D3C65B998E1549F197B5DB538323AB2118564BB92892EAA0A57`），apksigner 校验 v1/v2 签名有效，签名证书 `CN=AirMirror`（SHA-256 `74cf589db41c9f3fabd788cda2caa3e6ecf401bdc42e72c4a230ac502d8dd230`）。

## 5. 备注

- 用户提供的 `sqa_` 令牌与本地 SonarQube 实例不匹配（HTTP 401），本次使用本机实例 `http://localhost:9200` 完成扫描；分析数据全量保存在本目录 JSON 报告中。
- 构建环境：原 `release/.gradle`、`release/build`、`release/kotlin` 是指向已不存在的 `S:\am-quality\*` 的 NTFS junction，已移除失效链接并恢复正常构建目录；交付前已清理 `.scratch/` 等临时日志。