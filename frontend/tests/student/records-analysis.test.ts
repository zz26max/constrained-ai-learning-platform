import { describe, expect, it } from 'vitest'
import {
  evidenceQuery,
  latestEvidence,
  reviewTarget,
  selectNeedsPractice,
  shouldShowNeedsPractice,
  type KnowledgeAssessmentLike,
} from '../../src/features/student/records-analysis'

function kp(over: Partial<KnowledgeAssessmentLike> = {}): KnowledgeAssessmentLike {
  return {
    knowledgePointId: 'kp-1',
    title: '循环语句',
    assessmentState: 'needs_practice',
    evidenceCount: 2,
    explanation: '循环边界判断仍有错误',
    evidence: [
      { id: 'e2', assignmentId: 'a-9', feedbackId: 'f-9', result: 'needs_practice', occurredAt: '2026-03-02T10:00:00.500Z' },
      { id: 'e1', assignmentId: 'a-1', feedbackId: 'f-1', result: 'meets_expectation', occurredAt: '2026-03-01T10:00:00Z' },
    ],
    ...over,
  }
}

describe('学习记录派生逻辑', () => {
  it('只挑选规则状态为需要巩固的知识点', () => {
    const list = [
      kp({ knowledgePointId: 'a', assessmentState: 'needs_practice' }),
      kp({ knowledgePointId: 'b', assessmentState: 'learning' }),
      kp({ knowledgePointId: 'c', assessmentState: 'basically_mastered' }),
      kp({ knowledgePointId: 'd', assessmentState: 'insufficient_evidence' }),
    ]
    expect(selectNeedsPractice(list).map(x => x.knowledgePointId)).toEqual(['a'])
  })

  it('保持后端返回顺序，不按状态重排', () => {
    const list = [
      kp({ knowledgePointId: 'x', assessmentState: 'needs_practice' }),
      kp({ knowledgePointId: 'y', assessmentState: 'needs_practice' }),
    ]
    expect(selectNeedsPractice(list).map(x => x.knowledgePointId)).toEqual(['x', 'y'])
  })

  it('最近评价取后端首条：乱序、小数秒与相同时间都不重排', () => {
    const item = kp({
      evidence: [
        { id: 'e3', assignmentId: 'a3', feedbackId: 'f3', result: 'needs_practice', occurredAt: '2026-03-05T08:00:00.250Z' },
        { id: 'e9', assignmentId: 'a9', feedbackId: 'f9', result: 'needs_practice', occurredAt: '2026-03-05T08:00:00.250Z' },
        { id: 'e1', assignmentId: 'a1', feedbackId: 'f1', result: 'meets_expectation', occurredAt: '2026-03-04T08:00:00Z' },
      ],
    })
    expect(latestEvidence(item)?.id).toBe('e3')
  })

  it('复盘评价指向最近评价的作业与反馈', () => {
    expect(reviewTarget(kp())).toEqual({ assignmentId: 'a-9', feedbackId: 'f-9' })
  })

  it('判题证据入口携带知识点筛选与返回课程', () => {
    expect(evidenceQuery(kp(), 'off-1')).toEqual({ knowledgePointId: 'kp-1', returnOfferingId: 'off-1' })
    expect(evidenceQuery(kp(), '')).toEqual({ knowledgePointId: 'kp-1' })
  })

  it('没有教师评价时安全降级', () => {
    const empty = kp({ evidence: [], evidenceCount: 0 })
    expect(latestEvidence(empty)).toBeNull()
    expect(reviewTarget(empty)).toBeNull()
    expect(selectNeedsPractice([empty]).length).toBe(1)
    expect(shouldShowNeedsPractice(false, [empty])).toBe(true)
  })

  it('没有需要巩固知识点时返回空，供页面显示提示', () => {
    const list = [kp({ assessmentState: 'learning' }), kp({ assessmentState: 'insufficient_evidence' })]
    expect(selectNeedsPractice(list)).toEqual([])
    expect(shouldShowNeedsPractice(false, list)).toBe(false)
  })

  it('自测课程不套用教师评价语义', () => {
    expect(shouldShowNeedsPractice(true, [kp()])).toBe(false)
  })

  it('空数据与空值不抛错', () => {
    expect(selectNeedsPractice(null)).toEqual([])
    expect(selectNeedsPractice(undefined)).toEqual([])
    expect(latestEvidence(null)).toBeNull()
    expect(reviewTarget(undefined)).toBeNull()
    expect(evidenceQuery(null, 'off-1')).toBeNull()
    expect(shouldShowNeedsPractice(false, [])).toBe(false)
  })
})