# T09063 六台安卓模拟器并发联调记录（2026-12-18）

## 范围与边界

- 目的：补齐四期多安卓控制评审任务的「6–9 台安卓模拟器联调」环境验证，在真实多实例下验证 AirMirror 现有单设备投屏 + P2A 远程控制链路的并发稳定性。
- 代码基线：`D:\code\AirMirror`，branch `main`，HEAD `4312500`（工作区干净，无源码改动）。
- 被测包：`D:\code\AirMirror\release\build\app\outputs\apk\debug\AirMirror-0.1.0-m0-universal-debug.apk`（7,755,950 bytes），通过 `adb install -r` 安装到六台模拟器。
- PC 接收端：`D:\code\AirMirror\release\build\pc-client\install\pc-client\lib\*`，主类 `io.github.wangnan05563.airmirror.pc.Main`，六路各自启动 headless 接收端。
- 结论边界：当前仓库尚无四期设备池 / 网格 / 同步组原生实现，本记录证明的是「6 台 Android 终端同时投屏并独立完成 P2A HOME 注入与连续点击注入」的并发基线，**不作为 PRD AC-01～AC-16 功能验收通过证据**。

## 环境拓扑

六台 AVD 根目录为 `D:\AndroidAvd`，均为 x86_64、540×960、240dpi、无窗口、软件 GPU（`swiftshader_indirect`）；模拟器端口与 PC 接收端一一映射，通过每台设备各自执行 `adb reverse tcp:41524 tcp:<hostPort>` 接入本机回环。避免与在线物理真机 `R5CR716VVEM` 混用。

| 模拟器 | AVD | Android / API | Guest MemTotal | PC 接收端端口 | 屏幕/编码 |
| --- | --- | --- | --- | --- | --- |
| `emulator-5554` | `am33_01` | 13 / API 33 | 725,484 kB（768MB lowram） | 41523 | 540×960 H.264 |
| `emulator-5556` | `am29_01` | 10 / API 29 | 752,016 kB（768MB lowram） | 41525 | 540×960 H.264 |
| `emulator-5558` | `am29_02` | 10 / API 29 | 1,010,064 kB（1024MB lowram） | 41527 | 540×960 H.264 |
| `emulator-5560` | `am29_03` | 10 / API 29 | 752,016 kB（768MB lowram） | 41529 | 540×960 H.264 |
| `emulator-5562` | `am29_04` | 10 / API 29 | 1,010,064 kB（1024MB lowram） | 41531 | 540×960 H.264 |
| `emulator-5564` | `am29_05` | 10 / API 29 | 752,016 kB（768MB lowram） | 41533 | 540×960 H.264 |

宿主机：Windows 11，32GB 内存（`TotalVisibleMemorySize ≈ 31.43GB`）；六台 qemu 进程工作集合计约 `6.38GB`（测试结束后采样）。

## 联调步骤（最终成功批次）

1. 预配置每台模拟器：`adb -s <dev> root` → `am force-stop io.github.wangnan05563.airmirror` → `pm grant ... RECORD_AUDIO` → 写入 `shared_prefs/airmirror-pairing.xml` 的 `control_enabled=true`（API29 初始启动不会自动生成该文件，手工 push 并校正 uid/gid 10116、权限 660）→ 写入无障碍服务并置 `accessibility_enabled=1` → `adb reverse tcp:41524 tcp:<hostPort>` → 关闭动画、`svc power stayon true`。
2. 六路 PC 接收端并发启动，参数统一为：`--receive port <port> seconds 90 headless 1 advertise 0 p2a 1 p2a-home 1 p2a-soak 1 metrics-file <path> name EMU-PC-<port>`。从日志解析 6 位投屏码（TTL 60s）。
3. 六台 `SenderActivity` 直连启动，传入 `TARGET_HOST=127.0.0.1`、`TARGET_PORT=41524`、`TARGET_CREDENTIAL=<code>`（`adb root` 后启动未导出 Activity）。
4. 约 7 秒后统一接受系统录屏弹窗：API33 固定坐标 `(397,658)`，API29 固定坐标 `(407,647)`（均提前经 UI dump 取得，联调中不再 dump）。
5. 以 PC 日志 `[p2a] state=requesting` 为就绪事件，逐台立即点击系统 P2A 授权浮层：API33 `(408,630)`，API29 `(408,587)`；避免等全部就绪或做 UI dump 导致先请求设备超过 30 秒超时。最终第三批六台全部一次授权成功。
6. 六台同时处于 `state=active` 后采集活跃快照（`p2aState/inputCount/videoDecoded/...`）并用 `dumpsys activity activities` 核对前台 Activity；直至接收端 90 秒结束，读取六份最终 `[summary]` 与 `metrics-*.json`。

