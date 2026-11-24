import type { JudgingEvidenceItemDTO } from '../api/evidence'
import { guard, invalid, ok, pageWindow, paginate, searchParams } from './envelope'
import type { MockHandler, MockRequestContext } from './types'

/**
 * 学习证据的 mock 数据。
 *
 * **这是测试与并行开发用的固定样例，不是真实学习记录。**
 * 真实模式下该接口由后端 `answer_evidence` 提供；mock 只在
 * `VITE_API_MODE=mock` 时启用，生产构建会被消除（`scripts/check-no-mock.mjs`）。
 *
 * 三条样例刻意覆盖界面的三个关键语义：
 * 1. 未观察到辅导介入且通过 —— 文案必须说明这不等于"已独立掌握"；
 * 2. 使用提示后未通过（含未通过规则）；
 * 3. 介入情况不明且待对账 —— 不能显示成错误或失败。
 */

const KP_DOM = '00000000-0000-4000-8000-000000000510'
const KP_SEMANTIC = '00000000-0000-4000-8000-000000000511'
const A_VIEWPORT = '00000000-0000-4000-8000-000000000610'
const A_SQL = '00000000-0000-4000-8000-000000000611'

export const MOCK_EVIDENCE_ITEMS: JudgingEvidenceItemDTO[] = [
  {
    knowledgePointId: KP_DOM,
    knowledgePointTitle: '文档结构与视口声明',
    assignmentId: A_VIEWPORT,
    assignmentTitle: '示例练习：补全首页的移动端声明',
    outcome: 'correct',
    independence: 'unassisted',
    independenceBasis: 'no_hint_policy_enabled_at_submit',
    independenceResolved: 1,
    evidenceQuality: 'valid_unassisted',
    failedRuleIds: [],
    errorClass: null,
    workspaceRevision: 2,
    occurredAt: '2026-11-21T09:12:00Z',
  },
  {
    knowledgePointId: KP_DOM,
    knowledgePointTitle: '文档结构与视口声明',
    assignmentId: A_VIEWPORT,
    assignmentTitle: '示例练习：补全首页的移动端声明',
    outcome: 'wrong',
    independence: 'hinted',
    independenceBasis: 'tutoring_hint_before_submit',
    independenceResolved: 1,
    evidenceQuality: 'hinted_wrong',
    failedRuleIds: ['viewport', 'h1-title'],
    errorClass: 'MISSING_ELEMENT',
    workspaceRevision: 1,
    occurredAt: '2026-11-19T14:03:00Z',
  },
  {
    knowledgePointId: KP_SEMANTIC,
    knowledgePointTitle: '语义化标签',
    assignmentId: A_SQL,
    assignmentTitle: '示例练习：统计作业数量',
    outcome: 'correct',
    independence: 'unknown',
    independenceBasis: 'no_submission_pending',
    independenceResolved: 0,
    evidenceQuality: 'unknown_independence',
    failedRuleIds: [],
    errorClass: null,
    workspaceRevision: 1,
    occurredAt: '2026-11-22T20:40:00Z',
  },
]

/**
 * 汇总由样例现算，避免与列表不一致。
 * 口径与后端一致：观察到的介入 = hinted | assisted；九格按证据行计数。
 */
function summaryOf(items: readonly JudgingEvidenceItemDTO[]) {
  const count = (predicate: (item: JudgingEvidenceItemDTO) => boolean) => items.filter(predicate).length
  const observed = (item: JudgingEvidenceItemDTO) =>
    item.independence === 'hinted' || item.independence === 'assisted'
  const unobserved = (item: JudgingEvidenceItemDTO) => item.independence === 'unassisted'
  const unknown = (item: JudgingEvidenceItemDTO) => item.independence === 'unknown'

  const matrix = {
    passedUnobserved: count(i => i.outcome === 'correct' && unobserved(i)),
    passedObserved: count(i => i.outcome === 'correct' && observed(i)),
    passedUnknown: count(i => i.outcome === 'correct' && unknown(i)),
    failedUnobserved: count(i => i.outcome === 'wrong' && unobserved(i)),
    failedObserved: count(i => i.outcome === 'wrong' && observed(i)),
    failedUnknown: count(i => i.outcome === 'wrong' && unknown(i)),
    invalidUnobserved: count(i => i.outcome === 'not_applicable' && unobserved(i)),
    invalidObserved: count(i => i.outcome === 'not_applicable' && observed(i)),
    invalidUnknown: count(i => i.outcome === 'not_applicable' && unknown(i)),
    total: items.length,
  }

  return {
    matrix,
    unresolvedCount: count(item => item.independenceResolved === 0),
    // 兼容字段（标记 deprecated），保持与后端一致
    unassistedCorrect: matrix.passedUnobserved,
    unassistedWrong: matrix.failedUnobserved,
    hintedCorrect: count(item => item.independence === 'hinted' && item.outcome === 'correct'),
    unknownIndependenceCount: matrix.passedUnknown + matrix.failedUnknown + matrix.invalidUnknown,
  }
}

export const evidenceHandlers: Record<string, MockHandler> = {
  listMyKnowledgeEvidence: (context: MockRequestContext) => {
    const denied = guard(context, ['student'])
    if (denied !== null) return denied

    const window = pageWindow(searchParams(context))
    if (window === null) return invalid(context, 'page 或 pageSize 不合法。', 'query')

    const knowledgePointId = searchParams(context).get('knowledgePointId')
    const filtered = knowledgePointId === null
      ? MOCK_EVIDENCE_ITEMS
      : MOCK_EVIDENCE_ITEMS.filter(item => item.knowledgePointId === knowledgePointId)

    const page = paginate(filtered, window)
    return ok(context, { ...page, summary: summaryOf(filtered) })
  },
}
