# AirMirror

[![License](https://img.shields.io/badge/license-Apache--2.0-blue.svg)](LICENSE)
[![Platform](https://img.shields.io/badge/platform-Android%205.1%2B-green.svg)](#技术栈)
[![minSdk](https://img.shields.io/badge/minSdk-22-lightgrey.svg)](#技术栈)
[![GitHub](https://img.shields.io/badge/GitHub-wangnan05563%2FAirMirror-blue?logo=github)](https://github.com/wangnan05563/AirMirror)
[![Release](https://img.shields.io/github/v/release/wangnan05563/AirMirror?label=Release)](https://github.com/wangnan05563/AirMirror/releases)

![AirMirror：局域网投屏接收端 —— Android 5.1+ · 免费 · 开源 · 无需账号](branding/social-preview-1280x640.png)

多协议无线投屏 / 镜像接收端（Android TV 与盒子），配一个 Windows PC 发送端。仓库是完整可运行的工程：Android 端 `minSdk 22`、PC 端自带 JRE、JVM 单测全绿、M0/M1 已完成，M2 的 P0 承诺（发现、镜像、推送、投屏码、音画同步、断线恢复、隐私边界、老设备降级、安装自启等）已实现并通过单测与模拟器验收。**4K 画质与老设备 C 级长稳目前只有单测覆盖**，真机取证仍在进行，能力口径见下文「实现状态」。

## 现状

- 主文档：[AirMirror 产品需求文档 v1.6](docs/AirMirror-PRD-v1.1.md) —— 注意文件名仍是 `v1.1`，内部版本号已到 v1.6，改名会在 §15 与评审文档里留下断链，故保留。
- 文档布局：现行 PRD、设计规范、协议、调研、验证与质量文档按主题放在 [`docs/`](docs/README.md)，仓库根只保留本文件与构建入口。
- 里程碑路线：M0 协议验证 → M1 最小可用 → M2 P0 完整 → M3 P1 → M4 P2（见 PRD §15）。
- 版本线：对外版本 v2.0（候选，尚未通过发布回归门），构建号形如 `0.1.0-m0.<versionPatch>`；交付物、已知问题与门禁状态见[发布说明](docs/product/AirMirror-发布说明-v2.0-20261126.md)。
- 目标设备：接收端为 Android 5.1（API 22）及以上的电视与盒子。Q-5 原裁 Android 4.4（API 19），2026-11-12 经 T04908 裁决 1 重签为 API 22，以启用无障碍遍历顺序 API；Android 4.4–5.0 设备不再受支持。

## GitHub 仓库与发布

- **官方仓库**：<https://github.com/wangnan05563/AirMirror>（默认分支 `main`）。PRD、评审、WBS 与专项优化文档都随仓库提交，不另设 wiki；从仓库根目录的 `README.md`（本文件）进入即可。
- **唯一官方分发渠道是 GitHub Release**：PRD 的 Q-6 已裁定「只发 GitHub Release」，不走任何应用商店。App 内「检查更新」直接查询本仓库的 GitHub Release；安装新版本时由系统弹「未知来源」授权，App 不自批，也不内置任何第三方下载源。
- **从源码构建**（想自己编译的访客）：见下文「构建与安装」。Windows 用 `scripts/build.ps1`；其它平台直接用仓库自带的 Gradle wrapper（`./gradlew testDebugUnitTest assembleDebug --offline`）。JDK 17+ 与 Android SDK（`platforms` + `platform-tools`）是硬依赖。
- **发版流程**：见「构建与安装 → 一键发布」。脚本从 `git remote origin` 解析仓库，构建后打 tag 并创建 Release 上传 APK；缺凭据、工作区脏或产物不全时当场失败并回滚远端草稿，不会留下半成品。`-DryRun` 可只读校验流程。
- **议题与贡献**：Bug 与建议请到仓库开 issue（附复现步骤、设备型号、系统版本）；提交前跑 `scripts/build.ps1`，单测与打包须全绿。详细约定见「贡献」一节。

## 实现状态（速览）

> 验收层级记号：**U** = JVM 单测锁死；**E** = 模拟器设备腿实测；**R** = 必须真机 / 第二台设备，目前拿不到证据。
> 完整逐条映射见 PRD 能力地图与《AirMirror 项目现状总览》。

**已实现并通过单测 + 模拟器验收（U+E）**：FS-01 屏幕镜像、FS-02 DLNA 媒体推送、FS-03 投屏码、FS-06 低延迟音画同步、FS-07 设备发现（含组播禁用降级）、FS-08 竖屏与画面适配、FS-09 会话控制与接管、FS-10 断线与恢复、FS-11 隐私与数据边界（端到端加密 + 防滥用限流 + 数据零留存）、FS-13 接收端安装与自启、6.1 电视端视觉与焦点、6.2 手机端设备卡片交互、7.1 扩展项合规守卫、1.1 双 ABI 安装包；P2 的访客浏览器上传（一次性 token 入口 + 本地缓存 + 直接播放）也已落地并完成设备腿验证：`GET /w/<token>/` 返回 200、`POST /w/<token>/upload` 返回 `{"ok":true}`、接收端整屏显示上传图片，二次上传后缓存目录只保留最新一份。

**已实现但只有单测（U）**：FS-05 4K 四道门（判定链路在设备上只能看到 1080p60 上限，4K 画质需真机与真 4K 源）、FS-12 老设备 A/B/C 分级（策略与降级已实现，C 级长稳需低端真机）。

**未实现 / 待真机（R）**：FS-04 跨网投屏的客户端链路（信令、打洞、可靠 UDP 隧道、双端入口）已落地，并已用「模拟器 + 宿主机参考信令服务」跑通端到端（MATCH → 候选交换 → UDP 打洞 → 隧道 → HELLO/HELLO_ACK 码锚 → 端到端加密 → AUTH → H.264 编码 → 接收端解码渲染）；默认关闭、需自行配置信令端点，公网/跨网段真机验收仍属 R。其余端到端验收需第二台同网设备、真 TV 遥控器或真 4K 源（发现回环、遥控器 D-pad、HDR 画质、真机延迟听测等），已逐项挂出派生取证单。

## 跨网投屏（可选，默认关闭）

跨网只做「信令 + 打洞直连」，不自建中继（PRD Q-4），画面与音频仍点对点、不经服务器。信令服务只按投屏码哈希配对两端并转发候选地址，拿不到投屏码原文与媒体内容。

仓库自带一个 stdlib 参考服务，仅用于自测/自部署：

```powershell
python scripts\signal-server.py --host 0.0.0.0 --port 8787
```

电视端「显示设置」与手机端「跨网信令」填 `http://<运行服务的主机>:8787` 后生效；留空即完全关闭，App 不会向任何外部服务发请求。生产部署请放在 TLS 反向代理之后并做限流。

## USB 连接直接投屏（免 Wi-Fi，T09278）

PC 客户端作为主机，Android 手机用 USB 数据线连电脑后直接投屏（不需要同一 Wi-Fi）：

- 主界面连接卡底部新增**「USB 投屏」状态行**（USB 图标 + 状态文案）与「开始 / 重试 / 停止 USB 投屏」按钮；菜单 **设置(S) → USB 连接行为…** 可选 **自动投屏 / 手动确认（默认）/ 仅文件传输**，即时生效并写入 `%APPDATA%\AirMirror\usb-connect.properties`。
- 链路：轮询 `adb devices -l` 识别 USB 设备 → `getprop` 读厂商/型号/系统并判断是否可投屏 → `adb reverse tcp:41523 tcp:41523` 建反向隧道 → `am start` 带 host/port/投屏码拉起手机端 `SenderActivity` → 手机确认录屏后经 USB 隧道连回 PC 接收端（复用既有投屏码鉴权 + 加密）。
- 拔出数据线自动停流并提示「USB 数据线已断开，投屏已停止」；等待手机确认超时 30s 自动重试一次；未授权/离线/未装 App/TV 设备都给明确提示。
- 前置：电脑安装 Android Platform Tools（`adb` 在 `PATH` 或 `ANDROID_HOME`/`AIRMIRROR_ADB` 指向），手机打开 USB 调试并允许本机调试。Android 系统要求每次录屏由手机本人点「立即开始」确认。
- 命令行：`--usb list` 列 USB 设备；`--receive ... --usb auto|manual|file` 无界面模式。操作指引见[帮助指南 §9](docs/product/AirMirror-帮助指南-v2.0-20261126.md)，实测证据见 [T09278 测试报告](docs/validation/AirMirror-报告-USB直连投屏-20261226.md)。

## 构建与安装

依赖：JDK 17+、Android SDK（`platforms` 与 `platform-tools`）、仓库自带 Gradle wrapper。Windows 上一条命令完成依赖检测、单测与打包：

```powershell
$env:JAVA_HOME = '<你的 JDK 17 目录>'
.\scripts\build.ps1            # 默认 testDebugUnitTest + assembleDebug；-Release 打未签名 release 包
```

不用脚本时等价于：

```powershell
.\gradlew.bat testDebugUnitTest assembleDebug --console=plain --offline
```

发布包默认**未签名**。配置好密钥后可显式签名（密钥路径与口令只走命令行参数，不入库）：

```powershell
.\gradlew.bat assembleRelease -PkeystoreFile=D:\tools\keys\airmirror-release.jks `
  -PkeystorePassword=<store-password> -PkeyAlias=airmirror -PkeyPassword=<key-password>
```

App 内「检查更新」会查询内置仓库的 GitHub Release；安装新版本时由系统弹「未知来源」授权，App 不自批。

### Windows PC 发送端

面向 Windows 10/11 x64。

```powershell
.\scripts\package-pc.ps1 -VersionPatch 20261122-003
# 产出 release\release\AirMirror-PC-0.1.0-m0.20261122-003-win-x64.zip
#   与 release\release\AirMirror-PC-0.1.0-m0.20261122-003-win-x64-setup.exe（未签名）
# 解压后可直接运行 AirMirror-PC.bat；安装到当前用户：
powershell -ExecutionPolicy Bypass -File .\install.ps1 -Silent
# 包内 scripts\fix-firewall.ps1 / uninstall.ps1 分别修复防火墙与卸载
```

`setup.exe` 是 NSIS 编译的当前用户安装器（`RequestExecutionLevel user`），装到 `%LOCALAPPDATA%\Programs\AirMirror-PC`，写开始菜单与「应用和功能」卸载项，卸载走包内 `Uninstall.exe`。没有代码签名证书，所以 EXE 恒为未签名，SmartScreen 会提示；脚本不伪造签名、不改系统安全策略。缺少 NSIS 时用 `-SkipInstaller` 只出便携 ZIP。

PC 包自带精简 JRE 17，不需要系统 Java；安装/卸载/防火墙规则与首启向导见 [`docs/pc/AirMirror-规范-PC安装与卸载-v2.0.md`](docs/pc/AirMirror-规范-PC安装与卸载-v2.0.md)。`scripts\test-pc-package.ps1` 可在本机复跑 ZIP 布局、静默安装、自检、防火墙 dry-run 与卸载；加 `-TestInstaller` 还会对同一版本的 setup EXE 做「静默安装 → 校验注册表/快捷方式/自带 JRE → 静默卸载 → 校验清干净」的全流程验证（本机已装 AirMirror PC 时脚本直接拒绝，避免覆盖真实安装）。

**应用内更新**有两条路径。**启动后静默检查一次**，发现新版本时主界面顶部会自己冒出更新条（「发现新版本 vX（当前 vY）」+ `立即更新` / `更新说明` / `忽略此版本`）；也可以手动走菜单「帮助 → 检查更新」（`Ctrl+U`）。两条路都读内置仓库的 Latest Release，只认 `win-x64` 的 setup EXE（没有则退到便携 ZIP），下载到 `%TEMP%\AirMirror-PC-update`。下载支持**断点续传**（`Range`，服务器不认就截断重下）与**暂停/继续**：中途停下的字节留在 `.part` 里，下次接着传，不把 38 MB 重下一遍。安装版下载完可直接「立即安装」——程序先退出、2 秒后再拉起安装器（NSIS 没有关闭运行实例的能力，jar 被占用时覆盖会失败）；便携版拿到 ZIP 后打开所在文件夹手工覆盖。版本号读包根 `VERSION`，开发运行没有该文件时菜单会直接说明并跳过检查。下载地址限定 `github.com` / `api.github.com` / `objects.githubusercontent.com`。`--check-update` 可无界面跑同一条链路，发版后用来冒烟。

版本号约定：`versionName` 是对外展示的可读版本；`versionCode` 由 `versionPatch`（`YYYYMMDD-NNN`）派生为「日期后 6 位 × 1000 + 序号」，例如 `20261116-009 -> 261116009`，保证单调递增。在线更新覆盖安装必须提升 `versionCode`，只改 `versionName` 会被系统当成不可安装；debug 包保留 `-debug` 标记，不为了“正式感”去掉它。

本地一键打包（只出包，不碰远端）：

```powershell
.\scripts\build-package.ps1              # APK + PC 便携 ZIP + 未签名 setup EXE
.\scripts\build-package.ps1 -SkipTests   # 刚跑过单测，只重打包
.\scripts\build-package.ps1 -SkipPc      # 只打 APK
```

也可双击 `scripts\build-package.bat`。脚本按 `scripts\android-tools.config.json` 自动挑 JDK，末尾校验三件产物齐全并打印大小与 SHA-256，任一缺失即以非零码退出。JDK 候选与版本区间同构建脚本共用一份配置，不在这里另存路径。

一键发布（两条凭据通道，任选其一，都只从环境变量读取）：

- `gh` 已 `gh auth login`；或
- 没有 `gh` 时设置 `GITHUB_TOKEN`（细粒度 token 需 `Contents: Read and write`），脚本经 GitHub REST API 创建远端 tag 与 Release，不需要 `git push` 凭据。

```powershell
$env:GITHUB_TOKEN = '<your token>'   # 仅无 gh 时需要；不要写进仓库
.\scripts\release.ps1 -DryRun     # 只校验流程与产物，不写任何远端
.\scripts\release.ps1             # 构建 → 打 tag → 建 Release → 上传 APK + PC ZIP + setup EXE
```

脚本在前置检查全部通过后才写远端：缺凭据、工作区有未提交改动、产物不全或 tag 已存在时当场失败，不会留下「本地有 tag、远端没 Release」的半成品。REST 通道先建草稿 Release、传完资产再转正，任何一步失败都会回滚本次创建的远端 tag 与草稿。工作区检查是为了让 Release 里的包能从 tag 原样重建——`-DryRun` 只读，允许脏工作区。现有产物若带 `-unsigned` 会显式警告（未签名包安装会被系统拒绝）。

发布与构建已联动：显式 `-Tag v0.1.0-m0.20261118-003` 时，构建会使用 tag 尾部的 `20261118-003` 作为 `versionPatch`，保证 APK 的 `versionName` 与 tag 一致；脚本在发布前用 `aapt dump badging` 复核，不一致直接失败。`-SkipBuild` 复用已有产物时会同时校验版本号，并要求 APK 修改时间不早于 `HEAD`（否则不是当前提交构建的包，拒绝发布）；`-SkipTests` 可把跳过单测的意图传给构建。`release.ps1` 默认还会执行 `package-pc.ps1` 并把 PC ZIP 与未签名 setup EXE 一起上传，两者都会在 `-SkipBuild` 复用产物时检查修改时间不早于 `HEAD`；`-SkipPc` 可跳过整块 PC 产物。构建脚本的 `-VersionPatch` 成功后会把该 patch 同步回 `.build-state/`，避免下一次自动构建又生成一个已发布号。

所有可重复构建文件都收敛在 `release/`：Gradle 的中间产物在 `release/build/<module>/`，项目缓存与 Kotlin 持久化目录在 `release/.gradle`、`release/kotlin`，WGC 原生助手的 cargo target 在 `release/build/wgc-helper/`，Robolectric 证据截图在 `release/evidence/`（由单测生成，不进版本库；删掉 `release/` 后重跑 `:app:testDebugUnitTest` 即重建），SonarScanner 工作目录在 `release/scannerwork`，可直接安装的包汇总在 `release/debug/`（`AirMirror-<版本>-universal-debug.apk` 为全 ABI 包，如 `AirMirror-0.1.0-m0-universal-debug.apk`，版本号取 `versionName`、debug 标记保留；构建脚本从 `release/build/app/outputs/apk/debug` 复制过来）和 `release/release/`（签名后的 `-universal-release.apk`）。删掉整个 `release/` 即可彻底清理，下一次构建自动重建；版本号序列状态单独放在 `.build-state/`，不随清理重置。

清理时先停掉 Gradle daemon（Windows 下 daemon 可能占用 `release/.gradle`），再删目录：

```powershell
.\gradlew.bat --stop
Remove-Item -LiteralPath .\release -Recurse -Force
```

装到已连接的设备并拉起接收端：

```cmd
scripts\push-apk.cmd                       :: 单台设备
scripts\push-apk.cmd emulator-5554         :: 指定设备
scripts\push-apk.cmd emulator-5554 clean   :: 清 App 数据，复验首启引导
```

## 技术栈

- Kotlin 2.0.21 + AGP 8.7.3 + Gradle 8.9，`minSdk 22`（Q-5 重签） / `targetSdk 35`；界面用平台 View 代码绘制，仅引入 zxing core（二维码）、AppCompat 与 Material Components（统一按钮造型），全 ABI release 包 ≈2.3MB。
- 协议与判定拆成不引用 `android.*` 的纯逻辑（`:protocol-core` 与各模块 `*Policy`），JVM JUnit4 与 Robolectric 覆盖；设备侧（MediaProjection、MediaPlayer、SSDP/HTTP）保留在 android 层。
- 私有通道（AMRC 帧格式 + HKDF 密钥派生 + AES 端到端加密）、DLNA 接收端（SSDP/描述/SOAP/媒体播放）、局域网发现（NSD + 广播 + 定向探测）。
- 安全与隐私：投屏内容不落盘、诊断默认关闭、连接限流、中继侧不可解密（帧头明文，内容加密）。

## 仓库里的产品与开发文档

完整索引见 [`docs/README.md`](docs/README.md)。常用入口：

| 文件 | 内容 |
| --- | --- |
| [`docs/AirMirror-PRD-v1.1.md`](docs/AirMirror-PRD-v1.1.md) | 产品需求文档（当前 v1.6，稳定文件名） |
| [`docs/product/AirMirror-PRD-跨终端远程控制-v1.2-20261126.md`](docs/product/AirMirror-PRD-跨终端远程控制-v1.2-20261126.md) | 跨终端远程控制现行 PRD |
| [`docs/product/AirMirror-发布说明-v2.0-20261126.md`](docs/product/AirMirror-发布说明-v2.0-20261126.md) | v2.0 候选版交付物、已知问题与发布门状态 |
| [`docs/validation/AirMirror-方案-代表设备选型.md`](docs/validation/AirMirror-方案-代表设备选型.md) | A/B/C 三级代表设备与重新选型记录 |
| [`docs/validation/AirMirror-验证状态-20261129.md`](docs/validation/AirMirror-验证状态-20261129.md) | 当前验证结论、已知风险与待补环境 |
| [`docs/quality/AirMirror-报告-SonarQube-20261126.md`](docs/quality/AirMirror-报告-SonarQube-20261126.md) | 最终 SonarQube 指标与质量门禁结论 |

## 许可与复用边界

项目已确定开源（PRD 的 Q-2 裁定），**许可证为 Apache-2.0**（2026-11-05 用户裁定；全文见 `LICENSE`，第三方参考清单与版权声明见 `NOTICE`）。无论选型如何，仍按 PRD §8.10 的保守口径执行：GPL / LGPL / AGPL 的同类实现（UxPlay、airplay2-receiver、miraclecast、deskreen 等）只参考协议流程与架构设计，不链接、不复制代码；Apache-2.0 / MIT 项目（scrcpy、QtScrcpy、go2tv）可引入，但需保留版权声明与许可副本。

AirPlay、Google Cast 为私有协议，本项目只参考其协议流程，当前接收端尚未实现；能力边界以 `ProtocolBoundary` 为准（仅 AMRC 私有通道、DLNA 推送、浏览器上传可用，其余协议统一展示「暂不支持」）。相关合规评估在上架前完成，实现时不含任何厂商商标。

## 开发取证

- **验证拓扑**：单台模拟器（x86_64，装 universal 包）内同时跑发送端与接收端；宿主侧 `adb forward tcp:14523 tcp:41523` 让 Node 伪发送端打进设备，`adb reverse` 供设备取宿主媒体；Node 中间代理充当「中继等价物」逐字节抓包，用于验证端到端加密与「中继不可解密」判据。
- **临时目录布局（新片一律遵守）**：`.mtask_tmp/<片号>_<主题>/{scripts,evidence,logs}`，每片一个子目录；根目录只放通用工具（`mcp.py`、`ui_tap.js`、`gate.js`）。历史平铺文件保持原位不搬家（任务结论里引用的路径不能断链），新产生的取证一律进新布局。
- **取证安全纪律**：含凭据的 dump/截图测后即删，日志留存前先扫描；单据只走 MCP/REST 通道，绝不直接写 sqlite（只读 `mode=ro` 取证可以）；`mtask_update_task_result` 是整文替换，追加前必须先读回 `handle_result` 再拼接。

## 贡献

- 提交前跑 `scripts/build.ps1`：单测与打包必须全绿；协议与判定逻辑优先放在不依赖 `android.*` 的纯函数里，并补 JVM 单测。
- **新增 TCP 服务必须同时设读超时与并发上限**：本项目所有服务都是「每连接一线程」，缺任一项都等于给局域网里任何人一个线程耗尽入口。三处现有实现可直接照抄：`DlnaServer`（请求头 10s + 16 路，实测空连接 10136ms 断开、第 17 个 30ms 被拒）、`ReceiverSession`（握手 10s + 16 路，实测 10017ms / 33ms）、`BrowserCastServer`（头 10s + 体 60s，实测空连接 0.244s 断开）。超限时直接关 socket，不要先起线程再判。
- 不要引入 GPL / LGPL / AGPL 代码（见「许可与复用边界」）；引入 Apache-2.0 / MIT 组件需保留版权与许可副本，并在 `NOTICE` 登记。
- 提交即表示同意以 Apache-2.0 授权该贡献；问题与建议请开 issue，附复现步骤、设备型号与系统版本。

