# AirMirror 朋友圈宣传文案（2026-12-02）

- 文档类型：对外传播素材（文案 + 配图），不构成产品承诺
- 生成日期：2026-12-02
- 对应版本：当前公开 Release `v0.1.0-m0.20261126-001`（M0 里程碑，非正式版）
- 事实依据：`README.md`、主 PRD FS-02/FS-03/FS-11、`app/build.gradle.kts`（`minSdk = 22`）、GitHub Release 实况
- 修订提示：版本号或 `minSdk` 变更后，文案与配图需同步复核

配套图片（同目录）：

- [`poster-4x5.png`](poster-4x5.png) —— 1080×1350 主图（建议首图）
- [`poster-1x1-tv.png`](poster-1x1-tv.png) —— 1080×1080 方图（电视端真实界面）
- [`poster-4x5.html`](poster-4x5.html) / [`poster-1x1-tv.html`](poster-1x1-tv.html) —— 两张图的生成源，改字改版后重新出图用（Chrome 无头渲染，见文末）

下载地址统一用：`https://github.com/wangnan05563/AirMirror/releases`

---

## 版本 A：主推（推荐，约 200 字）

> 首行是折叠前唯一能看见的一句，别改成客套话。

```
把闲置的电视，变成无线投屏大屏。

AirMirror 是我写的一个开源投屏接收端，装在电视盒子或 Android TV 上就行：
手机扫一下码，或者输 6 位数字，画面立刻上去。
局域网直连，不经服务器、不用登录、不留存任何内容。

相册里的照片、播放器里的视频，点一下「投屏」也能直接推到大屏（DLNA）。
Windows 电脑也有客户端，和 Android 安装包放在同一个 Release 里。
无广告、无账号、不收费，Apache-2.0 开源，代码全在 GitHub。

电视是 Android 5.1 以上的都能装，旧盒子也能救回来。

下载：github.com/wangnan05563/AirMirror/releases
```

---

## 版本 B：短版（约 90 字，适合随手发）

```
闲置的电视盒子别扔，装个 AirMirror 就能当投屏大屏用。

手机扫码或输 6 位码就连上，局域网直连不走服务器，
不登录、不留存、无广告，开源免费。

Android 5.1+ 的电视 / 盒子都能装：
github.com/wangnan05563/AirMirror/releases
```

---

## 版本 C：故事型（第一人称，约 260 字）

```
家里那台电视，买的时候是智能的，用了两年连投屏都嫌它卡。

后来干脆自己写了个接收端：AirMirror。
装在电视盒子上一跑，手机扫码就能把画面投上去，
延迟低到能拿它看视频、演示 PPT。

最满意的是它足够「干净」：
局域网内点对点直连，画面不经过任何服务器；
不注册、不登录、不埋点，看完什么都不留；
没有开屏广告，也没有「升级会员解锁高清」。

代码开源在 GitHub，Apache-2.0，随便看、随便改。
Android 5.1 以上的电视和盒子都能跑，家里淘汰的旧盒子正好派上用场。

下载：github.com/wangnan05563/AirMirror/releases
```

---

## 配图建议

朋友圈最多 9 图，2～4 图观感最好：

| 位置 | 图片 | 作用 |
| --- | --- | --- |
| 第 1 张 | `poster-4x5.png` | 主视觉，一眼看懂「这是干什么的」 |
| 第 2 张 | `poster-1x1-tv.png` | 电视端真实界面，证明不是 PPT 产品 |
| 可选 | 手机端实拍（自己拍一张正在投屏的电视） | 真实感最强，比任何设计图都管用 |

四宫格时补一张电视 + 手机的合影（同一画面里出现两块屏），视觉上最直观。

---

## 发布细节

