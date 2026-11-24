# T4-R / T4-C 可行性评估（v2 · 修订版）

> **版本**：v2（修订自 v1，修订说明见 §14）
> **状态**：只读评估，**未修改任何代码、配置、数据库或接口**
> **分支**：`feat/lms-stage1a-t4`　｜　**HEAD**：`0f5c9e6`　｜　**commits**：409
> **日期**：2026-11-24
> **审计基线快照**：`.dsh-workflow/snapshots/20261124-T4R-baseline/`（10 个文件 + patch + zip）
> **核实环境**：隔离库 `lms_t4_verify`（V1–V23，25 条证据样本）

---

## 1. 当前实现结构

### 1.1 Git 状态（实测）

| 项 | 值 | 与预期一致 |
| --- | --- | --- |
| 分支 | `feat/lms-stage1a-t4` | ✅ |
| HEAD | `0f5c9e6` | ✅ |
| `0f5c9e6..HEAD` | **0 个提交** | ✅ 未 commit |
| 暂存区 | 空 | ✅ |
| 已跟踪改动 | `docs/openapi.yaml`、`frontend/src/api/generated/schema.d.ts`、`frontend/src/app/router.ts`、`frontend/src/mocks/index.ts`、`docs/README.md`（文档登记） | ✅ |
| 未跟踪新增 | `api/evidence.ts`、`features/evidence/`（3 文件）、`mocks/evidence.ts`、`tests/evidence-presentation.test.ts`、`docs/reports/`（本评估） | ✅ 无计划外改动 |

### 1.2 后端链路（T1–T3 已交付）

```
CheckService.create ──(同事务)──> assignment_checks + check_rule_snapshot（冻结规则、哈希、主知识点）
        │
CheckWorker.execute ──> 真实判题容器 ──> assignment_checks.complete(result)
        │
        └──> AnswerEvidenceService.record(checkId)
                 ├─ 幂等：已存在则返回
                 ├─ 独立性推导（§2.2）
                 ├─ current 排序：(workspace_revision, policy_version)
                 └─ INSERT answer_evidence

EvidenceBackfillWorker ──> 职责1 补偿（无快照/无主知识点则跳过）
                        └─ 职责2 对账（resolved=0 → 7 列原子 UPDATE）
                                    │
MyKnowledgeEvidenceService.list ────┘──> GET /api/v1/me/knowledge-evidence
```

### 1.3 前端现状

| 项 | 现状 |
| --- | --- |
| 证据页 | `features/evidence/StudentEvidencePage.vue`（折叠态 + 展开详情） |
| 路由 | `/student/evidence` → `student-evidence`（`requiresRole: 'student'`） |
| **「学习记录」真实实现** | **`features/student/visual/StudentRecords.vue`**（245 行），路由 `student-progress` → `/student/progress`、`/student/progress/:offeringId` |
| 疑似死代码 | `features/dashboard/LearningRecordsPage.vue`（141 行）**未被路由引用**（本轮**不删**） |
| 侧边栏 | 现有「学习记录」入口指向 `/student/progress`，本轮**不新增菜单** |

---

## 2. 现有数据模型及其真实语义

### 2.1 字段语义与**非空性**（本轮实测，不再只凭 CHECK 推断）

| 字段 | `IS_NULLABLE` | 现有 25 行中的 NULL 数 | 真实来源 |
| --- | --- | --- | --- |
| `outcome` | **NO** | **0** | `AnswerEvidenceService.outcomeOf(check)` |
| `independence` | **NO** | **0** | `resolve()` 六分支（§2.2） |
| `independence_resolved` | **NO** | **0** | 同上 |
| `is_current` | **NO** | — | 写入时按 `(revision, policy_version)` 排序 |
| `total_rules` / `failed_rules` | **NO** | — | 判题结果 |

> `information_schema.COLUMNS` 显示三列 `IS_NULLABLE = NO`，且样本数据 `outcome_null = 0 / independence_null = 0 / resolved_null = 0`。
> **结论**：每条记录必然有且仅有一个 `outcome` 与一个 `independence` —— 这是"恰好落入一格"的**结构保证**，而非统计口径的假设。

### 2.2 独立性推导分支（`AnswerEvidenceService.resolve`）

