import { computed, onScopeDispose, reactive, ref, shallowRef, watch } from 'vue'
import { defineStore } from 'pinia'
import { aiApi } from '../../api'
import type {
  AiAction,
  AiCapabilitiesDTO,
  AiConversationDTO,
  AiMessageDTO,
  AiRequestDTO,
  AiScopeRef,
} from '../../api/ai'
import { ApiError, TransportError } from '../../api/client'
import { useAuthStore } from '../../stores/auth'

const MESSAGE_PAGE_SIZE = 20
const CONVERSATION_PAGE_SIZE = 20

export type { AiAction } from '../../api/ai'

export interface AiWorkspaceBridge {
  label: string
  prepare: () => Promise<number>
  selectedCode: () => string
  resumeEditing: () => void
}

export interface AiPageContext {
  scopeRef: AiScopeRef
  title: string
  description?: string
  citationOfferingId?: string
  helpAssignmentId?: string
  hasTeacher?: boolean
  workspace?: AiWorkspaceBridge
  inline?: boolean
}

export interface AiDraft {
  message: string
  messageIsPreset: boolean
  attempt: string
  includeWorkspace: boolean
  action: AiAction
}

export interface AiCitation {
  resourceId: string
  title: string
}

interface UncertainSend {
  id: symbol
  conversationRef: string
  draftKey: string
  submitted: AiDraft
  beforeSequence: number
  inFlight: boolean
}

function blankDraft(): AiDraft {
  return { message: '', messageIsPreset: false, attempt: '', includeWorkspace: false, action: 'ask' }
}

export function aiScopeKey(scope: AiScopeRef | null): string {
  return scope === null ? '' : JSON.stringify([scope.scopeType, scope.objectId ?? null, scope.offeringId ?? null])
}

function detailsRecord(error: ApiError): Record<string, unknown> {
  return error.errorDetails !== null && typeof error.errorDetails === 'object'
    ? error.errorDetails as Record<string, unknown>
    : {}
}

function uncertainResponse(error: unknown): boolean {
  return error instanceof TransportError || (error instanceof ApiError && error.status >= 500)
}

export function aiErrorMessage(error: unknown): { message: string; requestId: string | null } {
  if (error instanceof ApiError) {
    const suffix = error.requestId ? `（请求 ${error.requestId}）` : ''
    const retry = error.retryAfterSeconds && error.retryAfterSeconds > 0
      ? ` 请约 ${error.retryAfterSeconds} 秒后重试。`
      : ''
    return { message: error.message + retry + suffix, requestId: error.requestId }
  }
  if (error instanceof TransportError) return { message: error.message, requestId: null }
  if (error instanceof Error) return { message: error.message, requestId: null }
  return { message: '服务暂不可用，请稍后重试。', requestId: null }
}

