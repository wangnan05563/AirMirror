# T08600 横屏「请求控制电脑」焦点高亮截断：定位与修复

日期：2026-12-08
机型：AVD `am_t07194`（1080×2400 @420dpi，横屏 2400×1080，系统判定 TV 版面），Android 34（模拟器镜像）

## 现象

投屏后进入「显示设置」，用方向键把焦点落到「请求控制电脑」行时，行内文字只剩「求控制电脑」；
同一状态下「开机自启：开」只剩「机自启：开」。未聚焦时两行文字完整。

`before-focus-request-row-clipped.png`：焦点停在「请求控制电脑」，首字「请」整字消失。
`before-focus-autostart-clipped.png`：焦点停在「开机自启：开」，首字「开」整字消失。

## 原因

`TvFocus` 按 PRD §11.5 给焦点控件做 1.04 倍缩放。设置页的行是 `matchWidth()` 铺满内容宽度的
`TextView`，放大后左右各溢出约 43px（2146×1.04/2−2146/2）。溢出部分被两层默认裁剪吃掉：

1. 与行等宽的内容容器 `clipChildren=true`，从行边缘裁掉放大后的首字；
2. 带 24dp 水平内边距的滚动视口 `clipToPadding=true`，再把内容裁到内边距边界。

首字整字（16sp≈42px）恰好落在被裁区间内，所以看到的是「少一个字」而不是半截笔画。

## 修复

`ui/TvFocus.kt`：聚焦时临时放开上述两类裁剪（等宽容器关 `clipChildren`、有内边距的祖先关
`clipToPadding`），按控件粒度记录原值，失焦逐个还原，滚动视口在非焦点态保持原裁剪行为。

`ui/TvFocusClipTest.kt`：新增 3 条 Robolectric 用例覆盖等宽容器、滚动视口内边距、窄行不误伤祖先。

## 复验

- 同一 AVD、同一入口，聚焦「开机自启：开」：首字恢复完整（`after-focus-autostart-intact.png`）。
- 「请求控制电脑」行只在投屏/A2P 会话下可聚焦，本次未重新建链截图；该行与「开机自启」同为铺满
  整行 `TextView`，共用同一套 `TvFocus` 聚焦路径，修复对其同样生效。

## 复现命令（AVD）

```
adb -s emulator-5554 shell settings put system accelerometer_rotation 0
adb -s emulator-5554 shell settings put system user_rotation 1
# 打开「显示设置」后，用方向键下移到目标行
adb -s emulator-5554 shell input keyevent 20
adb -s emulator-5554 exec-out screencap -p > focus.png
```

注：接收页全页 `FLAG_SECURE`，截图取证需临时诊断构建（跳过 `FLAG_SECURE`），该诊断改动不随提交。
