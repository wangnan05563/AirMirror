# T08573 A2P 授权矩阵第 2 组复测（2026-12-13）

## 环境

- PC：Windows，主屏 1280×800；PC CLI `--allow-control 1 --auto-allow-control 1 --width 1280 --height 800 --fps 30`。
- 手机：Samsung `<MODEL>`（`<SERIAL>`），Android 15，横屏 3200×1440。
- 视频层 bounds：`[370,0][2930,1440]`，有效内容 2560×1440，左右黑边各 370 px。
- 本轮 A2P 请求 id：`c1ae1411ae2c4bc8a6111298`；PC 审计 `request` → `grant ok`。
- 第 1 组拒绝/30 秒超时/取消证据仍见 `../t08573-a2p-auth-matrix-20261213/`。

## 第 2 组：坐标、拖拽、长按右键、双指滚动

### 四角 + 中心坐标

手机触点按视频层归一化映射到 PC 全屏 1280×800。实测结果：

| 点位 | 手机坐标 | 期望 PC | 实际 PC | 误差 |
|---|---|---|---|---|
| 左上 | (371,1) | (1,1) | (1,1) | 0 px |
| 右上 | (2929,1) | (1278,1) | (1278,1) | 0 px |
| 左下 | (371,1438) | (1,798) | (1,798) | 0 px |
| 右下 | (2929,1438) | (1278,798) | (1278,798) | 0 px |
| 中心 | (1650,720) | (640,400) | (640,400) | 0 px |

原始值见 `pc-cursor-corners.tsv`；最大误差 0 px，满足 ≤2 px。

### 拖拽

手机从 `(800,400)` 滑到 `(1200,600)`，时长 1000 ms；PC 目标窗口记录 `down Left (215,222)`、连续 30 个 move、`up Left (414,332)`，终点与归一化期望 `(414,333)` 相差 1 px。

### 长按右键

手机在 `(1900,500)` 按住 800 ms；PC 目标窗口记录 `down Right (764,277)` → `up Right (764,277)`，没有左键事件。长按阈值 500 ms，800 ms 已覆盖。

### 双指滚动

用独立 instrumentation（`two-finger-runner.java`，目标包为测试 APK 自身，不重启 AirMirror）注入两指同向上滑：

- 两指起点 `(1500,950)`、`(1800,950)`，终点 `(1500,450)`、`(1800,450)`，30 步。
- PC 目标窗口记录 14 次 `wheel`，每次 `delta=-120`，光标坐标保持 `(914,278)` 不变。
- 没有产生左键/右键事件，没有重复点击。

原始日志见 `pc-gesture-target.tsv`，汇总见 `pc-gesture-summary.tsv`。

## 第 3 组：结束会话与断线释放（部分）

- 手机点击停止控制：PC 审计记录 `a2p stop 1 user`；从 adb 发 tap 到审计出现 stop 约 434 ms，PC 目标窗口随后收到 `up Left`、`up Right` 释放。
- 断线 1 秒释放：二次复测已形成时间线，但**未通过**：Wi-Fi 断开后 PC release 约在 3 秒重连窗之后，目标窗口 `down Left` 12:09:26.927 → `up Left` 12:09:37.888；详见 `pc-disconnect-summary.txt` / `pc-disconnect-target.tsv`。判定为第 3 组缺口，不记为通过。
- UAC / 锁屏：本轮未执行；沿用 T06611 的代码级拦截测试，不作为 T08573 真机证据。

## 第 4 组：单控制器 / busy / 方向冲突

未执行，缺第二台控制器（第二部手机或 AVD），本轮不做结论。

## 第 5 组：媒体不回归（部分）

A2P 控制期间 PC 侧持续输出 `frames`/`fps`，采样 12 条均为 29~31 fps，未出现断流或明显掉帧；见 `pc-media-stats.log`。这只是媒体稳定性观察，不等于完整媒体回归矩阵。

## 补充：`rate_limited` 真机回包

`phone-control-audit.tsv` 中存在历史行：

- `a2p deny 1 rate_limited25`
- `a2p deny 1 rate_limited572`

原因是手机端解析 PC 回包得到的具体秒数，说明 PC 冷却分支确实在真机回过 `rate_limited:<秒>`。对应 PC 审计当时记录为 `deny denied`，没有保留 `rate_limited` 原因字段；该证据只作为补充，不改变 T08769 的 `verified=false` 结论。

## 结论

第 2 组四项已完成并有 PC/手机双侧证据；第 3 组停止控制通过，断线释放实测约 3 秒（未达 1 秒，判失败），UAC/锁屏未完成；第 4 组未执行；第 5 组只有媒体稳定性观察。T08573 继续保持 `todo + verified=false`。

## 复现要点

1. 手机横屏，进入接收页，PC CLI 连接并 `--auto-allow-control 1`。
2. 长按画面打开“显示设置” → “远程控制” → “请求控制电脑”。
3. 关闭设置面板后，用 `adb shell input tap/swipe` 做单指手势；双指滚动用测试 APK 的 instrumentation 注入（源码见 `two-finger-runner.java`）。
4. PC 侧用全屏 WinForms 目标窗口记录 `MouseDown/Move/Up/Wheel`，用 `System.Windows.Forms.Cursor.Position` 读取光标坐标。
