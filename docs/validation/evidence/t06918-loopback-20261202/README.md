# T06918 访客网页投屏 loopback 收敛 — 现场证据（2026-12-02）

## 结论

访客网页投屏服务默认只绑 IPv4 loopback，页面地址固定 `127.0.0.1`，不再把 token 明文地址挂到局域网 IP。AVD 实测通过：本机 `127.0.0.1:<port>` 可访问，模拟器 wlan0 地址连接被拒绝。

## 改动

- `BrowserCastServer`：新增 `bindAddress`（默认 `InetAddress.getByName("127.0.0.1")`），`ServerSocket(0, 50, bindAddress)`；新增 `address` 只读属性供断言。
- `ReceiverHost.browserCastUrl()`：固定 `server.url("127.0.0.1")`，不再取 `dlna.localIpv4()`。
- `strings.xml`：`browser_cast_url` → `浏览器投屏（仅本机）：%1$s`；新增 `browser_cast_notice` = `仅本机可访问，明文 HTTP 未加密；跨设备请走加密私有通道。`
- `ReceiverActivity`：入口下方新增可见告警 `browserNotice`，仅浏览器入口显示时显示，入口隐藏时同步隐藏。
- `BrowserCastServerTest`：新增 `默认只监听 loopback`。

### 现场发现并修正

首版使用 `InetAddress.getLoopbackAddress()`。JVM 单测得到 `127.0.0.1`，但 Android AVD 上该方法返回 IPv6 `::1`，`netstat` 实际监听 `::1:54720`，而页面 URL 写死 `127.0.0.1`，会形成「监听 v6、连接 v4」的不可达路径。改为显式 `InetAddress.getByName("127.0.0.1")` 后，监听变为 `::ffff:127.0.0.1:47853`（Android IPv4-mapped 表示，等价于仅 IPv4 loopback）。

## 验证环境

- AVD：`E:\Android\avd\am_soak_b24.avd`，`emulator-5554`，API24，720x1280，2G。
- APK：`release/build/app/outputs/apk/debug/AirMirror-0.1.0-m0-universal-debug.apk`
- SHA256：`F36935B30F99975C4ADC64847121BCFE2E714D011F8FA39967AB692CCAE2F833`
- 安装方式：`adb -s emulator-5554 install -r <apk>`（先卸载旧 debug 签名包再安装）。

## 证据文件

- `logcat-port.txt`：`browser cast on port 47853`。
- `netstat.txt`：`::ffff:127.0.0.1:47853` LISTEN；另有 adb server 的 `127.0.0.1:5037` 与本机其它测试端口，均非 `0.0.0.0`。
- `http-loopback.txt`：`adb forward tcp:47853 tcp:47853` 后 `curl http://127.0.0.1:47853/` → `HTTP=404`（服务可达，根路径无 token 返回 404）。
- `lan-refused.txt`：在设备内取 wlan0 IPv4 后 `toybox nc -w 2 <wlan0-ip> 47853` → `Connection refused`；命令不打印实际 IP。
- `unit-test.txt`：`BrowserCastServerTest` `tests=18 skipped=0 failures=0 errors=0`，`默认只监听 loopback` 通过。
- `accessibility-test.txt`：`AccessibilityManifestTest` `tests=12 skipped=0 failures=0 errors=0`。
- `apk-sha256.txt`。

## 未覆盖 / 说明

- `uiautomator dump` 因界面持续刷新（投屏码/二维码倒计时）反复 `could not get idle state`，本轮未取得可机读的 UI 层级截图；文本资源与代码路径已改，像素级 UI 证据缺。
- 未做浏览器上传文件的完整投屏链路；本轮范围是「监听地址与入口文案收敛」，上传路径沿用既有 18 项单测覆盖。
- 跨设备入口需另走加密私有通道，不在本单范围。
