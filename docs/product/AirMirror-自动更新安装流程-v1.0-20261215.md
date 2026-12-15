# AirMirror 安卓在线更新安装流程（T08890）

- 日期：2026-12-15
- 范围：Android 端「检查更新 → 下载 → 校验 → 拉起安装 → 冷启动补装」
- 结论：正常发版（同包名、同证书、versionCode 递增）可全程覆盖安装，不再出现「提示卸载」；只有证书确实变化时才要求卸载，且卸载后由用户重新下载，这是 Android 平台限制，不是应用可以选择的行为。

## 1. 原链路的四个断点

1. 下载完成只弹一次安装框，Activity 被回收或用户切后台后没有任何待安装记录，回来只能重新下载。
2. 「安装未知应用」授权页返回后原流程直接结束，用户必须再点一次检查更新、再下一遍包。
3. 签名判定只覆盖「解析失败」和「不一致」两种情况，且依赖已废弃的 `GET_SIGNATURES`；v2/v3 单签包可能被误判为无签名，反过来把能装的包挡掉。
4. 签名不一致时提示「卸载后再点检查更新」，但卸载会把应用私有目录里的安装包一起删掉，形成死链。

## 2. 新链路

1. 下载：校验 HTTP 状态、`Content-Length` 与实际字节数、剩余空间；失败按网络/服务/空间/包不完整/写盘分类给出可执行提示。
2. 落待安装记录：下载成功后把文件路径、版本名、versionCode 写入 `SharedPreferences`，进程被杀也不丢。
3. 统一判定：`ApkInstaller.guard` 一次检查包名、versionCode、签名；只有「同包名 + 不降级 + 同证书」才直接拉起系统安装器。
4. 授权续装：缺「安装未知应用」权限时跳系统设置页，`onActivityResult` 返回后立即续装，不再让用户重新下载。
5. 后台兜底：下载完成时页面不在前台，则不尝试后台拉起 Activity（Android 10+ 会拦截），改发一条可点击的安装通知。
6. 冷启动补装：每次冷启动读待安装记录；若已安装版本仍低于记录版本，弹「更新包已下载，是否立即安装」；已装上则自动清理记录。
7. 签名变化：仅此时提示卸载，并明确告知卸载后需重新下载；不再承诺一个卸载后不存在的本地包。

## 3. 平台限制（必须如实告知）

- 普通应用无法静默卸载自己再自动安装新包：卸载会删除应用及其私有数据，监听卸载广播的组件也随应用消失。要完全自动只能依赖 Root、系统签名或设备管理白名单，普通发版不具备。
- Android 8.0+ 必须由用户为应用打开「安装未知应用」；应用只能引导，不能代批。
- Android 10+ 限制后台启动 Activity，因此后台只能发通知，用户点击后再进系统安装器。
- 签名不一致无法覆盖安装，这是系统安全策略；正常发版只要沿用同一 keystore，就不会走到这条路。

## 4. 测试用例

| 场景 | 预期 |
| --- | --- |
| 同版本/更高 versionCode、同签名 | 直接打开系统安装器，不出现卸载提示 |
| versionCode 低于本机 | 提示「版本低于当前，Android 不允许覆盖」，不拉起安装器 |
| 包名不是 AirMirror | 拒绝安装并提示，不拉起安装器 |
| APK 截断/未签名 | 提示安装包损坏，不拉起安装器 |
| 签名确实不一致 | 提示先卸载；卸载后引导重新下载，不出现「卸载后本地包消失」的死链 |
| 未授予「安装未知应用」 | 跳设置页；返回后自动续装 |
| 下载完成时切到后台 | 发安装通知，点击进入系统安装器 |
| 下载完成前进程被杀 | 下次冷启动提示安装，无需重新下载 |
| 存储空间不足 / 网络中断 / HTTP 5xx | 分别提示清理空间、重试、稍后再试 |
| 已安装版本 ≥ 待安装记录 | 冷启动自动清理记录，不再重复提示 |

## 5. 改动文件

- `app/src/main/java/io/github/wangnan05563/airmirror/update/ApkInstaller.kt`
- `app/src/main/java/io/github/wangnan05563/airmirror/update/ApkDownload.kt`
- `app/src/main/java/io/github/wangnan05563/airmirror/update/UpdatePrefs.kt`
- `app/src/main/java/io/github/wangnan05563/airmirror/update/UpdateNotifier.kt`
- `app/src/main/java/io/github/wangnan05563/airmirror/ui/SenderActivity.kt`
- `app/src/main/java/io/github/wangnan05563/airmirror/receiver/BootReceiver.kt`
- `app/src/test/java/io/github/wangnan05563/airmirror/update/ApkInstallGuardTest.kt`