# 图标按钮与悬浮提示规范（T08730）

> 适用：PC 发送端动作行与连接卡的 7 个动作按钮、Android 控制浮层的 6 个工具按钮。
> 依据：T08730「优化按钮图标及悬浮提示并截图验证」；受 T04812《UI 基础规范》与《无障碍规范》R10 约束。
> 结论先行：**只对「有真实鼠标悬浮」的 PC 端与「工具条」这类图标语义明确的按钮去文本**；
> Android 主流程的文字按钮（含 MaterialButton 27 处）**除 T08742 签字的 C 档 3 个工具按钮外保持文字不变**——冻结规范里的按钮字号
> （TV 24sp / 手机 16sp）和无障碍 R10「描述 = 可见文字 + 状态」都以可见文字为前提，改它需要产品签字；已于 2026-12-15 签字（T08742）。

## 1. 为什么不是「全系统去文本化」

T08730 原文按 Web 前端描述（扫描 `<button>`、CSS `transition`、浏览器 1440/1920 截图）。本仓库没有 Web 前端：

| 界面 | 技术栈 | 是否存在鼠标悬浮 | 本单处置 |
| --- | --- | --- | --- |
| PC 发送端 | Swing + FlatLaf（`pc-client/`） | 有 | 去文本 + 图标 + 悬浮提示 + 按压动画 |
| Android 控制浮层 | 原生 View（`ui/ControlOverlayView.kt`） | 无（触屏） | 工具条图标化，名字移入长按提示 |
| Android 主流程页面 | 原生 View + MaterialButton | 无 | **不改**，保留文字（冻结规范 + R10） |
| 访客页（`web/GuestPage.kt`） | 内联 HTML，3 个按钮 | 有 | 不改：访客页只有「发送 / 重发 / 再次投送」三个整句动作，图标化会让语义变差 |

访客页与主流程页面如需图标化，应先改规范再实施，不在本单偷偷改。

## 2. 图标—功能映射

图标统一 24×24 视图框、2dp 圆头描边（PC 为 Java2D 自绘，Android 为 VectorDrawable），
几何取自 Lucide（ISC 许可），不引第三方图标包、不新增二进制资源。

### 2.1 PC 发送端（`pc/PcIcons.kt`、`pc/PcTheme.kt`、`pc/PcMainLayout.kt`）

| 图标 | 位置 | 可达名 / 悬浮提示 | 说明 |
| --- | --- | --- | --- |
| `REFRESH` 环形箭头 | 连接卡「局域网设备」右侧 | 刷新发现 · 刷新：重新搜索局域网接收端 | 原「刷新发现」 |
| `TRASH` 垃圾桶 | 连接卡「最近设备」右侧 | 忘记设备 · 忘记：从最近设备里移除当前选择 | 原「忘记设备」 |
| `QR` 二维码 | 动作行第 1 | 扫码配对 · 扫码配对：用手机扫码建立配对 | |
| `WIZARD` 魔棒 | 动作行第 2 | 设置向导 · 设置向导：三步检查网络与权限 | |
| `FOLDER` 文件夹 | 动作行第 3 | 文件 · 文件：打开双栏文件传输 | 提示会随连接状态改写为「文件：未连接 / 文件：<不可用原因>」，见 `Main.kt` |
| `PLAY` 实心三角 | 动作行第 4（主色实心按钮） | 开始投屏 · 开始投屏（Enter） | 唯一主按钮，自绘胶囊底色 |
| `STOP` 实心方块 | 动作行第 5 | 停止投屏 · 停止当前投屏 | 未连接时禁用，图标自动降到 40% 不透明度 |

### 2.2 Android 控制浮层（`app/src/main/res/drawable/ic_control_*.xml`、`ui/ControlOverlayView.kt`）

| 图标资源 | 按钮 | 长按提示 | 无障碍描述（未改动，来自 `ControlUiCopy`） |
| --- | --- | --- | --- |
| `ic_control_mouse` | 虚拟鼠标 | 虚拟鼠标 | 开启虚拟鼠标 / 虚拟鼠标已开启，点按关闭并恢复触摸控制 |
| `ic_control_fine` | 精细模式 | 精细 | 开启精细模式 / 精细模式已开启，点按恢复标准灵敏度 |
| `ic_control_text` | 文本输入 | 文本 | 输入文本发送到电脑，单次上限 4096 字节 |
| `ic_control_clipboard` | 发送剪贴板 | 剪贴板 | 把本机剪贴板内容发送到电脑 |
| `ic_control_gesture` | 手势提示 | 手势提示 | 查看手势提示：单指点击左键，拖拽移动，长按右键，双指上下滚动 |
| `ic_control_close` | 退出控制 | 退出控制 | 退出控制，返回投屏画面 |

### 2.3 顶部状态条与显示设置（2026-12-11 修订）

用户真机截图反馈「顶部横幅压住画面、底部方块过大」后，按「少遮挡、留边、图标化」调整：

