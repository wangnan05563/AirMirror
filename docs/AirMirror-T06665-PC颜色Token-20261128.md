# AirMirror T06665 · PC 远程 Android 窗口颜色收敛（2026-11-28）

## 结论

`P2AControlDock.kt` / `P2AVideoView.kt` 的 **13 处 RGB 字面量**全部收敛到新 `P2AColors`，窗口不再各自拼色；新增静态守卫测试，后续页面写 `Color(0x...)` 会直接失败。

## 改动

- `pc-client/.../p2a/P2AColors.kt`（新增）：`surface`、`toolbarSurface`、`textPrimary`、`textSecondary`、`textMuted`、`buttonNeutral`、`buttonSecondary`、`danger`、`onDanger`。
- `P2AControlDock.kt`
  - 手势提示、按钮文字、STOP/EXIT/普通按钮底色、停止按钮前景、工具条半透明底全部改取 token；删除 `java.awt.Color` 导入。
- `P2AVideoView.kt`
  - 工具条宿主、内容面、头部底色、设备名/状态/延迟文字全部改取 token；视频区 `Color.BLACK` 保留为视频底色语义。
- `P2AColorTokenGuardTest.kt`（新增）：扫描上述两个页面，出现 `Color(0x` 即断言失败。

## 验证

| 项 | 结果 |
|---|---|
| `:pc-client:test` | BUILD SUCCESSFUL（与 `:app:assembleDebug` 同批，4m52s） |
| 静态守卫 | `P2AColorTokenGuardTest.p2a windows contain no rgb literals` 通过 |
| 编译 | `:pc-client:compileKotlin` 通过 |
| 视觉 | token 值与替换前逐值相同，默认观感不变；无新增截图（PC 预览测试 headless 自动跳过） |

## 边界

- 未接真实 PC↔Android P2A 会话做窗口截图；本任务只验证颜色单一来源与静态约束。
- `P2AColors` 当前为 Light 值；PC 窗口暂不跟随系统明暗，后续如需深色主题在此对象扩展主题映射。
