# AirMirror 品牌资源

## 文件

| 文件 | 用途 |
| --- | --- |
| `logo.svg` | 矢量主标（512×512 viewBox，可直接编辑/缩放） |
| `logo-512.png` / `logo-192.png` / `logo-48.png` | 位图主标（透明背景） |
| `logo.ico` | Windows 图标（16/32/48/64/128/256 多尺寸） |
| `social-preview-1280x640.png` | GitHub 仓库 Social Preview |
| `app/src/main/res/mipmap-*/ic_launcher.png` / `ic_launcher_round.png` | Android 旧式启动图标（API 22–25，mdpi 48 → xxxhdpi 192） |
| `app/src/main/res/mipmap-anydpi-v26/ic_launcher*.xml` | Android 8+ 自适应图标（背景色 + 矢量前景 + 单色蒙版） |

## 配色（与 `ui/Theme.kt` 同源）

- 背景 `#0B1F3A`、面板 `#12314F`、强调 `#17C3B2`、文字/目标屏 `#FFFFFF`。

## 构成与安全区

- 圆角方形底（圆角半径 22%），左侧青绿描边屏为「源」，右侧白色描边屏为「目标」，中间青绿箭头表示镜像投射。
- 图形主体落在画布 16%~84% 区间，四周至少 16% 留白；48px 下仍能分辨两个屏幕与箭头。
- 不依赖文字或字体，单色印刷时可退化为纯轮廓。

## 使用规范

- 图标优先引用 `@mipmap/ic_launcher`；系统会优先使用 API 26+ 的 adaptive icon，旧系统回退到位图 PNG。`android:roundIcon` 指向同一套 `ic_launcher_round`。
- 社交预览图上传到 GitHub 仓库 Settings → Social preview；只改仓库里的 PNG 不会更新已生成的分享卡片，需手工重传一次。
- 预览图上的版本口径（当前「Android 5.1+」）由 `minSdk` 决定：**改 `minSdk` 必须同时改 `scripts/gen-branding.py` 并重跑**，否则分享卡片会落后于安装包现实（2026-12-02 修过一次：旧图仍写 Android 4.4+）。
- 禁止：拉伸变形、改配色、叠加文字、加阴影/外发光、把两个屏幕拆开单独使用。

## 重新生成

```powershell
python scripts/gen-branding.py   # 需 Pillow（仅开发机依赖，不进 APK）
```
