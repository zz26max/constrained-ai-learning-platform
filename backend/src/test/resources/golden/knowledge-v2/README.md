# knowledge-v2 Golden 基线

本目录是 **knowledge-v2 行为的冻结基线**，由 `KnowledgeV2GoldenIT` 读取并逐字节比对。

## 存在意义

阶段 1a 引入了第二套证据表（`answer_evidence`）与新的读取路径。仅靠"同一次运行内前后对比"
无法发现**一致性错误**——例如有人改了 `KnowledgeService.state()` 的阈值，前后自然一致地错。
本基线用**事先冻结的预期输出**证明 knowledge-v2 的正式行为没有被改变。

## 基线来源

| 项 | 值 |
| --- | --- |
| 代码基线 | `a6b7cf7`（`docs: STATUS 记录受限辅导 v2 交付并基线对齐 8072833`） |
| 生成方式 | `git worktree add --detach` 隔离的原始工作树（不是已修改的工作区） |
| 生成命令 | `mvn -B -o -Dtest=NoSuchTest -Dsurefire.failIfNoSpecifiedTests=false -Dit.test=KnowledgeV2GoldenIT -Dgolden.update=true verify` |
| 固定时钟 | `2026-11-23T00:00:00Z`（测试内 `@Primary Clock`） |
| 数据库 | Testcontainers `mysql:8.4.11`，Flyway V1–V20 全新迁移 |
| 生成日期 | 2026-11-23 |

## 文件

| 文件 | 内容 |
| --- | --- |
| `dataset.sql` | 固定数据集（固定 UUID、固定时间戳），加载进全新迁移的临时库 |
| `knowledge-v2-baseline.expected.json` | `analyze()` 的整体快照（含 `fullAssessments`，防新增字段漏检） |
| `s01`–`s08.expected.json` | 逐知识点的 `assessmentState` 等字段 |
| `s09.expected.json` | `recommendation`（候选排序结果） |
| `s10.expected.json` | 无知识点教学班的输出 |

## 场景对照

| 场景 | 知识点 | 输入 | 期望 |
| --- | --- | --- | --- |
| s01 | KP01 | 无证据、无进行中任务 | `insufficient_evidence` |
| s02 | KP02 | 1 个作业 `meets_expectation` | `insufficient_evidence` + "尚需另一项" |
| s03 | KP03 | 2 个不同作业 `meets_expectation` | `basically_mastered` |
| s04 | KP04 | 最新 `needs_practice` | `needs_practice` |
| s05 | KP05 | 最新 `insufficient_evidence` | `insufficient_evidence` |
| s06 | KP06 | 无证据 + 有进行中任务 | `learning` |
| s07 | KP07 | 证据在 91 天前 | `insufficient_evidence` + `freshness=stale` |
| s08 | KP08 | 同一作业两条证据（一条 superseded） | 只计 1 个作业 → `insufficient_evidence` |
| s09 | —— | 上述数据导出的推荐 | 指向未提交作业 A7 |
| s10 | —— | 无知识点的教学班 | 空数组 + `recommendation=null` |

> **s08 的已知偏离**：原计划是"同一作业两条 `current` 证据"，但数据库约束
> `uq_current_knowledge_evidence(student_id, assignment_id, knowledge_point_id, current_slot)`
> 保证每"学生×作业×知识点"只有一条 `is_current=1`，该输入无法构造。
> 改用"一条 superseded + 一条 current"，同样验证"非 current 不计数"。
>
> **该约束本身另有专门测试**：`EvidenceCurrentUniquenessIT`（T5.15）断言第二次插入 `is_current=1`
> 会被 MySQL 以 1062 拒绝，且先把旧行置 0 后可以插入。基线文件不需要为此改动——它是
> 约束行为的回归保护，与 knowledge-v2 输出无关。

## 基线不可被覆盖

本目录的 `.expected.json` 来自 `a6b7cf7` 的原始代码。**任何后续阶段都不得覆盖它们**；
若必须变更，按 §"重新生成纪律"执行，并在提交说明中单独标注。

## 规范化规则

`KnowledgeV2GoldenIT.Json` 自行实现（不依赖 Jackson 版本行为）：

- 对象键按字典序排序
- `Instant` 用 ISO-8601 UTC（`2026-11-23T00:00:00Z`）
- `BigDecimal` 去尾零后用 `toPlainString()`
- 数组保持原顺序（`evidenceIds` 的排序本身是契约的一部分）

## 重新生成纪律

1. **必须**在目标代码基线的干净工作树上生成（建议 `git worktree add --detach`），
   不要在已修改的工作区生成。
2. 生成后**人工审查**全部 `expected.json`，确认状态与文案符合 `DEVELOPMENT.md` §8.2 的 knowledge-v2 规则。
3. 提交说明中单独注明"基线变更"及理由，**不要与功能提交混在一起**。
4. CI 中若检测到 `-Dgolden.update=true`，应视为配置错误并失败。
5. 本基线的任何变更都意味着 **knowledge-v2 的正式行为发生了改变**，需要单独评审。
