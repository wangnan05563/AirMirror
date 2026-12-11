# AirMirror 品牌资源

主标为 **3D 毛发渲染版**：深蓝毛绒圆角方底 + 左青绿描边屏（源）+ 右白色描边屏（目标）+ 青绿箭头，
浅灰摄影棚柔光。栅格母版 `logo-3d-furry-master.png`（1536×1536，透明底）是唯一视觉来源，
其余尺寸全部由 `scripts/gen-branding.py` 从它派生，不手工改小图。

## 文件

| 文件 | 用途 |
| --- | --- |
| `logo-3d-furry-master.png` | 毛发母版（透明底，抠自 3D 渲染稿） |
| `logo.svg` | 平面版矢量主标（512×512 viewBox，文档/印刷兜底，不参与 App 图标） |
| `logo-512.png` / `logo-192.png` / `logo-48.png` | 毛发位图主标（透明底、四周约 4% 留白） |
| `logo.ico` | Windows 图标：16/24/32 用同构图清晰版，48/64/128/256 用毛发版（BMP 帧，兼容 NSIS） |
| `social-preview-1280x640.png` | GitHub 仓库 Social Preview（毛发图标 + 浅灰圆角板） |
| `installer-welcome.bmp` / `installer-header.bmp` | NSIS 欢迎页 164×314 / 内页横条 150×57 |
| `app/src/main/res/mipmap-*/ic_launcher.png` / `ic_launcher_round.png` | Android 旧式启动图标（API 22–25，mdpi 48 → xxxhdpi 192） |
| `app/src/main/res/mipmap-*/ic_launcher_foreground.png` / `ic_launcher_monochrome.png` | Android 8+ 自适应图标前景/单色层（108dp 画布，主体 72dp） |
| `app/src/main/res/mipmap-anydpi-v26/ic_launcher*.xml` | Android 8+ 自适应图标（浅灰背景 `#EDEDED` + 位图前景 + 单色层） |
| `app/src/main/res/drawable-nodpi/brand_mark_furry.png` | App 内品牌标记（About/待连接页 24dp） |
| `pc-client/src/main/resources/assets/logo-192.png` | PC 窗口/任务栏图标（`BrandIcon.kt` 加载） |

## 配色（与 `ui/Theme.kt` 同源）

- 背景 `#0B1F3A`、面板 `#12314F`、强调 `#17C3B2`、文字/目标屏 `#FFFFFF`、摄影棚底色 `#EDEDED`。

## 构成与安全区

- 圆角方形底，左侧青绿描边屏为「源」，右侧白色描边屏为「目标」，中间青绿箭头表示镜像投射。
- 主体落在画布 4%~96% 区间（4% 透明留白）；48px 下仍能分辨两个屏幕与箭头。
- Android 自适应图标：108dp 画布中放 72dp 主体，落在系统圆形/方形裁切安全区内。
- 16/24/32px 不放大毛发纹理（会糊成一团），改用同构图的清晰版；48px 起全部毛发版。
- 不依赖文字或字体，单色层退化为纯剪影。

## 使用规范

- 图标优先引用 `@mipmap/ic_launcher`；系统会优先使用 API 26+ 的 adaptive icon，旧系统回退到位图 PNG。`android:roundIcon` 指向同一套 `ic_launcher_round`。
- 社交预览图上传到 GitHub 仓库 Settings → Social preview；只改仓库里的 PNG 不会更新已生成的分享卡片，需手工重传一次。
- 预览图上的版本口径（当前「Android 5.1+」）由 `minSdk` 决定：**改 `minSdk` 必须同时改 `scripts/gen-branding.py` 并重跑**，否则分享卡片会落后于安装包现实（2026-12-02 修过一次：旧图仍写 Android 4.4+）。
- 禁止：拉伸变形、改配色、叠加文字、加阴影/外发光、把两个屏幕拆开单独使用。

## 重新生成

```powershell
python scripts/gen-branding.py          # 默认毛发版（需 branding/logo-3d-furry-master.png + Pillow）
python scripts/gen-branding.py --flat   # 母版缺失时的平面版兜底
```

脚本一次写出全部派生资源：PNG/ICO、NSIS 位图、Android 各密度图标与自适应图层、
App 内标记、PC 窗口图标。改母版后重跑并提交所有产物即可，所有端会自动对齐。
