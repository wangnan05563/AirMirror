# T08730 / T08741 控制浮层真机回归证据（2026-12-10）

设备：Galaxy S21 Ultra 档真机（型号按 SLO §04 记作档位代号 A2），Android 15 / SDK35，物理 1440×3200，density 600，三键导航。
包：`AirMirror-0.1.0-m0-universal-debug.apk`（debug，含 `SecureWindowPolicy` 取证逃生开关）。
连接：`adb forward tcp:41524 tcp:41523` + PC 客户端 `--host 127.0.0.1 --port 41524 --allow-control 1 --auto-allow-control 1`。
取证：`airmirror_debug_secure_window_off=1` 解除 FLAG_SECURE 后 `screencap`，测试结束已恢复 0、字号恢复 1.0。

| 文件 | 内容 | 结论 |
| --- | --- | --- |
| `t08741-overlay-five-buttons.png` | 浮层默认 5 钮（虚拟鼠标/文本/剪贴板/手势提示/退出） | 基准形态 |
| `t08741-tooltip-virtual-mouse.png` | 长按虚拟鼠标 | tooltip 正常 |
| `t08741-tooltip-fine.png` | 长按精细（开启虚拟鼠标后出现） | tooltip 正常 |
| `t08741-tooltip-text.png` | 长按文本 | tooltip 正常 |
| `t08741-tooltip-clipboard.png` | 长按剪贴板 | tooltip 正常 |
| `t08741-tooltip-gesture.png` | 长按手势提示 | tooltip 正常 |
| `t08741-tooltip-exit-missing.png` | 长按退出控制（6 钮齐全，X 上方无提示） | **缺陷：tooltip 缺失** |
| `t08741-font200-overlay.png` | `font_scale=2.0` 下浮层 | 6 钮不裁切；**顶部状态条文字裁切** |

缺陷汇总与修复单见 T08745；逐项验证过程见 T08741 处理结果。
