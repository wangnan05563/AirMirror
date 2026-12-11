# T08730 / T08745 控制浮层图标居中取证（2026-12-11）

## 问题
底部工具条与顶部停止钮的图标用 `TextView` 的 compound drawable 承载。空文本时 compound drawable
不跟随 `gravity = CENTER`，实际贴在内容区左侧，选中态圆底看起来"图标偏左"。

真机（SM-G9980，1440×3200）截图量测：选中态青绿圆中心 x=109.5px，箭头图标包围盒中心 x=58.5px，
**偏左 51px（约 14dp）**。见 `before-left-aligned.png`。

## 修复
`app/src/main/java/io/github/wangnan05563/airmirror/ui/ControlOverlayView.kt`

- `applyToolIcon(iconRes, tint, boxDp)`：把矢量图包进 `InsetDrawable`，左右 inset 取
  `(按钮边长 - 图标 intrinsicWidth) / 2`，让 compound drawable 与按钮同宽，图标自然居中；
  底栏按钮按 44dp、顶部停止钮按 36dp 分别计算。
- `tintToolIcon`：着色时先拆 `InsetDrawable` 再 tint 内部矢量图，避免包一层后颜色不生效。
- 仍保留 `compoundDrawables[0]` 非空，`ControlOverlayUiTest` 的图标存在性断言不受影响。

## 验证
- 单测：`:app:testDebugUnitTest --tests '*ControlOverlay*'`、随后全量
  `:app:testDebugUnitTest :protocol-core:test` 均 BUILD SUCCESSFUL。
- 真机（SM-G9980，debug 包，commit d5268b0）：开启虚拟鼠标后截 `after-centered.png`，
  青绿圆质心 x=109.2px，箭头白色像素质心 x=106.3px，**残差 2.9px（约 0.8dp）**，
  属箭头形状本身的视觉重心差，肉眼已居中；修复前同口径偏左 51px。
- 全屏原图见 `after-fullscreen.png`。

## 文件
- `before-left-aligned.png`：修复前工具条（1440×3200 截图裁剪放大）
- `after-centered.png`：修复后工具条（同一裁剪口径，虚拟鼠标选中态）
- `after-fullscreen.png`：修复后整屏