关键启动命令（每台）：

```powershell
$env:ANDROID_AVD_HOME='D:\AndroidAvd'
D:\Tools\Android\sdk\emulator\emulator.exe -avd <avd> -port <port> -memory <768|1024> -lowram -no-window -no-audio -no-boot-anim -no-snapshot -gpu swiftshader_indirect -no-metrics
adb -s emulator-<port> shell am start -n io.github.wangnan05563.airmirror/.ui.SenderActivity --es io.github.wangnan05563.airmirror.TARGET_HOST 127.0.0.1 --ei io.github.wangnan05563.airmirror.TARGET_PORT 41524 --es io.github.wangnan05563.airmirror.TARGET_CREDENTIAL <code>
```

## 实测结果（六台同时 active）

### 最终汇总指标（各接收端 90 秒窗口结束的 `[summary]` / metrics 文件）

| 模拟器 | 活跃时 P2A | HOME 注入后前台 Activity | 接收帧 | 解码帧 | 解码失败 | 注入计数 | 注入 p95 / max | 最大帧间隔 | 平均解码 CPU | 音频帧 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| `emulator-5554` | active | `com.android.launcher3/.uioverrides.QuickstepLauncher` | 425 | 374 | 0 | 109 | 6 / 16 ms | 242 ms | 11.6% | 3208 |
| `emulator-5556` | active | `com.android.launcher3/.Launcher` | 441 | 388 | 0 | 105 | 5 / 9 ms | 270 ms | 10.2% | 0 |
| `emulator-5558` | active | `com.android.launcher3/.Launcher` | 442 | 389 | 0 | 103 | 2 / 35 ms | 260 ms | 12.2% | 0 |
| `emulator-5560` | active | `com.android.launcher3/.Launcher` | 411 | 359 | 0 | 99 | 3 / 32 ms | 235 ms | 10.7% | 0 |
| `emulator-5562` | active | `com.android.launcher3/.Launcher` | 418 | 366 | 0 | 95 | 3 / 7 ms | 247 ms | 6.2% | 0 |
| `emulator-5564` | active | `com.android.launcher3/.Launcher` | 407 | 354 | 0 | 91 | 3 / 7 ms | 271 ms | 7.0% | 0 |

补充共同指标：
- 六台 `videoDrop=1`（均为首帧前预热阶段丢帧）、`decodeFail=0`、`open=true`、`size=540x960`、`warmup=50~52`。
- 帧率约 5.0–5.4 fps（`[stats]` 窗口 `fps/winFps`），首帧耗时 7,576–11,007 ms，配置到首帧 6,606–7,418 ms；瓶颈在低配无窗口模拟器的软件编码/解码，不是网络失败。
- 六台活跃快照均记录 `p2aState=active`；PC 日志均有 `[auth] peer=Android SDK built for x86_64 ... caps=0x13 secure=true`、`[p2a] state=active 已授权 · ok`、`[p2a] selftest home sent=true`。
- API33 `emulator-5554` 音频通路正常（`audio=3208` 帧，约 1.04MB）；五台 API29 日志明确输出 `audio unsupported: 当前系统未开放声音采集`，本轮 API29 仅验证视频 + P2A，不覆盖音频回采。

### 关键日志摘录

```text
# emulator-5554 (41523)
[auth] peer=Android SDK built for x86_64 device=am-66b350362c0640ac ver=1 caps=0x13 secure=true
[p2a] state=active 已授权 · ok
[p2a] selftest home sent=true
[summary] recv=425 decoded=374 decodeFail=0 size=540x960 audio=3208 firstFrameMs=11007 gapMaxMs=242 p2aState=none cpuPercent=11.6 inputP95Ms=6 inputCount=109 videoDrop=1
# 注：summary 的 p2aState=none 是接收端 90 秒退出时状态复位；活跃快照中六台均为 active。

# emulator-5556 (41525)
[p2a] state=active 已授权 · ok
[p2a] selftest home sent=true
[summary] recv=441 decoded=388 decodeFail=0 size=540x960 audio=0 firstFrameMs=8203 gapMaxMs=270 p2aState=none cpuPercent=10.2 inputP95Ms=5 inputCount=105 videoDrop=1

# emulator-5558 (41527)
[summary] recv=442 decoded=389 decodeFail=0 size=540x960 audio=0 firstFrameMs=7776 gapMaxMs=260 p2aState=none cpuPercent=12.2 inputP95Ms=2 inputCount=103 videoDrop=1

# emulator-5560 (41529)
[summary] recv=411 decoded=359 decodeFail=0 size=540x960 audio=0 firstFrameMs=7987 gapMaxMs=235 p2aState=none cpuPercent=10.7 inputP95Ms=3 inputCount=99 videoDrop=1

# emulator-5562 (41531)
[summary] recv=418 decoded=366 decodeFail=0 size=540x960 audio=0 firstFrameMs=7576 gapMaxMs=247 p2aState=none cpuPercent=6.2 inputP95Ms=3 inputCount=95 videoDrop=1

# emulator-5564 (41533)
[summary] recv=407 decoded=354 decodeFail=0 size=540x960 audio=0 firstFrameMs=7739 gapMaxMs=271 p2aState=none cpuPercent=7.0 inputP95Ms=3 inputCount=91 videoDrop=1
```

