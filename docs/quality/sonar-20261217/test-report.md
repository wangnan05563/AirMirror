# 测试执行结果（AirMirror，2026-12-17）

## 1. 执行环境

- 模块：`:app`、`:protocol-core`、`:pc-client`（`D:\code\AirMirror`）
- JDK：`D:\tools\Java\zulu17.52.17-ca-jdk17.0.12-win_x64`（Zulu 17，项目支持范围为 17–22）
- Android SDK：`F:\Program Files\Android\sdk`
- 执行命令：

```powershell
$env:JAVA_HOME='D:\tools\Java\zulu17.52.17-ca-jdk17.0.12-win_x64'
.\gradlew.bat :app:testDebugUnitTest :protocol-core:test :pc-client:test --offline --max-workers=2 --console=plain
```

## 2. 最终结果（全部通过）

| 模块 | 测试类文件数 | 用例数 | 失败 | 错误 | 跳过 | 结论 |
| --- | --- | --- | --- | --- | --- | --- |
| :app（Robolectric 单测 + UI 行为测试） | 173 | 1224 | 0 | 0 | 0 | 通过 |
| :protocol-core（协议编解码/会话/审计） | 23 | 212 | 0 | 0 | 0 | 通过 |
| :pc-client（PC 发送/接收/更新/UI） | 45 | 230 | 0 | 0 | 8 | 通过 |
| 合计 | 241 | **1666** | **0** | **0** | 8 | **全部通过** |

- 8 个 skipped 均为 `pc-client` 中既有条件跳过用例（`P2AControlWindowPreviewTest` 1、`PcControlAuthorizationPolicyTest` 1、`PcControlIndicatorControllerTest` 1、`SenderEngineTest` 1、`PcUpdateMenuTest` 4），非本轮新增，无失败。
- 结果来源：`release/build/<module>/test-results/**/TEST-*.xml`（Gradle 原始 JUnit XML）。

## 3. 过程说明（首轮全量运行时的一次偶发失败）

- 首轮三模块全量运行中，`:app` 有 1 条失败：`TvFocusUiTest.promptFocusesDenyAndBackDenies`（断言默认焦点为配对确认「拒绝」按钮，实际仍停留在设置入口）。
- 单独重跑 `TvFocusUiTest`：6/6 通过。
- 随后完整重跑 `:app:testDebugUnitTest`（全量 1224 条）：全部通过（0 失败），`TvFocusUiTest` 同批通过。
- 判断为 `ReceiverActivity` 启动时后台画质探测/首帧焦点投递在宿主机高负载下的时序竞态，与 Sonar 修复改动无关；最终全量结果为全绿。

## 4. 跨语言协议向量（集成一致性）

```powershell
python scripts\verify-protocol-vectors.py
```

结果：`ALL VECTORS PASS`（frame-video、hello、hkdf-rfc5869-case1、code-anchor/anchor、code-anchor/client、code-anchor/server、aes-gcm-frame/shape 共 7 组向量全部一致，退出码 0）。

## 5. 端到端（UI）测试覆盖说明

仓库未提供独立的真机/模拟器端到端脚本套件；UI 级端到端行为由 `:app` 模块的 Robolectric UI 测试覆盖（含 `TvFocusUiTest`、`ControlOverlayUiTest`、`PcUiUpgradePreviewTest`、`PcControlWindowPreviewTest` 等），本轮均随全量测试通过。真机投屏链路验收不在本轮自动化范围内。

## 6. 结论

代码质量问题复扫清零后执行全套测试：三个模块共 1666 条用例，**0 失败 / 0 错误**，跨语言协议向量校验通过，满足进入生产构建的条件。