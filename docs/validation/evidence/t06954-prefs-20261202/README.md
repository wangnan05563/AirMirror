# T06954 偏好字段加密残项：DLNA uuid 与 last_cast_target（2026-12-02）

## 结论

`airmirror-dlna.xml` 的 SSDP uuid 与 `airmirror-pairing.xml` 的 `last_cast_target` 都已改为 AndroidKeyStore 密文落盘；旧明文在首次读取时迁移并删除。API24 AVD 上用干净提交构建的 APK 复验，两个文件中只剩 `uuid_v2` / `last_cast_target_v2`，没有 `uuid` / `last_cast_target` 明文。

## 根因

T06923 已把配对身份字段迁到 `PinVault` 密文，但两处遗留仍走普通 `SharedPreferences`：

- `DlnaServer.persistedUuid()` 直接把随机 UUID 写进 `airmirror-dlna.xml` 的 `uuid`；
- `DeviceStore.lastCastTarget()` / `saveLastCastTarget()` 直接把“电视名 + 指纹 + 使用时间”写进 `last_cast_target`。

这两个字段都可关联到本机长期身份或使用习惯，不属于“画面/文件名/URL”，但仍应按隐私口径加密。

## 修复（绝对路径与改动点）

- `D:\code\otherProjects\AirMirror\app\src\main\java\io\github\wangnan05563\airmirror\dlna\DlnaServer.kt`
  - 新增 `PREF_UUID_V2 = "uuid_v2"`。
  - `persistedUuid()` 改为 `PinVault.androidKeystore("airmirror-dlna-uuid-key")`：先解 `uuid_v2`；旧 `uuid` 读出后立即加密迁移并删除；密钥不可用时只返回本次进程内随机值，不写明文。
- `D:\code\otherProjects\AirMirror\app\src\main\java\io\github\wangnan05563\airmirror\pairing\DeviceStore.kt`
  - `lastCastTarget()` / `saveLastCastTarget()` 改走 `readSecret` / `saveSecret`。
  - 新增 `KEY_LAST_CAST_V2 = "last_cast_target_v2"` 与 `ALIAS_LAST_CAST = "airmirror-last-cast-key"`；旧 `last_cast_target` 自动迁移删除。
- `D:\code\otherProjects\AirMirror\app\src\test\java\io\github\wangnan05563\airmirror\pairing\PrefsVaultTest.kt`
  - 新增 `last cast target is encrypted and migrated`：写入旧明文，读取后断言 `last_cast_target_v2` 是纯十六进制密文、旧键已删、重开仍能解出同一条记录。

## 验证（实测证据）

构建：`:app:assembleDebug --offline` 在干净 worktree（HEAD `a03198e`，含 T06954 提交 `a376585`）上 `BUILD SUCCESSFUL`；APK SHA256：

```text
C35989DD70685D912848DFC4A777E3DEA6BE9A1A96A32F5D70455A7D85343A4A
```

单测：`:app:testDebugUnitTest --tests 'io.github.wangnan05563.airmirror.pairing.PrefsVaultTest' --offline` 返回 `BUILD SUCCESSFUL`。

AVD 现场（API24 `emulator-5554`，`E:\Android\avd\am_soak_b24.avd`）：

1. 卸载旧包后安装上述干净 APK（避免版本降级混入旧构建）。
2. 首次启动创建 `shared_prefs`，`force-stop` 后写入旧格式种子：
   - `airmirror-dlna.xml`：`<string name="uuid">11111111-2222-3333-4444-555555555555</string>`
   - `airmirror-pairing.xml`：`<string name="last_cast_target">fp-device-1|e5aea2e58e85e794b5e8a786|1750000000000</string>`
3. 启动 `ReceiverActivity`，再启动 `SenderActivity`（后者在 `maybeAutoConnect()` 读取 `lastCastTarget()`）。
4. 读取落盘文件：

```text
airmirror-dlna.xml:
    <string name="uuid_v2">…</string>          # 只有 uuid_v2，无 uuid

airmirror-pairing.xml:
    <string name="last_cast_target_v2">…</string>  # 只有 last_cast_target_v2，无 last_cast_target
```

原始 XML 见 `dlna-after.xml`、`pairing-after.xml`；均为密文，未包含投屏码或设备序列号。

## 本次回写

- Git 提交：`a376585`（`fix(privacy): encrypt DLNA uuid and last cast target at rest (T06954)`）。
- 后续证据脱敏提交：`a03198e`（T06925 报告中的物理机型已脱敏；本任务干净构建基于此 HEAD）。
- 已回写本任务处理结果并关联 `a376585`。

## 边界

- `DlnaServer.kt` 工作树里有并行 WIP（503 忙拒绝/描述缓存），本任务只提交 `PinVault` 导入与 `persistedUuid()` 两段，未裹挟 WIP。
- AVD 种子是测试专用的临时 `shared_prefs` 注入；生产路径只会在旧键真实存在时执行迁移。
