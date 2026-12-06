# AirMirror T06666 API 22/24/29/31 兼容矩阵

> 任务：T06666（来源 T06625，AC-12 缺口）
> 日期：2026-11-28
> 范围：接收端投屏首页 / 二维码 / 投屏码 / P2A 控制只读矩阵
> 2026-12-03 T06833 恢复：正文与 `docs/assets/t06666-api-matrix-20261128/` 截图已同仓入库，正文不再只存在于历史提交。

## 结论

- API 22、24、29、31 四个模拟器均成功安装并启动接收端；首页同时显示设备名、二维码、6 位投屏码和“更多信息”入口，**首页/二维码/投屏码矩阵 4/4 通过**。
- P2A 控制按设计分流：
  - **API 22 只读**：设置页明确显示“本机 Android 版本过低（需 7.0/API 24+），只能作为控制端查看，不能被电脑控制”，无障碍注入显示“系统不支持”，符合 AC-12“控制不可用只读”。
  - **API 24、29、31 控制可用**：开启“允许被控制 + 无障碍”后，`control_request` 均成功进入 `P2A` 路由并弹出“电脑请求控制本机”授权卡，debug 回执 `routed error=none`。
- 本轮只验证接收端首页状态与 P2A 授权入口，**未做真实 PC→四端 H.264 实流投屏**；AC-12 的“投屏正常”仍需在集成联调阶段做实流验证，不能把本轮矩阵当作全链通过。

## 环境与设备

| API | 设备名 | 模拟器 serial | 分辨率 | 首页投屏码（截图瞬间） | adb 版本证据 |
|---|---|---|---|---|---|
| 22 | AndroidSDKbu-92 | emulator-5560 | 1080×1920 | 321587 | `t06666-api22-sdk.txt` = 22；`t06666-api22-size.txt` = 1080x1920 |
| 24 | AndroidSDKbu-51 | emulator-5560 | 1080×1920 | 303890 | `t06666-api24-sdk.txt` = 24；`t06666-api24-size.txt` = 1080x1920 |
| 29 | AndroidSDKbu-22 | emulator-5560 | 1080×1920 | 783656 | `t06666-api29-sdk.txt` = 29；`t06666-api29-size.txt` = 1080x1920 |
| 31 | AndroidSDKbu-90 | emulator-5560 | 1080×1920 | 457858 | `t06666-api31-sdk.txt` = 31；`t06666-api31-size.txt` = 1080x1920 |

投屏码每 60 秒轮换，上表只记录截图瞬间值，不作为固定码。

## 执行过程

1. 系统镜像：安装 `system-images;android-22;default;x86_64`、`android-24;default;x86_64`、`android-31;default;x86_64`；`android-29;google_apis;x86_64` 原已存在。
2. 磁盘：E 盘余量不足（API 24/31 建 AVD 时 userdata 复制失败），统一把 AVD 建到 `F:\Android\avd`，启动前设 `ANDROID_AVD_HOME=F:\Android\avd`。
3. 每个版本执行：
   - `emulator -avd t06666_apiNN -no-window -no-snapshot -no-audio -port 5560 -gpu swiftshader_indirect`
   - `adb -s emulator-5560 install -r release/build/app/outputs/apk/debug/AirMirror-0.1.0-m0-universal-debug.apk`
   - `adb shell am start -n io.github.wangnan05563.airmirror/.ui.ReceiverActivity`
   - `adb exec-out screencap -p > t06666-apiNN-home.png`
