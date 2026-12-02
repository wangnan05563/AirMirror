# T06913 证据脱敏 sidecar：自检与历史证据还原验证（2026-12-02）

## 结论

`tools/check-device-pii.py` 新增 `--emit-mapping`：扫描命中时按类型生成稳定代号 `<前缀>-sha256-<sha8>`，并把「代号 → {kind, sha8, original}」写入不入库的 `.mapping.json`。`--self-test` 增加脱敏→还原往返断言，22 条全过；全仓守卫仍通过 0 命中。

用已脱敏的 `docs/assets/t06125-20261124/adb-devices.txt` 做实际还原验证：从 T06906 脱敏提交的父版本取回原值，生成 4 条 sidecar，逐条校验 SHA-256 前 8 位一致、且代号确实存在于当前文档；本目录不记录任何原值。

## 改动

- `tools/check-device-pii.py`
  - 新增 `placeholder()` / `build_mapping()` / `write_mapping()`：固定前缀 `A1/A2/A3/IP/MAC/ACCT`，后缀为原值 SHA-256 前 8 位；sidecar 合并写、原子替换。
  - 新增 `ensure_untracked()`：输出路径若在仓库内且未被 gitignore，直接拒绝，防止含原值的 sidecar 被误提交。
  - `--emit-mapping PATH`：扫描后把本次命中写入 sidecar；失败退出码 2。
  - `--self-test` 新增 `MAPPING_ROUNDTRIP`：源码脱敏后原值不残留、sidecar 可逐字还原。
- `.gitignore`：新增 `*.mapping.json` 兜底；默认仍放 `.scratch/pii/`。
- `docs/validation/AirMirror-规范-证据脱敏sidecar-T06913.md` §2～§4：代号格式、sidecar schema、生成命令、查阅与回收口径。
- `docs/validation/AirMirror-规范-性能SLO-v2.0.md` §04 / §06：同步指向 sidecar 口径，自测计数 22。

## 验证

1. 自测：`python tools/check-device-pii.py --self-test` → `self-test: 22 条断言, 失败 0`（见 `self-test.txt`）。
2. 全仓守卫：`python tools/check-device-pii.py .` → `通过（0 条命中）`（见 `guard.txt`）。
3. 实际证据还原：对 `docs/assets/t06125-20261124/adb-devices.txt` 生成 `.scratch/pii/t06913-t06125.mapping.json`，4 条 entry：
   - `sha_ok=True`：每条 `sha8 == SHA-256(original)[:8]`；
   - `present_in_doc=True`：4 个代号都在当前文档中；
   - 还原结果唯一对应 T06125 的同一台物理设备与会话；sidecar 含原值，绝不入库（见 `mapping-check.txt`，只记录键名与布尔值）。
4. 路径守卫负对照：把输出改到仓库内未忽略的 `visible.json`，工具返回 `sidecar 必须落在 gitignore 路径…`，退出码 2。

## 边界

- sidecar 只用于跨单比对同一设备/会话；查完不把原值抄回任何入库文件。
- 守卫不带 sidecar 仍照常判通过，sidecar 不参与 G1 门禁；丢失后按原取证命令重取，不能重取的在 result 标「不可复现」。
- `A-DEVICE`、`a-prod`、`a-board` 是 T06906 旧占位，不含 sha8；sidecar 仍可按键还原，但新证据统一用含 sha8 的代号。