| 顺序 | 条件 | `independence` | `resolved` | basis |
| --- | --- | --- | --- | --- |
| 1 | 该 revision **无提交** | `unknown` | **0** | `no_submission_pending` |
| 2 | 有 `help_replies`（`r.created_at < submitted_at`） | `assisted` | 1 | `help_reply_before_submit` |
| 3 | 否则 `MAX(tutoring_requests.hint_level) > 0`（`completed` 且 `workspace_revision <= rev`） | `hinted` | 1 | `tutoring_hint_before_submit` |
| 4 | 否则 `ai_policy_id IS NULL` | `unknown` | 1 | `policy_unavailable` |
| 5 | 否则政策未启用 | `unknown` | 1 | `policy_disabled_at_submit` |
| 6 | 其余 | `unassisted` | 1 | `no_hint_policy_enabled_at_submit` |

对账超窗（默认 30 天）后，`resolved=0` 转 `unknown` + **`no_submission_after_window`**，`resolved=1`。

### 2.3 七个语义问题

| # | 问题 | 答案 | 依据 |
| --- | --- | --- | --- |
| 1 | 一条证据对应多少条辅导事件 | **N:M**（提示 `MAX`、求助 `EXISTS`） | `AnswerEvidenceStore:93-110` |
| 2 | 辅导事件会否重复 | **会**，当前已去重 | 同上 |
| 3 | 同一次判题能否有多个提示层级 | **能**，证据只存 `MAX`（单值 1–3） | `V11:31,43` |
| 4 | 提示与求助是否都属介入 | **都属于**，但映射到不同 `independence`（求助→`assisted` 优先于提示→`hinted`） | `resolve()` 分支 2/3 |
| 5 | 辅导缺失能否判为"未观察到" | **不能**。需"有提交 ∧ 无求助 ∧ 无提示 ∧ **政策非空且已启用**"才是 `unassisted` | 分支 4/5/6 |
| 6 | `pending` 是否只代表独立性未核对 | **是**，唯一来源是"该 revision 无提交" | 分支 1 |
| 7 | 待对账记录是否仍有有效判题结果 | **有**，`outcome` 与独立性解耦 | `recordOnce()` |

### 2.4 发现的三个缺陷（本轮不修，仅报告）

| ID | 缺陷 | 影响 | 证据 |
| --- | --- | --- | --- |
| **D-1** | **汇总未应用知识点筛选**：`summaryForStudent(studentId)` 的 SQL 只有 `student_id`/`is_current`，未传 `knowledgePointId` | 筛选后列表变而汇总不变，违反 §6.1 | `AnswerEvidenceStore:343-356`、`MyKnowledgeEvidenceService:47` |
| **D-2** | `hinted + wrong` 不落入任何字段 | 真实数据 25 条只解释 24 条 | 真实接口输出 |
| **D-3** | `assisted` 维度**完全没有**统计字段 | 有求助的记录在汇总里隐形 | 5 字段清单 |

### 2.5 【修订】`resolved=0` 与 `independence` 的硬约束（v1 §3.5 的矛盾已纠正）

**结论：`independence_resolved = 0` **蕴含** `independence = 'unknown'`，反向不成立。**

由数据库 CHECK 强制：

```sql
CONSTRAINT ck_answer_evidence_provisional
  CHECK (independence_resolved = 1 OR independence = 'unknown')
```

**实测验证（在隔离库执行）**：

| 验证 | 命令 | 结果 |
| --- | --- | --- |
| 拒绝非法组合 | 尝试写入 `resolved=0` + `independence='unassisted'` | **`ERROR 3819 (HY000): Check constraint 'ck_answer_evidence_provisional' is violated.`** |
| 该行确实未写入 | `SELECT COUNT(*) WHERE id=…0001` | **0 行** |
| 反向确认不是整表拒绝 | 写入 `resolved=1` + `unassisted` | **成功**（随后清理） |
| 真实数据分布 | `GROUP BY independence_resolved, independence` | `(0, unknown)=1`；`(1, hinted)=1`；`(1, unassisted)=23` |

**由此推导出三条必须遵守的规则**：

1. **`unresolved` 是 `unknown` 列的**子集**，不是"可与任意格子重叠"**。
   一条待对账记录只能落在 `passed.unknown` / `failed.unknown` / `invalid.unknown` 三格之一。
2. **`unknown` 列 ≠ `unresolved`**。`unknown` 列还包含 `policy_unavailable`、`policy_disabled_at_submit`、`no_submission_after_window` 三种**已核对**（`resolved=1`）的情况。
   因此 `unresolved ≤ unknown 列合计`，等号不必然成立。