## 联调发现与踩坑

1. **API29 768MB 冷启不稳定**：并发首次启动时 `am29_02`（5558）与 `am29_04`（5562）在 768MB 下 guest `MemAvailable≈0`，被 lowmemorykiller 反复重启，约 11 分钟仍未 `sys.boot_completed=1`；将这两台改为 `-memory 1024 -lowram` 重启后很快完成启动。`-lowram` 必须显式传入，否则 768MB 配置会被模拟器抬到约 2GB。
2. **force-stop 与无障碍绑定顺序**：`am force-stop <pkg>` 会清空 `enabled_accessibility_services`（`settings get` 变为 `null`）。正确顺序为：`force-stop` → 写入 `enabled_accessibility_services` 与 `accessibility_enabled=1` → 等 1–2 秒绑定 → 再启动 `SenderActivity`；否则 P2A 权限位不置位或注入被拒。
3. **授权阶段不能做 UI dump**：P2A 请求活跃期间执行 `uiautomator dump` 会让无障碍服务短暂解绑并取消/错过授权请求；联调期间只应在系统录屏弹窗阶段取一次固定坐标，授权浮层阶段用固定坐标或 `AirMirrorP2AOverlay` 日志坐标直接点击。
4. **P2A 浮层 30 秒超时是并发关键路径**：六台同时启动时各台进入 `state=requesting` 的时刻相差数秒到数十秒；等全部设备就绪再依次点击，先请求的设备会 `[p2a] state=denied ... timeout`。必须以每台 `[p2a] state=requesting` 为触发事件立即点击允许（首批 5/6、第二批 4/6、事件驱动第三批 6/6 active）。
5. **API29 音频未开放**：即使 `pm grant RECORD_AUDIO`，五台 API29 仍记录 `audio unsupported: 当前系统未开放声音采集`；仅 API33 在相同 APK 上完成音频帧接收，说明为 API29 模拟器镜像能力限制，建议后续真机或更高 API 镜像补测。
6. **六台软件编解码负载**：6 路同开时每路约 5 fps、首帧 7–11 秒，但全部 `decodeFail=0`、`inputP95Ms≤6ms`，P2A 注入不因视频解码负载丢控制；需要更高帧率时应改用硬件加速/更多 CPU 或减少并发。

## 验证结论与缺口

- **已实测通过**：6 台 Android 模拟器（1×API33 + 5×API29）同时在线并全部 `sys.boot_completed=1`；6 路 AirMirror 同时完成配对、MediaProjection 授权、视频投屏、P2A 远程控制授权；6/6 HOME 注入将前台从 `SenderActivity` 切换到桌面 Launcher；6/6 持续点击注入计数 91–109，`decodeFail=0`。
- **未覆盖/留待四期实现**：设备池管理、2×2/3×3 网格、Tab 切换、同步组/批量签到属于四期新功能，当前基线代码没有实现，无法在本轮模拟器测试中验证，仍由项目四期实现待办跟踪。
- **环境行为说明**：API29 音频未覆盖；低配无窗口模拟器软件解码约 5 fps，不代表物理真机性能上限。

## 复现提示

- 全部临时启动日志、metrics 文件与 AVD 外部配置仅用于本轮取证，完成后已清理或位于仓库外；本目录仅保留本报告，不引入构建产物或临时文件。
- 复现时确保 `ANDROID_AVD_HOME=D:\AndroidAvd`，并避免对在线物理真机执行 `adb -s` 操作；使用模拟器序列号逐个指定。