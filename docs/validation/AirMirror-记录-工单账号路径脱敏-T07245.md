# T07245 工单 result 账号路径清理（2026-12-05）

来源：T07244 残余项。T07244 已清硬件类；本单清 `handle_result` 中仍含账号路径类 ACCOUNT 标识的 166 张。

## 范围与口径

- 全库 `handle_result` 命中 ACCOUNT needle 的 166 张（全部 done），共 301 处；
  形态为本地用户目录、WHOAMI 主机账号串。
- 占位代号沿用 T06913/T07196 sidecar：`ACCT-sha256-<sha8>`，原名只存
  `.scratch/pii/*.mapping.json`（gitignore）。
- 账号串按路径段边界替换（前后禁字母/数字/点/下划线/连字符），避免切到同前缀的更长用户名。
- 写通道仅 MCP：`mtask_update_task_result` 整文替换 + 立即 `mtask_update_task {status}` 复位；未直写 sqlite。
- 执行前快照：`D:\code\backups\mtask-pre-t07245-20261205.db`（仅本机）。

## 结果

| 项 | 值 |
| --- | --- |
| 目标工单 | 166（全部 done） |
| result 替换 | 301 处 |
| 执行后全库 ACCOUNT 命中 | 0 |
| 全库 title/description/handle_result 总命中 | 0 / 0 / 0 |
| status 逐单比对 | 166/166 与执行前一致 |
| 结果文本与计划逐字比对 | 166/166 一致，无归并追加 |

## 验证

- 全库 32 needle 重扫：title、description、handle_result 三字段命中数均为 **0**，覆盖全部任务。
- 166 张工单 status 全部保持 done；result 与计划文本逐字一致，未出现母单归并副作用。
- 至此工单库正文（标题/描述/结果）内的真机标识与账号路径均已清零。

## 备份与回滚

- 执行前快照 `mtask-pre-t07245-20261205.db`；如需回看原文，可从快照读取对应单，不将快照上传或分发。
