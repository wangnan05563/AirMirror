# T06953 / T06955 PC 在线更新 UI 链路复验（2026-12-17 ～ 12-18，Windows）

## 背景

- **T06953**：PC 顶部更新条一键下载安装（更新条 → 确认 → 下载/续传 → 立即安装 → 安装器 → 升级）。
- **T06955**：PC 菜单「帮助(H) → 检查更新…（Ctrl+U）」手动检查并安装最新版。

本轮在隔离安装目录 `F:\t06953-ui-install` 复验旧版 `0.1.0-m0.20261211-009` 的 UI 点击链路。测试时桌面已锁屏（`LogonUI`），外部屏幕截图不可用，因此改用同进程真实 Swing 驱动：启动生产入口 `io.github.wangnan05563.airmirror.pc.Main`，遍历真实组件树并用 `JButton/JMenuItem.doClick()` 操作，离屏 `paintAll` 生成截图；NSIS 向导通过 Win32 控件树 `BM_CLICK` 操作。自动化驱动只用于点击/取证，业务逻辑、下载、安装器与安装流程均为真实代码。

## 复现到的缺陷与修复

1. **PcDownload 默认 host 白名单绑定错误（导致所有 UI 下载必败）**
   - 现象：官方旧版 `009` 点更新条「立即更新」→「下载并安装」后立刻弹出「下载失败：更新包地址不在允许的域名内」。
   - 根因：`download()` 默认 `allowHost = { hostAllowed(it) }`，但回调传入的是裸 host（`github.com`），`hostAllowed(url)` 内部再 `URI(host).host` 恒为 `null`。
   - 修复：新增 `isAllowedHost(host)`（去尾点、小写后匹配白名单/子域），`hostAllowed(url)` 复用，默认回调改为 `{ isAllowedHost(it) }`；补单测覆盖 `github.com`、`objects.githubusercontent.com`、`evilgithub.com` 与默认门禁回归。
2. **PcInstaller 等待脚本宿主进程残留**
   - 现象：`cmd /c start "" /min xx.cmd` 实际落到 `cmd /K`，旧 Java 退出后隐藏 cmd 常驻并占用脚本，锁/脚本删不掉。
   - 修复：改为 `cmd.exe /c start "" /min cmd.exe /c "<script>"`（新增 `launchCommand` 并断言）。
3. **PcInstaller 等待脚本删锁顺序错误**
   - 现象：原脚本先 `del "%~f0"` 再删 `.airmirror-update.lock`；cmd 删除正在执行的批处理后不再执行后续命令，锁永久残留。
   - 修复：交换顺序，先删 lock 再删自身；单测断言顺序；真实升级后确认 `.cmd` 与 `.lock` 均已清理。
4. **启动静默检查期间手动菜单点击被无反馈吞掉**
   - 现象：启动 0.5s 内点「检查更新…」无响应（静默检测占着 `checking=true`，但菜单项仍可点，`runCheck` 直接 return）。
   - 修复：静默检查期间同样禁用菜单项并显示「正在检查…」，结束后恢复；补回归单测。

## 实测链路与证据

| 场景 | 结果 | 证据 |
| --- | --- | --- |
| 官方旧版 `009` 未修复：更新条确认后下载 | 必现「下载失败：更新包地址不在允许的域名内」；反射日志显示 `PENDING_URL=…hostAllowed=true`，证实白名单绑定 bug | `01-official-009-host-gate-failure.png`、`driver-banner-failure-official-009.log` |
| T06953 更新条路径（旧版 009 + 修复补丁 jar） | 更新条显示 `发现新版本 v0.1.0-m0.20261214-001（当前 v0.1.0-m0.20261211-009），安装包 45.4 MB` → 立即更新 → 确认「下载并安装」→ 从 44.4 MB 断点续传 → 提示已下载（45.4 MB）→ 立即安装 → 等待脚本拉起 NSIS → 完成安装 → `VERSION` 与注册表均为 `0.1.0-m0.20261214-001` | `02-banner-update-bar.png`、`03-banner-confirm-dialog.png`、`04-banner-resume-download.png`、`05-banner-download-complete.png`、`driver-banner-success.log` |
| T06955 菜单路径（最终修复构建 jar，SHA-256 `1B7926…521E`） | 帮助菜单弹出「检查更新… Ctrl+U」→ 确认弹窗 → 等待续传 97%（44.4/45.4 MB）→ 完成提示 → 立即安装 → 等待脚本清理 `.cmd`/`.lock` 并拉起安装器 PID 46048 → NSIS 安装完成 | `06-menu-help.png`、`07-menu-confirm-dialog.png`、`08-menu-resume-download.png`、`09-menu-download-complete.png`、`driver-menu-success-final.log` |
| 升级后校验 | `VERSION=0.1.0-m0.20261214-001`；`app\lib\pc-client.jar` SHA-256 `6443405E…C89A`（与官方新版发行件一致）；`BUILD-INFO.json` commit `2cd46db9…`；`HKCU\Software\AirMirror\PC\Version=0.1.0-m0.20261214-001`；等待脚本结束后更新临时目录仅剩已下载安装包本体，`.cmd` 与 `.lock` 均不存在 | `install-verification.txt` |
| 单测 | `gradlew.bat :pc-client:test --tests "*PcUpdate*" --offline` 通过：`PcUpdateTest` 30、`PcUpdateMenuTest` 12、`PcUpdateBannerTest` 7，共 49 个用例 0 失败 0 跳过 | `unit-tests.txt` |

关键数据：

- 官方新版安装包：`AirMirror-PC-0.1.0-m0.20261214-001-win-x64-setup.exe`，47,637,099 B，SHA-256 `F525B02D3E60FDDDE4C2AA0D4509FE10BF40C53D25EA6153F9B8B78219570CAF`。
- 测试用旧版补丁 jar：680,390 B，SHA-256 `1B792617AD3F7D0410AEF864335DB5F0AC880EDA50351D55BD45ACC46682521E`。
- 测试隔离目录 `F:\t06953-ui-install`、短临时目录 `F:\t06953-tmp`；测试结束后已恢复原安装状态并清理临时文件。

## 边界说明

- **已发布的线上旧包 `009` 与 `001` 本身仍带 `PcDownload` 白名单 bug**（构建早于本次修复）；本次改动修复主源码，需随下一次 PC 发版构建后旧客户端才能正常走 UI 在线更新。本次 UI 复验用旧 tag 回移修复源码构建的补丁 jar 触发“旧版发现新版”的完整升级链路。
- 桌面处于锁屏状态，截图来自真实 Swing 组件的离屏绘制而非物理显示器抓屏；NSIS 向导未截屏，以 Win32 控件树文案（选择安装位置/安装/完成）和安装后文件/注册表哈希核验为准。
- 更新包下载完成后，等待脚本只负责清理 `.cmd` 与 `.lock`；下载的安装包本体仍留在 `%TEMP%\AirMirror-PC-update`（原有行为，未在本次改动范围）。