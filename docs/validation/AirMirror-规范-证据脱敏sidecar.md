# 证据脱敏 sidecar 规范（T06913）

制定日期：2026-12-02　适用范围：所有需要把真机/仿真实测证据入库的工单

## 1. 目标

把设备标识从「固定中文占位」升级为**可还原代号 + 不入库 sidecar**：正文不再含原值，但后续单仍能凭代号与 sidecar 比对同一台设备、同一轮会话，不必为对齐一个标识值重跑整轮取证。

## 2. 代号格式

正文统一使用 `<前缀>-sha256-<sha8>`，`sha8` 是原值 SHA-256 的前 8 位：

| 类型 | 前缀 | 示例 |
| --- | --- | --- |
| 真机序列号 | `A1` | `A1-sha256-395146c8` |
| 机型 | `A2` | `A2-sha256-6883854f` |
| 产品/板名 | `A3` | `A3-sha256-9794e3ea` |
| 局域网地址 | `IP` | `IP-sha256-ef2921fe` |
| 网卡地址 | `MAC` | `MAC-sha256-…` |
| 账号路径 | `ACCT` | `ACCT-sha256-…` |

历史占位（`A-DEVICE`、`a-prod`、`a-board`）可以继续由 sidecar 按键还原，但新证据不再产生这种无量值代号。

## 3. sidecar 形态

每条证据文件配一个同名 `.mapping.json`（或按工单聚合为一个），结构：

```json
{
  "schema": "airmirror-pii-map/v1",
  "entries": {
    "A1-sha256-395146c8": {
      "kind": "ADB_SERIAL",
      "sha8": "395146c8",
      "original": "…"
    }
  }
}
```

- `entries` 的 key 必须与正文中的代号逐字一致；`sha8` 必须等于 `SHA-256(original)` 前 8 位。
- sidecar **绝不入库、不进工单正文、不进回复**；默认放 `.scratch/pii/<工单>.mapping.json`（`.scratch/` 已被 gitignore）。
- `.gitignore` 另加 `*.mapping.json` 兜底；`--emit-mapping` 若发现目标路径在仓库内且未被忽略，直接拒绝写入。

## 4. 生成与查阅

1. 先按 §2 完成正文替换。
2. 生成 sidecar：

   ```powershell
   python tools/check-device-pii.py . --emit-mapping .scratch/pii/<工单>.mapping.json
   ```

   工具会把本次扫描命中的原值写入 sidecar，占位代号与 `--self-test` 的往返断言同源；路径不合法时退出码 2。
3. 跨单比对时临时读 sidecar；查完不把原值抄回任何入库文件。
4. sidecar 丢失：按原取证命令重取；无法重取的在 result 标「该证据不可复现」，不得把明文补回正文。
5. 守卫不带 sidecar 仍照常判通过；sidecar 不参与 G1 门禁，避免把「有原值」当成可入库凭据。

## 5. 自检

`python tools/check-device-pii.py --self-test` 现为 22 条断言，其中 `MAPPING_ROUNDTRIP` 验证：脱敏后原值不残留、代号含 sha8、sidecar 可逐字还原。全仓 `python tools/check-device-pii.py .` 应通过 0 命中。
