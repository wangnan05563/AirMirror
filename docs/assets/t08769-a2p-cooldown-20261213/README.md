# T08769 A2P 拒绝后冷却接入（真机部分证据）

日期：2026-12-13
设备：Samsung `<MODEL>`（`<SERIAL>`），Android 15，横屏 3200×1440
App：`0.1.0-m0`，包名 `io.github.wangnan05563.airmirror`
PC：Windows，`pc-client` CLI，`--allow-control 1`，无授权处理器（headless 自动拒绝）

## 改动

- `protocol-core` 新增 `ControlCooldown`：首次拒绝 60 秒，连续 3 次拒绝 10 分钟，允许后清零；对端 `rate_limited:<秒>` 可校准本地倒计时。
- `PcControlRouter` 在 `onRequest` 前检查冷却，新请求返回 `rate_limited:<剩余秒>`；重放单号仍保持 `stale_request`。拒绝/允许分别写入冷却。
- `SenderEngine` 无授权处理器时改走 `complete(allow=false)`，修复会话停在 REQUESTED 导致后续 `control_busy` 的问题，并让 headless 拒绝也计入冷却。
- `ReceiverActivity` 在拒绝/超时后启动本地 60 秒冷却，设置页显示“冷却中（N 秒）”并禁用“请求控制电脑”；收到 `rate_limited:<秒>` 时按对端剩余时间校准。

## 真机已验证

1. 首次请求由 PC 自动拒绝（无授权处理器）：
   - PC 审计：`request` → `deny denied`
   - 手机审计：`request` → `deny denied`
2. 拒绝后手机设置页进入冷却，倒计时与禁用态可见：
   - `phone-ui-cooldown-25s.xml`：`冷却中（25 秒）`，节点 `enabled=false`
   - `phone-ui-cooldown-ended.xml`：60 秒后恢复 `请求控制电脑`，节点 `enabled=true`
3. 手机本地冷却期间入口不可点击，不再出现“拒绝后立刻再次弹出授权请求”。

## 自动化验证

`.\gradlew.bat :protocol-core:test :pc-client:test` 通过：

- `ControlCooldownTest`：首次 60 秒、第三次 600 秒、允许清零、对端剩余时间校准、`rate_limited:<秒>` 编解码。
- `PcControlRouterTest`：拒绝后新请求返回 `rate_limited:60`、60 秒后恢复 Prompt、第三次拒绝 600 秒、允许后清零、重放仍为 `stale_request`。

## 验证缺口（未标 verified）

真机未捕获服务端 `rate_limited` 日志：手机本地冷却会在入口处直接禁用，第二次请求不会发出；重建 Activity 可清空本地冷却，但本轮重建与再次导航耗时超过 60 秒，PC 冷却已过期。因此 `rate_limited` 的生产回包路径目前只有 `PcControlRouterTest` 的自动化证据，缺一条真机 PC/手机审计日志。T08769 保持 `verified=false`，待补真机复验。
