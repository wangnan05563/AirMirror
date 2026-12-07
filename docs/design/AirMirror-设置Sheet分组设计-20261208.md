# AirMirror 显示设置分组 Sheet 交互设计（T08597）

- 状态：设计稿，待需求方确认分组口径后实施
- 范围：仅 Android 接收端 `ui/ReceiverActivity` 的「显示设置」页面形态；不改 `DeviceStore` 的键名、落盘格式与同步逻辑
- 关联：T08600（设置页文字截断）、T08593（横屏向导截断）同属「长页面 + 矮视口」问题，本设计的 Sheet 也必须走同一套滚动与留白规则

## 1. 现状与问题

当前 `buildSettingsPanel()` 是单列 `ScrollView + LinearLayout`，8 个分组纵向排列：

| # | 分组 | 主要内容 |
|---|------|---------|
| 1 | 显示模式 | 完整显示 / 横向铺满 / 横向拉伸（3 行，每行含说明） |
| 2 | 显示行为 | 跟随旋转、竖屏标签 |
| 3 | 画质 | 档位、码率上限、画质角标开关 |
| 4 | 访问控制 | 访问模式三档、PIN、信任列表、明文回环告警 |
| 5 | 兼容性 | 旧版明文协议等 |
| 6 | P2A 远程控制 | 总开关、无障碍入口、会话授权说明 |
| 7 | A2P 控制电脑 | 请求/停止控制、状态行、外接屏选择 |
| 8 | 文件传输（独立授权） | 文件访问开关、任务列表与取消 |
| 9 | 隐私 / 维护 | 诊断导出、审计导出、清理 |

问题：横屏可用高度约 380dp，上述内容全部展开后约 1200dp，用户每次改一项都要长距离滑动；
分组标题与相邻行在视口边缘被截断时（T08600），用户会误判成控件坏了。

## 2. 分组口径（建议）

按「用户改这一项时的心智」收成 4 个 Sheet，主页面只保留 4 张入口卡 + 当前值摘要：

| Sheet | 收录分组 | 入口摘要示例 |
|-------|---------|-------------|
| 画面 | 显示模式、显示行为、画质 | `完整显示 · 跟随旋转 · 1080p30` |
| 连接与授权 | 访问控制、兼容性 | `仅本机授权 · PIN 已开` |
| 远程控制 | P2A 远程控制、A2P 控制电脑 | `P2A 关闭 · A2P 未连接` |
| 文件与隐私 | 文件传输、隐私/维护 | `文件访问关闭 · 2 个任务` |

分组原则：一项设置若会改变「谁能看到/控制本机」，归连接与授权或远程控制；只改变画面呈现的归画面；
涉及本机数据出入的归文件与隐私。旧版明文协议属于兼容性，跟着授权口径走，避免用户在两处找开关。

## 3. Sheet 组件规格（可复用）

新增 `ui/BottomSheetPanel.kt`，只做容器，不感知业务：

- 结构：`FrameLayout(scrim) → LinearLayout(sheet: 圆角 16dp 顶角) → 拖动手柄(36×4dp) → 头部(标题 + 关闭) → ScrollView(内容)`
- 高度：`wrap_content`，上限 `min(视口 88%, 内容高)`；内容超出即可滚，底部留 `SystemBarInsetsPolicy` 的手势条高度 + 8dp
- 交互：点遮罩关闭、返回键关闭、下滑超过 30% 高度关闭；打开时 `A11y.hideSubtree(底层)`、关闭时恢复并把焦点还给入口卡
- 焦点：D-pad 进入 Sheet 后焦点落在第一行；`TvFocus.chainVisible(content)` 复用现有几何串链；滚动容器负责把焦点行滚入视口
- 无障碍：`A11y.announce(sheet, "已打开<标题>设置")`；遮罩不进入无障碍树；Sheet 内标题作为 `accessibilityPaneTitle`

## 4. 代码落点

1. `ReceiverActivity.buildSettingsPanel()` 拆成 `buildSettingsHome()`（4 张入口卡）+ 4 个 `buildXxxSheet()`；原 8 个 `refreshXxxRows()` 不改，仍按字段刷新，Sheet 打开时调用对应 refresh。
2. `settingsScroller / settingsPanel` 保留为「当前打开的 Sheet 内容」宿主，`showSettings()` 改为打开主页面，`openSheet(id)` 打开具体 Sheet；`hideSettings()` 与现有返回逻辑保持一致。
3. 落盘不动：`DeviceStore` 现有方法原样调用；Sheet 关闭不需要额外同步（原本就是即时落盘）。
4. 兼容：不引入 Material BottomSheet（项目已用 Material Components，但为兼容 5.0 与现有主题，先用自绘容器）；不使用 API 21 以上才有的属性。

## 5. 测试计划

- 功能：4 个 Sheet 内逐项读改写，关闭再打开值保持；`P2ASettingsUiTest`、`FileAccessSettingsUiTest`、`PlainLegacySettingsUiTest` 改为先 `openSheet()` 再断言
- 交互：Robolectric 里断言「打开 Sheet 后底层不可点」「返回键关闭」「关闭后焦点回入口卡」；横屏 `w960dp-h360dp` 下断言内容可滚、最后一行可达
- 兼容：`w360dp-h640dp`（小屏竖屏）、`w960dp-h540dp`（TV/横屏）、字体缩放 1.3 三组 qualifiers 各跑一次布局断言
- 性能：连续开关 50 次，断言无 View 泄漏（Sheet 复用同一实例，不每次新建）

## 6. 未决问题（需需求方确认）

1. 分组是否按上表 4 组收敛，还是保留 8 组、只把 3 个长分组单独成 Sheet？
2. 「画质」是否允许降级为 sheet 内的二级页（当前档位行是探测完后动态 addView，迁移时要保留动态刷新）
3. TV 端是否同样改为 Sheet（TV 上 Sheet 的 D-pad 返回路径与手机不同，需要单独确认交互）