3. **`unresolved` 仍不参与矩阵求和**（它是独立维度的计数），但它与矩阵的交集是**可精确描述**的，前端说明必须据此改写（见 §3.5、§8.4）。

---

## 3. 二维统计模型的数据映射方案

### 3.1 第一维：判题结果（`outcome`）

| 矩阵键 | `outcome` | 语义 |
| --- | --- | --- |
| `passed` | `correct` | 全部规则通过 |
| `failed` | `wrong` | 至少一项未通过 |
| `invalid` | `not_applicable` | 无有效判题结果 |

`ck_answer_evidence_outcome` 只允许这三值，**无其它类型**，无需扩展。

### 3.2 第二维：辅导介入（由 `independence` 归类）

| 矩阵键 | `independence` | 说明 |
| --- | --- | --- |
| `unobserved` | `unassisted` | 平台未观察到介入（**且**政策已启用） |
| `observed` | `hinted`、`assisted` | 观察到介入（提示 / 求助） |
| `unknown` | `unknown` | 信息不足（政策缺失/未启用/待对账/超窗） |

原始 `independence` 与 `independence_basis` **始终随每条记录返回**，归类不合并原始类型。

### 3.3 完整矩阵（9 格）

| 判题结果 ＼ 介入 | `unobserved` | `observed` | `unknown` |
| --- | ---: | ---: | ---: |
| `passed` | 格1 | 格2 | 格3 ← 含待对账 |
| `failed` | 格4 | 格5 | 格6 ← 含待对账 |
| `invalid` | 格7 | 格8 | 格9 ← 含待对账 |

`hinted + wrong` → **格5**；`assisted + wrong` → 也落格5（原始 `independence` 可区分）。

### 3.4 完整性约束（含零数据处理）

```
COALESCE(格1,0) + … + COALESCE(格9,0)  ==  total（同一 student_id + is_current=1 + 同一过滤条件）
total 用 COUNT(*) 计算                       ← 空集返回 0，不是 NULL
unresolved == COALESCE(SUM(independence_resolved=0),0)
unresolved ≤ (格3 + 格6 + 格9)               ← 由 §2.5 的 CHECK 保证
```

**零数据实测（本轮）**：

| 表达式 | 空集结果 |
| --- | --- |
| `SUM(x)` | **NULL** |
| `COALESCE(SUM(x),0)` | **0** |
| `COUNT(*)` | **0** |

→ 九个格位**必须** `COALESCE(SUM(CASE …),0)`；`total` **必须** 用 `COUNT(*)`。这是 v1 未写明的实现要求。

### 3.5 【修订】`unresolved` 与矩阵的关系（v1 表述已纠正）

**v1 错误**：「`unresolved` 可以与任意单元格重叠」「一条记录可同时是 `passed.unobserved` 且 `unresolved`」。
**实际**：`passed.unobserved` 要求 `independence='unassisted'`（⇒ `resolved=1`），与 `resolved=0` **互斥**，不可能同时成立。

| 关系 | 正确表述 |
| --- | --- |
| 落点 | `resolved=0` ⇒ `independence='unknown'` ⇒ **只可能落在格3/格6/格9** |
| 子集 | `unresolved ⊆ (格3+格6+格9)`，实测 `unresolved=1 ≤ unknown列=1` |
| 包含 | `unknown` 列还含 `policy_unavailable` / `policy_disabled_at_submit` / `no_submission_after_window` 三种**已核对**情况 |
| 求和 | `unresolved` **不参与**矩阵求和（它是独立维度） |
| 前端说明 | 必须写「等待核对的记录一定属于『介入情况不明』这一列」，**不能**写「可能与任意格子重叠」 |

**真实数据验证（隔离库，student A，`is_current=1`）**：

| 格1 | 格2 | 格3 | 格4 | 格5 | 格6 | 格7 | 格8 | 格9 | total | unresolved |
| ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 23 | 0 | 1 | 0 | **1** | 0 | 0 | 0 | 0 | **25** | **1** |

- 九格和 = 25 = `total` ✅（`identity_holds = 1`）
- `failed_observed = 1` —— **正是此前隐形的 `hinted + wrong`**，新模型下已正确落格
- `passed_unknown = 1` —— 待对账那条（`outcome=correct` + `unknown` + `resolved=0`）
- `unresolved=1 ≤ unknown列=1` ✅（`unresolved_is_subset_of_unknown = 1`）

