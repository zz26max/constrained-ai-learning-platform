import type {
  JudgingEvidenceItemDTO,
  JudgingEvidenceMatrixDTO,
  JudgingEvidenceSummaryDTO,
} from '../../api/evidence'

/**
 * 判题证据的展示语义。
 *
 * 六条不可越界的措辞规则（`tests/evidence-presentation.test.ts` 逐条锁定）：
 *
 * 1. 自动判题**可以发生在正式提交之前** —— 记录出现的时机不＝提交时刻。
 * 2. `unassisted` 只说明"平台未观察到辅导介入"，**不等于证明完全独立**。
 * 3. `unknown` **不等于判题失败**，只是介入情况无从判断。
 * 4. `等待核对` 只表示独立性推导尚未完成，**不代表判题结果无效**。
 * 5. 全部规则通过 **不等于知识点已经掌握**。
 * 6. 使用过 AI 提示 **也不代表能力较差**。
 *
 * 工程约束：
 * - 统计只重述后端给出的矩阵，**不在前端推导、相加或换算比例**；
 * - 技术枚举只出现在"展开详情"里，默认视图用自然语言。
 */

export type Tone = 'neutral' | 'positive' | 'caution' | 'muted'

export interface Labeled {
  label: string
  note?: string
  tone: Tone
}

const INDEPENDENCE: Record<string, Labeled> = {
  unassisted: {
    label: '没有辅导介入记录',
    note: '平台在这次判题前没有记录到提示或求助。这只说明没有介入记录，不等于已经能完全独立完成。',
    tone: 'neutral',
  },
  hinted: {
    label: '用过分层提示',
    note: '判题前收到过平台辅导的提示，说明当时需要一些引导。用过提示不代表能力较差。',
    tone: 'caution',
  },
  assisted: {
    label: '发起过求助',
    note: '判题前有求助记录，可能包含教师或同伴的帮助。',
    tone: 'caution',
  },
  unknown: {
    label: '介入情况不明',
    note: '缺少足够信息判断有没有用到提示或求助（例如没有记录 AI 政策）。这不等于判题失败，也不影响这次结果本身。',
    tone: 'muted',
  },
}

const OUTCOME: Record<string, Labeled> = {
  correct: { label: '全部规则通过', tone: 'positive' },
  wrong: { label: '有规则没通过', tone: 'caution' },
  not_applicable: {
    label: '这次没有得出有效结论',
    note: '判题没有正常完成，或缺少可比较的规则，这条记录不用于判断对错。',
    tone: 'muted',
  },
}

const BASIS: Record<string, string> = {
  help_reply_before_submit: '判题前有求助回复',
  tutoring_hint_before_submit: '判题前有辅导提示',
  no_hint_policy_enabled_at_submit: '判题前 AI 政策已启用，且没有提示记录',
  policy_disabled_at_submit: '判题时 AI 政策未启用',
  policy_unavailable: '判题时没有记录 AI 政策',
  no_submission_pending: '还没有对应提交，等待核对',
  no_submission_after_window: '超过等待期仍未提交',
  derivation_error: '推导过程出错',
  measurement_mode_tutoring_disabled: '测量期间平台关闭了辅导',
}

const QUALITY: Record<string, string> = {
  valid_unassisted: '可用于分析（无介入记录）',
  hinted_correct: '有提示且通过',
  hinted_wrong: '有提示且未通过',
  assisted_correct: '有求助且通过',
  assisted_wrong: '有求助且未通过',
  unknown_independence: '介入情况不明',
  invalid_execution: '判题没有有效执行',
  measurement_only: '仅用于测量，不计入学习状态',
  superseded_rule_set: '规则已变更，不与新规则比较',
}

