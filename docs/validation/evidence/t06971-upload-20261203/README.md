# T06971 访客上传→大屏显示取证（2026-12-03）

## 结论

访客页「上传文件」链路已在 API35 物理设备上端到端跑通：通过 `adb reverse` 把大屏 loopback 的 45909 映射到 PC，本机浏览器 GET 访客页返回 200，页面标题行包含大屏名；用同一 token 向 `/upload` POST 一张 640×360 PNG，返回 `200 {"ok":true}`。上传后接收端页面从「待连接页」（大屏名、投屏码、更多信息、浏览器入口行）变为仅剩「显示设置」按钮，说明图片层已接管画面。

## 环境与约束

- 接收端：API35 物理设备，HEAD `7ec45a8` debug APK，访问模式 `CONFIRM`（浏览器入口只在每次确认模式显示）。
- PC 与大屏不在同一网段，浏览器无法直接访问大屏 loopback；本次用 `adb reverse tcp:<port> tcp:<port>` 建立本机回环隧道。
- 接收窗口 `FLAG_SECURE`，`screencap` 仍只能取到系统栏黑图，不能作为像素级证据；因此以 uiautomator 层级前后变化 + HTTP 状态作为证据。
- 设备型号/序列号/内网 IP/token 均未入库；token 只保留在本地临时 dump，5 分钟自动轮换。

## 实测步骤

1. `am start .../.ui.ReceiverActivity`，展开「更多信息」，`uiautomator dump` 读到：
   - `浏览器投屏（仅本机）：http://127.0.0.1:45909/w/<TOKEN>/`
   - `仅本机可访问，明文 HTTP 未加密；跨设备请走加密私有通道。`
2. 从 PC `GET` 同一 URL，200，HTML 内容包含大屏名。
3. 生成 640×360 PNG（蓝底白字 `UPLOAD OK`），`POST /w/<TOKEN>/upload`，`Content-Type: image/png`、`X-File-Name: t06971-upload.png`；响应 `200 {"ok":true}`，文件 3,847 字节。
4. 上传后 `uiautomator dump`：待连接页的标题、投屏码、邀请文案、浏览器入口行全部消失，仅保留「显示设置」一个可点击节点；应用进程仍存活，DLNA 日志继续输出 `ssdp listener unavailable`。

## 证据文件

- `guest-entry.xml`：上传前展开「更多信息」的完整层级（含浏览器入口与明文告警）。
- `after-upload.xml`：上传后的层级（仅剩显示设置，说明图片层覆盖）。
- `upload-sample.png`：实际上传的 3,847 字节 PNG。

## 未闭环

- TV 形态设备的同屏渲染证据尚未取得；本机无 TV AVD，正在补装 Android TV 30 系统镜像后另测。
- HTTPS/证书通道仍未实施，按 T06948/T06916 同类外部依赖处理。
- 上传后未读取接收端图片像素（FLAG_SECURE 限制）；当前证据能证明"进入图片层"，不能证明"像素内容与上传文件逐像素一致"。
