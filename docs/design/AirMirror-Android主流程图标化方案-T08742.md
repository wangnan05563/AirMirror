# Android 主流程文字按钮图标化方案（T08742）

> 状态：**已批准 v1.0（C 档先行，2026-12-13）**。产品负责人已批准 C 档 3 个仅图标按钮进入实施；A/B 档按本方案执行，不涉及规范例外。
> 批准记录：2026-12-13 会话内确认「批准」，范围为 C 档 3 个（关于页返回、发送页暂停/继续、发送页声音）。批准后直接在本任务内实施，未另建实施单。
> 范围：Android 主流程 26 个固定文字按钮 + 1 个错误卡动态动作按钮（共 27 个调用点）。
> 关联规范：`AirMirror-规范-UI基础.md`（T04812）、《AirMirror-规范-无障碍.md》R10。
> 前置结论：T08730 只改了 PC 动作行与 Android 控制浮层；主流程仍全部保留文字。

## 1. 结论先行

不建议把 26 个按钮统一改成纯图标。建议按动作风险分三档：

| 档位 | 处置 | 适用 |
| --- | --- | --- |
| A 保留文字 | 不加图标或只加装饰图标，可见文字必须保留 | 危险动作、授权/拒绝、整句动作、主入口、首次引导 |
| B 图标 + 文字 | 图标放左，文字保留 | 工具类动作、连接类动作、设备卡动作 |
| C 仅图标 | 去文字，长按 500ms 出名称，读屏描述含动作+状态 | 仅高频、图标语义唯一、触控 ≥48dp 的 3 个工具位 |

按此口径，真正需要改规范的只有 **C 档 3 个按钮**；其余 24 个不需要突破 T04812 的字号冻结与 R10 的可见文字前提。

## 2. 逐按钮判定

图例：A=保留文字，B=图标+文字，C=仅图标。`A11yCopy` 为现有文案出口，未列新文案。

