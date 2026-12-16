# T09022 真机验收记录（2026-12-17）

## 环境与安装包

- 手机：Samsung SM-G9980（`R5CR716VVEM`），Android 15 / API 35，屏幕 1440×3200，density override 640（1dp=4px）。
- 测试包来源：`9e45b82`（T09022 实现提交）在 G10 用 JDK 17 重新执行 `:app:assembleDebug` 构建，覆盖安装真机（`adb install -r`，保留原数据）。
  - 产物：`AirMirror-0.1.0-m0-universal-debug.apk`，7,749,355 bytes
  - `versionCode=261214001`，`versionName=0.1.0-m0`
  - SHA-256：`5A051E86833DF6C7A821E9E6993132FABCD02696A69E70CC2BAA92407E70C868`
  - 校验 dex：`classes15/classes6` 含 `停止控制`、`ic_control_stop`，不含 `可随时停止`（与旧包区分）。
- PC 接收端：N204（`DESKTOP-N204S3J`）运行 `pc-client` headless 接收（`--receive p2a ... width 432 height 960 fps 6 bitrate 1500 port 41523`），手机 `adb reverse tcp:41524 tcp:41523`。
- 触摸注入：`adb shell input swipe/tap`（Android InputManager 真实触摸事件）；未单独用 PC 鼠标拖拽（见「未覆盖」）。

## 验收步骤与结果

### 1. 授权卡与控制态横幅

真机完成 MediaProjection「整个屏幕」授权后进入 SenderActivity，PC 端发起 P2A 控制请求，手机弹出新版授权卡（`电脑请求控制本机` / 控制设备 / 来源 / 操作范围 / 30 秒倒计时 / 拒绝・允许）。

点击「允许」（物理坐标 `(1088,2036)`）后，手机出现新版紧凑提示框：

- 窗口：`ty=ACCESSIBILITY_OVERLAY`，`mAttrs={(435,0)(569x176) gr=TOP START CENTER ...}`
  - 宽度 569px ≈ 142.25dp，高度 176px = 44dp；
  - 水平中心 719.5 ≈ 屏幕中心 720；`y=0`。
- 可见文案仅 `电脑正在控制本机`；右侧为红色圆形内白色圆角方块图标，无文字。
- 截图：[`t09022-real-device-banner-default.png`](t09022-real-device-banner-default.png)、[`t09022-real-device-top-statusbar-crop.png`](t09022-real-device-top-statusbar-crop.png)
- 授权卡截图：[`t09022-real-device-auth-card.png`](t09022-real-device-auth-card.png)

观感记录：`y=0` 使提示框与状态栏处于同一水平带；本机截图里居中落在左侧时间/通知图标与右侧信号/电量图标之间，未压住时间与电量，但占据状态栏中部通知区。展开通知栏时遮住左侧运营商文字。是否接受需产品确认；如需避让，建议把状态栏/挖孔安全 inset 作为顶部偏移。

授权延迟（T06622）复现：点击允许后 PC 日志仍先保持 `[p2a] state=requesting`，约 15s 后转 `[p2a] state=timeout`，之后（约 40–60s）才迟到转为 `[p2a] state=active peer=SM-G9980`；T09022 未修复该缺陷。

### 2. 触摸拖拽与边界夹紧

| 操作 | 起点 → 终点（px，时长） | 结果（窗口 `(x,y)`） | 结论 |
| --- | --- | --- | --- |
| 默认顶部下滑（第一次） | `(650,90)` → `(1100,1400)`，500ms | `(435,0)` → `(461,75)`，同时通知栏被拉下 | **被系统状态栏手势抢占**；仅跟随约 75px 后中断 |
| 关闭通知栏后再次下滑 | `(650,130)` → `(650,1200)`，1500ms | `(461,75)` → `(461,171)`，通知栏再次被拉下 | 同上，慢速仍只跟随约 96px 后中断 |
| 状态栏下方水平拖拽 | `(650,260)` → `(150,260)`，1000ms | `(461,171)` → `(0,171)` | 生效，左边界精确夹紧 `x=0` |
| 状态栏下方斜向拖拽 | `(300,260)` → `(900,1600)`，1200ms | `(0,171)` → `(600,1512)` | 生效，位移与手势一致（+600, +1341） |
| 拖向右下极限 | `(780,1600)` → `(1400,3100)`，1200ms | `(600,1512)` → `(871,3011)` | x 夹紧 `1440-569=871`；y 在屏内（单次手势未到 `y=3024` 上限），不出屏 |