const ERROR_CLASS: Record<string, string> = {
  MISSING_ELEMENT: '页面缺少要求的元素',
  TEXT_MISMATCH: '文本内容与要求不一致',
  CSS_MISMATCH: '样式与要求不一致',
  SQL_RESULT_MISMATCH: '查询结果与预期不一致',
  EXECUTION_TIMEOUT: '执行超时',
  RESOURCE_LIMIT: '超出资源限制',
  RUNNER_UNAVAILABLE: '判题环境不可用',
  UNKNOWN: '未能归类的失败',
}

function lookup(table: Record<string, Labeled>, code: string, fallback: string): Labeled {
  return table[code] ?? { label: fallback, note: `未识别的取值：${code}`, tone: 'muted' }
}

export function independenceOf(code: string): Labeled {
  return lookup(INDEPENDENCE, code, '介入情况未知')
}

export function outcomeOf(code: string): Labeled {
  return lookup(OUTCOME, code, '结果未知')
}

export function basisText(code: string): string {
  return BASIS[code] ?? `其他依据（${code}）`
}

export function qualityText(code: string): string {
  return QUALITY[code] ?? `其他质量（${code}）`
}

export function errorClassText(code: string | null | undefined): string {
  if (code === null || code === undefined || code === '') return ''
  return ERROR_CLASS[code] ?? `其他原因（${code}）`
}

export function resolutionOf(resolved: number | null | undefined): Labeled {
  return resolved === 1
    ? { label: '已核对', tone: 'neutral' }
    : {
        label: '等待核对',
        note: '这次判题先于提交发生，独立性会在提交后自动核对。等待核对不代表判题结果无效。',
        tone: 'muted',
      }
}

export function failedRulesText(ruleIds: readonly string[]): string {
  if (ruleIds.length === 0) return '没有没通过的规则'
  return `没通过的规则：${ruleIds.join('、')}`
}

/** 折叠状态下的一句话结论。 */
export function headline(item: JudgingEvidenceItemDTO): string {
  const outcome = outcomeOf(item.outcome)
  if (item.outcome === 'not_applicable') return outcome.label

  if (item.outcome === 'correct') {
    return item.independence === 'unassisted'
      ? '全部规则通过，且没有辅导介入记录'
      : `全部规则通过，${independenceOf(item.independence).label}`
  }

  const failed = item.failedRuleIds.length
  const count = failed > 0 ? `${failed} 项规则没通过` : '有规则没通过'
  return item.independence === 'unassisted' ? `${count}，无辅导介入记录` : `${count}，${independenceOf(item.independence).label}`
}

export interface DetailRow {
  label: string
  value: string
  tone?: Tone
}

export function detailRows(item: JudgingEvidenceItemDTO): DetailRow[] {
  const rows: DetailRow[] = [
    { label: '判题结果', value: outcomeOf(item.outcome).label, tone: outcomeOf(item.outcome).tone },
    { label: '辅导介入', value: independenceOf(item.independence).label, tone: independenceOf(item.independence).tone },
    { label: '判定依据', value: basisText(item.independenceBasis) },
    { label: '核对状态', value: resolutionOf(item.independenceResolved).label, tone: resolutionOf(item.independenceResolved).tone },
    { label: '记录质量', value: qualityText(item.evidenceQuality) },
    { label: '对应修改', value: `第 ${item.workspaceRevision} 次修改` },
  ]
  if (item.failedRuleIds.length > 0) {
    rows.push({ label: '未通过的规则', value: item.failedRuleIds.join('、') })
  }
  const error = errorClassText(item.errorClass)
  if (error) rows.push({ label: '失败归类', value: error })
  return rows
}

// ---------------------------------------------------------------------
// 3×3 矩阵展示
// ---------------------------------------------------------------------

export interface MatrixColumn {
  key: 'unobserved' | 'observed' | 'unknown'
  label: string
}

export interface MatrixRow {
  key: 'passed' | 'failed' | 'invalid'
  label: string
  cells: { key: string; value: number }[]
  total: number
}