---

## 4. API 契约变更方案

### 4.1 纯增量（不删不改进旧字段）

```yaml
JudgingEvidenceMatrix:
  type: object
  additionalProperties: false
  properties:
    passedUnobserved:  {type: integer, minimum: 0}
    passedObserved:    {type: integer, minimum: 0}
    passedUnknown:     {type: integer, minimum: 0}
    failedUnobserved:  {type: integer, minimum: 0}
    failedObserved:    {type: integer, minimum: 0}
    failedUnknown:     {type: integer, minimum: 0}
    invalidUnobserved: {type: integer, minimum: 0}
    invalidObserved:   {type: integer, minimum: 0}
    invalidUnknown:    {type: integer, minimum: 0}
    total:             {type: integer, minimum: 0}   # 恒等于九格之和
  required: [九格, total]
```

`JudgingEvidenceSummary`：

| 字段 | 处置 |
| --- | --- |
| `matrix` | **新增**，权威 |
| `unresolvedCount` | **保留**（独立维度，非废弃） |
| `unassistedCorrect` / `unassistedWrong` / `hintedCorrect` / `unknownIndependenceCount` | **保留** + `deprecated: true`，说明"由 matrix 取代，T5 后移除" |

### 4.2 旧字段消费方（5 处，全部可兼容）

| 位置 | 兼容策略 |
| --- | --- |
| `AnswerEvidenceStore.summaryForStudent` | 增加矩阵列 |
| `frontend/.../presentation.ts` | 改读 `matrix`，旧字段兜底 |
| `frontend/src/mocks/evidence.ts` | 同步产出 matrix |
| `frontend/tests/evidence-presentation.test.ts` | 改断言 matrix |
| `docs/openapi.yaml` + `schema.d.ts` | 增量更新 |

无外部消费者。

### 4.3 汇总必须接受 `knowledgePointId`（修 D-1）

`summaryForStudent(studentId, knowledgePointId?)` 与 `listForStudent` 使用**同一套 WHERE**。

---

## 5. 前后端修改文件清单

### 5.1 后端

| 文件 | 改动 |
| --- | --- |
| `analytics/AnswerEvidenceStore.java` | `summaryForStudent` 加 `knowledgePointId`；9 列 `COALESCE(SUM(CASE…),0)` + `COUNT(*)` 作 `total` |
| `analytics/MyKnowledgeEvidenceService.java` | 传 `knowledgePointId`（修 D-1） |
| 汇总 DTO（等价类） | 新增 `matrix` |
| `docs/openapi.yaml` | 新增 `JudgingEvidenceMatrix`、`matrix`；旧 4 字段标 deprecated |

### 5.2 前端

| 文件 | 改动 |
| --- | --- |
| `features/evidence/presentation.ts` | `matrixRows()` 取代 `primaryMetrics`；说明文案按 §3.5 改写 |
| `features/evidence/StudentEvidencePage.vue` | 矩阵表格 + unresolved 独立行 + 课程无关提示 |
| `features/evidence/evidence.css` | 矩阵样式（桌面表格 / 移动端紧凑） |
| `features/student/visual/StudentRecordsHub.vue` | **新增**：双视图容器 |
| `features/student/visual/StudentRecords.vue` | **业务逻辑不改**（仅作为行为视图嵌入） |
| `app/router.ts` | `student-progress*` → Hub；`student-evidence` 指向 Hub |
| `api/evidence.ts`、`mocks/evidence.ts` | 类型/mock 同步 |
| `api/generated/schema.d.ts` | 重生成 |
| `tests/evidence-presentation.test.ts` | 矩阵断言 |

---

## 6. 是否需要数据库迁移

**不需要。**

- 矩阵完全由现有 **NOT NULL** 列聚合（§2.1）
- 无需新表/新列/回填/重建
- 唯一"写"变化是修 D-1 的查询参数

---

## 7. 是否影响已有 API 消费者

| 影响面 | 评估 |
| --- | --- |
| 路径 / 查询参数 | **不变** |
| 响应 | **只增不改**：新增 `matrix`；旧字段保留并 deprecated |
| 现有后端测试 | `AnswerEvidenceReliabilityIT` 断言 total/隔离，不受影响；`AnswerEvidenceChainIT` 不读 summary |
| 前端 | 需同步改读 `matrix` |
| 其他端 | 无 |