export const useAiStore = defineStore('ai', () => {
  const auth = useAuthStore()
  const api = aiApi()
  const studentChatEnabled = ref(false)
  const pageContext = shallowRef<AiPageContext | null>(null)
  const studentChat: AiPageContext = {
    scopeRef: { scopeType: 'studentChat' },
    title: '通用学习对话',
    description: '可以在其他学生页面继续这段对话。',
  }
  const context = shallowRef<AiPageContext | null>(null)
  const open = ref(false)
  const expanded = ref(false)
  watch(open, value => { if (!value) expanded.value = false }, { flush: 'sync' })
  const loadingCapabilities = ref(false)
  const loadingConversations = ref(false)
  const loadingMessages = ref(false)
  const loadingEarlier = ref(false)
  const threadError = ref(false)
  const creatingConversation = ref(false)
  const sending = ref(false)
  const capabilities = shallowRef<AiCapabilitiesDTO | null>(null)
  const conversations = shallowRef<AiConversationDTO[]>([])
  const activeConversationRef = ref<string | null>(null)
  const messages = shallowRef<AiMessageDTO[]>([])
  const messagePage = ref(1)
  const hasEarlierMessages = ref(false)
  const pendingRequest = shallowRef<AiRequestDTO | null>(null)
  const followedRequest = shallowRef<{ requestRef: string; conversationRef: string | null } | null>(null)
  const polling = ref(false)
  const error = ref<string | null>(null)
  const notice = ref<string | null>(null)
  const attemptRequired = ref(false)
  const uncertainSends = reactive(new Map<string, UncertainSend>())
  const rememberedRequests = new Map<string, { requestRef: string; conversationRef: string | null }>()
  const recoveringUnknown = ref(false)
  const drafts = reactive(new Map<string, AiDraft>())
  const selectedConversations = reactive(new Map<string, string>())
  const citations = shallowRef<AiCitation[]>([])
  let generation = 0
  let identityGeneration = 0
  let threadGeneration = 0
  let capabilityRead: AbortController | null = null
  let conversationRead: AbortController | null = null
  let threadRead: AbortController | null = null
  let earlierRead: AbortController | null = null
  let pollRead: AbortController | null = null
  let recoveryRead: AbortController | null = null
  let panelPaused = false
  let pollTimer: ReturnType<typeof setTimeout> | null = null
  let pollDelay = 1000
  let pollGeneration = 0

  const scopeKey = computed(() => aiScopeKey(context.value?.scopeRef ?? null))
  const scopeLabel = computed(() => context.value?.title ?? '当前页面')
  const enabled = computed(() => capabilities.value?.enabled === true)
  const historyAvailable = computed(() => capabilities.value?.historyAvailable === true)
  const readOnly = computed(() => capabilities.value !== null && historyAvailable.value && !enabled.value)
  const unavailable = computed(() => capabilities.value !== null && !historyAvailable.value)
  const ready = computed(() => capabilities.value !== null && historyAvailable.value)
  const activeConversation = computed(() => conversations.value.find(item => item.conversationRef === activeConversationRef.value) ?? null)
  const requestPending = computed(() => followedRequest.value !== null || pendingRequest.value?.status === 'queued' || pendingRequest.value?.status === 'running')
  const allowedActions = computed(() => capabilities.value?.allowedActions ?? [])
  const unknownSend = computed(() => uncertainSends.has(scopeKey.value))
  const unknownInFlight = computed(() => uncertainSends.get(scopeKey.value)?.inFlight === true)
  const effectiveAction = computed<AiAction | null>(() => {
    const chosen = activeDraft.value?.action
    return chosen && allowedActions.value.includes(chosen) ? chosen : allowedActions.value[0] ?? null
  })
  const hasDraft = computed(() => {
    const draft = activeDraft.value
    return draft !== null && (draft.message.trim() !== '' || draft.attempt.trim() !== '' || draft.includeWorkspace)
  })

  function stopPolling(): void {
    pollGeneration += 1
    pollRead?.abort()
    pollRead = null
    if (pollTimer !== null) clearTimeout(pollTimer)
    pollTimer = null
    pollDelay = 1000
    polling.value = false
  }

  function clearMessages(): void {
    threadGeneration += 1
    attemptRequired.value = false
    threadRead?.abort()
    earlierRead?.abort()
    threadRead = earlierRead = null
    loadingMessages.value = false
    loadingEarlier.value = false
    threadError.value = false
    messages.value = []
    messagePage.value = 1
    hasEarlierMessages.value = false
    citations.value = []
  }

  function clearThread(): void {
    clearMessages()
    activeConversationRef.value = null
    pendingRequest.value = null
    followedRequest.value = null
    stopPolling()
  }

  function cancelScopeReads(): void {
    capabilityRead?.abort()
    conversationRead?.abort()
    recoveryRead?.abort()
    capabilityRead = conversationRead = recoveryRead = null
    loadingCapabilities.value = false
    loadingConversations.value = false
    recoveringUnknown.value = false
  }

  function resetMemory(): void {
    generation += 1
    identityGeneration += 1
    cancelScopeReads()
    clearThread()
    drafts.clear()
    selectedConversations.clear()
    capabilities.value = null
    conversations.value = []
    loadingCapabilities.value = false
    loadingConversations.value = false
    loadingMessages.value = false
    loadingEarlier.value = false
    sending.value = false
    creatingConversation.value = false
    error.value = null
    notice.value = null
    uncertainSends.clear()
    rememberedRequests.clear()
    attemptRequired.value = false
  }

  const canChoosePage = computed(() => studentChatEnabled.value && pageContext.value !== null
    && !pageContext.value.inline && pageContext.value.scopeRef.scopeType !== 'assignmentWork')

  function useGeneralChat(): void {
    if (studentChatEnabled.value && pageContext.value?.scopeRef.scopeType !== 'assignmentWork' && !pageContext.value?.inline) setContext(studentChat)
  }

  function usePageChat(): void {
    if (canChoosePage.value && pageContext.value) setContext(pageContext.value)
  }

  function configureStudentChat(enabled: boolean): void {
    studentChatEnabled.value = enabled
    if (enabled) useGeneralChat()
    else if (context.value === studentChat) clearContext()
  }

  function registerPage(next: AiPageContext): void {
    const keepSelection = pageContext.value !== null && context.value === pageContext.value
      && aiScopeKey(next.scopeRef) === scopeKey.value
    pageContext.value = next
    if (!studentChatEnabled.value || next.inline || next.scopeRef.scopeType === 'assignmentWork' || keepSelection) setContext(next)
    else useGeneralChat()
  }

  function removePage(previous: AiPageContext): void {
    if (pageContext.value !== previous) return
    pageContext.value = null
    if (studentChatEnabled.value) useGeneralChat()
    else clearContext()
  }

  function resetSession(): void {
    pageContext.value = null
    studentChatEnabled.value = false
    resetMemory()
    context.value = null
    open.value = false
  }

  function setContext(next: AiPageContext): void {
    const previousKey = scopeKey.value
    const nextKey = aiScopeKey(next.scopeRef)
    context.value = next
    if (previousKey !== nextKey) {
      generation += 1
      cancelScopeReads()
      clearThread()
      followedRequest.value = rememberedRequests.get(nextKey) ?? null
      capabilities.value = null
      conversations.value = []
      loadingCapabilities.value = false
      loadingConversations.value = false
      sending.value = false
      creatingConversation.value = false
      error.value = null
      notice.value = null
      attemptRequired.value = false
      panelPaused = false
      if (next.scopeRef.scopeType !== 'studentChat' || open.value) void loadCapabilities()
    } else if (next.inline && panelPaused) {
      panelPaused = false
      void loadCapabilities()
    }
  }

  function clearContext(): void {
    if (context.value === null) return
    context.value = null
    generation += 1
    cancelScopeReads()
    clearThread()
    capabilities.value = null
    conversations.value = []
    open.value = false
    error.value = null
    notice.value = null
    attemptRequired.value = false
  }

  function openPanel(): void {
    if (context.value === null || open.value) return
    open.value = true
    panelPaused = false
    if (!loadingCapabilities.value) void loadCapabilities()
  }
  function closePanel(): void {
    open.value = false
    panelPaused = true
    stopPolling()
    citations.value = []
  }
  function toggleExpanded(): void {
    if (open.value && !context.value?.inline) expanded.value = !expanded.value
  }

  function setError(cause: unknown): void {
    const formatted = aiErrorMessage(cause)
    error.value = formatted.message
  }

  async function loadCapabilities(): Promise<boolean> {
    const current = context.value
    const currentGeneration = generation
    const currentScope = scopeKey.value
    if (current === null) return false
    capabilityRead?.abort()
    const controller = new AbortController()
    capabilityRead = controller
    loadingCapabilities.value = true
    error.value = null
    try {
      const result = await api.getCapabilities(current.scopeRef, { signal: controller.signal })
      if (controller.signal.aborted || generation !== currentGeneration || scopeKey.value !== currentScope) return false
      capabilities.value = result.data
      if (result.data.historyAvailable) {
        if (followedRequest.value === null) followedRequest.value = rememberedRequests.get(currentScope) ?? null
        return await loadConversations(true)
      }
      rememberedRequests.delete(currentScope)
      conversationRead?.abort()
      clearThread()
      conversations.value = []
      loadingConversations.value = false
      return true
    } catch (cause) {
      if (controller.signal.aborted || generation !== currentGeneration || scopeKey.value !== currentScope) return false
      capabilities.value = null
      conversationRead?.abort()
      clearThread()
      conversations.value = []
      loadingConversations.value = false
      setError(cause)
      return false
    } finally {
      if (capabilityRead === controller) {
        capabilityRead = null
        loadingCapabilities.value = false
      }
    }
  }

  /** Silent re-read after a delivered reply or a server-side gate: keeps level and budget state current without the loading state. */
  async function refreshCapabilities(): Promise<void> {
    const current = context.value
    const currentGeneration = generation
    const currentScope = scopeKey.value
    if (current === null || capabilities.value === null) return
    try {
      const result = await api.getCapabilities(current.scopeRef)
      if (generation !== currentGeneration || scopeKey.value !== currentScope) return
      capabilities.value = result.data
    } catch {
      // Keep the last known capabilities; the server still decides when sending.
    }
  }

  async function loadConversations(refreshActive = false): Promise<boolean> {
    const current = context.value
    const currentGeneration = generation
    const currentScope = scopeKey.value
    if (current === null || historyAvailable.value !== true) return false
    conversationRead?.abort()
    const controller = new AbortController()
    conversationRead = controller
    loadingConversations.value = true
    try {
      const result = await api.listConversations(current.scopeRef, { page: 1, pageSize: CONVERSATION_PAGE_SIZE }, { signal: controller.signal })
      if (controller.signal.aborted || generation !== currentGeneration || scopeKey.value !== currentScope || historyAvailable.value !== true) return false
      conversations.value = result.data.items
      const selected = selectedConversations.get(scopeKey.value)
      const active = activeConversationRef.value
      const nextRef = conversations.value.some(item => item.conversationRef === active)
        ? active
        : conversations.value.find(item => item.conversationRef === selected)?.conversationRef
          ?? conversations.value.find(item => item.status === 'active')?.conversationRef
          ?? conversations.value[0]?.conversationRef
          ?? null
      let threadOk = true
      if (nextRef !== null && nextRef !== active) {
        threadOk = await selectConversation(nextRef)
      } else if (nextRef !== null && refreshActive) {
        threadOk = await refreshMessages()
      } else if (nextRef === null && active !== null) {
        clearMessages()
        activeConversationRef.value = null
      }
      if (controller.signal.aborted || generation !== currentGeneration || scopeKey.value !== currentScope || historyAvailable.value !== true) return false
      const pending = conversations.value.find(item => item.pendingRequestRef !== null)
      if (pending?.pendingRequestRef && followedRequest.value === null) {
        followRequest(pending.pendingRequestRef, pending.conversationRef)
      } else {
        resumePending()
      }
      return threadOk
    } catch (cause) {
      if (!controller.signal.aborted && generation === currentGeneration && scopeKey.value === currentScope) {
        if (cause instanceof ApiError && [401, 403, 404].includes(cause.status)) {
          rememberedRequests.delete(currentScope)
          capabilities.value = null
          conversations.value = []
          clearThread()
        }
        setError(cause)
      }
      return false
    } finally {
      if (conversationRead === controller) {
        conversationRead = null
        loadingConversations.value = false
      }
    }
  }

  async function selectConversation(conversationRef: string): Promise<boolean> {
    if (!conversations.value.some(item => item.conversationRef === conversationRef)) return false
    clearMessages()
    activeConversationRef.value = conversationRef
    selectedConversations.set(scopeKey.value, conversationRef)
    error.value = null
    notice.value = null
    const currentGeneration = generation
    const loaded = await refreshMessages()
    if (generation !== currentGeneration || activeConversationRef.value !== conversationRef) return false
    const pending = conversations.value.find(item => item.pendingRequestRef !== null)
    if (pending?.pendingRequestRef && followedRequest.value === null) followRequest(pending.pendingRequestRef, pending.conversationRef)
    else resumePending()
    return loaded
  }

  async function fetchTail(conversationRef: string, signal: AbortSignal): Promise<{ items: AiMessageDTO[]; lastPage: number }> {
    const first = await api.listMessages(conversationRef, { page: 1, pageSize: MESSAGE_PAGE_SIZE }, { signal })
    const lastPage = Math.max(1, Math.ceil(first.data.total / MESSAGE_PAGE_SIZE))
    signal.throwIfAborted()
    const tail = lastPage === 1 ? first : await api.listMessages(conversationRef, { page: lastPage, pageSize: MESSAGE_PAGE_SIZE }, { signal })
    signal.throwIfAborted()
    return { items: tail.data.items, lastPage }
  }

  async function fetchAfter(conversationRef: string, beforeSequence: number, signal: AbortSignal): Promise<{ items: AiMessageDTO[]; lastPage: number; after: AiMessageDTO[] }> {
    const tail = await fetchTail(conversationRef, signal)
    const after = [...tail.items.filter(item => item.sequence > beforeSequence)]
    // A request's user message and reply can straddle a page boundary.
    // Read backwards until the original sequence is covered, not merely the last page.
    let page = tail.lastPage
    let earliest = tail.items[0]?.sequence ?? Infinity
    while (page > 1 && earliest > beforeSequence) {
      signal.throwIfAborted()
      const previous = await api.listMessages(conversationRef, { page: --page, pageSize: MESSAGE_PAGE_SIZE }, { signal })
      signal.throwIfAborted()
      after.unshift(...previous.data.items.filter(item => item.sequence > beforeSequence))
      earliest = previous.data.items[0]?.sequence ?? Infinity
    }
    return { ...tail, after }
  }

  async function loadEarlierMessages(): Promise<void> {
    const conversationRef = activeConversationRef.value
    if (conversationRef === null || loadingEarlier.value || !hasEarlierMessages.value) return
    const currentThread = threadGeneration
    const currentGeneration = generation
    const targetPage = messagePage.value - 1
    earlierRead?.abort()
    const controller = new AbortController()
    earlierRead = controller
    loadingEarlier.value = true
    try {
      const result = await api.listMessages(conversationRef, { page: targetPage, pageSize: MESSAGE_PAGE_SIZE }, { signal: controller.signal })
      if (controller.signal.aborted || threadGeneration !== currentThread || activeConversationRef.value !== conversationRef) return
      const merged = new Map(messages.value.map(item => [item.id, item]))
      for (const item of result.data.items) merged.set(item.id, item)
      messages.value = [...merged.values()].sort((a, b) => a.sequence - b.sequence)
      messagePage.value = targetPage
      hasEarlierMessages.value = targetPage > 1
    } catch (cause) {
      if (!controller.signal.aborted && generation === currentGeneration && threadGeneration === currentThread) setError(cause)
    } finally {
      if (earlierRead === controller) {
        earlierRead = null
        loadingEarlier.value = false
      }
    }
  }

  async function refreshMessages(): Promise<boolean> {
    const conversationRef = activeConversationRef.value
    if (conversationRef === null) return false
    const currentThread = ++threadGeneration
    threadRead?.abort()
    earlierRead?.abort()
    earlierRead = null
    loadingEarlier.value = false
    const controller = new AbortController()
    threadRead = controller
    loadingMessages.value = true
    threadError.value = false
    try {
      const tail = await fetchTail(conversationRef, controller.signal)
      if (controller.signal.aborted || threadGeneration !== currentThread || activeConversationRef.value !== conversationRef) return false
      messages.value = tail.items
      messagePage.value = tail.lastPage
      hasEarlierMessages.value = tail.lastPage > 1
      return true
    } catch (cause) {
      if (!controller.signal.aborted && threadGeneration === currentThread) {
        messages.value = []
        hasEarlierMessages.value = false
        threadError.value = true
        setError(cause)
      }
      return false
    } finally {
      if (threadRead === controller) {
        threadRead = null
        loadingMessages.value = false
      }
    }
  }

  async function createConversation(): Promise<string | null> {
    const current = context.value
    const currentGeneration = generation
    const currentScope = scopeKey.value
    if (current === null || enabled.value !== true || creatingConversation.value || requestPending.value || unknownSend.value) return null
    creatingConversation.value = true
    error.value = null
    try {
      const token = await auth.ensureCsrfToken()
      if (generation !== currentGeneration || scopeKey.value !== currentScope) return null
      const result = await api.createConversation(current.scopeRef, { csrfToken: token })
      if (generation !== currentGeneration || scopeKey.value !== currentScope) return null
      conversations.value = [result.data, ...conversations.value.filter(item => item.conversationRef !== result.data.conversationRef)]
      clearMessages()
      selectedConversations.set(scopeKey.value, result.data.conversationRef)
      activeConversationRef.value = result.data.conversationRef
      return result.data.conversationRef
    } catch (cause) {
      if (generation !== currentGeneration || scopeKey.value !== currentScope) return null
      if (cause instanceof ApiError && cause.status === 403 && cause.code === 'CSRF_INVALID') {
        const message = await auth.recoverCsrfFailure(cause.requestId)
        if (generation === currentGeneration && scopeKey.value === currentScope) error.value = message
        return null
      }
      setError(cause)
      return null
    } finally {
      if (generation === currentGeneration && scopeKey.value === currentScope) creatingConversation.value = false
    }
  }

  function followRequest(requestRef: string, conversationRef: string | null, initiatedSend = false): void {
    stopPolling()
    pendingRequest.value = null
    followedRequest.value = { requestRef, conversationRef }
    rememberedRequests.set(scopeKey.value, { requestRef, conversationRef })
    if (conversationRef !== null) {
      conversations.value = conversations.value.map(item => item.conversationRef === conversationRef ? { ...item, pendingRequestRef: requestRef } : item)
    }
    pollDelay = 1000
    resumePending(initiatedSend)
  }

  function resumePending(initiatedSend = false): void {
    const request = followedRequest.value
    if (request === null || polling.value || panelPaused || (!initiatedSend && !open.value && !context.value?.inline)) return
    pollDelay = 1000
    void pollRequest(request.requestRef, request.conversationRef)
  }

  async function pollRequest(requestRef: string, knownConversationRef: string | null): Promise<void> {
    const currentGeneration = generation
    const currentScope = scopeKey.value
    const currentPoll = pollGeneration
    const controller = new AbortController()
    pollRead = controller
    polling.value = true
    try {
      const result = await api.getRequest(requestRef, { signal: controller.signal })
      if (controller.signal.aborted || generation !== currentGeneration || scopeKey.value !== currentScope || pollGeneration !== currentPoll) return
      const conversationRef = result.data.conversationRef || knownConversationRef
      pendingRequest.value = result.data
      followedRequest.value = { requestRef, conversationRef }
      rememberedRequests.set(currentScope, { requestRef, conversationRef })
      if (conversationRef !== null) {
        if (!conversations.value.some(item => item.conversationRef === conversationRef)) {
          await loadConversations()
          if (generation !== currentGeneration || scopeKey.value !== currentScope || pollGeneration !== currentPoll) return
        }
        conversations.value = conversations.value.map(item => item.conversationRef === conversationRef
          ? { ...item, pendingRequestRef: result.data.status === 'queued' || result.data.status === 'running' ? requestRef : null }
          : item)
      }
      if (result.data.status === 'queued' || result.data.status === 'running') {
        pollTimer = setTimeout(() => { void pollRequest(requestRef, conversationRef) }, pollDelay)
        pollDelay = Math.min(5000, pollDelay + 1000)
        return
      }
      followedRequest.value = null
      if (rememberedRequests.get(currentScope)?.requestRef === requestRef) rememberedRequests.delete(currentScope)
      stopPolling()
      if (result.data.status === 'failed') {
        const formatted = result.data.error
        error.value = (conversationRef !== activeConversationRef.value ? '另一会话：' : '') + (formatted?.message ?? '这次请求未能完成，请稍后重试。')
      } else {
        notice.value = (conversationRef !== activeConversationRef.value ? '另一会话：' : '') + (result.data.status === 'fallback'
          ? '未能生成完整回答，已显示可用的引导内容。'
          : '回答已更新。')
      }
      if (conversationRef !== null && conversationRef === activeConversationRef.value) await refreshMessages()
      await refreshCapabilities()
    } catch (cause) {
      if (controller.signal.aborted || generation !== currentGeneration || scopeKey.value !== currentScope || pollGeneration !== currentPoll) return
      stopPolling()
      if (cause instanceof ApiError && [401, 403, 404].includes(cause.status)) {
        rememberedRequests.delete(currentScope)
        capabilities.value = null
        conversations.value = []
        clearThread()
      }
      setError(cause)
    } finally {
      if (pollRead === controller) pollRead = null
    }
  }

  function ensureDraft(): AiDraft {
    const key = `${scopeKey.value}:${activeConversationRef.value ?? 'new'}`
    let draft = drafts.get(key)
    if (draft === undefined) {
      draft = reactive(blankDraft())
      drafts.set(key, draft)
    }
    return draft
  }

  const activeDraft = computed(() => drafts.get(`${scopeKey.value}:${activeConversationRef.value ?? 'new'}`) ?? null)
  const workspaceUnavailable = computed(() => activeDraft.value?.includeWorkspace === true && !context.value?.workspace)

  function setDraft(patch: Partial<AiDraft>): void {
    const draft = ensureDraft()
    // A server-side attempt request applies to the rejected action and its attachment.
    if ((patch.action !== undefined && patch.action !== draft.action)
      || (patch.includeWorkspace !== undefined && patch.includeWorkspace !== draft.includeWorkspace)) {
      attemptRequired.value = false
    }
    // An edit transfers ownership of the text to the student, even if it matches a preset.
    if (patch.message !== undefined) draft.messageIsPreset = false
    Object.assign(draft, patch)
  }

  function clearDraft(key = `${scopeKey.value}:${activeConversationRef.value ?? 'new'}`): void {
    const draft = drafts.get(key)
    if (draft !== undefined) Object.assign(draft, blankDraft())
  }

  function clearSubmittedDraft(key: string, submitted: AiDraft): void {
    const current = drafts.get(key)
    if (current && current.message === submitted.message && current.attempt === submitted.attempt
      && current.action === submitted.action && current.includeWorkspace === submitted.includeWorkspace) clearDraft(key)
  }

  async function send(): Promise<boolean> {
    const current = context.value
    const currentGeneration = generation
    const currentIdentity = identityGeneration
    const currentScope = scopeKey.value
    if (current === null || enabled.value !== true || sending.value || requestPending.value || unknownSend.value
      || creatingConversation.value || loadingCapabilities.value || loadingConversations.value || loadingMessages.value || threadError.value
      || activeConversation.value?.status === 'closed') return false
    const action = effectiveAction.value
    if (action === null) return false
    const draft = ensureDraft()
    const submitted = { ...draft }
    let draftKey = `${currentScope}:${activeConversationRef.value ?? 'new'}`
    if (action === 'ask' && submitted.message.trim() === '') {
      error.value = '请先输入你的问题。'
      return false
    }
    if (workspaceUnavailable.value) return false
    if (submitted.includeWorkspace && submitted.attempt.trim() === '') {
      attemptRequired.value = true
      return false
    }
    sending.value = true
    error.value = null
    notice.value = null
    attemptRequired.value = false
    let conversationRef = activeConversationRef.value
    let workspaceRevision: number | null = null
    let uncertain: UncertainSend | null = null
    try {
      if (conversationRef === null) {
        conversationRef = await createConversation()
        if (conversationRef === null) return false
        if (generation !== currentGeneration || scopeKey.value !== currentScope) return false
        const newKey = `${currentScope}:${conversationRef}`
        drafts.set(newKey, { ...submitted })
        drafts.delete(draftKey)
        draftKey = newKey
      }
      // A draft follows its assignment across pages, but the editable workspace does not.
      // The page can change during conversation creation, saving or CSRF renewal.
      if (submitted.includeWorkspace) {
        if (!current.workspace || context.value?.workspace?.prepare !== current.workspace.prepare) return false
        workspaceRevision = await current.workspace.prepare()
        if (generation !== currentGeneration || scopeKey.value !== currentScope || activeConversationRef.value !== conversationRef) return false
        if (!Number.isInteger(workspaceRevision) || workspaceRevision < 1) {
          error.value = '工作区尚未保存，请返回编辑器确认。'
          return false
        }
      }
      const token = await auth.ensureCsrfToken()
      if (generation !== currentGeneration || scopeKey.value !== currentScope || activeConversationRef.value !== conversationRef) return false
      if (submitted.includeWorkspace && context.value?.workspace?.prepare !== current.workspace?.prepare) return false
      // The action shown in the composer and the action submitted share the same decision.
      if (!enabled.value || !allowedActions.value.includes(action)) {
        error.value = '当前允许的辅导方式已变化，请确认后重新发送。'
        return false
      }
      uncertain = { id: Symbol(), conversationRef, draftKey, submitted, beforeSequence: messages.value.at(-1)?.sequence ?? 0, inFlight: true }
      uncertainSends.set(currentScope, uncertain)
      const result = await api.sendMessage(conversationRef, {
        action,
        message: submitted.message.trim(),
        studentAttempt: current.scopeRef.scopeType === 'assignmentWork' ? submitted.attempt.trim() || null : null,
        workspaceRevision,
      }, { csrfToken: token })
      if (identityGeneration === currentIdentity && uncertainSends.get(currentScope)?.id === uncertain.id) {
        rememberedRequests.set(currentScope, { requestRef: result.data.requestRef, conversationRef })
        uncertainSends.delete(currentScope)
        clearSubmittedDraft(draftKey, submitted)
      }
      if (generation !== currentGeneration || scopeKey.value !== currentScope) {
        if (identityGeneration === currentIdentity && scopeKey.value === currentScope && context.value !== null) {
          if (historyAvailable.value) followRequest(result.data.requestRef, conversationRef)
          else {
            followedRequest.value = rememberedRequests.get(currentScope) ?? null
          }
        }
        return false
      }
      auth.markActionSucceeded()
      followRequest(result.data.requestRef, conversationRef, true)
      if (activeConversationRef.value === conversationRef) await refreshMessages()
      return true
    } catch (cause) {
      if (uncertain && identityGeneration === currentIdentity && uncertainSends.get(currentScope)?.id === uncertain.id) {
        if (uncertainResponse(cause)) uncertainSends.set(currentScope, { ...uncertain, inFlight: false })
        else uncertainSends.delete(currentScope)
      }
      if (identityGeneration === currentIdentity && cause instanceof ApiError && cause.code === 'AI_REQUEST_IN_PROGRESS') {
        const pendingRef = detailsRecord(cause)['pendingRequestRef']
        if (typeof pendingRef === 'string') rememberedRequests.set(currentScope, { requestRef: pendingRef, conversationRef: null })
      }
      if (generation !== currentGeneration || scopeKey.value !== currentScope) {
        if (identityGeneration === currentIdentity && scopeKey.value === currentScope && context.value !== null
          && cause instanceof ApiError && cause.code === 'AI_REQUEST_IN_PROGRESS') {
          const pendingRef = detailsRecord(cause)['pendingRequestRef']
          if (typeof pendingRef === 'string' && historyAvailable.value) followRequest(pendingRef, null)
        }
        return false
      }
      if (cause instanceof ApiError && cause.code === 'AI_REQUEST_IN_PROGRESS') {
        const pendingRef = detailsRecord(cause)['pendingRequestRef']
        notice.value = '已有请求正在处理，已恢复回复进度。本次输入已保留。'
        if (typeof pendingRef === 'string') followRequest(pendingRef, null, true)
        return false
      }
      if (cause instanceof ApiError && cause.status === 403 && cause.code === 'CSRF_INVALID') {
        const message = await auth.recoverCsrfFailure(cause.requestId)
        if (generation === currentGeneration && scopeKey.value === currentScope) error.value = message
        return false
      }
      if (cause instanceof ApiError && ['AI_DISABLED', 'OFFERING_ARCHIVED', 'ASSIGNMENT_ARCHIVED', 'SESSION_CLOSED'].includes(cause.code ?? '')) {
        error.value = aiErrorMessage(cause).message
        await loadCapabilities()
        return false
      }
      if (cause instanceof ApiError && cause.code === 'WORKSPACE_CONFLICT') {
        const revision = detailsRecord(cause)['currentRevision']
        notice.value = typeof revision === 'number'
          ? `工作区已在其他页面更新到第 ${revision} 版。请重新打开编辑区确认内容后再发送。`
          : '工作区已在其他页面更新，请重新打开编辑区确认内容后再发送。'
        return false
      }
      if (cause instanceof ApiError && ['ATTEMPT_REQUIRED', 'HINT_LIMIT_REACHED', 'VALIDATION_ERROR', 'RATE_LIMITED'].includes(cause.code ?? '')) {
        attemptRequired.value = cause.code === 'ATTEMPT_REQUIRED'
        void refreshCapabilities()
        setError(cause)
        return false
      }
      if (uncertainResponse(cause) && uncertain !== null) {
        error.value = '发送结果暂时无法确认。请先查询会话与请求状态，不要重复发送。'
        return false
      }
      if (cause instanceof ApiError && [401, 403, 404].includes(cause.status)) {
        capabilities.value = null
        conversations.value = []
        clearThread()
      }
      setError(cause)
      return false
    } finally {
      if (generation === currentGeneration && scopeKey.value === currentScope) sending.value = false
    }
  }

  async function recoverUnknownSend(): Promise<void> {
    const key = scopeKey.value
    const record = uncertainSends.get(key)
    if (!record || record.inFlight || recoveringUnknown.value) return
    const currentGeneration = generation
    const controller = new AbortController()
    recoveryRead = controller
    recoveringUnknown.value = true
    notice.value = null
    const valid = () => !controller.signal.aborted && generation === currentGeneration && scopeKey.value === key && uncertainSends.get(key)?.id === record.id
    try {
      if (!await loadCapabilities() || !valid() || !historyAvailable.value) {
        if (valid()) error.value = '仍无法确认发送结果，请稍后重新查询，不要重复发送。'
        return
      }
      const currentThread = threadGeneration
      const tail = await fetchAfter(record.conversationRef, record.beforeSequence, controller.signal)
      if (!valid()) return
      const accepted = tail.after.find(item => item.role === 'user' && item.content === record.submitted.message.trim())
      uncertainSends.delete(key)
      error.value = null
      if (activeConversationRef.value === record.conversationRef && threadGeneration === currentThread && !loadingMessages.value) {
        messages.value = tail.items
        messagePage.value = tail.lastPage
        hasEarlierMessages.value = tail.lastPage > 1
        threadError.value = false
      }
      if (accepted) {
        clearSubmittedDraft(record.draftKey, record.submitted)
        notice.value = '已查到本次发送记录，无需重新发送。'
        if (accepted.requestRef && followedRequest.value === null) followRequest(accepted.requestRef, record.conversationRef, true)
      } else {
        notice.value = '已重新读取会话状态，未查到本次新增消息。请确认后再决定是否发送。'
      }
    } catch {
      if (valid()) error.value = '仍无法确认发送结果，请稍后重新查询，不要重复发送。'
    } finally {
      if (recoveryRead === controller) {
        recoveryRead = null
        recoveringUnknown.value = false
      }
    }
  }

  function showCitation(citation: AiCitation): void {
    citations.value = [citation]
  }

  function closeCitations(): void { citations.value = [] }

  watch(() => auth.identity?.id, () => {
    resetMemory()
    open.value = false
    if (context.value?.scopeRef.scopeType === 'studentChat') return
    if (context.value !== null) void loadCapabilities()
  })
  onScopeDispose(() => { cancelScopeReads(); clearThread() })

  return {
    context, open, expanded, loadingCapabilities, loadingConversations, loadingMessages, loadingEarlier, threadError,
    creatingConversation, sending, capabilities, conversations, activeConversationRef, messages,
    messagePage, hasEarlierMessages, pendingRequest, followedRequest, polling, error, notice,
    unknownSend, unknownInFlight, recoveringUnknown, attemptRequired, citations, scopeKey, scopeLabel, enabled, historyAvailable, readOnly, unavailable,
    ready, activeConversation, requestPending, allowedActions, effectiveAction, activeDraft, hasDraft, workspaceUnavailable,
    configureStudentChat, registerPage, removePage, canChoosePage, useGeneralChat, usePageChat,
    setContext, clearContext, openPanel, closePanel, toggleExpanded, loadCapabilities, refreshCapabilities,
    loadConversations, selectConversation, loadEarlierMessages, refreshMessages,
    createConversation, ensureDraft, setDraft, clearDraft, send, recoverUnknownSend,
    showCitation, closeCitations, resetSession, resumePending,
  }
})
