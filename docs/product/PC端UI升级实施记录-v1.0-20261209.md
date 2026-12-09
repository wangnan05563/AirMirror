# PC 端 UI 升级实施记录（T08621）

> 依据：`docs/product/PC端UI升级方案-v1.0-20261209.md`（FlatLaf + MigLayout、6 类窗口改造）+ `docs/demo/pc-client-ui-demo.html`（亮色令牌、三组两栏、短字段定宽、窄屏单列、日志区伸缩）。
> 结论：方案与 DEMO 已落地到代码；构建、单测、无界面自检通过；主窗口已在 1920×1080@150% 的真实桌面完成 1100×620 双栏与 760×620 单列验收，修复了首屏高度顶出屏幕、双栏卡片最小宽度溢出和窄屏表单初始滚动位置三个问题。

## 1. 完成范围

| 窗口/组件 | 改造结果 |
| --- | --- |
| 主窗口 `PcSenderFrame` | 12 行单列 → 「连接 / 画质与声音」双栏 + 独立「授权与安全」2×2 分组；动作行固定在表单滚动区下方、始终可见；可伸缩日志、状态栏；<1100dp 折单列，表单区可纵向滚动 |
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

- **窗口宽度 ≥ 1100dp**：连接 / 画质与声音左右两栏；授权四卡 2×2（实测双栏最小内容宽 1056dp，加窗口边距约 1098dp；阈值从 DEMO 的 980 调到 1100）。
- **< 1100dp**：两卡上下排列、授权四卡单列；表单区自动出现纵向滚动条，日志与状态栏始终可见。
- **短字段**：端口、投屏码 `96dp`，设备名 `180dp`；IP、设备下拉、日志区吃掉剩余宽度。
- **高度**：日志区 `growy + pushy` 吃掉多余高度；窄屏表单区与日志按 0.25 / 1 的权重分配，表单溢出时自身滚动；动作行不再放进滚动区，避免「开始投屏」被滚出首屏。
- **初始/最小尺寸**：主窗口初始 1100×620、最小 720×480（均为缩放令牌），并再按 `maximumWindowBounds` 封顶；向导最小 680×460；文件窗口最小 720×480。仅作可用性下限，布局随尺寸重排，不再 `pack()` 定死。
- **高 DPI**：真实桌面 1920×1080、150% 缩放（Java 用户坐标 1280×720）。`pack()` 的 1268×737 首选尺寸会放大到 1902×1105 物理像素，高度超出屏幕；封顶后 1100×620 对应 1650×930，完整落入屏幕。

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
44 个 suite / 217 tests / 0 failures / 0 skipped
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

> 证据图由 `PcUiUpgradePreviewTest` 离屏渲染生成（`pc-client/release/build/pc-ui-preview`），不依赖真实窗口。
> 授权弹窗、向导、文件传输窗口已在真实桌面补做点击验收（见 6.6）；被控常驻条、更新条仍为离屏图。

### 6.5 真实窗口验收（1920×1080 @150%）

G10O4NL 桌面会话实测：物理屏 1920×1080、DPI 150%，Java 用户坐标 1280×720。`pack()` 首屏首选尺寸 1268×737，放大后 1902×1105 物理像素，高度顶出屏幕；封顶到 1100×620 后窗口物理 1650×930，完整可见。

主窗口 1100×620（双栏；动作行固定在表单下方；日志/状态栏可见）：

![真实主窗口 1100](assets/t08621-pc-ui-20261209/t08621-real-main-1100.png)

主窗口 760×620（单列；连接、画质与声音上下排列；动作行始终可见；表单可滚动）：

![真实主窗口 760](assets/t08621-pc-ui-20261209/t08621-real-main-760.png)

主窗口 980×620（断点从 980 调到 1100 后，该宽度已折单列，不再出现右栏被裁）：

![真实主窗口 980](assets/t08621-pc-ui-20261209/t08621-real-main-980.png)

验收中定位并修复的三个真实问题：

1. **首屏高度顶出屏幕**：`pack()` 的 737dp 高度超过 `maximumWindowBounds` 的 680dp；改为 `min(1100/620, 可用区)` 封顶，并同步封顶最小尺寸。
2. **双栏卡片横向溢出**：设备下拉框的 preferred 宽度把连接卡拉到约 900dp，`cardsRow` 最小宽度 1216dp 大于内容区 1058dp；缩短音频说明文案、卡片内边距 14→10、两张卡加 `wmin 0`、设备/最近设备下拉框最小宽度 120dp 后，`cardsRow` 实测 1056dp，双栏完整显示。
3. **窄屏首屏停在表单中段**：单列时表单高于窗口，初始焦点/布局把视口停在授权区；窗口显示后显式回到顶部，并把动作行移出滚动区，保证「开始投屏」始终可见。
4. **980~1099dp 阈值区间仍排两栏**：`cardsRow` 实测最小宽 1056dp，而原阈值 980dp 会在 980~1099dp 继续排两栏，右侧被裁；把主窗口断点从 980dp 调到 1100dp，980dp 实测已为单列。