---

## 8. 与学习记录页面的整合方案

### 8.1 路由结构（`StudentRecordsHub.vue`）

| 路由 `name` | `path` | 渲染 | 默认视图 |
| --- | --- | --- | --- |
| `student-progress-select` | `/student/progress` | Hub | `behavior` |
| `student-progress` | `/student/progress/:offeringId` | Hub | `behavior` |
| `student-evidence` | `/student/evidence` | Hub | **`evidence`** |

### 8.2 【修订】`/student/evidence` 的 Vue Router 实现

**v1 只写"保留别名"，实现上不足以保证进入证据视图**——纯 `alias` 或复用同一路由记录时 `route.query.view` 为空，Hub 会落到默认 `behavior`，直接访问就走错视图。

**采用方案 A：两条独立路由记录 + Hub 按路由名兜底**

```ts
// 视图判定顺序（Hub 内）
const view = computed(() => {
  const q = route.query.view
  if (q === 'evidence' || q === 'behavior') return q
  return route.name === 'student-evidence' ? 'evidence' : 'behavior'
})
```

- `/student/evidence` 走 `student-evidence` 路由名 → **必定**进入证据视图，URL 不变、书签不失效
- `/student/progress/:offeringId?view=evidence` → 由 query 决定
- 非法 `view` 值 → 回退 `behavior`（不报错）

**备选方案 B（不采用）**：`redirect: () => ({ name:'student-progress', query:{ view:'evidence' } })`。确定性好，但会改变 URL、丢失原 query，且与"保留别名"的产品决策不符。

### 8.3 【修订】`offeringId` 的语义（防止误读）

**事实**：`GET /api/v1/me/knowledge-evidence` 是**学生维度的全量证据**，**不接受也不支持 `offeringId`**（契约查询参数只有 `knowledgePointId`/`page`/`pageSize`）。

**风险**：学生从 `/student/progress/⟨某课程⟩?view=evidence` 进入时，会以为"证据已按这门课筛选"，而实际是全部课程。

**处置（两条同时执行）**：

1. **URL 归一化**：Hub 在进入证据视图时，若当前路由带 `:offeringId`，用 `router.replace` 去掉该段，规范为 `/student/progress?view=evidence`（保留 `view`，其余 query 保留）。这样 URL 不再携带误导性的课程段。
2. **页面显式说明**：证据视图顶部固定一行说明——
   「学习证据按你的**全部课程**汇总，与上面的课程选择无关；课程维度的筛选不在本期范围内。」

**不采用**：给 API 加 `offeringId` 过滤——属接口语义扩展，未获授权，且会牵扯"证据是否应按课程归集"的产品问题。

### 8.4 学生端必须说清的三句话

| 位置 | 文案要点 |
| --- | --- |
| 矩阵旁 | 「两个维度相互独立：判题结果说明这次规则是否通过，辅导介入说明平台**观察到**你用了提示或求助。」 |
| 介入列旁 | 「没有介入记录**只表示平台没观察到**，不代表你已经能完全独立完成；使用过 AI 提示也不代表能力较差。」 |
| 待对账行 | 「等待核对**一定**出现在『介入情况不明』这一列，只表示独立性还没算完，**判题结果本身已经有效**。等待核对的数量不会重复计入矩阵九格，但会和『介入情况不明』列有重叠。」 |

---

## 9. 潜在数据歧义和风险

| # | 风险 | 处置 |
| --- | --- | --- |
| R-1 | `unassisted` 被误读为"已掌握" | 否定语境断言 + 说明句 |
| R-2 | `observed` 合并提示与求助 | 矩阵只汇总，原始值仍可见 |
| R-3 | `unknown` 含四种成因 | 展开显示 basis；文案说"信息不足，不是失败" |
| R-4 | ~~`unresolved` 与任意格子重叠~~ | **已纠正**：仅与 `unknown` 列重叠（§3.5） |
| R-5 | 多条辅导事件重复计数 | 按 `answer_evidence` 行计数，**不 join 辅导表** |
| R-6 | D-1 未修则筛选下矩阵失真 | 本轮一并修 + 断言 |
| R-7 | 旧字段与矩阵并存 | 标 deprecated，T5 后移除 |
| R-8 | 隔离库数据与真实库不一致 | 只用隔离库验收并在报告注明 |
| **R-9** | **零数据 `SUM` 返回 NULL 导致前端显示空白** | **九格 `COALESCE(…,0)`，`total` 用 `COUNT(*)`** |
| **R-10** | **课程页 URL 让学生误以为证据已按课程筛选** | URL 归一化 + 页面固定说明（§8.3） |