| 位置 | 改动 | 取值 |
| --- | --- | --- |
| 顶部状态条 | 紧贴屏幕顶部，只与左右留边；不再铺满整行 | 顶部 0dp、左右 10dp，上下内边距 2dp，圆角 24dp 深色底 |
| 顶部文案 | 只留一句方向明确的状态，设备名与细节进入读屏描述 | 手机 12sp / TV 24sp；「正在控制电脑」「电脑正在控制本机」 |
| 顶部停止 | 去文字，改 36dp 红色圆形图标按钮 | `ic_control_stop`（停止）/ `ic_control_close`（取消·拒绝）；长按提示与 `contentDescription` 保留「停止控制 / 取消请求 / 拒绝控制」 |
| 底部工具条 | 每个按钮的大方块改为单条居中胶囊，图标之间只留 2dp；选中态才在图标后点一颗主色圆点 | 按钮 44×44dp，图标 24dp；条内边距 3dp，整条居中 |
| 显示设置 | 右上角文字按钮改 44dp 圆形齿轮图标（TV 52dp），无可见文字 | `ic_settings_gear`（Lucide `settings`，ISC）；长按提示「显示设置」 |

顶部按钮仍保留「停止 / 取消 / 拒绝」三种动作的区别：可见形态统一为图标，区别由状态文案、长按提示与读屏描述承担；
`ControlUiCopy.stopActionDescription(state)` 是这三条读屏文案的唯一出口。

## 3. 交互反馈

| 端 | 状态 | 表现 | 时长/参数 |
| --- | --- | --- | --- |
| PC | 悬停 | 底色转主色浅底 + 300ms 后出 Tooltip | `Button.hoverBackground`；`ToolTipManager.initialDelay = 300ms` |
| PC | 按下 | 图标缩到 88% 并下移 0.6px，松开回弹 | 16ms/帧，约 140ms 收敛（`PressAnimatedIcon`） |
| PC | 主按钮按下 | 胶囊底色 `#2563EB → #1E40AF`，悬停 `#1D4ED8` | 自绘 `PcPrimaryButton`，避免 FlatLaf 用浅蓝底吞掉白图标 |
| PC | 禁用 | 图标降到 40% 不透明度 | `PcIcons.VectorIcon` 按 `isEnabled` 取色 |
| Android | 按下 | 90ms 缩到 90%，松手 160ms 回弹 | `View.animate()`，只动 scale 不改布局 |
| Android | 选中（虚拟鼠标/精细） | 底色转 `Theme.ACCENT`，图标转 `Theme.TEXT_ON_DARK` | `styleTool()` 同步重着色 |
| Android | 长按 0.5s | 出名字 | `TooltipCompat.setTooltipText`（API 26+ 系统 tooltip，22–25 走 AndroidX 兜底） |

触屏没有 hover，因此 Android 不实现「悬浮提示」，用长按等价替代；这两件事在规范里分开写，避免后续误配。

## 4. 无障碍底线

- PC：每个图标按钮都必须有 `accessibleName`（读屏与自动化测试的唯一名字）与非空 `toolTipText`；
  `PcUiUpgradePreviewTest` 里有断言，缺一即失败。
- Android：`A11y.describe` 的 34 个接线点一处未改，描述本来就包含动作与状态（见上表），
  去掉可见文字不会让 TalkBack 少读信息。
- 触达尺寸：PC 图标按钮最小 32×30dp（实际 36×34dp）；Android 工具按钮 44×44dp、顶部停止 36×36dp、
  显示设置 44×44dp（TV 52×52dp）。2026-12-11 按用户「减少遮挡」口径从 48dp 下调，读屏名与长按提示不变，
  发版前仍需按《无障碍规范》§验收清单跑一遍 TalkBack 与 200% 字号回归。

## 5. 截图与复现

证据图在 `docs/assets/t08730-icon-buttons-20261210/`：

| 文件 | 内容 | 生成方式 |
| --- | --- | --- |
| `t08730-main-1440.png` | 主窗口 1440×860，动作行与连接卡均为图标 | `PcUiUpgradePreviewTest` 离屏渲染 |
| `t08730-main-1920.png` | 主窗口 1920×860 | 同上 |
| `t08730-actions-normal.png` | 动作行正常态 | 同上 |
| `t08730-actions-hover.png` | 动作行悬停态（真实 `MOUSE_ENTERED` 置 rollover） | 同上 |
| `t08730-actions-pressed.png` | 动作行按下态（`isPressed` + 等动画收敛） | 同上 |
| `t08730-hover-tooltip.png` | 真实 Swing 窗口 + 鼠标悬停「文件」按钮后的 Tooltip | `tools/ui-hover-tooltip-shot/`（见该目录 README） |
| `t08730-overlay-*.png` | Android 控制浮层工具条（Robolectric NATIVE 渲染） | `ControlOverlayPreviewTest` |

复现命令（JDK 17）：

```
.\gradlew.bat :pc-client:test --tests "*PcUiUpgradePreviewTest" -x checkDevicePii
.\gradlew.bat :pc-client:installDist -x checkDevicePii
# 悬浮提示（需要真实桌面会话，不能用 headless）：见 tools/ui-hover-tooltip-shot/README.md
.\gradlew.bat :app:testDebugUnitTest --tests "*ControlOverlay*" -x checkDevicePii
```

## 6. 未覆盖与待决

1. Android 主流程 27 处文字按钮未图标化：与 T04812 冻结字号、无障碍 R10 冲突。已由 T08742 闭合：2026-12-15 产品签字，C 档 3 个仅图标按钮已实施；其余 24 个保持 A/B 档，B 档图标+文字待单独立项。
2. 访客页 3 个按钮未图标化：整句动作按钮图标化会丢语义。
3. 真机 TalkBack 与 200% 字号回归未在本单重跑：本次改了浮层文案层（顶部状态精简为一句）
   与触达尺寸（44/40dp），发版前仍按《无障碍规范》§验收清单跑一遍 UI dump 100% 覆盖。