- 截图：默认顶部下滑被通知栏打断 [`t09022-real-device-drag-top-blocked-by-shade.png`](t09022-real-device-drag-top-blocked-by-shade.png)；左边界 [`t09022-real-device-drag-left-clamp.png`](t09022-real-device-drag-left-clamp.png)；中部 [`t09022-real-device-drag-mid.png`](t09022-real-device-drag-mid.png)；右下角 [`t09022-real-device-drag-bottom-right.png`](t09022-real-device-drag-bottom-right.png)。
- **真机发现 1（拖拽）**：提示框默认 `y=0` 位于三星状态栏手势区，从文案区域按下并向下滑动时，系统通知栏下拉手势会抢走后续触摸，提示框只移动约 75–96px 便中断，无法从默认位置直接拖到屏幕中下部。移至状态栏下方（`y=171`）后拖拽正常并精确跟随/夹紧。这未在 Robolectric 单测覆盖。
- **真机发现 2（遮挡）**：拖到右下角时提示框与系统导航栏重叠：文字压住返回键图标区域，红色停止按钮位于导航栏右侧（见 [`t09022-real-device-bottom-nav-overlap-crop.png`](t09022-real-device-bottom-nav-overlap-crop.png)）。几何夹紧只按整屏尺寸计算，未扣除导航栏 inset；不过悬浮窗在导航栏之上，点击停止仍生效。

### 3. 点击停止图标

- 在右下角位置点击红色停止图标中心 `(1352,3099)`。
- PC 日志：`[p2a] state=stopped`（用户停止），`ctrl=2`；`state=stopped peer=SM-G9980` 持续保持。
- 手机截图：[`t09022-real-device-stopped-banner-gone.png`](t09022-real-device-stopped-banner-gone.png) 中横幅已消失。
- `dumpsys window`：该无障碍窗变为 `mViewVisibility=0x8`、`mHasSurface=false`、`isOnScreen=false`（控制器复用同一 View，`hide()` 将视图置 GONE；窗口壳仍缓存在 WindowManager，但不可见且不接收触摸）。
- 结论：停止点击生效，权限释放与 PC `stopped` 状态一致。

## 验收结论

- 通过项：默认水平居中与 `y=0`、44dp 高紧凑小窗、仅保留 `电脑正在控制本机` 文案、红圆白方块无文字停止图标、状态栏下方拖拽流畅且边界夹紧不出屏、右下角点击停止图标生效。
- 未通过/待确认项：
  1. **默认顶部 `y=0` 向下拖拽被三星状态栏通知栏手势拦截**，无法从默认位置直接拖到屏幕任意位置，与「支持自由拖拽」验收标准存在冲突。
  2. `y=0` 与状态栏同带、拖到底与系统导航栏重叠的观感问题，需产品确认是否通过 inset 避让。
  3. T06622 授权结果迟到激活仍复现。
- 因存在真机拖拽缺陷，T09022 本轮不标注 `verified=true`，保持 `done / verified=false`，并在 MTask 处理结果追加本记录。

## 未覆盖

- PC 鼠标真实拖拽未单独执行（本轮已完成真机触摸注入路径；PC 鼠标注入最终同样转为触摸事件，但默认顶部是否仍被系统手势抢占需后续在 T09022 修复后一并复测）。
- T06621/T06623 及其他三期未验证任务本轮未复测。