| # | 页面/位置 | 代码位置 | 当前文字 | 档 | 建议图标 | 改后可见文字 | 长按提示 | 读屏描述 |
|---:|---|---|---|---|---|---|---|---|
| 1 | 首页主入口 | `MainActivity.kt:55` | 投到其他设备 | A | 不加图标 | 投到其他设备 | 无 | `A11yCopy.mainSend()` |
| 2 | 首页次入口 | `MainActivity.kt:62` | 接收别人投来的画面 | A | 不加图标 | 接收别人投来的画面 | 无 | `A11yCopy.mainReceive()` |
| 3 | 关于页返回 | `AboutActivity.kt:42` | 返回 | C | `ic_arrow_left` | 无 | 返回 | `A11yCopy.aboutBack()` |
| 4 | 关于页开源声明 | `AboutActivity.kt:97` | 查看开源声明 | A | 不加图标 | 查看开源声明 | 无 | `A11yCopy.aboutNotice()` |
| 5 | 关于页项目主页 | `AboutActivity.kt:103` | 打开项目主页 | A | 不加图标 | 打开项目主页 | 无 | `A11yCopy.aboutProject()` |
| 6 | 加载卡取消 | `LoadingStateCard.kt:79` | 取消 | A | 不加图标 | 取消 | 无 | `A11yCopy.loadingCancel()` |
| 7 | 错误卡动作 | `ErrorStateCard.kt:112` | `ErrorNotice.actionLabel()` 动态 | A | 不加图标 | 保持动态整句 | 无 | 沿用 `ErrorNotice` 现有动作描述 |
| 8 | 显示设置-完成 | `ReceiverActivity.kt:1561` | 完成 | A | 不加图标 | 完成 | 无 | `A11yCopy.finish()` |
| 9 | 首页设置-完成 | `ReceiverActivity.kt:1638` | 完成 | A | 不加图标 | 完成 | 无 | `A11yCopy.finish()` |
| 10 | 投屏授权-拒绝 | `ReceiverActivity.kt:3309` | 拒绝 | A | 不加图标 | 拒绝 | 无 | 现有授权描述，含设备名 |
| 11 | 投屏授权-允许 | `ReceiverActivity.kt:3315` | 允许 | A | 不加图标 | 允许 | 无 | 现有授权描述，含设备名 |
| 12 | 结束确认-取消 | `ReceiverActivity.kt:3341` | 取消 | A | 不加图标 | 取消 | 无 | `A11yCopy.endCancel()` |
| 13 | 结束确认-结束 | `ReceiverActivity.kt:3348` | 结束 | A | 不加图标 | 结束 | 无 | `A11yCopy.endConfirm()` |
| 14 | 首启引导-上一步 | `ReceiverActivity.kt:3531` | 上一步 | A | 不加图标 | 上一步 | 无 | `A11yCopy.onboardingBack()` |
| 15 | 首启引导-跳过 | `ReceiverActivity.kt:3532` | 跳过 | A | 不加图标 | 跳过 | 无 | `A11yCopy.onboardingSkip()` |
| 16 | 首启引导-下一步/完成 | `ReceiverActivity.kt:3533` | 下一步 / 完成 | A | 不加图标 | 下一步 / 完成 | 无 | `A11yCopy.onboardingNext()` |
| 17 | 发送页权限修复 | `SenderActivity.kt:299` | 去设置打开权限 | B | `ic_settings_gear` | 去设置打开权限 | 无 | 现有权限修复描述 |
| 18 | 发送页暂停/继续 | `SenderActivity.kt:374` | 暂停 / 继续 | C | `ic_pause` / `ic_play` | 无 | 暂停投屏 / 继续投屏 | `A11yCopy.pause()` |
| 19 | 发送页停止 | `SenderActivity.kt:381` | 停止 | A | 不加图标 | 停止 | 无 | `A11yCopy.stop()` |
| 20 | 发送页声音 | `SenderActivity.kt:397` | 声音：开 / 关 | C | `ic_volume_on` / `ic_volume_off` | 无 | 声音开 / 声音关 | `A11yCopy.audio()` |
| 21 | 接管条-拒绝 | `SenderActivity.kt:453` | 拒绝 | A | 不加图标 | 拒绝 | 无 | 现有接管描述，含设备名 |
| 22 | 接管条-让出 | `SenderActivity.kt:459` | 让出 | A | 不加图标 | 让出 | 无 | 现有接管描述，含设备名与后果 |
| 23 | 入口-扫码连接 | `SenderActivity.kt:508` | 扫码连接 | B | `ic_qr` | 扫码连接 | 无 | `A11yCopy.scanStart()` |
| 24 | 入口-改用投屏码 | `SenderActivity.kt:513` | 改用投屏码 | B | `ic_keypad` | 改用投屏码 | 无 | `A11yCopy.scanToCode()` |
| 25 | 用码连接行 | `SenderActivity.kt:686` | 用码连接 | B | `ic_link` | 用码连接 | 无 | `A11yCopy.codeConnect()` |
| 26 | 地址连接行 | `SenderActivity.kt:686` | 直接连接 | B | `ic_link` | 直接连接 | 无 | `A11yCopy.addressConnect()` |
| 27 | 设备卡动作 | `SenderActivity.kt:959` | 镜像屏幕 / 停止镜像 /… | B | `ic_cast` / `ic_stop` | 保持动作文字 | 无 | `A11yCopy.cardAction()` |

校验：A 档 18 个、B 档 6 个、C 档 3 个，共 27 个调用点；其中 #7 为动态动作组，不增加固定按钮数，固定文字按钮为 26 个。

> 注：#3 关于页返回只在关于页出现，属于页面级导航；若产品认为顶部系统返回已足够，可保持 A 档文字，不纳入 C 档。

## 3. C 档仅图标的硬门槛

只有同时满足以下 6 条，才允许去文字：

1. 动作是高频工具，不是危险动作、授权动作、整句动作或主入口。
2. 图标语义唯一：团队内 5 人盲测，≥4 人能说出与长按提示一致的动作。
3. 触控区域 ≥48×48dp；图标 24dp，视觉留白 ≥12dp。
4. 长按 500ms 出现名称提示；长按不触发原动作，松手不误触。
5. 读屏描述 = 动作 + 当前状态，且与长按提示同源；不得只写图标名。
6. 通过 UI dump 100% 覆盖、TalkBack 与 200% 字号回归；不通过则回退 B 档。

## 4. 触屏长按提示规范

触屏没有 hover，不能用 PC 的 Tooltip 语义。统一规则：