### 6.6 真实点击补验（2026-12-09）

在 G10O4NL 真实桌面会话（1920×1080 @150%）补做三项点击验收：

1. **设置向导**：从主窗口物理点击「设置向导」进入，依次点击「下一步」走完网络检查、防火墙、发现设备、完成首次投屏四步；第 4 步「开始投屏」实测 `enabled=true`，最后点击「先跳过，进入主界面」关闭。截图见 760×540 真实窗口。
2. **授权弹窗**：真实 `JDialog` 弹出 440×237，物理点击「允许控制」，`showPrompt()` 返回 `ALLOW`。
3. **文件传输窗口**：真实 `JFrame` 打开，1100×620 双栏；缩到 760×620 后折成单列并通过纵向滚动条到达「任务」卡。

![真实向导第 1 步](assets/t08621-pc-ui-20261209/t08621-real-wizard-step1.png)

![真实向导第 4 步](assets/t08621-pc-ui-20261209/t08621-real-wizard-step4.png)

![真实授权弹窗](assets/t08621-pc-ui-20261209/t08621-real-auth-dialog.png)

![真实文件窗口 1100](assets/t08621-pc-ui-20261209/t08621-real-file-1100.png)

![真实文件窗口 760](assets/t08621-pc-ui-20261209/t08621-real-file-760.png)

![真实文件窗口 760 滚动到底部](assets/t08621-pc-ui-20261209/t08621-real-file-760-scrolled.png)

补验中定位并修复的文件窗口真实问题：

1. **断点命中但布局不重排**：760dp 时 `narrowLayout=true`，但 MigLayout 的 `setColumnConstraints` 只改约束缓存，两栏组件仍按旧列数摆放；改为重建 `MigLayout` 并把现有两栏组件重新加入，窄屏才真正折成上下单列。
2. **单列后任务卡被裁**：两个文件卡纵向排列后高于 620dp，任务卡被挤出窗口；把内容区包进 `Scrollable` 的 `JScrollPane`，宽屏跟踪视口高度保持首屏完整，窄屏允许纵向滚动到任务卡。

复测：`:pc-client:test` 44 suites / 217 tests / 0 failures / 0 skipped；`--self-check` 输出 `AIRMIRROR_PC_SELF_CHECK_OK version=17.0.12`。

## 7. 边界与未做项

- 主题只落地 DEMO 的亮色；暗色/跟随系统未做（方案评审未拍板，保守按 DEMO 执行）。
- 「文件访问」在授权区呈现为信息卡（由手机侧授权决定，未连接时入口置灰），不是第四个开关；文件按钮原逻辑与入口不变。
- 向导、授权弹窗、文件传输窗口已补真实点击验收；文件窗口本轮用离线测试会话打开，验证的是布局/断点/滚动，不是完整手机传输链路。
- 「帮助 → 检查更新」的下载进度弹窗真实点击尚未采集；更新条与菜单仍以离屏图为准。

## 8. 桌面会话人工复验清单

1. `pc-client.bat` 启动，主窗口默认 1100×620；拖宽到 ≥1100dp，确认双栏与授权 2×2；缩到 760×600，确认单列、表单滚动、日志/状态栏与动作行仍可见。**已验：1100/760/980 主窗口。**
2. 「设置向导」逐步骤走完，确认胶囊高亮、卡片不出现深色底、短字段不拉满整行。**已验：四步真实点击。**
3. 手机发起被控：确认授权弹窗长设备名换行、倒计时颜色、默认按钮为「拒绝」；允许后常驻条出现，停止按钮文字不换行。**授权弹窗已真实点击；常驻条仍为离屏图。**
4. 连接手机后打开「文件」窗口：宽屏左右两栏 45/55，窄屏上下单列；列表与任务区随窗口高度伸缩。**已验：离线测试会话下 1100/760 与窄屏滚动。**
5. 「帮助 → 检查更新」：下载进度弹窗按内容自适应，不出现固定 520×110 被裁切。**更新条已有离屏图，真实交互待验。**
