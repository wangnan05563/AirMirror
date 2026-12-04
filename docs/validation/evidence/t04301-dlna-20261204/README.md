# T04301 DLNA 推送腿复测（B24 API24）

日期：2026-12-04
设备：`am_soak_b24.avd`，Android 7.0 / API24 / x86_64，`emulator-5558`
应用：AirMirror `0.1.0-m0-universal-debug`，APK SHA256 `BA96AAD3…A82F3E8`
DLNA 端口：`57759`（`AirMirrorDlna: DMR up on port 57759`）

## 结论

镜像腿此前已闭环；本轮回补 DLNA 推送腿：在同一接收端上完成 `SetAVTransportURI` → `Play` → `GetTransportInfo` → `GetPositionInfo`，图片与基线 H.264 视频均进入 PLAYING 并稳定 8 个采样。视频 `RelTime=00:00:08`、`TrackDuration=00:00:08`，证明实际播到片尾，不是只改状态。

## 拓扑与取证方式

- B24 是 QEMU NAT，PC 侧无法直接组播发现，故本轮用 `adb forward tcp:57759 tcp:57759` 访问 DLNA 控制端点，用 `adb reverse tcp:8898 tcp:8898` 让接收端从 PC 的 HTTP 服务拉媒体。
- 控制端点：`http://127.0.0.1:57759/ctl/AVTransport`（从 `description.xml` 的 AVTransport `controlURL` 解析）。
- SSDP 发现本机未重复：B24 NAT 下组播不可达；同版本 DLNA SSDP 已在真机由 T06970 复验（M-SEARCH 200 OK、USN 稳定、description.xml 200）。本轮只补推送控制与播放。

## 结果

### 图片

`t04301-dlna-image.log`：

- `SetAVTransportURI` → HTTP 200
- `Play` → HTTP 200
- `GetTransportInfo` 连续 8 次 `state=PLAYING status=OK`

### 视频（基线 H.264）

`t04301-dlna-video-baseline.log`：

- 640×480@24、H.264 baseline、AAC，8 秒
- `SetAVTransportURI` → HTTP 200
- `Play` → HTTP 200
- `GetTransportInfo` 连续 8 次 `state=PLAYING status=OK`

`t04301-dlna-position.log`：

```
RelTime=00:00:08 TrackDuration=00:00:08
RelTime=00:00:08 TrackDuration=00:00:08
RelTime=00:00:08 TrackDuration=00:00:08
```

### 兼容性观察

先用 1280×720 H.264 High profile 视频，B24 MediaPlayer 报 `error (1,-2147483648)`，logcat `NuCachedSource2 source returned error -1010`，应用提示“这个格式放不了”。换 640×480 baseline 后正常播放；说明 API24 老设备对 High profile 支持不足，不是 DLNA 控制链路失败。失败日志保留在 `t04301-dlna-video-highprofile-fail.log`。

## 证据缺口

- B24 截图 `screencap` 返回 0 字节，无法提供画面像素证据；仅有 `uiautomator` 层级（媒体全屏时只剩“显示设置”浮层）与播放位置/状态证据。
- 本轮未在 B24 上重复 SSDP 组播发现；依赖 T06970 的真机 SSDP 证据。
- 未在物理 TV/盒子复测，仍属 B24 仿真兼容性证据。