1. **链接不可点**：朋友圈正文里的网址不会变成可点链接。正文照写（方便复制），另在**第一条评论**里再发一次地址，朋友可以直接复制。
2. **折叠**：正文超过约 6 行会被折叠成「全文」，所以第一行必须是钩子，别写「大家好，我做了个东西」。
3. **别用话题标签堆砌**：朋友圈的 `#` 不参与检索，写一两个当装饰即可，堆多了像微商。
4. **首评模板**（发布后自己评论一条）：
   ```
   下载在这里，只发 GitHub Release，没有别的下载源：
   https://github.com/wangnan05563/AirMirror/releases
   装的时候系统会提示「未知来源」，允许一次即可。
   ```
5. **答疑备用**（有人问再回，不必预先写进正文）：
   - 「要联网吗？」→ 只要手机和电视在同一个 Wi-Fi / 局域网，不需要外网。
   - 「iPhone 能用吗？」→ 照片、视频可以用支持 DLNA 的 App 推上去；屏幕镜像目前还没开放，App 里也是这么显示的（`ProtocolBoundary.kt` 明确写「iPhone 镜像暂未开放」）。别答成「能」，会翻车。
   - 「要钱吗？」→ 免费开源，Apache-2.0，没有会员。

---

## 事实核对（避免吹过头）

| 文案里的说法 | 依据 |
| --- | --- |
| 局域网直连、不经服务器、不留存 | README「跨网只做信令 + 打洞直连，不自建中继」；FS-11 隐私与数据边界 |
| 扫码 / 6 位投屏码 | FS-03 投屏码；截图即电视端真实界面 |
| DLNA 推送 | FS-02 DLNA 媒体推送 |
| 无广告、无账号、免费开源 | 分发只走 GitHub Release；LICENSE 为 Apache-2.0 |
| Android 5.1+ | `minSdk = 22`（Q-5 于 2026-11-12 由 API 19 重签为 22） |
| Windows 电脑客户端 | 最新 Release 内 `AirMirror-PC-…-win-x64.zip`（38 MB）；仅 Windows x64，无 macOS/Linux |

**当前 Release 实况**：`v0.1.0-m0.20261126-001`（2026-11-26），含 APK（2.4 MB）与 PC 包，SHA-256 写在发布说明里。版本号是 **M0 里程碑**，所以文案里别写「正式版」「稳定版」「1.0」这类字眼——朋友装完发现是早期版本，反而扣分。

**刻意没写的**：4K（四道门只有单测证据，真机 4K 源未验）、跨网投屏（默认关闭，需自建信令）、iPhone 屏幕镜像（AirPlay 接收端尚未实现，代码里按「暂不支持」展示）。这类话一旦写进朋友圈，来问的人会当场把你问穿。

---

## 社交预览图（已修）

`branding/social-preview-1280x640.png` 曾印「Android 4.4+」，与 `minSdk 22`（Android 5.1）矛盾——那是 Q-5 改判前的旧图，而它正好会被 GitHub 当作分享卡片展示。2026-12-02（T06941）已由 `scripts/gen-branding.py` 重出：版本口径改为「Android 5.1+」，并在分隔线下补一行能力清单「DLNA 推送 · 投屏码配对 · 浏览器上传 · 端到端加密」（均为已验证能力，不含 4K / 跨网 / AirPlay）。

重出后需手工同步到远端一次：GitHub 仓库 Settings → Social preview → 上传该图。只改仓库里的文件不会自动更新分享卡片。

---

## 重新出图

两张图都是单文件 HTML（logo 与电视截图已内联为 base64，无外部依赖），改完文字后用 Chrome 无头模式重渲染：

```bash
# 4:5 主图（1080×1350）
chrome --headless=new --disable-gpu --hide-scrollbars --force-device-scale-factor=1 \
  --window-size=1080,1350 --screenshot=poster-4x5.png \
  "file:///<repo>/docs/promo/poster-4x5.html"

# 1:1 方图（1080×1080）
chrome --headless=new --disable-gpu --hide-scrollbars --force-device-scale-factor=1 \
  --window-size=1080,1080 --screenshot=poster-1x1-tv.png \
  "file:///<repo>/docs/promo/poster-1x1-tv.html"
```

改动后请打开 PNG 复核四项：底部 GitHub 地址完整、右上角系统版本完整、电视示意图投屏码未被裁、无文字重叠。
