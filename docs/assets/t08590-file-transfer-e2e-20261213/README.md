# T08590 文件传输双端实机验收（2026-12-13）

## 环境

- PC：Windows，`pc-client` 生产代码（`SenderEngine` / `FileTransferSession` / `PcSenderFrame`）。
- 手机：SM-G9***0，Android 15，屏幕 1440×3200；通过 `adb forward tcp:41523 tcp:41523` 连接。
- 手机共享目录：`/sdcard/Android/data/io.github.wangnan05563.airmirror/files/AirMirrorShare/`。
- 手机端安装本次修复后的 debug APK（含 `HelloAck.serverCapabilities`）。

## 协议修复

验收过程中发现并修复两个阻塞缺陷：

1. `HelloAck.capabilities` 是双方交集。PC 不声明 `FILE_ACCESS`，交集里永远看不到手机的文件授权位。新增 `HelloAck.serverCapabilities`，由接收端回传自身完整能力，PC 用它判断 `FILE_ACCESS`。
2. `keyShare != null && proof == null` 时编码端没有写 proof 长度占位，解码端把 `serverCapabilities` 前两字节当成 proof 长度消耗，最终 `serverCapabilities=0`。编码端补 `writeShort(0)` 占位。

修复前实测 `ackCaps=35 serverCaps=0`；修复后 `ackCaps=35 serverCaps=107`（含 `FILE_ACCESS`）。

## 七步验收结果

| 步骤 | 场景 | 结果 | 证据 |
|---|---|---|---|
| 1 | 默认关闭文件访问 | PC 文件按钮置灰，提示“文件：手机未允许文件访问” | `step1-main-window-file-disabled.png`、`step1-main-window.log` |
| 2 | 手机单独授权文件访问 | PC 文件窗口可用，双栏分别列出本机目录与手机共享目录 | `step2-pc-file-window-dual-pane.png`、`step2-file-access-on-listing.log` |
| 3 | 上传 100 MB | `COMPLETED`，104,857,600 / 104,857,600 字节；两端 SHA256 一致 | `step3-upload-100mb.log`、`device-checks.txt` |
| 4 | 下载手机文件 | `COMPLETED`，24 字节；下载文件 SHA256 与手机端一致 | `step4-download.log`、`device-checks.txt` |
| 5 | 传输中途取消 | `CANCELLED`，停在 3,801,088 字节；手机端无成品、无 `.part` 残留 | `step5-cancel-mid-transfer.log` |
| 6 | 传输中途关闭文件授权 | 1 GB 上传在 10,616,832 字节处 `FAILED`，`code=not_authorized`，提示“对方未允许文件访问”；手机端无成品 | `step6-revoke-mid-transfer.log` |
| 7 | 控制已授权、文件未授权 | `controlActive=true`，同时 `fileReason=手机未允许文件访问`，再次列目录仍 `not_authorized` | `step7-control-only.log`、`step7-phone-file-on-control-off.png` |

## 关键哈希

- 本机 100 MB 源文件：
  `20492a4d0d84f8beb1767f6616229f85d44c2827b64bdbfb260ee12fa1109e0e`
- 手机端 100 MB 成品：同哈希。
- 手机样本 `t08590-from-phone.txt`：24 B，
  `ad1f60ec3e95e6bd0e06f4a762b5dfa73c49964979e106c4f08f5a7f53090fb1`
- 下载到 PC 的副本：同哈希。

## 验证方式说明

- 功能断言由无 GUI 的 Kotlin `JavaExec` 夹具驱动生产 `SenderEngine` / `FileTransferSession`，连接真实手机执行；手机侧授权开关通过 `adb` 真实操作。
- 两张 PC 截图由生产 Swing 组件实际渲染：主窗口为 `PcSenderFrame`，文件窗口为 `FileTransferWindow`。截图不是设计稿或手工合成。
- 手机独立性截图来自真机设置页。

## 文件

- `step1-main-window-file-disabled.png`：主窗口文件按钮置灰，状态栏给出未授权原因。
- `step2-pc-file-window-dual-pane.png`：文件窗口双栏。
- `step7-phone-file-on-control-off.png`：手机“文件访问开 + A2P 未连接”同屏。
- `step1-main-window.log` 至 `step7-control-only.log`：生产代码输出的验收日志。
- `device-checks.txt`：手机端目录、大小、SHA256、临时目录与 `file_access` 状态。
