# T08745 控制浮层缺陷修复与真机回归（2026-12-11）

设备：A2 档真机（Android 15 / SDK35，1440×3200，density 640，三键导航）。
包：`AirMirror-0.1.0-m0-universal-debug.apk`（debug，含 `SecureWindowPolicy` 取证逃生开关）。
连接：`adb forward tcp:41524 tcp:41523` + PC 客户端
`--host 127.0.0.1 --port 41524 --code <配对码> --allow-control 1 --auto-allow-control 1`。
取证：`airmirror_debug_secure_window_off=1` 解除 FLAG_SECURE 后 `screencap`；测试结束字号恢复 1.0、开关恢复 0。

## 修复口径

产品裁决：底栏 X 不再叫「退出控制」，改为「隐藏工具栏」，只收起顶栏/底栏，控制会话保持连接。

| 缺陷 | 处理 |
| --- | --- |
| ① X 长按无 tooltip | 保留 `TooltipCompat`，文案改为「隐藏工具栏」；真机长按可见 |
| ② X 只隐藏浮层却停控制、描述误导 | X 只隐藏工具栏；A2P 控制保持；读屏名改为「隐藏工具栏，控制保持连接；可在设置页重新显示」 |
| ③ 底栏与系统导航热区重叠 | 监听 `navigationBars + systemGestures` insets，底栏和手势提示卡整体上移 |
| ④ 200% 字号顶栏文字裁切 | 顶栏贴顶、12sp、`maxLines=2`、不省略；真机 200% 复测无裁切 |

隐藏后如果没有恢复入口，控制中的轻触会被 A2P 手势吃掉，设置齿轮也随系统栏隐藏，形成死路。
因此浮层在隐藏态保留右上角「显示工具栏」浮标；设置页 A2P 分组同时提供「重新显示控制工具栏」行。

## 证据

| 文件 | 内容 | 结论 |
| --- | --- | --- |
| `t08745-tooltip-hide-toolbar.png` | 长按 X | tooltip 显示「隐藏工具栏」 |
| `t08745-hidden-with-restore-chip.png` | 隐藏后（200% 字号） | 顶栏/底栏消失，右上角保留「显示工具栏」，底部提示「工具栏已隐藏，控制仍在连接」 |
| `t08745-restored-toolbar.png` | 点浮标恢复 | 顶栏与底栏原样回来，控制未中断 |
| `t08745-bottom-inset.png` | 100% 字号控制中 | 底栏 bounds `[252,2784][1188,2984]`，系统导航区约从 3040px 开始，留出约 56px 安全间距 |
| `t08745-font200-topbar.png` | 200% 字号控制中 | 顶栏「正在控制电脑」完整显示，无省略、无上下裁切 |

## 验证

- `:app:testDebugUnitTest` 全量通过（1207 条）。
- `ControlOverlayUiTest` 覆盖：X 隐藏后浮层仍可见、恢复浮标出现、点击浮标恢复底栏。
- `AccessibilityManifestTest` 点击接线点计数 47→48（新增设置页恢复行，已配 `A11y.describe`）。
- `ThemeTokenGuardTest`：浮标字号复用 `controlTextSize(context)`，不新增字面量。
