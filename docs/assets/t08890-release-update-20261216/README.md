# T08890 正式签名包覆盖安装复验（2026-12-16，Android 14 模拟器）

## 背景

T08890（安卓端在线更新安装链路修复）已在三星 A2-sha256-86941738 / Android 15 真机验证了检查更新、下载、未知来源授权、授权返回自动续装、待安装记录跨进程恢复等分支，唯一未闭环项是：**最终覆盖安装需要在正式签名包上复验**（调试签名包在真机上被 Google Play 保护机制拦截）。

本次在 G10 的 Android 14 模拟器上用**正式签名证书**的两个不同 versionCode 包走通了完整链路：修复后代码构建的旧版本包 → 应用内「检查更新」→ 下载 GitHub Release 正式包 → 授权「安装未知应用」→ 返回自动续装 → 系统安装器「Update」→ 覆盖安装成功 → 关于页显示新版本号。

## 环境

- 模拟器：`mb_clean_34`（AVD，1080×2340 @440dpi，x86_64）
- 系统：Android 14（API 34），`google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys`
- 签名证书（三个包一致，`apksigner verify --print-certs`）：
  - `Signer #1 certificate DN: CN=AirMirror, OU=AirMirror, O=wangnan05563, L=Zhengzhou, ST=Henan, C=CN`
  - `SHA-256: 74cf589db41c9f3fabd788cda2caa3e6ecf401bdc42e72c4a230ac502d8dd230`
  - 校验对象：GitHub 正式包 `v0.1.0-m0.20261211-009`、`v0.1.0-m0.20261214-001`，以及本地用仓库 `.env` 中正式 keystore 构建的修复版 `20261213-002`
- 被安装的旧版本包（修复后代码）：从 `origin/main` 提交 `8f3227a`（含 T08890 的 `9aefbdb`、`04182d5`）在 clean worktree 执行
  `:app:assembleRelease -PversionPatch=20261213-002 --offline` 得到：
  - 文件：`AirMirror-0.1.0-m0.20261213-002-universal-release.apk`（3,200,813 B）
  - `versionCode=261213002`，`versionName=0.1.0-m0.20261213-002`
  - 取更低的 patch 序号（低于线上 261214001）是为了让修复后的安装包能在应用内把 GitHub 线上正式包识别为「更高版本的可用更新」
- 应用内实际下载安装的新版本包：GitHub Release `v0.1.0-m0.20261214-001` 资产
  `AirMirror-0.1.0-m0.20261214-001-universal-release.apk`（3,197,774 B，`versionCode=261214001`）

## 实测步骤与证据

| 步骤 | 操作与现象 | 证据 |
| --- | --- | --- |
| 1 | 卸载旧包后 `adb install` 修复版 `20261213-002`，启动 App 点「投到其他设备」进入 `SenderActivity`，冷启动静默检查命中线上新版本，弹出「发现新版本 v0.1.0-m0.20261214-001」（含 `稍后` / `下载并安装`） | `01-update-available.xml` |
| 2 | 点「下载并安装」，从 GitHub 实际下载 3.2MB APK；界面显示「正在下载更新… 15%」（随后到 65%，最终完成）；完成后 `airmirror-update.xml` 落盘 `pending_name=0.1.0-m0.20261214-001`、`pending_code=261214001`、`pending_path=/data/user/0/io.github.wangnan05563.airmirror/cache/updates/AirMirror-0.1.0-m0.20261214-001-universal-release.apk`，且该文件实际存在（3,197,774 B） | `02-downloading.xml`；README 下方「UpdatePrefs 快照」 |
| 3 | 未授予「安装未知应用」：弹出「还需要一步授权」对话框，点「去设置」进入系统「Install unknown apps」页（显示 AirMirror / `0.1.0-m0.20261213-002` / `Allow from this source`） | `03-install-permission-dialog.xml`、`04-install-unknown-apps-settings.xml` |
| 4 | 打开开关，`adb shell appops get io.github.wangnan05563.airmirror REQUEST_INSTALL_PACKAGES` 返回 `REQUEST_INSTALL_PACKAGES: allow`；按返回键回到 App，`onActivityResult` 自动续装（无需再次点「检查更新」） | 见下方命令记录 |
| 5 | 系统直接进入 `com.google.android.packageinstaller/.PackageInstallerActivity`，显示「AirMirror / Do you want to update this app? / Cancel / Update」，**未出现「打开方式」选择器** | `05-system-installer-update.xml` |
| 6 | 点「Update」→ 系统安装器显示「App installed.」；`dumpsys package` 显示 `versionCode=261214001`、`versionName=0.1.0-m0.20261214-001`、`lastUpdateTime=2026-12-16 09:06:29`；PackageManager 认可同证书升级，**正式签名覆盖安装成功** | `06-app-installed.xml`、`08-dumpsys-package-after-update.txt` |
| 7 | 重新打开 App →「关于 AirMirror」，界面显示「版本 0.1.0-m0.20261214-001 / 包名 io.github.wangnan05563.airmirror」 | `07-about-after-update.xml` |

### UpdatePrefs 快照（下载完成后、更新前）

```xml
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map>
    <string name="pending_name">0.1.0-m0.20261214-001</string>
    <long name="pending_code" value="261214001" />
    <string name="pending_path">/data/user/0/io.github.wangnan05563.airmirror/cache/updates/AirMirror-0.1.0-m0.20261214-001-universal-release.apk</string>
</map>
```

### 关键命令记录

```text
adb shell appops get io.github.wangnan05563.airmirror REQUEST_INSTALL_PACKAGES
  -> Default mode: default            （授权前）
  -> REQUEST_INSTALL_PACKAGES: allow  （在设置页打开开关后）

adb shell input keyevent KEYCODE_BACK
  -> topResumedActivity=...com.android.packageinstaller.PackageInstallerActivity

# 点 Update 后
adb shell dumpsys package io.github.wangnan05563.airmirror | grep -E "versionCode|versionName|lastUpdateTime"
  versionCode=261214001 minSdk=22 targetSdk=35
  versionName=0.1.0-m0.20261214-001
  lastUpdateTime=2026-12-16 09:06:29
```

## 边界与说明

- 未保留截图：`SenderActivity` 启用了 `FLAG_SECURE`（T06832），`adb exec-out screencap -p` 拿到的画面主体为黑屏，因此证据全部采用 `uiautomator dump` 的 UI 层级 XML 与 `dumpsys package` 文本。
- 安装完成后的 `MY_PACKAGE_REPLACED` 清理待安装记录分支本次未观察到清空：本次「新版本」用的是线上正式包 `20261214-001`，它的代码早于 T08890 修复（不含 `BootReceiver` 清理逻辑）。该清理分支已在前序「三星真机 261215001（含修复代码）」验证中通过。
- 该 AVD 为 `google_apis`/`userdebug` 镜像，不含 Play 商店与 Play 保护机制的安装确认界面，因此本次实测覆盖的是「正式签名证书 + 应用内下载 + 系统安装器 + 覆盖安装」链路；此前三星真机上调试签名被 Play 保护拦截属于系统安全策略，正式签名发布包不触发该调试签名告警。