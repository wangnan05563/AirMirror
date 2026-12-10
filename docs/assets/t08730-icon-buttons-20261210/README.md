# T08730 图标按钮与悬浮提示 证据图

对应规范：`docs/design/AirMirror-规范-图标与提示-T08730.md`

## 文件

| 文件 | 内容 | 采集方式 |
| --- | --- | --- |
| `t08730-main-1440.png` | PC 主窗口 1440×860：连接卡两个图标按钮 + 动作行 5 个图标按钮 | `:pc-client:test --tests "*PcUiUpgradePreviewTest"` 离屏渲染（headless 可用） |
| `t08730-main-1920.png` | PC 主窗口 1920×860 | 同上 |
| `t08730-actions-normal.png` | 动作行正常态 | 同上，测试内用 `MOUSE_ENTERED`/`isPressed` 触发真实 ButtonModel 状态 |
| `t08730-actions-hover.png` | 动作行悬停态（「文件」按钮） | 同上 |
| `t08730-actions-pressed.png` | 动作行按下态（主按钮，动画收敛后取帧） | 同上 |
| `t08730-hover-tooltip.png` | 真实 Swing 窗口 + 鼠标悬停「文件」按钮后的 Tooltip | 独立 JVM 运行 `release/build/t08730-tooltip/TooltipShot.java`（需要真实桌面会话，headless 出不来 Tooltip 窗口） |
| `t08730-overlay-*.png` | Android 控制浮层工具条：普通 / 选中（虚拟鼠标+精细）/ 按下 | `:app:testDebugUnitTest --tests "*ControlOverlayPreviewTest"`，Robolectric `@GraphicsMode(NATIVE)` 真实绘制 |

## 说明

- PC 端三态图是同一套 `PcUi.iconAction` 生成的真实控件，没有手绘 mock；悬停底色来自 FlatLaf，
  按下图标的缩放来自 `PressAnimatedIcon`。
- Tooltip 截图里能看到「文件：打开双栏文件传输」，证明去文字后名字没有丢，且提示带状态前缀。
- Android 触屏没有 hover，对应能力是长按 0.5s 出 tooltip（`TooltipCompat`）；长按弹层是系统窗口，
  Robolectric 无法绘制，故 Android 侧只留工具条三态图，名字由单测断言 `toolTipText` 与 `contentDescription`。
- 分辨率口径：PC 图为逻辑像素 1:1 渲染（`UIScale=1.0`）；Android 图为 411dp 宽、420dpi 下 1080px 宽画布。
