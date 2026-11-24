import { describe, expect, it } from 'vitest'
import {
  MATRIX_NOTES,
  SCOPE_NOTICE,
  basisText,
  detailRows,
  errorClassText,
  failedRulesText,
  headline,
  independenceOf,
  matrixView,
  occurredText,
  outcomeOf,
  qualityText,
  resolutionOf,
  rowSummary,
} from '../src/features/evidence/presentation'
import { MOCK_EVIDENCE_ITEMS } from '../src/mocks/evidence'
import type {
  JudgingEvidenceItemDTO,
  JudgingEvidenceSummaryDTO,
} from '../src/api/evidence'

/**
 * 锁定**措辞与统计口径**，不是样式。
 * 任何改动让 unassisted 读起来像"已独立"、让 unknown/等待核对读起来像"失败"，
 * 或让待核对被重复计入九格，都必须让测试失败。
 */

const SUMMARY: JudgingEvidenceSummaryDTO = {
  matrix: {
    passedUnobserved: 3,
    passedObserved: 2,
    passedUnknown: 1,
    failedUnobserved: 1,
    failedObserved: 4,
    failedUnknown: 0,
    invalidUnobserved: 0,
    invalidObserved: 0,
    invalidUnknown: 1,
    total: 12,
  },
  unresolvedCount: 2,
  unassistedCorrect: 3,
  unassistedWrong: 1,
  hintedCorrect: 2,
  unknownIndependenceCount: 2,
}

/** 样例本身由 mock 提供，避免测试另抄一份数据。 */
const BASE: JudgingEvidenceItemDTO = MOCK_EVIDENCE_ITEMS[0] as JudgingEvidenceItemDTO

const item = (patch: Partial<JudgingEvidenceItemDTO> = {}): JudgingEvidenceItemDTO => ({
  ...BASE,
  ...patch,
})

function assertNegated(text: string): void {
  for (const sentence of text.split(/[。；]/).filter(part => /掌握|独立|证明/.test(part))) {
    expect(sentence, `必须在否定语境中：${sentence}`).toMatch(/不代表|不等于|不等同|不能|只说明|只表示/)
  }
}

describe('独立性措辞', () => {
  it('unassisted 只说明没有介入记录，不等于完全独立', () => {
    const labeled = independenceOf('unassisted')
    expect(labeled.label).toBe('没有辅导介入记录')
    expect(labeled.note).toContain('不等于')
    assertNegated(`${labeled.label}${labeled.note ?? ''}`)
    expect(labeled.tone).toBe('neutral')
  })

  it('unknown 明确不等于判题失败', () => {
    const text = `${independenceOf('unknown').label}${independenceOf('unknown').note ?? ''}`
    expect(independenceOf('unknown').tone).toBe('muted')
    expect(text).toContain('不等于判题失败')
    expect(text).toContain('不影响')
  })

  it('提示措辞明确不贬低能力', () => {
    expect(independenceOf('hinted').note).toContain('不代表能力较差')
  })
})

describe('结果措辞', () => {
  it('全部规则通过不等于已经掌握', () => {
    expect(outcomeOf('correct').label).toBe('全部规则通过')
    expect(outcomeOf('correct').label).not.toContain('掌握')
  })

  it('not_applicable 不是失败', () => {
    expect(outcomeOf('not_applicable').tone).toBe('muted')
    expect(outcomeOf('not_applicable').label).not.toContain('失败')
  })
})

describe('等待核对', () => {
  it('只表示独立性待核对，并声明不代表结果无效', () => {
    const labeled = resolutionOf(0)
    expect(labeled.label).toBe('等待核对')
    expect(labeled.note).toContain('不代表判题结果无效')
    expect(labeled.tone).toBe('muted')
  })

  it('已核对为中性', () => {
    expect(resolutionOf(1).label).toBe('已核对')
  })
})

