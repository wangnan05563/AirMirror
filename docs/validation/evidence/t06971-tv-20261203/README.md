# T06971 TV 渲染补证（1920×1080 横屏）

## 环境

- API35 物理设备，临时 `wm size 1920x1080`、`wm density 240`（原 1440×3200 / 450dpi 已恢复）。
- 选它是因为 `TvFocus.isTvMode` 的兜底分支把「宽度 ≥1024 且宽>高」认作 TV 布局；本轮未启动 Android TV AVD（D 盘仅约 1.19GB，`mb_verify34` 启动要求 7.3GB，启动直接报磁盘不足）。
- 因此本文证明的是 **TV 宽度布局分支**在真实 Activity 上渲染，不等同于 Android TV `uiMode`/Leanback/遥控器全链路。

## 操作

1. `adb shell wm size 1920x1080`、`adb shell wm density 240`。
2. 把访问模式切到 `CONFIRM`（`ReceiverHost.browserCastUrl()` 只在该模式返回入口）；默认 `PIN` 模式按设计隐藏该行。
3. `am force-stop` 后启动 `ReceiverActivity`，展开「更多信息」。
4. `uiautomator dump` 后 `PAGE_DOWN` 两次滚到底，再 dump；得到 `tv-ui.xml`。

## 结果（均为 uiautomator 实际层级，非 OCR）

- `浏览器投屏（仅本机）：http://127.0.0.1:33961/w/<TOKEN>/`，bounds `[96,413][1824,481]`
- `仅本机可访问，明文 HTTP 未加密；跨设备请走加密私有通道。`，bounds `[96,481][1824,540]`
- `浏览器投屏二维码，扫码打开上传页`，bounds `[870,552][1050,732]`
- 根层级 `[0,0][1920,1080]`，`TvLayoutSpec.isTvLayout(uiModeTv=false,1920,1080)=true`

截图为黑图：`ReceiverActivity` 使用 `FLAG_SECURE`，与 T06971 窄屏/上传两轮同口径，XML 层级是可用的 UI 证据。

## 边界

- HTTPS/证书通道仍未实施，按 T06971 描述转 T04868/T06916 同类外部依赖处理，不在本桶伪造。
- 入口 token 与设备名已替换为 `<TOKEN>` / `AIRMIRROR-TV-A`，原始值不入库。
