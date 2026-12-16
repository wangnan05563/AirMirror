# T06627 / T06628 MTask Web 真实浏览器交互验收（2026-12-16）

## 环境与方法

- 被测对象：G10 本机运行的 MTask Web（`http://127.0.0.1:39877/`，SPA 构建产物由本机服务直接伺服）；MTask 源码仓库 `D:\code\MTask` 当前 HEAD `6cca55516c456f9ccd6567ca168e2b9cf09bc6b0`（2026-12-15 16:38:51 +0800，`feat(test-map): 地图工具条同款图标按钮增加功能简称 (T08886)`）。
- 浏览器：Playwright 驱动的 Chromium（`chromium-1255\chrome-win64\chrome.exe`，headless），每个用例使用全新 browser context（空 localStorage / sessionStorage），模拟首次访问用户。
- 分辨率：1440×900、1024×768 两种视口，均用真实鼠标点击（Locator.click）与真实键盘按键（ArrowLeft / ArrowRight），非直接调用 React 事件或脚本触发跳转。
- 项目：AirMirror 三期项目 `afe29f1b-d4a9-4eb5-9b4e-e1d3136df58a`，路由为深链 `#/project/<projectId>/<tab>`。
- 首次访问页面会弹出新手向导模态框（`dialog[open][aria-label*="向导"]`，按钮含「跳过」），脚本用真实点击「跳过」关闭后再执行后续交互（向导本身截图见 `t06627-1440x900-00-onboarding-guide.png`）。这是既有新手引导，不属于本次两个需求的缺陷。
- 可复现脚本：`verify_t06627_t06628.py`（同目录），依赖 Python Playwright + Chromium；输出 JSON 为 `evidence.json`（含每一步全部 DOM 断言原文）。页面 `pageerror` 在全部用例中均为 0 条。

## T06627：能力中心页签化 + 报表周期组件归位

被测路由：`#/project/afe29f1b-d4a9-4eb5-9b4e-e1d3136df58a/report`（能力中心）。

| 步骤 | 1440×900 实测 | 1024×768 实测 |
| --- | --- | --- |
| 首次进入 | 先弹出「能力中心 · 使用向导」1/3，点「跳过」后关闭 | 同左 |
| 默认态 | 2 个页签：`AI 分析能力 9 项`（`aria-selected=true`）、`功能卡片 11 项`（`false`）；`#workbench-sheet-capabilities` 可见、`#workbench-sheet-functions` 带 `hidden` | 同左 |
| 报表周期组件归位 | 全页仅 1 个 `[data-ai-analysis-toolbar]`，位于 `#workbench-sheet-capabilities` 内；能力页签文本含「报表周期 / 日报 / 周报 / 月报 / 输出格式 / 范围」，功能卡片面板文本不含「报表周期」「日报」 | 同左 |
| 真实点击「功能卡片」 | 选中态切换为 functions；能力面板 `hidden=true`、功能面板可见；工具栏仍只存在于能力面板（`toolbarInCaps=true`、`toolbarInFuncs=false`），页面上不可见 | 同左 |
| 真实点击「AI 分析能力」 | 切回 capabilities；能力面板可见、功能面板 `hidden=true` | 同左 |
| 键盘切换 | 焦点在能力页签时按 `ArrowRight` → 切到功能卡片（焦点移到 `workbench-tab-functions`）；按 `ArrowLeft` → 切回能力页签 | 同左 |
| 刷新恢复 | 选中「功能卡片」后页面重载，仍选中 functions，面板与工具栏归属一致；`localStorage["mtask.report.workbench.sheet"]` 在默认/切换后依次为 `"capabilities"` → `"functions"`，重载后为 `"functions"` | 同左 |
| 切换动效实测 | 页签按钮计算样式 `transition-duration: 0.18s, 0.15s`、`animation-name: none`（选中态高亮 + 下划线由 `.is-active` 切换）；两个面板为 `display:none`（`hidden` 属性）即时显隐，`transition-duration: 0s`、`animation-name: none`。即：页签过渡 0.18s/0.15s，面板切换无 CSS 动画 | 同左 |
| 控制台错误 | `pageerror` 0 条 | 0 条 |

截图（按顺序）：

