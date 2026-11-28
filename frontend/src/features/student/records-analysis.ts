/**
 * 学习记录页的派生逻辑（纯函数，便于专项测试）。
 *
 * 规则状态完全来自后端 knowledge-v2 的 assessmentState，前端不做任何掌握度推断。
 */

export type AssessmentState = 'basically_mastered' | 'learning' | 'needs_practice' | 'insufficient_evidence'

export interface EvidenceItem {
  id: string
  assignmentId: string
  feedbackId: string
  result: string
  occurredAt: string
}

export interface KnowledgeAssessmentLike {
  knowledgePointId: string
  title?: string
  assessmentState: AssessmentState
  evidenceCount: number
  evidence: readonly EvidenceItem[]
  explanation?: string
}

export interface ReviewTarget {
  assignmentId: string
  feedbackId: string
}

/** 路由查询参数（用索引签名以匹配 vue-router 的 LocationQueryRaw）。 */
export type EvidenceQuery = Record<string, string>

/** 仅保留规则状态为“需要巩固”的知识点，保持后端返回顺序。 */
export function selectNeedsPractice<T extends KnowledgeAssessmentLike>(assessments: readonly T[] | null | undefined): T[] {
  if (!assessments?.length) return []
  return assessments.filter(item => item.assessmentState === 'needs_practice')
}

/**
 * 最近一条评价：后端已按 `occurred_at DESC, id DESC` 返回，直接取首条。
 * 不在前端按字符串重排，避免小数秒/时区格式差异导致误判。
 */
export function latestEvidence(item: KnowledgeAssessmentLike | null | undefined): EvidenceItem | null {
  const evidence = item?.evidence
  return evidence && evidence.length > 0 ? evidence[0]! : null
}

/** 复盘入口：指向最近评价对应的作业与反馈；无评价时返回 null（安全降级）。 */
export function reviewTarget(item: KnowledgeAssessmentLike | null | undefined): ReviewTarget | null {
  const latest = latestEvidence(item)
  if (!latest?.assignmentId || !latest?.feedbackId) return null
  return { assignmentId: latest.assignmentId, feedbackId: latest.feedbackId }
}

/** 判题证据入口：携带知识点筛选与返回课程上下文。 */
export function evidenceQuery(item: KnowledgeAssessmentLike | null | undefined, offeringId: string): EvidenceQuery | null {
  if (!item?.knowledgePointId) return null
  const query: EvidenceQuery = { knowledgePointId: item.knowledgePointId }
  if (offeringId) query['returnOfferingId'] = offeringId
  return query
}

/** 需要巩固区域是否应显示（个人自测课程不套用教师评价语义）。 */
export function shouldShowNeedsPractice(isSelfStudy: boolean, assessments: readonly KnowledgeAssessmentLike[] | null | undefined): boolean {
  return !isSelfStudy && selectNeedsPractice(assessments).length > 0
}