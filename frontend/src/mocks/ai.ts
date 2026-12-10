import type { AiCapabilitiesDTO, AiConversationDTO, AiMessageDTO, AiRequestDTO, AiScopeRef } from '../api/ai'
import { P1B_IDS } from './assignments'
import { P1A_IDS } from './constants'
import { fail, guard, invalid, missing, ok, pageWindow, paginate, searchParams, segment } from './envelope'
import { randomUUID } from './random'
import type { MockHandler, MockRequestContext } from './types'

interface StoredConversation {
  dto: AiConversationDTO
  messages: AiMessageDTO[]
  nextSequence: number
}
interface StoredRequest {
  dto: AiRequestDTO
  conversationRef: string
  content: string
  polls: number
}

const conversations = new Map<string, StoredConversation>()
const requests = new Map<string, StoredRequest>()
const fixtureTime = '2026-10-14T02:00:00Z'
const assignmentRef = `legacy:${P1B_IDS.assignmentWeb}`

function sameScope(a: AiScopeRef, b: AiScopeRef): boolean {
  return a.scopeType === b.scopeType && (a.objectId ?? null) === (b.objectId ?? null) && (a.offeringId ?? null) === (b.offeringId ?? null)
}

function readScope(context: MockRequestContext): AiScopeRef | null {
  const params = searchParams(context)
  const scopeType = params.get('scopeType')
  const allowed = ['studentChat', 'studentHome', 'courseOffering', 'courseChapter', 'courseResource', 'assignmentWork', 'publishedReview', 'studentRecords', 'studentRecordsSummary', 'teacherOfferingAnalytics']
  if (scopeType === null || !allowed.includes(scopeType)) return null
  return { scopeType, objectId: params.get('objectId'), offeringId: params.get('offeringId') } as AiScopeRef
}

function advance(request: StoredRequest): void {
  if (request.dto.status === 'completed' || request.dto.status === 'fallback' || request.dto.status === 'failed') return
  request.polls += 1
  if (request.polls === 1) { request.dto.status = 'running'; return }
  const conversation = conversations.get(request.conversationRef)
  const content = '你已经描述了现象和尝试。下一步先缩小范围：只保留触发问题的必要元素，再逐项恢复，找出第一次出现异常的改动。你准备先检查哪一项？'
  request.dto.status = 'completed'
  request.dto.completedAt = new Date().toISOString()
  request.dto.result = {
    content,
    citations: conversation?.dto.scopeRef.scopeType === 'studentChat' ? [] : [{ resourceId: P1A_IDS.resourceWeb, title: 'CSS 尺寸约束与溢出' }],
    contentUnavailableReason: null,
    mode: 'guided_question',
    hintLevel: 1,
    policyVersion: 1,
    generationPolicyVersion: 1,
    nextAction: 'try_and_report',
  }
  if (conversation !== undefined) {
    conversation.messages.push({ id: randomUUID(), requestRef: request.dto.requestRef, sequence: conversation.nextSequence++, role: 'assistant', content, createdAt: request.dto.completedAt, mode: 'guided_question', hintLevel: 1, policyVersion: 1, contentUnavailableReason: null, citations: request.dto.result.citations })
    conversation.dto.pendingRequestRef = null
    conversation.dto.lastMessageAt = request.dto.completedAt
  }
}

function body(context: MockRequestContext): Record<string, unknown> {
  return context.bodyJson !== null && typeof context.bodyJson === 'object' ? context.bodyJson as Record<string, unknown> : {}
}

export function resetMockAiState(): void {
  conversations.clear()
  requests.clear()
  const seeded: StoredConversation = {
    dto: { conversationRef: assignmentRef, scopeRef: { scopeType: 'assignmentWork', objectId: P1B_IDS.assignmentWeb }, createdAt: fixtureTime, status: 'active', pendingRequestRef: null, lastMessageAt: fixtureTime },
    nextSequence: 3,
    messages: [
      { id: randomUUID(), requestRef: 'legacy:seeded-request', sequence: 1, role: 'user', content: '窄屏时菜单溢出，应该检查哪里？', createdAt: fixtureTime, mode: null, hintLevel: null, policyVersion: null, contentUnavailableReason: null, citations: [] },
      { id: randomUUID(), requestRef: 'legacy:seeded-request', sequence: 2, role: 'assistant', content: '先观察溢出发生的具体断点，再检查容器的宽度约束与子项的 min-width。你注意到溢出从哪个宽度开始了吗？', createdAt: fixtureTime, mode: 'guided_question', hintLevel: 1, policyVersion: 1, contentUnavailableReason: null, citations: [{ resourceId: P1A_IDS.resourceWeb, title: 'CSS 尺寸约束与溢出' }] },
    ],
  }
  conversations.set(assignmentRef, seeded)
}

