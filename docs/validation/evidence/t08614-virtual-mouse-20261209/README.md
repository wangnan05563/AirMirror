# T08614 虚拟鼠标验证记录

日期：2026-12-09  
环境：Windows，API 34 AVD `am_t07194`（`emulator-5554`，1080×2400），无物理真机

## 已执行

1. 完整单元测试
   - 命令：
     `gradlew.bat --no-daemon :app:testDebugUnitTest :app:assembleDebug`
   - 结果：`BUILD SUCCESSFUL`，166 个测试套件、1185 个测试、0 failures、0 skipped。
   - 本任务新增：`VirtualMouseControllerTest` 9 条、`VirtualMouseCursorUiTest` 1 条；`ControlOverlayUiTest` 新增 3 条工具条/开关断言，全部通过。
2. 构建
   - 产物：`release/build/app/outputs/apk/debug/AirMirror-0.1.0-m0-universal-debug.apk`
   - 大小：6,982,097 bytes；时间：2026-12-09 04:53:19。
3. AVD 安装与冷启动
   - `adb install` 成功；`MainActivity` `topResumedActivity`；logcat 无 `FATAL EXCEPTION`。
4. 主题守卫
   - `ThemeTokenGuardTest` 通过，左键闪烁 120ms 复用 `Theme.DURATION_FOCUS_MS`，未新增硬编码时长。

## 未完成验证（诚实缺口）

- 未做“手机 AVD → PC 客户端”端到端点击/拖拽验收：当前环境没有可勾选“允许被控制”的 PC 客户端授权会话，也没有物理真机。
- 因此 T08614 只能回传 `done + verified=false`；不能声明 PC 端实际左/右键、指针手感已实测。
- AVD 启动验证只覆盖应用可安装、可启动、无崩溃；控制浮层的 4 个按钮布局由 Robolectric 360dp 测试覆盖，不是 AVD 投屏中截图。

## 复验入口

- 单测：`gradlew.bat --no-daemon :app:testDebugUnitTest --tests "io.github.wangnan05563.airmirror.ui.VirtualMouse*" --tests "io.github.wangnan05563.airmirror.ui.ControlOverlayUiTest"`
- 真机/PC 复验：手机安装同 APK，PC 端 AirMirror 勾选“允许被控制”，手机发起 A2P 控制并逐次允许；按设计文档第 1~9 条验收。
