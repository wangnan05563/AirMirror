# T06923 配对身份字段加密：真机/仿真取证（2026-12-02）

## 结论

AndroidKeyStore 的 AES/GCM 加密已恢复，`airmirror-pairing.xml` 中的身份字段全部转为 `*_v2` 密文；
进程重启后能解出同一设备 ID，PIN 明文快照也在首次读取时迁移为 `pin_state_v2`。

## 根因

`PinVault.seal()` 加密时自带 12 字节 IV 传给 `GCMParameterSpec`。AndroidKeyStore 生成的密钥默认
`setRandomizedEncryptionRequired(true)`，禁止调用方提供 IV，`Cipher.init(ENCRYPT_MODE, key, spec)`
直接抛 `InvalidAlgorithmParameterException`。`seal()` 的 `runCatching` 把它吞成空串，`DeviceStore`
因此只打 `secret not persisted: keystore unavailable`，看起来像“密钥库不可用”。

修复：加密时只传 key，让 KeyStore 生成 IV，再把 `cipher.iv` 写进密文头；解密仍按旧格式读取 IV。
这样既满足 AndroidKeyStore 的随机 IV 要求，也兼容已落盘的旧密文。

## 现场结果

| 设备 | Android | sealed 非空 | device_id_v2 | trusted_v2 | device_identity_key_v2 | pin_state_v2 |
| --- | --- | --- | --- | --- | --- | --- |
| R5CR716VVEM（真机） | 35 | 是 | 是 | 是 | 是 | 是（v1 已删） |
| emulator-5554（am_soak_b24） | 24 | 是 | 是 | 是 | 是 | 是 |
| emulator-5556（mb_verify34） | 34 | 是 | 是 | 是 | 是 | 是 |

- 真机第二次冷进程启动后 `deviceId` 仍为 `am-4b8a97ba52294a92`，证明跨进程解密可用。
- API24 此前报 `secret not persisted`，修复后同样写出 v2 密文；API24 的 KeyStore GCM 也要求随机 IV，
  与真机是同一个根因，不是“低版本不支持”。
- 文件中不再出现明文 `device_id` / `trusted` / `recent_targets` / `device_identity_key` / `pin_state_v1`。

## 复现命令

```powershell
adb -s <serial> install -r release/build/app/outputs/apk/debug/AirMirror-0.1.0-m0-universal-debug.apk
adb -s <serial> shell am force-stop io.github.wangnan05563.airmirror
adb -s <serial> shell am start -n io.github.wangnan05563.airmirror/.debug.VaultProbeActivity
adb -s <serial> shell "run-as io.github.wangnan05563.airmirror cat files/vault-probe.txt"
adb -s <serial> shell "run-as io.github.wangnan05563.airmirror cat shared_prefs/airmirror-pairing.xml"
```

探针 APK SHA256：`207C161F3A681E45E8FB1A5DA5CE6FD0122EDB53A9E82A95013D59177F453338`。
探针仅在 `src/debug` 中存在，不进入 release 包；取证后已从工作树移除。最终 debug APK（无探针）
SHA256：`FBC03A4444FDD46BC41F4ED2C660F172B77F917D0A6467C625EE6F7FE9AAF648`。

## 未闭环残项

- `DlnaServer.persistedUuid()` 仍把 SSDP uuid 明文写入 `airmirror-dlna.xml`。该文件当前有并行 WIP，
  本轮未改动，另立派生单跟踪。
- `airmirror-pairing.xml` 中的 `last_cast_target`（最近目标名+地址+端口）仍是明文；它属于“最近目标”
  业务字段而非身份密钥，是否纳入加密需按隐私口径另行裁决。