4. API 22 首次启动出现 3 步引导，点“跳过全部”后进入首页。
5. P2A 控制验证：
   - API 22：打开“显示设置”→“P2A 远程控制”，直接读取系统不支持文案并截图，不注入。
   - API 24/29/31：打开“显示设置”→滚动到“P2A 远程控制”→点“允许被控制”；`settings put secure enabled_accessibility_services .../p2a.P2AAccessibilityService` + `accessibility_enabled=1`；再向 debug receiver 发显式广播。
   - 广播载荷（Base64 后放 `payload64`，避免 `&` 被 shell 截断）：
     `op=control_request&direction=p2a&role=controller&from=pc&sid=session-1&requestId=t06666req000000NN&nonce=t06666nonce000000NN&controllerType=desktop`
   - 命令：`am broadcast -n io.github.wangnan05563.airmirror/.p2a.P2ADebugReceiver -a io.github.wangnan05563.airmirror.DEBUG_P2A_ROUTE --es payload64 <base64>`
   - API 24/29/31 均返回 `debug p2a payload ... routed error=none`，并出现 25 秒倒计时授权卡；API 22 设置页保持只读文案。

## 证据

目录：`docs/assets/t06666-api-matrix-20261128/`

| 文件 | 说明 |
|---|---|
| `t06666-api22-home.png` | API22 首页，AndroidSDKbu-92 / 321587，二维码正常 |
| `t06666-api22-p2a-settings.png` | API22 P2A 设置，明确“版本过低，只能作为控制端查看，不能被电脑控制” |
| `t06666-api24-home.png` | API24 首页，AndroidSDKbu-51 / 303890 |
| `t06666-api24-p2a-settings.png` | API24 P2A 设置，允许被控制已开启、无障碍已开启 |
| `t06666-api24-control-request.png` | API24 `control_request` 授权卡，25 秒倒计时 |
| `t06666-api29-home.png` | API29 首页，AndroidSDKbu-22 / 783656 |
| `t06666-api29-p2a-settings.png` | API29 P2A 设置，控制入口可操作（非只读） |
| `t06666-api29-p2a-enabled.png` | API29 开启允许被控制后的设置态 |
| `t06666-api29-control-request.png` | API29 `control_request` 授权卡 |
| `t06666-api31-home.png` | API31 首页，AndroidSDKbu-90 / 457858 |
| `t06666-api31-p2a-enabled.png` | API31 开启允许被控制后的设置态 |
| `t06666-api31-control-request.png` | API31 `control_request` 授权卡 |
| `t06666-apiNN-sdk.txt` | `ro.build.version.sdk` 原始输出：22/24/29/31 |
| `t06666-apiNN-size.txt` | `wm size` 原始输出：均为 `Physical size: 1080x1920` |

## 验证

- 构建：`:app:assembleDebug --offline --console=plain` → **BUILD SUCCESSFUL in 11m 3s**；仅既有 deprecation 警告。
- 安装：四个版本 `install -r` 均 Success；`ReceiverActivity` 均正常启动。
- 首页矩阵：4/4 通过；设备名、二维码、6 位投屏码、更多信息入口齐全。
- 控制只读：API22 按 `P2AInjectionPolicy.MIN_API = 24` 判定不支持，设置页无可用开关，只读文案与代码一致。
- 控制可用：API24/29/31 在允许被控制 + 无障碍绑定后，`control_request` 均 `error=none` 并弹授权卡；说明 P2A 控制链路在 24+ 可进入授权阶段，未做“允许后实际注入”的二次点击验证。
- 本轮测试 APK 由当前工作区构建（工作区含其他并行任务未提交 WIP），只用于 API 兼容矩阵；本轮不提交任何应用代码，只提交本矩阵文档与截图。

## 本次回写

- 独立提交：本任务提交（仅 docs 文档 + `docs/assets/t06666-api-matrix-20261128/` 证据，不含并发 WIP）。
- 已关联 git：`mtask_link_git_commit T06666`。
- 任务状态：done，`verified=false`（未做四端真实 PC→Android 实流投屏，AC-12 全链留给集成联调）。

## 下一步建议（仅观察，不建单）

- 集成联调阶段补 PC→API22/24/29/31 的真实 H.264 投屏首帧与 30 秒稳定性；API22 仅验证只读，不允许控制。
