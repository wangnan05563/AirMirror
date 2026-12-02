# T06970 API35 真机迁移与 DLNA SSDP 修复复验

日期：2026-12-03
设备：Android API35 真机，1440×3200；型号、序列号、设备名已脱敏。
应用：AirMirror `0.1.0-m0-universal-debug`
APK SHA256：`6BC7A4239BB4506E739B3B0DB941D79B7F9890CDC90CEE4681F8721FF71373CB`
APK 大小：6,884,616 bytes

## 1. 修复根因

旧日志一直在报：

```
AirMirrorSsdp: ssdp listener unavailable, retrying: already bound
```

先前结论“1900 被系统投屏占用”不成立。实际根因在 `Ssdp.kt`：

- `MulticastSocket()` 无参构造已经隐式绑定到一个临时端口；
- 随后 `bind(InetSocketAddress(Ssdp.PORT))` 对已绑定 socket 二次 bind，必然抛 `SocketException: already bound`。

修复：

```kotlin
val listener = MulticastSocket(null as SocketAddress?)
listener.reuseAddress = true
listener.timeToLive = 4
listener.bind(InetSocketAddress(Ssdp.PORT))
```

用 `null SocketAddress` 创建未绑定 socket，才能先设置 `SO_REUSEADDR` 再绑定 1900。

## 2. 迁移验收

保留 `/data/data/io.github.wangnan05563.airmirror/shared_prefs/` 旧数据安装覆盖，未清数据。

`airmirror-dlna.xml`：

- 只有 `uuid_v2`
- 无旧键 `uuid`

`airmirror-pairing.xml`：

- 有 `last_cast_target_v2`
- 无旧键 `last_cast_target`

见 `prefs-keys.txt`。

发送端上次设备读取路径：启动 `SenderActivity` 后，`DeviceStore.lastCastTarget()` 从 `last_cast_target_v2` 解密并参与自动选中逻辑；页面正常渲染上次设备卡片（离线、刚刚连过），没有解密异常或回退到旧键。页面文本见 `sender-page.txt`，设备名已脱敏为 `<last-device>`。

UUID 跨冷启动稳定：首次应答、冷启动后应答、覆盖安装后应答的 `USN` 均为同一 UUID；UUID SHA256 前 16 位 `DFA9AEE1E3C1D012`，见 `uuid-stability.txt`。

## 3. SSDP 发现验收

真机启动接收端后，1900 处于监听：

```
UNCONN 0 0 *:1900 *:*
```

见 `ssdp-listen.txt`。

从 PC 向 `239.255.255.250:1900` 发标准 M-SEARCH，ST 为 `urn:schemas-upnp-org:device:MediaRenderer:1`：

- 首次启动：1 条 `HTTP/1.1 200 OK`，`SERVER: AirMirror/1.0 UPnP/1.0 DLNADOC/1.50`
- 冷启动后：1 条 200 OK，USN 不变
- 覆盖安装最终 APK 后：1 条 200 OK，USN 不变

见：

- `ms-search-initial.log`
- `ms-search-after-cold-restart.log`
- `ms-search-after-reinstall.log`
- `logcat-ssdp.txt`（包含 `answered M-SEARCH ... replies=1`）

另外从 PC 拉取 `LOCATION` 指向的 `description.xml`，HTTP 200、正文 1560 bytes，`URLBase` 指向真机 DLNA 服务端口。

早期冷启动复验曾出现 0 响应，原因是取证脚本未绑定 PC 的 WLAN 出口，Windows 多网卡组播路由把 M-SEARCH 发到了别的网卡，不是 App 重启后失效。将 M-SEARCH socket 绑定到 WLAN 源地址并设置 `IP_MULTICAST_IF` 后，冷启动稳定收到 200 OK。

## 4. 构建与测试

- `:app:assembleDebug` 成功；`adb install -r` 返回 `Success`
- `SsdpTest`：10 tests / 0 failures / 0 errors
- `PrefsVaultTest`：7 tests / 0 failures / 0 errors（覆盖 `last_cast_target` → `last_cast_target_v2` 迁移）
- `:checkDevicePii`：0 命中，allow=0

见 `build.txt`、`install.txt`、`targeted-tests.log`、`prefs-tests.log`。

## 5. 脱敏说明

本目录不包含序列号、投屏码、设备名、型号明文；IP 以 `<receiver-ip>` / `<pc-ip>` 代替；DLNA UUID 以 `<uuid>` 代替并仅保留 SHA256 前缀用于稳定性比对。
