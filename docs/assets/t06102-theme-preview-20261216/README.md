# T06102 主题预览页真机（模拟器）启动验证 — 2026-12-16

## 环境

- 设备：Android 模拟器 AVD `mb_clean_34`（`sdk_gphone64_x86_64`，Android 14 / API 34，1080×2340 @ 440dpi，无 Play Store）
- 构建：`:app:assembleDebug --offline`（JDK 17，BUILD SUCCESSFUL）
- APK：`release/build/app/outputs/apk/debug/AirMirror-0.1.0-m0-universal-debug.apk`，7,743,215 B，SHA-256 `5C11888FB738CE0346A58D532ABA2994ACE7C19ABB3CAE071F50A7B9F3EF4629`
- 安装后 `dumpsys package`：`versionName=0.1.0-m0`，`versionCode=261214001`，`minSdk=22`，`targetSdk=35`
- 说明：本次 APK 由 G10 工作区代码构建（HEAD `ec50a90` + 会话前已存在的未提交改动），未触动这些改动、也未纳入本证据提交。

## 启动步骤与结果

1. `adb install -r -t AirMirror-0.1.0-m0-universal-debug.apk` → `Success`
2. `adb shell am force-stop io.github.wangnan05563.airmirror`
3. `adb shell am start -W -n io.github.wangnan05563.airmirror/io.github.wangnan05563.airmirror.ui.ThemePreviewActivity`
   - `Status: ok`，`LaunchState: COLD`，`TotalTime: 1905`
   - `topResumedActivity=.../.ui.ThemePreviewActivity`，`mCurrentFocus=Window{... ThemePreviewActivity}`
   - logcat 无 `FATAL EXCEPTION` / `AndroidRuntime` 崩溃
4. `uiautomator dump`（首屏，43 个节点）：标题 `Midnight Theme Tokens`、`Raw · 原始层`（8 色板）、`Semantic · 语义层`；截图可见标题与色板完整显示、未被状态栏/手势条遮挡。
5. `input touchscreen swipe 540 1800 540 300 800` 后再次 dump/screencap：滚动到 `Component · 组件层`（主操作/次操作/兜底/协议标签/离线标签/不支持）、`Typography · 字阶`（40/32/24/14sp）、`Metrics · 刻度`（圆角 14/16/12/24/6dp、动效 120/200/150ms、5% 安全区 @1920×1080 = 96px/54px、OLED 能力位 `supportsTrueBlack=true, releaseSelectable=false`），内容完整可达。

## 产物

| 文件 | SHA-256（前 16 位） | 说明 |
| --- | --- | --- |
| `theme-preview-top-1080x2340.png` | `E9F63DDD708F8574` | 首屏截图（Midnight Theme Tokens / Raw / Semantic） |
| `theme-preview-bottom-1080x2340.png` | `469542578922B335` | 滚动到底截图（Component / Typography / Metrics / OLED 能力位） |
| `theme-preview-top.xml` | `4781AA66F9ED5158` | 首屏 uiautomator dump |
| `theme-preview-bottom.xml` | `8BC9AF95748CFF58` | 滚动后 uiautomator dump |

## 附带验证：发送端飞行模式空态（AM-NET-04）

同一模拟器上开启飞行模式（`cmd connectivity airplane-mode enable`，`settings get global airplane_mode_on` → `1`，关闭 Wi-Fi/数据）后启动 debug 导出的 `SenderActivity`，`uiautomator dump`（`sender-airplane-am-net-04.xml`）实际出现：

- `错误码 AM-NET-04` / `手机没有联网` / `打开 Wi-Fi 或手机热点，连上和电视同一个网络后再试。` / 按钮 `去设置`、`重试发现`

即 T06106/T06107 的 `NO_NETWORK` 判定在真实 Android 14 系统（非 Robolectric）上生效，错误卡与插画组件由 `ErrorStateCard`/`ErrorIllustrationView` 实际渲染。
该页已启用 `FLAG_SECURE`（T06832），`screencap` 返回 0 字节且 SurfaceFlinger 记录 `FB is protected: PERMISSION_DENIED`，故该状态只保留 UI dump、不提供截图（隐私保护按设计生效）。
