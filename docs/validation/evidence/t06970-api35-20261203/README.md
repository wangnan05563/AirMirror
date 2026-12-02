# T06970 API35 真机复验记录（2026-12-03）

## 结论

- **DLNA SSDP uuid 迁移：通过（部分观测缺口）**。旧 `uuid` 明文在接收端冷启动后消失，只剩 `uuid_v2`；两次冷启动密文一致。
- **last_cast_target 迁移：通过**。发送端进入 `SenderActivity` 后旧 `last_cast_target` 明文消失，只剩 `last_cast_target_v2`。
- **DLNA 控制点发现：失败**。API35 真机日志持续报 `ssdp listener unavailable, retrying: already bound`，端口 1900 被占用；同网 M-SEARCH 只收到另一台 AirMirror 接收端应答，目标手机没有应答。
- **升级安装路径：未按原定“保留旧数据升级”执行**。设备上已装构建版本号更高且签名不同，`install -r` 被 `INSTALL_FAILED_VERSION_DOWNGRADE` / `INSTALL_FAILED_UPDATE_INCOMPATIBLE` 拒绝。改为卸载后安装干净 APK，再注入同一份旧 prefs 冷启动，验证迁移逻辑；数据已先备份。

因此本单**保持 todo、verified=false**，不伪验收。

## 环境

- 设备：Samsung API35 物理手机（型号、序列号、IP 脱敏）。
- 被测 APK：`AirMirror-0.1.0-m0-universal-debug.apk`
- SHA256：`C35989DD70685D912848DFC4A777E3DEA6BE9A1A96A32F5D70455A7D85343A4A`
- 安装后 versionCode `261126001`、versionName `0.1.0-m0`、targetSdk 35。

## 证据文件

- `apk-sha256.txt`：被测 APK 摘要。
- `install-notes.txt`：升级安装失败原因与干净安装结果。
- `prefs-before-keys.txt`：迁移前 prefs 仅有旧键。
- `prefs-after-keys.txt`：迁移后 prefs 仅有 v2 键（不记录密文值）。
- `cold-restart.txt`：两次冷启动 `uuid_v2` 稳定。
- `ssdp-1900-conflict.txt`：API35 端口 1900 占用日志与发现失败结论。

## 复现步骤

1. 备份旧 `airmirror-dlna.xml` / `airmirror-pairing.xml`。
2. 安装 APK；将旧 prefs 写入应用 `shared_prefs/`。
3. 启动 `ReceiverActivity`，等待 8s，读 `airmirror-dlna.xml`：应只有 `uuid_v2`。
4. 启动 `SenderActivity`，等待 8s，读 `airmirror-pairing.xml`：应只有 `last_cast_target_v2`。
5. 强制停止并二次启动 `ReceiverActivity`，比较 `uuid_v2`：应一致。
6. 从同网 PC 发 SSDP M-SEARCH，记录目标手机是否应答。

## 未闭环

- 端口 1900 被占用的原因未定（系统投屏/常驻 DLNA 进程），需要单独排查或改 SSDP 监听策略；本单只做迁移复验，不夹带代码修改。
- `uuid_v2` 的可解密性没有通过 SSDP UDN 观测到；目前只证明密文跨冷启动稳定，不能声称“控制点已看到解密后的 uuid”。