---

## 10. 测试计划

### 10.1 后端（新增 `AnswerEvidenceSummaryIT`）

| # | 场景 | 断言 |
| --- | --- | --- |
| 1 | 无介入 + 通过 | `passedUnobserved` +1 |
| 2 | 无介入 + 未通过 | `failedUnobserved` +1 |
| 3 | 提示 + 通过 | `passedObserved` +1 |
| 4 | **提示 + 未通过** | `failedObserved` +1（当前缺口） |
| 5 | 求助 + 未通过 | `failedObserved` +1 |
| 6 | 不明 + 通过 / 未通过 | `passedUnknown` / `failedUnknown` |
| 7 | 无有效结果 | `invalid*` |
| 8 | **九格之和 == total** | 恒等式 |
| 9 | **`unresolved ≤ passedUnknown+failedUnknown+invalidUnknown`** | 子集关系（**按 §2.5 纠正**） |
| 10 | **`resolved=0` 的记录不得出现在 `unobserved`/`observed` 列** | 违反即失败 |
| 11 | 分页不影响汇总 | 两页 matrix 相同 |
| 12 | 知识点筛选影响汇总（修 D-1） | matrix 与 total 同源变化 |
| 13 | 学生隔离 | A 的 matrix 不含 B |
| 14 | **零数据：九格全 0、total=0、unresolved=0，不得为 null** | `COALESCE` 生效 |

### 10.2 API / 契约

`validate_contract.py` 通过；`openapi-typescript` 重生成；真实 HTTP：401、A/B 隔离、筛选、分页。

### 10.3 前端

`presentation` 单测（矩阵、零值、§3.5 说明文案、旧字段兜底）；`typecheck` / `build` / `check:no-mock` / `test` / `verify`；真实截图 1440 / 390 / 375 + 空态 + 筛选 + 分页 + 展开。

### 10.4 回归

后端 `mvn -o verify`；`KnowledgeV2GoldenIT` 与 **11 个 Golden 文件 SHA-256 不变**；T1–T3 既有 IT 不回归。

---

## 11. 回滚方案

| 层 | 回滚方式 |
| --- | --- |
| 数据库 | **无需**（无迁移、无数据改写） |
| 后端 | 还原 3 个文件，接口回到仅旧字段 |
| 契约 | `git checkout -- docs/openapi.yaml` + 重生成类型 |
| 前端 | 还原 presentation/页面/router，撤回别名 |
| 数据 | 隔离库可整体丢弃 |
| 审计基线 | `.dsh-workflow/snapshots/20261124-T4R-baseline/` |

增量字段 + 旧字段保留 ⇒ **后端可单独回滚，不影响已发布前端**。

---

## 12. 工作量及实施顺序

| 序 | 工作包 | 内容 | 估时 |
| --- | --- | --- | --- |
| 1 | T4-C-1 | 契约：矩阵 + `matrix` + deprecated | 0.5 |
| 2 | T4-C-2 | 后端聚合（9 列 `COALESCE` + `COUNT(*)` + 修 D-1） | 1.0 |
| 3 | T4-C-3 | 后端 IT（**14 场景**，含 §10.1 #9/#10/#14） | 1.75 |
| 4 | T4-R-1 | Hub + 路由 + `/student/evidence` 视图兜底 + offeringId 归一化 | 1.0 |
| 5 | T4-R-2 | 矩阵展示 + 三句说明 + 移动端 | 1.0 |
| 6 | T4-R-3 | 前端单测 + verify | 0.5 |
| 7 | 验收 | 真实 HTTP + 截图 + 回归 | 1.0 |
| | **合计** | | **6.75 人日** |

---

## 13. 已批准且本轮维持的方案

3×3 矩阵；保留原始 `independence`/`basis`；`unresolved` 单列；旧字段 deprecated；修 D-1；`StudentRecordsHub` 整合；不新增侧边栏；不改 `StudentRecords.vue` 业务逻辑；无数据库迁移；不删 `LearningRecordsPage.vue`；不提前删隔离库。

---

## 14. 修订说明（v1 → v2）

### 14.1 修订 1：`resolved=0` 与 `independence` 的关系矛盾

