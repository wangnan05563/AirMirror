# SonarQube 修复后扫描报告（AirMirror）

- 复扫分析 ID：`415644fc-0ef2-4127-8601-dc58974a7ed4`
- 扫描提交时间：2026-12-17 14:51:41 +0800（CE 任务 `18155d48-7ec6-4981-8903-dadfc921dfa7`，状态 SUCCESS）
- 项目 Key：`AirMirror`，版本：`0.1.0-m0`，实例：`http://localhost:9200`
- 原始数据：`issues-after.json`、`qualitygate-after.json`、`measures-after.json`、`hotspots-after.json`、`project-analyses.json`

## 1. 问题清零结果

| 指标 | 修复前 | 修复后 |
| --- | --- | --- |
| 未解决问题总数 | 89 | **0** |
| BUG | 7 | 0 |
| CODE_SMELL | 82 | 0 |
| VULNERABILITY | 0 | 0 |
| BLOCKER / CRITICAL / MAJOR / MINOR / INFO | 0 / 49 / 27 / 13 / 0 | 0 / 0 / 0 / 0 / 0 |

`issues-after.json` 的 `total=0`、`issues=[]`，且 facets 中所有严重级别与类型计数均为 0。

## 2. 质量门

`qualitygate-after.json`：`status=OK`，`caycStatus=compliant`，4 个条件全部 OK：

| 条件 | 比较 | 阈值 | 状态 |
| --- | --- | --- | --- |
| new_coverage | LT | 80 | OK |
| new_duplicated_lines_density | GT | 3 | OK |
| new_security_hotspots_reviewed | LT | 100 | OK |
| new_violations | GT | 0 | OK |

## 3. 项目整体度量（measures）

| 指标 | 数值 |
| --- | --- |
| 代码行数（ncloc） | 37768 |
| 圈复杂度（complexity） | 8132 |
| 认知复杂度（cognitive_complexity） | 5639 |
| 重复行密度 | 0.8% |
| 测试覆盖率（coverage） | 0.0%（项目未接入 JaCoCo 覆盖率上报） |
| bugs / code_smells / vulnerabilities / violations | 0 / 0 / 0 / 0 |

## 4. 安全热点

共 3 条安全热点（规则 `kotlin:S1313`，本地组播地址硬编码），已全部标记为 **REVIEWED / SAFE**：

- `app/src/main/java/io/github/wangnan05563/airmirror/dlna/Ssdp.kt:21`
- `pc-client/src/main/kotlin/io/github/wangnan05563/airmirror/pc/MdnsAdvertiser.kt:150`
- `pc-client/src/main/kotlin/io/github/wangnan05563/airmirror/pc/MdnsDiscovery.kt:195`

组播地址（SSDP/mDNS）按协议规范固定，不属于敏感信息泄露，评审为安全。

## 5. 结论

修复后扫描残留问题为 **0**，质量门通过，安全热点均已评审为安全；满足进入测试与生产构建的前置条件。问题修复明细见 `fix-summary.md`。