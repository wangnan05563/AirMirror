# T08754 扁平 Logo → 3D 毛发物体（2026-12-11）

## 交付物

| 文件 | 平台 | 尺寸 | 说明 |
| --- | --- | --- | --- |
| `airmirror-3d-fur-pc-2048x1152.png` | PC | 2048×1152（16:9） | 横幅构图，物体居中，四周留负空间，可作官网/客户端启动页/宣传头图 |
| `airmirror-3d-fur-android-1536x1536.png` | Android | 1536×1536（1:1） | 方形构图，物体略大，适合移动端展示/商店图/启动页 |

## 设计口径

- 形状：沿用 `branding/logo.svg` 的构图——圆角方形底 + 左青绿描边屏 + 右白色描边屏 + 中间青绿箭头。
- 配色：严格沿用品牌色，未改色相/饱和度——底 `#0B1F3A`、强调 `#17C3B2`、目标屏 `#FFFFFF`。
- 材质：整体覆盖超细密毛发，描边位置隆起为毛绒脊线，边缘有细碎绒毛。
- 场景：干净浅灰 `#EDEDED` 无缝背景，左上大面积柔光箱主光 + 柔和补光，下方淡接触阴影，轻微漂浮感。
- 禁止项：无文字、无水印、无多余物体、无外发光。

## 生成方式

- 工具：内置 image_edit（seedream_5.5），参考图 `branding/logo-512.png`（透明底主标）。
- PC 提示词要点：3D 毛绒化、保留几何与配色、浅灰无缝棚、柔光箱、漂浮、16:9 负空间。
- Android 提示词要点：同材质与配色，1:1 构图、物体略大。
- 实际输出像素：PC 2048×1152、Android 1536×1536（生成服务对单边上限 2048，已在此上限内取最大可用尺寸）。

## 验证

- 逐张目视核对：双屏轮廓、箭头方向、圆角方形底均与原标一致；三色未漂移；毛发完整覆盖、无穿模；背景纯净无杂物体；阴影柔和。
- 原图未替换任何现有品牌资产（`branding/`、`mipmap-*` 均未改动），本目录仅为 3D 展示稿，供评审后再决定是否进入品牌资产库。

## 全端落地（同日续做）

评审通过后已把毛发版设为**唯一出图源**，不再保留「展示稿 vs 线上平面标」两套视觉。

- 母版：`branding/logo-3d-furry-master.png`（1536²，透明底，MediaKit 抠图，来自 Android 1536 方图）。
- 生成：`scripts/gen-branding.py` 默认走毛发版，一次派生 PNG/ICO、NSIS 位图、Android 各密度图标、
  adaptive 前景/单色层、App 内标记、PC 窗口图标；`--flat` 仅作母版缺失时的兜底。
- 覆盖范围：
  - 安卓启动图标：`mipmap-{mdpi..xxxhdpi}/ic_launcher(.png|_round.png)` + API 26+ adaptive
    （前景/单色为 108dp 位图，背景改浅灰 `#EDEDED`，与摄影棚底色一致）。
  - App 内品牌标记：`BrandMarkView` 改为绘制 `brand_mark_furry.png`，About / 待连接页自动同步。
  - PC：`logo.ico` 同时供安装包与快捷方式；新增 `BrandIcon` 给主窗口与文件传输窗口设置任务栏图标。
  - 安装界面：`installer-welcome.bmp` / `installer-header.bmp` 换成毛发标 + 浅灰圆角板。
  - 社交预览：`social-preview-1280x640.png` 同步。
- 小尺寸取舍：ICO 的 16/24/32 用同构图清晰版，48 起用毛发版；这些尺寸下毛发纹理不可辨，
  强行缩放只会糊成一团，桌面/任务栏仍保持轮廓与配色一致。
- 构建验证：`:app:assembleDebug`、`:pc-client:installDist` 均 BUILD SUCCESSFUL；APK 内
  `mipmap-*/ic_launcher*`、`drawable-nodpi/brand_mark_furry.png` 均已打包；PC 窗口 `WM_GETICON`
  取到 48px 毛发图标。

证据图：

- `icons-preview.png`：16→256px 明/暗底对照、legacy 48、adaptive 合成、App 内 24/32/48dp。
- `surface-previews.png`：社交预览 + 安装欢迎页/横条整体效果。
- `installer-welcome-preview.png` / `installer-header-preview.png`：安装界面素材放大核对。
- `pc-window-icon.png`：运行中的 PC 窗口实际图标（WM_GETICON 句柄导出）。

