# T06971 窄屏入口可见性取证（2026-12-03）

## 结论

窄屏（720x1280 / 320dpi）下，当前 HEAD 构建的 ReceiverActivity 已实际渲染出浏览器投屏入口与明文 HTTP 告警，两行文本均可从 uiautomator 层级读取，坐标不重叠、未被裁掉。

本目录只覆盖 T06971 第 1 项的窄屏部分。TV 渲染、访客页上传→大屏播放、HTTPS 通道仍未闭环，T06971 不标 done。

## 现场

- 设备：API35 物理手机（设备名以 `<DEVICE_NAME>` 占位，型号/序列号/内网地址不入库）。
- 显示：`wm size 720x1280`、`wm density 320`，验证后已执行 `wm size reset` / `wm density reset`。
- APK：HEAD `7ec45a8` 本地构建，SHA256 见 `apk-sha256.txt`。
- 访问模式：ReceiverActivity 设置面板切到「每次确认」后，浏览器入口才按设计显示。

## 证据

- `narrow-ui.txt`：从 `uiautomator dump` 提取的入口行、告警行、二维码与 DLNA 1900 告警，含实际 bounds。
- `display.txt`：显示覆盖参数与验证后恢复说明。
- `apk-sha256.txt`：被安装 APK 的摘要。

截图说明：接收端窗口使用 FLAG_SECURE，`screencap` 只得到系统栏，应用内容为黑；因此本项以 UI 层级文本为证据，不把黑图当作通过依据。

## 未闭环

1. TV 渲染：未找到可用的 TV 形态设备/模拟器，未取证。
2. 访客页上传→大屏播放：入口已出现，但 token 5 分钟轮换，跨进程上传链路尚未完成端到端回放验证。
3. HTTPS/证书通道：依赖外部证书通道，未实施。
