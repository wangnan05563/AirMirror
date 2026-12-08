# T08592 PC 安装包取证（2026-12-08）

## 产物

| 项 | 值 |
|---|---|
| 版本 | `0.1.0-m0.20261208-002` |
| 安装包 | `AirMirror-PC-0.1.0-m0.20261208-002-win-x64-setup.exe`（45,599,646 B，单文件，未签名） |
| SHA-256 | `1779411a2227c84fa600b188f04b9c3fb0a1282c2dad1232a1af6fabbdbabcc7` |
| 便携包 | `AirMirror-PC-0.1.0-m0.20261208-002-win-x64.zip`（48,717,165 B，SHA-256 `9d545627…596dc2`） |
| 构建命令 | `powershell -File scripts\package-pc.ps1 -VersionPatch 20261208-002` |

## 安装 / 启动 / 功能 / 卸载

1. **安装**：`setup.exe /S /D=<临时目录>` → 退出码 0；目录内含 `AirMirror-PC.bat`、`AirMirror.ico`、`Uninstall.exe`、`app\runtime\bin\javaw.exe`、`app\lib\pc-client.jar`、`VERSION`、`BUILD-INFO.json`。
2. **启动**：`app\runtime\bin\javaw.exe -cp app\lib\* ...pc.Main` → 主窗口「AirMirror PC 发送端」600×645 正常出现（`app-launch.png`）。
3. **功能可用**：主窗口局域网设备列表、接收端 IP/端口/投屏码、画质、声音、被控开关均正常渲染，标题栏图标为品牌 ico。
4. **卸载**：`Uninstall.exe /S` → 退出码 0；安装目录、开始菜单 `AirMirror` 目录、桌面快捷方式、`HKCU\Software\AirMirror\PC` 与卸载项全部清除。

## 安装界面

`installer-welcome.png`：品牌欢迎页（左栏 logo + AirMirror / 局域网投屏 / PC 接收端，深蓝底白字，标题栏为品牌图标），文案写明「自带精简 JRE、无需安装 Java、未签名 SmartScreen 处理方式」。

## 本轮由验证发现的缺陷（已修）

首轮安装包在开了辅助功能的机器上一启动就 `java.awt.AWTError: Assistive Technology not found: com.sun.java.accessibility.AccessBridge`——`jlink` 模块清单缺 `jdk.accessibility`。已在 `scripts/package-pc.ps1` 补上 `jdk.accessibility / java.prefs / jdk.charsets / jdk.localedata`，本目录的产物是修复后重建的 `20261208-002`。

## 未覆盖

- 干净 Windows 10/11（无 JDK）环境安装：本机自带多套 JDK，虽已用包内 JRE 启动，但「干净机」结论仍缺一台 VM；
- 代码签名：项目无证书，安装包保持未签名；
- 发布渠道：`scripts\release.ps1` 已把 setup EXE 作为发布资产，实际上传未执行。
