# T07244 工单 result 硬件标识清理（2026-12-05）

来源：T06926 残余项。T06926 已清 title/description；本单只清 `handle_result` 中仍含硬件类标识的 69 张，
账号路径类（166 张）不在本单范围。

## 范围与口径

- 全库 `handle_result` 命中 32 个 needle 的 69 张工单（todo 7 / done 62），共 115 处；
  其中硬件类 = 序列号 / 机型 / 产品代号 / MAC / 局域网 IP。
- 占位代号沿用 T06913/T07196 sidecar 映射（`A1`/`A2`/`A3`/`IP`/`MAC`/`ACCT` + `sha256-<sha8>`），
  原名只存 `.scratch/pii/*.mapping.json`（gitignore）。
- 写通道：`mtask_update_task_result` 整文替换 + 立即 `mtask_update_task {status}` 复位；未直写 sqlite。
- 执行前快照：`D:\code\backups\mtask-pre-t07244-20261205.db`（仅本机）。

## 结果

| 项 | 值 |
| --- | --- |
| 目标工单 | 69（todo 7 / done 62） |
| result 替换 | 115 处 |
| 执行后硬件类 result 命中 | 0 张 |
| status 逐单比对 | 69/69 与执行前一致 |
| 全局 title/description 命中 | 0 / 0（延续 T06926） |
| 账号路径类残余 | 166 张、301 处（未在本单范围） |

## 归并副作用

3 张母单（T05757 / T05761 / T07155）在本轮子单 result 更新时被刷新归并快照，
内容为「本单已脱敏正文 + 子单已脱敏节」的追加，长度增加但原脱敏正文完整保留（前缀校验通过），
追加节同样 0 硬件命中。

## 验证

- 全库重扫：`handle_result` 硬件类工单 69 → **0**；账号路径类仍 166 张（301 处）。
- 69 张工单 result 与计划文本逐字比对：66 张完全一致，3 张母单为预期归并追加（前缀一致、0 命中）。
- 69 张 status 与执行前逐单一致，未被 unread 覆盖；`ai_state` 留 unread 属接口行为。