- `t06627-1440x900-00-onboarding-guide.png`：首次进入的「能力中心 · 使用向导」模态框。
- `t06627-1440x900-01-default-capabilities.png`、`t06627-1024x768-01-default-capabilities.png`：默认「AI 分析能力」页签，报表周期工具条位于面板顶部。
- `t06627-1440x900-02-functions.png`、`t06627-1024x768-02-functions.png`：真实点击后「功能卡片」页签，仅展示 11 张功能卡片，无报表周期工具条。
- `t06627-1440x900-03-back-capabilities.png`、`t06627-1024x768-03-back-capabilities.png`：再点回「AI 分析能力」页签。

结论：原缺口「真实点击页签的切换动效与多分辨率截图」已用真实点击 + 键盘 + 刷新持久化 + 两种分辨率截图补齐。

## T06628：项目/产品选项仅测试菜单显示

| 步骤 | 1440×900 实测 | 1024×768 实测 |
| --- | --- | --- |
| 深链进入「任务」页 `#/project/<id>/tasks` | 左侧导航高亮「任务」，顶栏 activeGroup=任务；`[data-t06480="scope-switcher"]` 数量 0（不可见）；无项目/产品维度按钮、无产品下拉；首访先弹「任务 · 使用向导」，点「跳过」关闭 | 同左 |
| 深链进入「能力中心」`#/project/<id>/report` | activeGroup=项目；scope-switcher 数量 0；无维度按钮 / 产品下拉（首访弹「能力中心 · 使用向导」，点「跳过」关闭） | 同左 |
| 深链进入测试看板 `#/project/<id>/test-dashboard` | activeGroup=测试；scope-switcher 出现（1 个，可见）；维度按钮「项目」`aria-pressed=true`、「产品」`false`；产品下拉数量 0；无新手向导弹出 | 同左 |
| 真实点击「产品」维度 | 「产品」`aria-pressed=true`、「项目」`false`；产品下拉 `select[data-t06480="product-select"]` 出现（1 个，可见，选中「全部产品」）；`localStorage["mtask.activeScope.v1"]` = `{"dimension":"product","lastProjectId":"","lastProductKey":""}` | 同左 |
| 测试组内切换二级页签「测试地图」 | 仍为产品维度（产品按钮 pressed=true，产品下拉 1 个）；作用域保持，不会被重置 | 同左 |
| 真实点击左侧一级导航「任务」离开测试组 | scope-switcher 消失（数量 0）；顶部出现提示「产品维度仅用于测试模块，已切回项目维度」；`localStorage` 中 dimension 自动回写为 `project` | 同左 |
| 再点击左侧一级导航「测试」返回测试看板 | scope-switcher 重新出现；维度恢复为「项目」`aria-pressed=true`、产品按钮 `false`；产品下拉数量 0 | 同左 |
| 控制台错误 | `pageerror` 0 条 | 0 条 |

截图（按顺序）：

- `t06628-1440x900-01-tasks.png`、`t06628-1024x768-01-tasks.png`：任务页不显示项目/产品切换。
- `t06628-1440x900-02-report.png`、`t06628-1024x768-02-report.png`：能力中心页不显示项目/产品切换。
- `t06628-1440x900-03-test-project.png`、`t06628-1024x768-03-test-project.png`：测试看板显示「项目 / 产品」切换，默认选中项目维度。
- `t06628-1440x900-04-test-product.png`、`t06628-1024x768-04-test-product.png`：点击产品后显示「全部产品」下拉与只读聚合提示。
- `t06628-1440x900-05-tasks-after-product.png`、`t06628-1024x768-05-tasks-after-product.png`：从产品维度离开测试组后，切换器消失并提示「产品维度仅用于测试模块，已切回项目维度」。
- `t06628-1440x900-06-test-returned-project.png`、`t06628-1024x768-06-test-returned-project.png`：再次回到测试看板时已恢复项目维度。

结论：原缺口「真实点击 Tab 切换与不同分辨率截图」已用真实点击 + 两种分辨率截图补齐；产品维度离开测试组自动回项目维度的兜底行为也一并实测通过。

## 说明与边界

- 本次验收基于当前 MTask Web 本地服务与 Chromium 无头浏览器；覆盖桌面两种视口（1440×900、1024×768），未覆盖 Firefox/Safari 与移动端触屏。
- 原 T06628 提交记录 `65b09c1` 属于 MTask 仓库（`D:\code\MTask`），MTask 任务关联的 git 仓库为 AirMirror，故该提交仍无法直接关联；本次把上述真实浏览器验收证据落到 AirMirror 仓库并关联新提交。
- 首次访问各页面的新手向导为既有功能，脚本仅真实点击「跳过」以进入可交互状态，未对向导内容做改动。