# PC 端 UI 升级实施记录（T08621）

> 依据：`docs/product/PC端UI升级方案-v1.0-20261209.md`（FlatLaf + MigLayout、6 类窗口改造）+ `docs/demo/pc-client-ui-demo.html`（亮色令牌、三组两栏、短字段定宽、窄屏单列、日志区伸缩）。
> 结论：方案与 DEMO 已落地到代码；构建、单测、无界面自检通过；主窗口 1180/760 两种宽度、授权弹窗、被控条、更新条均已出离屏渲染图。真实窗口截图仍受当前 Agent 会话无屏幕设备限制，向导与文件窗口需在桌面会话复验（步骤见文末）。

## 1. 完成范围

| 窗口/组件 | 改造结果 |
| --- | --- |
| 主窗口 `PcSenderFrame` | 12 行单列 → 「连接 / 画质与声音」双栏 + 独立「授权与安全」2×2 分组；动作行、可伸缩日志、状态栏；<980dp 折单列，表单区可纵向滚动 |
| 首次向导 `OnboardingWizard` | 深色自绘 → 亮色卡片；步骤胶囊；短字段（端口/投屏码）96dp 定宽；窗口最小尺寸按 DPI 缩放 |
| 被控授权弹窗 `PcControlAuthorizationDialog` | 去掉固定 420×240，内容驱动卡片；长设备名/文案换行；倒计时与默认拒绝逻辑不变 |
| 被控常驻条 `PcControlIndicator` | 深色圆角条；停止按钮改为内边距驱动（不再写死 112×48）；长设备名截断不挤压按钮 |
| 文件传输 `FileTransferWindow` | 去掉 960×620 与左栏写死 400 宽；两栏 45% / 55% 比例；<980dp 上下单列；列表与任务区随高度分配 |
| 更新条/菜单 `PcUpdateBanner` / `PcUpdateMenu` | 更新条改浅蓝提示卡；进度条按 DPI 缩放；三个弹窗尺寸改为 `pack()`/缩放令牌 |

## 2. 依赖与版本约束

`pc-client/build.gradle.kts` 新增：

- `com.formdev:flatlaf:3.8`：统一主题、圆角、HiDPI 缩放（Apache-2.0）。
- `com.miglayout:miglayout-swing:11.4.2`：两栏、`grow/push`、窄屏重排（BSD-3-Clause）。

**版本约束（实测）：** MigLayout `11.5.2` 的 class 版本为 65（要求 Java 21），本项目运行时为 Java 17（`zulu17.0.12`），会抛 `UnsupportedClassVersionError`。固定 `11.4.2`（class 55）。打包后 `lib` 由 7.8MB 增至 9.0MB（+1.2MB）。

## 3. 统一令牌

新增 `PcTheme.kt`，色值与 DEMO `:root` 对齐，其他窗口不再散写颜色：

| 令牌 | 值 | 用途 |
| --- | --- | --- |
| `surface` | `#EEF1F5` | 窗口底色 |
| `card` | `#FFFFFF` | 卡片/表单 |
| `textPrimary` / `textSecondary` | `#1F2933` / `#6B7785` | 主/次文字 |
| `line` | `#DFE4EA` | 分隔线与卡片描边 |
| `accent` / `accentSoft` | `#2563EB` / `#EAF1FF` | 主按钮、提示条 |
| `ok` / `warn` | `#0F766E` / `#B45309` | 安全提示 / 默认关闭提示 |
| `logBackground` / `logText` | `#0F172A` / `#CBD5E1` | 日志与任务区 |
| `RADIUS_DP` / `GAP_DP` | `10` / `14` | 圆角 / 间距 |

所有像素均经 `UIScale.scale()` 或 `PcTheme.scale()`；字号从 L&F 字体派生（12/13/14/16/22pt），不写死屏幕像素。

## 4. 自适应口径

- **窗口宽度 ≥ 980dp**：连接 / 画质与声音左右两栏；授权四卡 2×2。
- **< 980dp**：两卡上下排列、授权四卡单列；表单区自动出现纵向滚动条，日志与状态栏始终可见。
- **短字段**：端口、投屏码 `96dp`，设备名 `180dp`；IP、设备下拉、日志区吃掉剩余宽度。
- **高度**：日志区 `growy + pushy` 吃掉多余高度；窄屏表单区与日志按 0.25 / 1 的权重分配，表单溢出时自身滚动。
- **初始/最小尺寸**：主窗口初始 1100×620、最小 720×480（均为缩放令牌）；向导最小 680×460；文件窗口最小 720×480。仅作可用性下限，布局随尺寸重排，不再 `pack()` 定死。

## 5. 改动文件

绝对路径（工作树 `D:\code\AirMirror-t08621`，对应主线 `D:\code\AirMirror`）：

