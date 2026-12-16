# T09022 修复后真机复验记录（2026-12-17）

## 修复内容

真机补验发现默认 `y=0` 与状态栏同带、向下拖拽被系统通知栏手势抢占，且拖到右下角会压住三键导航栏。本次修复：

- `P2AControlOverlayController`：控制态读取系统栏安全 inset（API 30+ 读取 `WindowManager.currentWindowMetrics.windowInsets` 的 `statusBars | displayCutout` 顶部与 `navigationBars` 底部，低版本回退 `status_bar_height` / `navigation_bar_height` 资源），默认位置放在状态栏/挖孔下方，拖拽边界扣除顶部与底部安全 inset。
- `P2AControlOverlayGeometry.clamp()`：新增 `safeTopPx` / `safeBottomPx` 参数，垂直范围夹紧在 `[safeTop, screenHeight - bannerHeight - safeBottom]`。
- 单测：`P2AControlOverlayGeometryTest` 新增 1440×3200 屏幕状态栏 144px / 导航栏 126px 安全区夹紧用例；调整 `P2AControlOverlayControllerTest` 断言默认位置避让顶部系统栏。`.\gradlew.bat :app:testDebugUnitTest --tests "*P2AControlOverlay*" --tests "*AccessibilityManifestTest*" -x checkDevicePii` 28 项全部通过。

## 环境与安装包

- 手机：Samsung Galaxy S21 5G，Android 15 / API 35，屏幕 1440×3200，density override 640（1dp=4px）。
- APK：基于 `a04d637` 隔离 worktree 构建并复用仓库签名配置，7,750,870 bytes，`versionCode=261214001`，`versionName=0.1.0-m0`，SHA-256 `19A11EDA55E292BB5EF06FBE0E5B516AE0A1A9B4CC1729A7ABFB77278AA80D2D`；`adb install -r` 覆盖安装成功，原数据保留。
- PC 接收端：测试 PC 运行 `pc-client` headless 接收（port 41523），手机 `adb reverse tcp:41524 tcp:41523`；控制请求由 PC 端发起。
- 触摸注入：`adb shell input swipe/tap`。

## 复验结果

| 项目 | 实测 | 结论 |
| --- | --- | --- |
| 默认位置 | logcat：`banner safe insets top=102 bottom=192 screen=1440x3200`；`dumpsys window windows`：`mAttrs={(435,102)(569x176) gr=TOP START CENTER ... ty=ACCESSIBILITY_OVERLAY}`；水平中心 719.5≈720，位于 102px 状态栏下方 | 通过：不压状态栏/挖孔，水平居中，左右留边距 435px |
| 从默认位置直接向下拖拽 | `(620,190) → (620,1500)`，1000ms；窗口 `(435,102) → (435,1414)`，全程未拉起通知栏 | 通过：修复默认位置被状态栏手势抢占的问题 |
| 拖到右下极限 | `(700,1500) → (1400,3100)`，1000ms；窗口 `(871,2832)`；`x=1440-569=871`，`y=3200-176-192=2832` | 通过：x/y 均夹紧在安全区内，不压 192px 导航栏 |
| 点击停止 | 在右下角停止图标中心 `(1352,2920)` 点击；PC 日志 `[p2a] state=stopped ... user`，`ctrl=2`；窗口 `mViewVisibility=0x8`、`mHasSurface=false`，横幅消失 | 通过：停止控制生效 |
| T06622 授权迟到激活 | 点击允许后 PC 端仍先保持 `state=requesting`，随后转 `state=timeout`，约 40–60s 才迟到转 `state=active`；此期间首次点击停止无效，激活后再次点击停止正常 | 已复现，属独立缺陷，不在 T09022 修复范围 |

## 截图证据

- 默认位置：[`t09022-fix-20261217-default.png`](t09022-fix-20261217-default.png)；状态栏下方细节：[`t09022-fix-20261217-default-statusbar-crop.png`](t09022-fix-20261217-default-statusbar-crop.png)
- 默认位置直接拖到中部：[`t09022-fix-20261217-drag-mid.png`](t09022-fix-20261217-drag-mid.png)
- 拖到右下安全边界：[`t09022-fix-20261217-drag-bottom-right.png`](t09022-fix-20261217-drag-bottom-right.png)；导航栏避让细节：[`t09022-fix-20261217-bottom-nav-crop.png`](t09022-fix-20261217-bottom-nav-crop.png)
- 点击停止后：[`t09022-fix-20261217-stopped.png`](t09022-fix-20261217-stopped.png)

## 结论与未覆盖

- T09022 真机复验通过：紧凑提示框默认避让状态栏、从默认位置可直接拖拽、拖拽边界避让底部导航栏且不掉出屏幕、无文字停止图标点击生效。
- 未覆盖：PC 鼠标 `GestureDescription` 真实拖拽未单独执行（真机触摸注入路径已覆盖）。
- T06622 授权迟到激活及 T06621/T06623 等其他缺陷不在本次真机复验范围。