# T06926 工单正文标识符批量脱敏（2026-12-05）

决策：Owner 选择批量脱敏（不再保留原声）。执行范围 = 全库 description 命中标识的 40 张工单
（含上一轮已处理的 T04497），并顺带清理同批 17 张工单 result 内的命中；标题含标识的 4 张一并处理。

## 口径

- 占位代号沿用 T06913/T07196 的 sidecar 映射：`<前缀>-sha256-<sha8>`（A1=序列号、A2=机型、
  A3=产品代号、IP=局域网地址、MAC=网卡地址、ACCT=账号路径），原名与代号的对应只存
  `.scratch/pii/*.mapping.json`（gitignore，不入库）。
- 替换按类别加边界断言（IP 前后不得为数字/点、MAC 前后不得为十六进制/冒号、机型/序列号前后不得为字母数字下划线），
  先长后短，避免切断更长的型号串。
- 唯一写通道为 MCP：`mtask_update_task` 改 title/description，`mtask_update_task_result` 改 result
  后立即用 `mtask_update_task {status}` 复位原状态；未直写 sqlite。

## 结果

| 项 | 数量 |
| --- | --- |
| description 命中工单 | 40（todo 14 / done 26） |
| description 替换 | 52 处 |
| result 顺带清理 | 17 张、48 处 |
| title 替换 | 4 张、4 处 |
| 执行后 title/description 命中 | 0 / 0 |
| 状态复位校验 | 40/40 与执行前一致 |

## 验证

- 执行前后各跑一次全库 32 needle 扫描：description 命中从 40 张降到 **0**，title 从 4 张降到 **0**。
- 逐单比对 `status`：40 张全部保持原值（含 14 张 todo，未被推到 unread 后丢状态）。
- 未改动 `ai_state` 语义：MCP 更新会把被改单标为 unread，属接口既定行为。

## 残余（本轮未动，需 Owner 再定）

- `handle_result` 仍有 **235 张**命中（硬件类 69 张、仅账号路径 166 张）。这些是历史取证原声，
  批量改写会触发 235 张单的状态/父单归并副作用，超出本单「39 张正文」授权范围，暂保留并在 result 标明。
- 执行前快照：`D:\code\backups\mtask-pre-t06926-20261205.db`（245 MB，仅本机）。