export interface MatrixView {
  columns: MatrixColumn[]
  rows: MatrixRow[]
  columnTotals: number[]
  grandTotal: number
  unresolved: number
}

/** 矩阵键由后端契约固定，前端只做定位与求和，**不推导**。 */
const ROW_KEYS = [
  { key: 'passed', label: '全部规则通过', prefix: 'passed' },
  { key: 'failed', label: '有规则没通过', prefix: 'failed' },
  { key: 'invalid', label: '没有有效结论', prefix: 'invalid' },
] as const

const COLUMN_KEYS = [
  { key: 'unobserved', label: '未观察到' },
  { key: 'observed', label: '观察到' },
  { key: 'unknown', label: '情况不明' },
] as const

function cellKey(prefix: string, column: string): string {
  return prefix + column.charAt(0).toUpperCase() + column.slice(1)
}

function num(matrix: JudgingEvidenceMatrixDTO, key: string): number {
  const value = (matrix as unknown as Record<string, unknown>)[key]
  return typeof value === 'number' ? value : 0
}

/**
 * 把后端矩阵整理成可渲染的 3×3。
 *
 * 行合计与列合计是**对后端已给数字的加总**，不产生新指标；
 * `grandTotal` 直接取后端 `total`，与九格之和应恒等（后端有断言）。
 */
export function matrixView(summary: JudgingEvidenceSummaryDTO): MatrixView {
  const matrix = summary.matrix
  const rows: MatrixRow[] = ROW_KEYS.map(row => {
    const cells = COLUMN_KEYS.map(column => {
      const key = cellKey(row.prefix, column.key)
      return { key, value: num(matrix, key) }
    })
    return {
      key: row.key,
      label: row.label,
      cells,
      total: cells.reduce((sum, cell) => sum + cell.value, 0),
    }
  })

  const columnTotals = COLUMN_KEYS.map((_, index) =>
    rows.reduce((sum, row) => sum + (row.cells[index]?.value ?? 0), 0))

  return {
    columns: COLUMN_KEYS.map(column => ({ key: column.key, label: column.label })),
    rows,
    columnTotals,
    grandTotal: num(matrix, 'total'),
    unresolved: summary.unresolvedCount,
  }
}

/**
 * 矩阵旁的三句说明。
 *
 * 第 3、4 句是本次修正的重点：`unresolved` 由数据库 CHECK 保证必为 `unknown`，
 * 因此它只与「介入情况不明」这一列重叠，**不是**与任意格子重叠。
 */
export const MATRIX_NOTES = [
  '两个维度相互独立：判题结果说明这次规则有没有通过，辅导介入说明平台有没有观察到你使用了提示或求助。',
  '没有介入记录只表示平台没观察到，不代表你已经能完全独立完成；用过 AI 提示也不代表能力较差。',
  '等待核对的记录一定出现在「介入情况不明」这一列，只表示独立性还没算完，判题结果本身已经有效。',
  '等待核对的数量不额外计入矩阵九格，因此九格之和等于上面的总计。',
] as const

/** 证据视图与课程无关，必须明写，避免学生误以为已按课程筛选。 */
export const SCOPE_NOTICE =
  '学习证据按你的全部课程汇总，与上面的课程选择无关；课程维度的筛选不在本期范围内。'

/** 日期：按本地时区显示到分钟；无效值原样回退，不抛错。 */
export function occurredText(value: string | null | undefined): string {
  if (!value) return ''
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) return value
  const pad = (n: number) => String(n).padStart(2, '0')
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())} ${pad(date.getHours())}:${pad(date.getMinutes())}`
}

/** 列表行的一句话摘要，用于窄屏与读屏。 */
export function rowSummary(item: JudgingEvidenceItemDTO): string {
  const parts = [item.knowledgePointTitle ?? '未命名知识点', headline(item)]
  if (item.independenceResolved !== 1) parts.push('等待核对')
  return parts.join(' · ')
}