- 长按阈值 500ms；`TooltipCompat.setTooltipText()`（API 26+ 系统 tooltip，22–25 走 AndroidX）。
- 提示文案只有动作名，不写解释句；例如「暂停投屏」「声音」「返回」。
- 长按只显示提示，不执行动作；`setOnLongClickListener` 返回 `true`。
- 提示出现后，手指移出按钮不触发点击；松手后 1.5 秒自动消失。
- 同一屏同时只允许一个 tooltip；页面切换/旋转时立即清除。

## 5. 规范修订（2026-12-13 已批准生效）

### 5.1 `AirMirror-规范-UI基础.md`

在「按钮字号/造型」后增加：

> **T08742 图标按钮例外（已批准）**：按钮默认保留可见文字，字号仍按 TV 24sp / 手机 16sp。仅当控件满足《Android 主流程图标化方案-T08742》C 档 6 条门槛时，可去掉可见文字；C 档清单以本方案批准版为准，新增仅图标按钮必须回填清单并重新批准。危险动作、授权/拒绝、整句动作、主入口、首次引导不得仅图标。

### 5.2 `AirMirror-规范-无障碍.md` R10

现 R10：

> 有可见文字的控件，描述 = 可见文字 + 必要状态/动作，不引入新词。

建议改为：

> **R10** 有可见文字的控件，描述 = 可见文字 + 必要状态/动作，不引入新词；仅图标控件，描述 = 动作 + 当前状态，名称与长按提示一致，且必须通过 UI dump 100% 与 TalkBack 验收。
>
> **R10a** 仅图标只允许用于工具类控件；危险动作、授权/拒绝、整句动作、主入口、首次引导必须保留可见文字。

R10 原文已由 2026-12-13 修订版替代；主流程仅图标按钮严格按本方案 C 档清单执行。

## 6. 实施边界

- 2026-12-13 批准后，本任务内先行实施 C 档 3 个按钮；其余 24 个调用点保持原档位，不随本单改动。
- B 档图标+文字后续单独立项，必须逐屏截图与 TalkBack 回归；不得借 C 档批准顺手改 B 档。
- 图标统一 24×24 viewport、2dp 圆头描边，几何取自 Lucide（ISC），不引第三方图标包、不新增二进制资源；新增 VectorDrawable 走现有 `ic_control_*` 风格。
- 回退策略：任一 C 档按钮在 5 人盲测中 <4 人识别，或 TalkBack/200% 字号回归失败，回退 B 档图标+文字，不进入发版。

## 7. 验收清单（2026-12-13 批准时勾选）

- [x] 产品确认 A/B/C 分档与 27 行清单（2026-12-13 批准 C 档先行，A/B 档按方案执行）。
- [x] 产品确认 C 档仅 3 个（关于页返回、暂停/继续、声音）。
- [ ] 设计确认图标语义与 24dp/48dp 触控规格（待真机视觉走查）。
- [ ] 无障碍确认 R10/R10a 修订措辞（待 TalkBack 回归）。
- [x] 研发确认签字前不改 UI 代码；签字后已在本任务内实施 C 档，未另建实施单。

## 8. 实施记录（2026-12-13）

- `UiKit.iconButton`：仅图标 MaterialButton，24dp 图标、48dp 最小触控、长按提示、读屏描述，图标色默认跟随文字色。
- `AboutActivity`：返回改为 `ic_arrow_left` 仅图标，48×48dp。
- `SenderActivity`：暂停/继续、声音改为仅图标；新增 `renderPauseButton()` / `renderAudioButton()`，状态切换时同步换图、长按提示与读屏名；暂停点击后立即刷新，不等轮询。
- 新增 `ic_arrow_left`、`ic_pause`、`ic_play`、`ic_volume_on`、`ic_volume_off` 5 个 VectorDrawable。
- 验证：`:app:compileDebugKotlin` 通过；`:app:testDebugUnitTest` 1208 项、0 失败。新增用例覆盖仅图标按钮的空可见文字、状态换图、长按提示与读屏描述。
- 待补：当前 N204 无 adb 设备，尚未完成 UI dump 100%、TalkBack、200% 字号与真机视觉走查；T08742 暂不标 `verified`。