| 项 | 内容 |
| --- | --- |
| **问题** | v1 §2.2 说 pending 对应 `unknown`，§3.5 又说 `unresolved` 可与任意格子重叠，自相矛盾 |
| **核实** | 只读 SQL：`ck_answer_evidence_provisional = (resolved=1) OR (independence='unknown')`；实测写入 `resolved=0 + unassisted` → **ERROR 3819 拒绝**，反向写入成功；真实数据分布 `(0,unknown)=1 / (1,hinted)=1 / (1,unassisted)=23` |
| **修改** | 新增 **§2.5** 固化该硬约束；**§3.5 重写**为「`unresolved` 是 `unknown` 列的子集」；§3.3 九格图中标注"含待对账"仅限 unknown 列；§8.4 待对账文案改写；§10.1 新增 #9/#10 两条断言 |
| **最终方案** | `unresolved ⊆ (格3+格6+格9)`；不参与矩阵求和；前端说明改为"一定属于『介入情况不明』这一列" |

### 14.2 修订 2：非空性必须查 `IS_NULLABLE`，不能只看 CHECK

| 项 | 内容 |
| --- | --- |
| **问题** | v1 仅凭 CHECK 枚举推断"非空" |
| **核实** | `information_schema.COLUMNS`：`outcome`/`independence`/`independence_resolved` 均 `IS_NULLABLE = NO`；样本 25 行 NULL 数均为 **0** |
| **修改** | **§2.1 重写**，加列"`IS_NULLABLE` / NULL 数 / 真实来源"三列，并明确这是"恰好落入一格"的**结构保证** |
| **最终方案** | 矩阵完整性以 NOT NULL 为结构依据；测试仍补一条"空数据"用例防退化 |

### 14.3 修订 3：零数据下 `SUM` 返回 NULL

| 项 | 内容 |
| --- | --- |
| **问题** | v1 写 `SUM(CASE …)` 但未处理空集 |
| **核实** | 空集实测：`SUM(x) = NULL`、`COALESCE(SUM(x),0) = 0`、`COUNT(*) = 0` |
| **修改** | **§3.4 新增**零数据表与"必须 `COALESCE` / `total` 用 `COUNT(*)`"的实现要求；新增 **R-9**；§10.1 新增 **#14** 零数据用例 |
| **最终方案** | 九格一律 `COALESCE(SUM(CASE…),0)`；`total = COUNT(*)` |

### 14.4 修订 4：`offeringId` 语义未定义

| 项 | 内容 |
| --- | --- |
| **问题** | `/student/progress/:offeringId?view=evidence` 会让学生以为证据已按课程筛选 |
| **核实** | 契约中该接口查询参数仅 `knowledgePointId`/`page`/`pageSize`，**无 `offeringId`**；服务端按 `student_id` 全量查询 |
| **修改** | 新增 **§8.3**：URL 归一化（`router.replace` 去掉课程段）+ 页面固定说明；**不采用**给 API 加 `offeringId`（未授权）；新增 **R-10** |
| **最终方案** | 证据视图与课程无关，URL 不携带课程段，页面明示"按全部课程汇总" |

### 14.5 修订 5：`/student/evidence` 的实现方式

| 项 | 内容 |
| --- | --- |
| **问题** | v1 只写"保留别名"，未定义实现；纯 alias 复用同一路由记录时 `route.query.view` 为空，Hub 会落 `behavior`，**直接访问走错视图** |
| **核实** | 现有路由 `student-evidence` 为独立记录（`router.ts:87`），但 Hub 若只读 query 则无法区分来源 |
| **修改** | **§8.2 重写**：给出视图判定顺序（query → 路由名兜底 → 非法值回退），保留 URL 与书签；备选 redirect 方案说明为何不采用 |
| **最终方案** | 方案 A：独立路由记录 + `route.name === 'student-evidence'` 兜底为 `evidence` |

### 14.6 未变动的部分

3×3 矩阵结构、`observed` 归类（`hinted`+`assisted`）、原始值保留、`unresolved` 独立统计、旧字段 deprecated、修 D-1、Hub 整合、无迁移、不删死代码、不删隔离库 —— **均与已批准方案一致**。

**工作量**：6.5 → **6.75 人日**（+0.25，来自后端 IT 从 13 场景增至 14 场景）。

---

**修订结束。未编写任何业务代码，等待最终批准。**