- `D:\code\AirMirror-t08621\pc-client\build.gradle.kts`：新增 FlatLaf / MigLayout 依赖与版本说明。
- `D:\code\AirMirror-t08621\pc-client\src\main\kotlin\io\github\wangnan05563\airmirror\pc\PcTheme.kt`：令牌、FlatLaf 安装、`PcCard`/`PcPill`、表单小工具。
- `D:\code\AirMirror-t08621\pc-client\src\main\kotlin\io\github\wangnan05563\airmirror\pc\PcMainLayout.kt`：主窗口可视骨架（两栏/单列、滚动表单、日志区）与 `applyResponsive`。
- `D:\code\AirMirror-t08621\pc-client\src\main\kotlin\io\github\wangnan05563\airmirror\pc\Main.kt`：保留全部业务监听；`PcTheme.install()` 先于组件创建；接入 `PcMainLayout`；去 600×400 固定最小尺寸；宽度变化驱动重排。
- `D:\code\AirMirror-t08621\pc-client\src\main\kotlin\io\github\wangnan05563\airmirror\pc\Onboarding.kt`：亮色卡片、步骤胶囊、短字段定宽、去 700×500 固定最小尺寸。
- `D:\code\AirMirror-t08621\pc-client\src\main\kotlin\io\github\wangnan05563\airmirror\pc\ControlAuthorizationDialog.kt` + `PcAuthorizationView.kt`：内容驱动弹窗；可视内容抽为可离屏渲染的面板。
- `D:\code\AirMirror-t08621\pc-client\src\main\kotlin\io\github\wangnan05563\airmirror\pc\ControlIndicator.kt`：圆角深色条、内边距按钮；可视条抽为 `PcIndicatorBar`。
- `D:\code\AirMirror-t08621\pc-client\src\main\kotlin\io\github\wangnan05563\airmirror\pc\FileTransferWindow.kt`：两栏比例、窄屏单列、列表/任务区伸缩、去固定尺寸。
- `D:\code\AirMirror-t08621\pc-client\src\main\kotlin\io\github\wangnan05563\airmirror\pc\update\PcUpdateBanner.kt`：主题化提示卡、缩放进度条。
- `D:\code\AirMirror-t08621\pc-client\src\main\kotlin\io\github\wangnan05563\airmirror\pc\update\PcUpdateMenu.kt`：下载/说明弹窗去固定尺寸，改 `pack()`/缩放内容尺寸。
- `D:\code\AirMirror-t08621\pc-client\src\test\kotlin\io\github\wangnan05563\airmirror\pc\PcUiUpgradePreviewTest.kt`：离屏证据图生成器（headless 可跑）。

## 6. 验证

### 6.1 构建

```
.\gradlew.bat :pc-client:installDist
BUILD SUCCESSFUL
lib 14 个 jar，合计 9.0 MB
```

### 6.2 单元测试

```
.\gradlew.bat :pc-client:test
BUILD SUCCESSFUL
41 个 suite / 203 tests / 0 failures / 8 skipped
```

### 6.3 无界面自检

```
release\build\pc-client\install\pc-client\bin\pc-client.bat --self-check
AIRMIRROR_PC_SELF_CHECK_OK version=17.0.12 ...
```

### 6.4 视觉证据

改造前（基线，取自 T08592 安装包验收截图，旧 UI 为 12 行单列、600×400 最小尺寸，底部按钮已被裁）：

![改造前主窗口](assets/t08621-pc-ui-20261209/t08621-before-main-t08592.png)

改造后 · 主窗口 1180×780（双栏，授权 2×2，日志吃掉多余高度）：

![改造后主窗口宽屏](assets/t08621-pc-ui-20261209/t08621-main-wide.png)

改造后 · 主窗口 760×780（单列 + 表单区滚动，日志与状态栏保持可见）：

![改造后主窗口窄屏](assets/t08621-pc-ui-20261209/t08621-main-narrow.png)

改造后 · 授权弹窗（内容驱动，不再固定 420×240）：

![授权弹窗](assets/t08621-pc-ui-20261209/t08621-auth-dialog.png)

改造后 · 被控常驻条（按钮改为内边距驱动）：

![被控常驻条](assets/t08621-pc-ui-20261209/t08621-indicator.png)

改造后 · 更新条（浅蓝提示卡）：

![更新条](assets/t08621-pc-ui-20261209/t08621-update-banner.png)

> 证据图由 `PcUiUpgradePreviewTest` 在当前无屏幕设备的 Agent 会话中离屏渲染生成（`pc-client/release/build/pc-ui-preview`），不依赖真实窗口。
> 向导与文件传输窗口依赖 `JDialog/JFrame`，本会话 AWT 报 `no screen devices` 无法截图；代码已按同一令牌改造，需在桌面会话按第 8 节复验。

## 7. 边界与未做项

- 主题只落地 DEMO 的亮色；暗色/跟随系统未做（方案评审未拍板，保守按 DEMO 执行）。
- 「文件访问」在授权区呈现为信息卡（由手机侧授权决定，未连接时入口置灰），不是第四个开关；文件按钮原逻辑与入口不变。
- 向导、文件传输窗口的**视觉截图**缺失（环境无显示设备），非功能缺失。

## 8. 桌面会话人工复验清单

1. `pc-client.bat` 启动，主窗口默认 1100×620；拖宽到 ≥980dp，确认双栏与授权 2×2；缩到 760×600，确认单列、表单滚动、日志/状态栏仍可见。
2. 「设置向导」逐步骤走完，确认胶囊高亮、卡片不出现深色底、短字段不拉满整行。
3. 手机发起被控：确认授权弹窗长设备名换行、倒计时颜色、默认按钮为「拒绝」；允许后常驻条出现，停止按钮文字不换行。
4. 连接手机后打开「文件」窗口：宽屏左右两栏 45/55，窄屏上下单列；列表与任务区随窗口高度伸缩。
5. 「帮助 → 检查更新」：下载进度弹窗按内容自适应，不出现固定 520×110 被裁切。