describe('3×3 矩阵视图', () => {
  const view = matrixView(SUMMARY)

  it('三个判题结果 × 三个介入维度', () => {
    expect(view.columns.map(column => column.key)).toEqual(['unobserved', 'observed', 'unknown'])
    expect(view.rows.map(row => row.key)).toEqual(['passed', 'failed', 'invalid'])
    expect(view.rows.every(row => row.cells.length === 3)).toBe(true)
  })

  it('逐格取后端数字，不在前端推导', () => {
    expect(view.rows.map(row => row.cells.map(cell => cell.value))).toEqual([
      [3, 2, 1],
      [1, 4, 0],
      [0, 0, 1],
    ])
  })

  it('行小计、列小计与总计自洽，且总计取后端 total', () => {
    expect(view.rows.map(row => row.total)).toEqual([6, 5, 1])
    expect(view.columnTotals).toEqual([4, 6, 2])
    expect(view.grandTotal).toBe(SUMMARY.matrix.total)
    expect(view.rows.reduce((sum, row) => sum + row.total, 0)).toBe(view.grandTotal)
  })

  it('等待核对独立取数，且不并入九格', () => {
    expect(view.unresolved).toBe(2)
    // 九格之和仍是 total，未因 unresolved 被加上去
    expect(view.rows.reduce((sum, row) => sum + row.total, 0)).toBe(12)
  })

  it('零数据时全部为 0，不会出现 NaN 或 undefined', () => {
    const zero = matrixView({
      ...SUMMARY,
      matrix: {
        passedUnobserved: 0,
        passedObserved: 0,
        passedUnknown: 0,
        failedUnobserved: 0,
        failedObserved: 0,
        failedUnknown: 0,
        invalidUnobserved: 0,
        invalidObserved: 0,
        invalidUnknown: 0,
        total: 0,
      },
      unresolvedCount: 0,
    })
    expect(zero.grandTotal).toBe(0)
    expect(zero.columnTotals).toEqual([0, 0, 0])
    for (const row of zero.rows) {
      for (const cell of row.cells) {
        expect(Number.isInteger(cell.value)).toBe(true)
      }
    }
  })

  it('后端缺字段时安全降级为 0，不产生 NaN', () => {
    const partial = matrixView({
      ...SUMMARY,
      matrix: { total: 0 } as unknown as JudgingEvidenceSummaryDTO['matrix'],
    })
    for (const row of partial.rows) {
      for (const cell of row.cells) {
        expect(cell.value).toBe(0)
      }
    }
  })
})

describe('矩阵说明文案', () => {
  it('说明两个维度相互独立', () => {
    expect(MATRIX_NOTES[0]).toContain('相互独立')
  })

  it('说明无介入记录不代表已掌握，且用提示不代表能力较差', () => {
    const text = MATRIX_NOTES.join('')
    expect(text).toContain('不代表你已经能完全独立完成')
    expect(text).toContain('不代表能力较差')
  })

  it('说明等待核对只可能出现在「介入情况不明」列，且不重复计入九格', () => {
    const text = MATRIX_NOTES.join('')
    expect(text).toContain('一定出现在「介入情况不明」这一列')
    expect(text).toContain('不额外计入矩阵九格')
    // 不得出现"可与任意格子重叠"这类错误表述
    expect(text).not.toContain('任意')
  })

  it('明确证据按全部课程汇总，与课程选择无关', () => {
    expect(SCOPE_NOTICE).toContain('全部课程')
    expect(SCOPE_NOTICE).toContain('无关')
  })
})

describe('折叠态与展开态', () => {
  it('折叠态不出现内部枚举与英文代码', () => {
    for (const sample of MOCK_EVIDENCE_ITEMS) {
      const text = headline(sample)
      expect(text).not.toMatch(/[a-z_]{4,}/)
    }
  })

  it('结果在先、介入在后', () => {
    const text = headline(item({ outcome: 'correct', independence: 'unassisted' }))
    expect(text.startsWith('全部规则通过')).toBe(true)
    expect(text).toContain('没有辅导介入记录')
  })

  it('展开态才出现判定依据与记录质量', () => {
    const rows = detailRows(item({ independenceBasis: 'policy_unavailable', evidenceQuality: 'unknown_independence' }))
    expect(rows.find(row => row.label === '判定依据')?.value).toContain('政策')
    expect(rows.find(row => row.label === '记录质量')?.value).toContain('介入情况不明')
  })

  it('只有存在失败规则时才出现规则名', () => {
    expect(detailRows(item({ failedRuleIds: [] })).some(row => row.label === '未通过的规则')).toBe(false)
    expect(detailRows(item({ failedRuleIds: ['a'] })).some(row => row.label === '未通过的规则')).toBe(true)
  })
})

describe('可读文本与容错', () => {
  it('失败规则为空时给肯定表述', () => {
    expect(failedRulesText([])).toBe('没有没通过的规则')
    expect(failedRulesText(['viewport'])).toBe('没通过的规则：viewport')
  })

  it('依据、质量、错误码均有中文映射，未知值保留代码', () => {
    expect(basisText('policy_unavailable')).toContain('政策')
    expect(qualityText('valid_unassisted')).toContain('无介入')
    expect(errorClassText('MISSING_ELEMENT')).toContain('元素')
    expect(errorClassText(null)).toBe('')
    expect(basisText('whatever')).toContain('whatever')
  })

  it('时间格式化容错', () => {
    expect(occurredText('')).toBe('')
    expect(occurredText('not-a-date')).toBe('not-a-date')
    expect(occurredText('2026-11-21T09:12:00Z')).toMatch(/^\d{4}-\d{2}-\d{2} \d{2}:\d{2}$/)
  })

  it('读屏摘要带上等待核对', () => {
    const unresolved = MOCK_EVIDENCE_ITEMS.find(sample => sample.independenceResolved === 0)
    expect(unresolved).toBeDefined()
    if (unresolved) expect(rowSummary(unresolved)).toContain('等待核对')
  })
})