export const aiHandlers: Record<string, MockHandler> = {
  getAiCapabilities(context) {
    const denied = guard(context, ['student', 'teacher'])
    if (denied) return denied
    const scope = readScope(context)
    if (scope === null) return invalid(context, '作用域无效。')
    const open = scope.scopeType === 'assignmentWork' && scope.objectId === P1B_IDS.assignmentWeb
    const general = scope.scopeType === 'studentChat'
    if (general) {
      const roleError = guard(context, ['student'])
      if (roleError) return roleError
    }
    const historical = scope.scopeType === 'publishedReview'
    const data: AiCapabilitiesDTO = {
      scopeRef: scope,
      enabled: open || general,
      historyAvailable: general || open || historical,
      allowedActions: open ? ['ask', 'concept', 'next_hint'] : general ? ['ask'] : [],
      maxHintLevel: open ? 3 : null,
      // The seeded conversation already delivered one hint; mock replies never go deeper than level 1.
      highestDeliveredHintLevel: open ? 1 : null,
      requireAttemptFromLevel: open ? 2 : null,
      hintQuotaExhausted: open ? false : null,
      boundaryText: open
        ? '引导模式：只解释概念、指出排查方向并提出引导问题，不提供完整可提交实现。'
        : general ? '只使用你输入的问题和本次对话记录。' : historical ? '当前场景仅提供历史记录，不生成新的回答。' : '当前场景尚未开放 AI 辅导。',
    }
    return ok(context, data)
  },
  listAiConversations(context) {
    const denied = guard(context, ['student', 'teacher'])
    if (denied) return denied
    const scope = readScope(context)
    const window = pageWindow(searchParams(context))
    if (scope === null || window === null) return invalid(context)
    return ok(context, paginate([...conversations.values()].map(item => item.dto).filter(item => sameScope(item.scopeRef, scope)), window))
  },
  createAiConversation(context) {
    const denied = guard(context, ['student'])
    if (denied) return denied
    const payload = body(context)['scopeRef'] as AiScopeRef | undefined
    if (payload === undefined || !['assignmentWork', 'studentChat'].includes(payload.scopeType)) return fail(context, 403, 'AI_DISABLED', '当前场景尚未开放新对话。')
    const conversationRef = `general:${randomUUID()}`
    const dto: AiConversationDTO = { conversationRef, scopeRef: payload, createdAt: new Date().toISOString(), status: 'active', pendingRequestRef: null, lastMessageAt: null }
    conversations.set(conversationRef, { dto, messages: [], nextSequence: 1 })
    return ok(context, dto)
  },
  listAiMessages(context) {
    const denied = guard(context, ['student', 'teacher'])
    if (denied) return denied
    const conversationRef = decodeURIComponent(segment(context, 4))
    const conversation = conversations.get(conversationRef)
    const window = pageWindow(searchParams(context))
    if (conversation === undefined) return missing(context)
    if (window === null) return invalid(context)
    return ok(context, paginate(conversation.messages, window))
  },
  sendAiMessage(context) {
    const denied = guard(context, ['student'])
    if (denied) return denied
    const conversationRef = decodeURIComponent(segment(context, 4))
    const conversation = conversations.get(conversationRef)
    if (conversation === undefined) return missing(context)
    if (conversation.dto.pendingRequestRef !== null) return fail(context, 409, 'AI_REQUEST_IN_PROGRESS', '已有请求正在处理。')
    const payload = body(context)
    const message = typeof payload['message'] === 'string' ? payload['message'] : ''
    if (payload['action'] === 'ask' && message.trim() === '') return invalid(context, '请输入问题。')
    const requestRef = `general:${randomUUID()}`
    const createdAt = new Date().toISOString()
    conversation.messages.push({ id: randomUUID(), requestRef, sequence: conversation.nextSequence++, role: 'user', content: message, createdAt, mode: null, hintLevel: null, policyVersion: null, contentUnavailableReason: null, citations: [] })
    const dto: AiRequestDTO = { requestRef, conversationRef, status: 'queued', result: null, error: null, createdAt, completedAt: null }
    requests.set(requestRef, { dto, conversationRef, content: message, polls: 0 })
    conversation.dto.pendingRequestRef = requestRef
    conversation.dto.lastMessageAt = createdAt
    return ok(context, { requestRef, status: 'queued' }, 202)
  },
  getAiRequest(context) {
    const denied = guard(context, ['student', 'teacher'])
    if (denied) return denied
    const requestRef = decodeURIComponent(segment(context, 4))
    const request = requests.get(requestRef)
    if (request === undefined) return missing(context)
    advance(request)
    return ok(context, request.dto)
  },
}
