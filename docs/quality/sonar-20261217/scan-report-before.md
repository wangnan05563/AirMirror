# SonarQube 修复前扫描报告（AirMirror）

- 扫描时间：2026-12-17（基线分析）
- 扫描地址：本机 SonarQube `http://localhost:9200`（版本 26.1.0.118079）
- 项目 Key：`AirMirror`，项目版本：`0.1.0-m0`
- 原始数据：`issues-before.json`、`qualitygate-before.json`
- 说明：本机实例不接受会话开始时提供的 `sqa_` 令牌（HTTP 401），本次基线/复扫均对本机实例执行。

## 1. 总览

| 指标 | 数值 |
| --- | --- |
| 未解决问题总数 | **89** |
| 涉及文件数 | 40 |
| BUG | 7 |
| CODE_SMELL | 82 |
| VULNERABILITY | 0 |
| CRITICAL | 49 |
| MAJOR | 27 |
| MINOR | 13 |
| BLOCKER / INFO | 0 |
| 质量门状态 | OK（当时未配置有效条件） |

## 2. 规则分布

| 规则 | 规则含义 | 数量 |
| --- | --- | --- |
| kotlin:S3776 | 认知复杂度（函数过长/分支过深） | 31 |
| kotlin:S1192 | 字符串字面量重复 | 16 |
| kotlin:S6619 | 冗余条件/可简化的分支 | 10 |
| kotlin:S899 | 异常抛出/吞没相关不良写法 | 7 |
| kotlin:S107 | 函数参数过多 | 4 |
| kotlin:S1128 | 未使用的导入 | 4 |
| kotlin:S1186 | 空函数体 | 2 |
| kotlin:S1481 | 未使用的局部变量 | 2 |
| kotlin:S6615 | 冗余集合操作/判断 | 2 |
| kotlin:S6510 | 不必要的外层 `try`/包装 | 2 |
| kotlin:S6511 | 异常处理作用域过宽 | 2 |
| kotlin:S6516 | 条件分支可合并/等价判断 | 2 |
| kotlin:S6532 | 字符串模板/格式化冗余 | 1 |
| kotlin:S4144 | 重复实现（近似方法） | 1 |
| kotlin:S1871 | 多分支代码重复 | 1 |
| kotlin:S6517 | 异常捕获顺序/范围问题 | 1 |
| kotlin:S1066 | 可合并的 `if` 语句 | 1 |

## 3. 严重级别 × 类型

| 级别 | BUG | CODE_SMELL | 合计 |
| --- | --- | --- | --- |
| CRITICAL | 0 | 49 | 49 |
| MAJOR | 0 | 27 | 27 |
| MINOR | 7 | 6 | 13 |
| 合计 | 7 | 82 | 89 |

## 4. 结论

基线 89 条问题全部为 Kotlin 静态检查项，无安全漏洞；主要集中在函数复杂度过高（S3776）与重复字面量（S1192），另有 7 条 MINOR 级潜在缺陷。全部问题已进入本轮修复，修复明细见 `fix-summary.md`，修复后复扫见 `scan-report-after.md`。