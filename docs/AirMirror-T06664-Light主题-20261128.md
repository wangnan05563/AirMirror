# AirMirror T06664 · Light 主题与系统明暗切换（2026-11-28）

## 结论

Light 语义色板已落地，并由 `Application` 按系统 `UI_MODE_NIGHT` 安装：
系统浅色 → Light，系统深色 → Midnight。实机 1080×2340 截图背景由 `#F5F8FB` 切换为 `#0B1F3A`，整页平均像素差 **188.3 / 255**（T06625 原失败值 6.24 / 255）。

## 改动

- `ThemeTokens.kt`
  - `ThemeId` 增加 `LIGHT`。
  - `RawPalette.light`：背景 `#F5F8FB`、面 `#FFFFFF`、抬升面 `#E8EEF5`、强调 `#0E7C72`、主文字 `#102033`、危险 `#B3261E`，二维码保持纯白。
  - `LightTheme` 全量派生 semantic/component，`ThemeResolver.releaseThemes()` 发布 Midnight + Light。
  - `ThemeRuntime.applySystem()` / `ThemeTokens.active` 作为动态取色入口；旧 `Theme` 常量改为 `get()` 动态读当前主题。
- `AirMirrorApp.kt`（新增）+ `AndroidManifest.xml`
  - 进程启动和 `onConfigurationChanged` 时安装主题，避免每个 Activity 各自判断 night mode。
- `ReceiverActivity.kt`
  - 右上「显示设置」底色由 `Theme.SCRIM`（Light 下是 80% 黑）改为组件语义 `cardElevated`，消除浅色页上的深色药丸。
- `ThemeTokensTest.kt`
  - 发布主题集合含 Light；Light/Midnight 背景、主文字必须不同；Light 背景/主文字对比 ≥ 4.5，白面/强调对比 ≥ 3.0；`ThemeId` 集合含 `LIGHT`。

## 验证

| 项 | 结果 |
|---|---|
| 单测 | `:app:testDebugUnitTest --tests ...ThemeTokensTest` → BUILD SUCCESSFUL（10m27s） |
| 构建 | `:app:assembleDebug` → BUILD SUCCESSFUL（8m53s），APK 装机成功 |
| Light 首页 | `docs/assets/t06664-light-dark-20261128/t06664-light-home.png` |
| Dark 首页 | `docs/assets/t06664-light-dark-20261128/t06664-dark-home.png` |
| 像素差 | 1080×2340，mean diff 188.32/255，bbox (0,72,1080,2340) |

实机为 `emulator-5554`（API 34，1080×2340，density 480，font_scale 1.0），`cmd uimode night no/yes` 冷启动对比。

## 边界

- 只验证接收端首页；发送端/关于页/设置页沿用同一 `Theme` 入口，未逐页截图。
- T06625 的多分辨率/200% 字体矩阵仍由 T06666 承接；本次不宣称 AC-20 全矩阵通过。
- 工作区存在其他并发 WIP，本提交只包含本任务文件与两处 `ReceiverActivity` 定点改动。
