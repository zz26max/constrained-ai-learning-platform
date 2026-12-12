<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, ref, watch } from 'vue'
import { RouterLink } from 'vue-router'
import AppIcon from '../../components/AppIcon.vue'
import UiButton from '../../components/ui/UiButton.vue'
import TutoringResourceDialog from '../tutoring/TutoringResourceDialog.vue'
import { formatTime } from '../courses/format'
import { useAiStore, type AiAction, type AiCitation } from './use-ai-store'

const props = withDefaults(defineProps<{ embedded?: boolean; fullscreen?: boolean; expandable?: boolean }>(), { embedded: false, fullscreen: false, expandable: false })
const emit = defineEmits<{ close: [] }>()
const store = useAiStore()
const modern = computed(() => props.expandable || props.fullscreen)
const messageInput = ref<HTMLTextAreaElement | null>(null)
const thread = ref<HTMLElement | null>(null)
const animatedMessages = ref<string[]>([])
const wordSegmenter = new Intl.Segmenter('zh-CN', { granularity: 'word' })
const messageGroups = computed(() => store.messages.map((message, index, messages) => {
  const joinsPrevious = messages[index - 1]?.role === message.role
  const joinsNext = messages[index + 1]?.role === message.role
  return { message, joinsPrevious, joinsNext }
}))
const animatedReplyWords = computed(() => new Map(store.messages
  .filter(message => message.role === 'assistant' && animatedMessages.value.includes(message.id) && message.content !== null)
  .map(message => {
    const words = Array.from(wordSegmenter.segment(message.content ?? ''), item => item.segment)
    // Long answers become readable promptly, even when they contain hundreds of words.
    return [message.id, [...words.slice(0, 24), words.slice(24).join('')].filter(Boolean)] as const
  })))
const panel = ref<HTMLElement | null>(null)
const historyMenu = ref<HTMLDetailsElement | null>(null)
const composerOptions = ref<HTMLDetailsElement | null>(null)
const citationTrigger = ref<HTMLElement | null>(null)
const citationResourceId = computed(() => store.citations[0]?.resourceId ?? null)
const attemptInput = ref<HTMLTextAreaElement | null>(null)
const attemptRevealed = ref(false)
const selectionNote = ref('')
const draft = computed(() => store.ensureDraft())
const action = computed(() => store.effectiveAction)
const actionLabels: Record<AiAction, string> = {
  ask: '追问', concept: '解释概念', next_hint: '下一层提示', explain: '解释', plan: '规划', review: '复盘', interpret: '分析', suggest: '建议',
}
// Levels, the attempt gate and the daily budget are decided by the server; the panel only mirrors them.
const maxHintLevel = computed(() => store.capabilities?.maxHintLevel ?? null)
const hintLevels = computed(() => maxHintLevel.value === null ? [] : Array.from({ length: maxHintLevel.value }, (_, index) => index + 1))
const highestHintLevel = computed(() => store.capabilities?.highestDeliveredHintLevel ?? null)
const attemptGateLevel = computed(() => store.capabilities?.requireAttemptFromLevel ?? null)
const quotaSpent = computed(() => store.capabilities?.hintQuotaExhausted === true)
function targetLevel(item: AiAction): number | null {
  if (highestHintLevel.value === null) return null
  if (item === 'concept') return 1
  if (item === 'next_hint') return highestHintLevel.value + 1
  return item === 'ask' ? Math.max(1, highestHintLevel.value) : null
}
function levelSpent(item: AiAction): boolean {
  const level = targetLevel(item)
  return maxHintLevel.value !== null && level !== null && level > maxHintLevel.value
}
const closed = computed(() => store.activeConversation?.status === 'closed')
const attemptNeeded = computed(() => {
  const level = action.value === null ? null : targetLevel(action.value)
  return store.attemptRequired || draft.value.includeWorkspace || (attemptGateLevel.value !== null && level !== null && level >= attemptGateLevel.value)
})
const showAttempt = computed(() => store.context?.scopeRef.scopeType === 'assignmentWork'
  && (attemptNeeded.value || attemptRevealed.value || draft.value.attempt.trim() !== ''))
const hasComposerOptions = computed(() => store.allowedActions.length > 1 || Boolean(store.context?.workspace)
  || store.context?.scopeRef.scopeType === 'assignmentWork')
const conversationLabel = (item: { conversationRef: string; createdAt: string; status: string }): string =>
  `${formatTime(item.createdAt)} · ${item.status === 'closed' ? '已关闭' : '进行中'} · ${item.conversationRef.slice(-6)}`
const pendingInAnotherConversation = computed(() => store.followedRequest?.conversationRef !== null
  && store.followedRequest?.conversationRef !== undefined
  && store.followedRequest.conversationRef !== store.activeConversationRef)
const editingBlocked = computed(() => store.creatingConversation || store.loadingCapabilities || store.loadingConversations
  || store.loadingMessages || store.threadError || store.sending || store.requestPending || store.unknownSend || quotaSpent.value)
const canSend = computed(() => store.enabled && action.value !== null && !editingBlocked.value && !store.workspaceUnavailable
  && !closed.value && !levelSpent(action.value)
  && (action.value !== 'ask' || draft.value.message.trim() !== ''))
const sendLabel = computed(() => store.sending ? '发送中…' : store.requestPending ? '等待回复…' : '发送')
const canCreate = computed(() => store.enabled && !store.creatingConversation && !store.sending && !store.requestPending && !store.unknownSend)

function closeMenus(): void {
  if (historyMenu.value) historyMenu.value.open = false
  if (composerOptions.value) composerOptions.value.open = false
}

function onPanelClick(event: MouseEvent): void {
  if (!(event.target instanceof Node)) return
  for (const menu of [historyMenu.value, composerOptions.value]) {
    if (menu?.open && !menu.contains(event.target)) menu.open = false
  }
}

function closeComposerOptionsOnEscape(event: KeyboardEvent): void {
  const options = composerOptions.value
  if (!options?.open) return
  event.preventDefault()
  options.open = false
  options.querySelector('summary')?.focus()
}

async function selectHistory(conversationRef: string): Promise<void> {
  closeMenus()
  historyMenu.value?.querySelector('summary')?.focus()
  if (conversationRef === store.activeConversationRef) return
  await store.selectConversation(conversationRef)
}

async function startConversation(): Promise<void> {
  closeMenus()
  await store.createConversation()
  await nextTick()
  messageInput.value?.focus()
}

function leaveForPage(): void {
  if (props.fullscreen) emit('close')
}

function actionPreset(item: AiAction): string {
  const teacher = store.context?.scopeRef.scopeType === 'teacherOfferingAnalytics'
  switch (item) {
    case 'ask': return ''
    case 'concept': return '请解释当前作业涉及的核心概念。'
    case 'next_hint': return '请给我下一层提示。'
    case 'explain': return '请解释当前学习内容中的核心概念。'
    case 'plan': return '请根据当前课程与待办建议今天的学习顺序。'
    case 'review': return '请根据这份评价的文字反馈，建议一个复习和自查步骤。'
    case 'interpret': return teacher ? '请解释班级的学习情况，建议下节课重点检查什么。' : '请解释平台当前的知识点状态和证据时效。'
    case 'suggest': return teacher ? '请根据班级的学习情况建议一个课堂复习活动。' : '请根据平台已有复习建议，给我一个可执行的自查步骤。'
  }
}

const assignment = computed(() => store.context?.scopeRef.scopeType === 'assignmentWork')
const starters = computed(() => {
  if (!modern.value || !store.enabled || editingBlocked.value || draft.value.message.trim()
    || closed.value) return []
  if (store.context?.scopeRef.scopeType === 'studentChat' && store.allowedActions.includes('ask')) {
    return [
      { action: 'ask' as const, label: '用例子解释一个概念', text: '请用一个生活中的例子解释这个概念：' },
      { action: 'ask' as const, label: '帮我检查思路', text: '请帮我检查下面的思路，指出我可能遗漏的地方：' },
    ]
  }
  return store.allowedActions.filter(item => item !== 'ask' && !levelSpent(item)).slice(0, 2)
    .map(item => ({ action: item, label: item === 'concept' ? '解释作业里的核心概念' :
      item === 'next_hint' ? '给我下一步的提示' : actionLabels[item], text: actionPreset(item) }))
})

function chooseAction(next: AiAction, text = actionPreset(next)): void {
  if (editingBlocked.value || !store.allowedActions.includes(next) || levelSpent(next)) return
  if (draft.value.messageIsPreset || draft.value.message.trim() === '') {
    store.setDraft({ action: next, message: text, messageIsPreset: true })
  } else {
    store.setDraft({ action: next })
  }
  closeMenus()
  messageInput.value?.focus()
}

function detachWorkspace(): void {
  store.setDraft({ includeWorkspace: false })
  closeMenus()
  messageInput.value?.focus()
}

function insertSelection(): void {
  const selected = store.context?.workspace?.selectedCode() ?? ''
  const attempt = draft.value.attempt
  const combined = attempt ? `${attempt}\n${selected}` : selected
  if (!selected.trim() || combined.length > 8000) {
    selectionNote.value = !selected.trim() ? '请先在编辑器中选中要讨论的代码。' : '选中的内容太长，请缩短后再插入。'
    return
  }
  selectionNote.value = ''
  store.setDraft({ attempt: combined })
  revealAttempt()
}

async function resumeEditing(): Promise<void> {
  closeMenus()
  if (store.expanded) {
    store.toggleExpanded()
    await nextTick()
  }
  store.context?.workspace?.resumeEditing()
}

function revealAttempt(): void {
  attemptRevealed.value = true
  void nextTick(() => {
    if (composerOptions.value) composerOptions.value.open = true
    attemptInput.value?.focus()
  })
}

function onSend(): void {
  if (!canSend.value) return
  // The gate is felt, not announced: reveal the attempt field and give it focus instead of sending.
  if (attemptNeeded.value && draft.value.attempt.trim() === '') {
    revealAttempt()
    return
  }
  closeMenus()
  void store.send()
}

function onKeydown(event: KeyboardEvent): void {
  if (event.key === 'Enter' && !event.shiftKey && !event.isComposing) {
    event.preventDefault()
    onSend()
  }
}

function openCitation(citation: AiCitation, event: MouseEvent): void {
  citationTrigger.value = event.currentTarget as HTMLElement
  store.showCitation(citation)
}

function closeCitations(destination: 'tutoring' | 'editor' = 'tutoring'): void {
  store.closeCitations()
  if (destination === 'editor') {
    void resumeEditing()
    return
  }
  void nextTick(() => citationTrigger.value?.focus())
}

function atLatest(element: HTMLElement): boolean {
  return element.scrollHeight - element.scrollTop - element.clientHeight <= 32
}

let followLatest = true
let resizeObserver: ResizeObserver | null = null
let readingAnchor: { row: HTMLElement; offset: number } | null = null
function onThreadScroll(): void {
  const element = thread.value
  if (!element?.clientHeight) return
  followLatest = atLatest(element)
  const top = element.getBoundingClientRect().top
  const row = followLatest ? undefined : Array.from(element.querySelectorAll<HTMLElement>('[data-message-id]'))
    .find(item => item.getBoundingClientRect().bottom > top)
  readingAnchor = row ? { row, offset: row.getBoundingClientRect().top - top } : null
}
function keepReadingPosition(): void {
  const element = thread.value
  if (!element?.clientHeight) return
  if (followLatest) element.scrollTop = element.scrollHeight
  else if (readingAnchor?.row.isConnected) {
    element.scrollTop += readingAnchor.row.getBoundingClientRect().top - element.getBoundingClientRect().top - readingAnchor.offset
  }
}
watch(thread, element => {
  resizeObserver?.disconnect()
  readingAnchor = null
  if (!element) return
  if (followLatest) element.scrollTop = element.scrollHeight
  if (typeof ResizeObserver !== 'undefined') {
    resizeObserver = new ResizeObserver(keepReadingPosition)
    resizeObserver.observe(element)
  }
}, { flush: 'post' })
watch(() => props.fullscreen, () => {
  onThreadScroll()
  closeMenus()
})

// Keep the same message DOM during refreshes. Only newly appended messages in
// this conversation enter; loading history, reopening and switching scopes do not.
watch([() => store.activeConversationRef, () => store.messages, () => store.requestPending],
  async ([conversation, messages, pending], [previousConversation, previousMessages], onCleanup) => {
    const element = thread.value
    const sameConversation = conversation === previousConversation
    const initialHistory = !previousMessages.length && !store.sending
    const pinned = element?.clientHeight ? atLatest(element) : followLatest
    const previousLast = previousMessages.at(-1)?.sequence ?? 0
    const newMessages = messages.filter(message => message.sequence > previousLast)
    if (!sameConversation || (messages !== previousMessages && initialHistory)) {
      animatedMessages.value = []
    } else if (messages !== previousMessages) {
      animatedMessages.value = newMessages.map(message => message.id)
    }
    const prepending = sameConversation && previousMessages.length > 0
      && (messages[0]?.sequence ?? Infinity) < (previousMessages[0]?.sequence ?? 0)
    const anchor = element?.clientHeight && (prepending || !pinned)
      ? Array.from(element.querySelectorAll<HTMLElement>('[data-message-id]'))
        .find(row => row.getBoundingClientRect().bottom > element.getBoundingClientRect().top)
      : undefined
    const anchorTop = anchor && element
      ? anchor.getBoundingClientRect().top - element.getBoundingClientRect().top
      : undefined
    let cancelled = false
    onCleanup(() => { cancelled = true })
    await nextTick()
    if (cancelled || !thread.value) return
    const current = thread.value
    if (!sameConversation || (initialHistory && messages !== previousMessages)) {
      followLatest = true
      current.scrollTop = current.scrollHeight
    } else if (anchor?.isConnected && anchorTop !== undefined) {
      current.scrollTop += anchor.getBoundingClientRect().top - current.getBoundingClientRect().top - anchorTop
    } else if (!prepending && pinned) {
      followLatest = true
      current.scrollTo({ top: current.scrollHeight, behavior: newMessages.length && !window.matchMedia('(prefers-reduced-motion: reduce)').matches ? 'smooth' : 'instant' })
    }
  })
watch([() => store.scopeKey, () => store.activeConversationRef], () => {
  attemptRevealed.value = false
  selectionNote.value = ''
  closeMenus()
})
watch(() => store.attemptRequired, required => { if (required) revealAttempt() })
watch(() => store.open, async value => {
  if (!value) closeMenus()
  if (value && !props.embedded) {
    await nextTick()
    if (thread.value && followLatest) thread.value.scrollTop = thread.value.scrollHeight
    messageInput.value?.focus()
  }
})
onBeforeUnmount(() => {
  resizeObserver?.disconnect()
  if (citationResourceId.value !== null) store.closeCitations()
})
</script>

<template>
  <section ref="panel" class="ai-panel" :class="{ 'ai-panel-embedded': embedded, 'ai-panel-modern': modern, 'ai-panel-fullscreen': fullscreen }" aria-labelledby="ai-panel-title" @click.capture="onPanelClick">
    <header class="ai-panel-header">
      <button v-if="modern" type="button" class="ai-header-button ai-return" aria-label="关闭学习助手" title="返回原页面" @click="emit('close')"><AppIcon :name="fullscreen ? 'arrowRight' : 'close'" :size="20" /><span>返回页面</span></button>
      <div class="ai-brand"><span class="ai-brand-mark"><AppIcon name="spark" :size="18" /></span><div><h2 id="ai-panel-title">学习助手</h2><p>{{ store.scopeLabel }}</p></div></div>
      <template v-if="modern">
        <button v-if="store.canChoosePage && store.context?.scopeRef.scopeType === 'studentChat'" type="button" class="ai-context-switch" @click="store.usePageChat"><AppIcon name="book" :size="16" />结合当前页面</button>
        <button v-else-if="store.canChoosePage" type="button" class="ai-context-switch is-contextual" @click="store.useGeneralChat"><AppIcon name="book" :size="16" />回到通用对话</button>
        <div class="ai-header-actions">
          <details v-if="store.ready && store.conversations.length" ref="historyMenu" class="ai-header-menu" data-ai-menu>
            <summary class="ai-header-button" title="会话历史" aria-label="会话历史"><AppIcon name="list" :size="20" /><span>历史</span></summary>
            <div class="ai-header-popover ai-history-popover">
              <h3>会话历史</h3>
              <button v-for="item in store.conversations" :key="item.conversationRef" class="ai-history-item" type="button" :class="{ 'is-current': item.conversationRef === store.activeConversationRef }" :aria-current="item.conversationRef === store.activeConversationRef ? 'true' : undefined" :disabled="store.sending || store.unknownSend" @click="selectHistory(item.conversationRef)">
                <span>{{ formatTime(item.createdAt) }}</span><small>{{ item.status === 'closed' ? '已关闭' : item.conversationRef === store.activeConversationRef ? '当前对话' : '继续对话' }}</small>
              </button>
            </div>
          </details>
          <button v-if="store.ready && store.enabled" class="ai-header-button ai-new-chat" type="button" aria-label="新对话" title="新对话" :disabled="!canCreate" @click="startConversation"><AppIcon name="plus" :size="20" /><span>新对话</span></button>
          <button v-if="expandable" class="ai-header-button ai-expand" type="button" :aria-label="fullscreen ? '退出全屏' : '全屏聊天'" :title="fullscreen ? '退出全屏' : '全屏聊天'" :aria-pressed="fullscreen" @click="closeMenus(); store.toggleExpanded()"><AppIcon :name="fullscreen ? 'shrink' : 'expand'" :size="20" /><span>{{ fullscreen ? '收起' : '全屏' }}</span></button>
        </div>
      </template>
      <UiButton v-else variant="quiet" aria-label="关闭学习助手" @click="store.closePanel(); emit('close')"><AppIcon name="close" :size="18" /></UiButton>
    </header>

    <div v-if="!modern && store.canChoosePage" class="ai-scope-note">
      <button v-if="store.context?.scopeRef.scopeType === 'studentChat'" type="button" class="button secondary" @click="store.usePageChat">结合当前页面</button>
      <button v-else type="button" class="button secondary" @click="store.useGeneralChat">回到通用对话</button>
    </div>

    <div v-if="store.loadingCapabilities || store.loadingConversations" class="ai-state" role="status"><span class="ai-loading-dot" aria-hidden="true"></span>正在读取当前场景…</div>
    <div v-else-if="store.capabilities === null && store.error" class="ai-inline-error" role="alert"><p>{{ store.error }}</p><UiButton variant="secondary" @click="store.loadCapabilities">重新读取</UiButton></div>

    <template v-else-if="store.unavailable">
      <div class="ai-state ai-empty">
        <span class="ai-empty-mark"><AppIcon name="spark" :size="22" /></span>
        <h3>当前场景尚未开放</h3>
      </div>
    </template>

    <template v-else-if="store.ready">
      <div v-if="!modern" class="ai-conversation-bar">
        <label v-if="store.conversations.length" class="ai-conversation-select"><span class="sr-only">选择辅导会话</span><select :value="store.activeConversationRef ?? ''" :disabled="store.sending || store.unknownSend" @change="store.selectConversation(($event.target as HTMLSelectElement).value)"><option v-for="item in store.conversations" :key="item.conversationRef" :value="item.conversationRef">{{ conversationLabel(item) }}</option></select></label>
        <span v-else class="ai-conversation-hint">新对话</span>
        <UiButton v-if="store.enabled" variant="secondary" :disabled="store.creatingConversation || store.sending || store.requestPending || store.unknownSend" @click="store.createConversation"><AppIcon name="plus" :size="16" />新对话</UiButton>
      </div>
      <p v-if="store.readOnly" class="ai-readonly" role="status">当前场景已关闭新对话，历史记录仍可查看。</p>

      <div v-if="store.error || store.notice || (store.unknownSend && !store.sending)" class="ai-messages-status" :class="{ 'sr-only': modern && store.notice === '回答已更新。' && !store.error && !store.requestPending && !store.unknownSend }" :role="store.error ? 'alert' : 'status'">
        <p v-if="store.error">{{ store.error }}</p><p v-else-if="store.notice">{{ store.notice }}</p>
        <p v-else>上次发送尚待确认，请先查询状态。</p>
        <UiButton v-if="store.unknownSend && !store.sending" variant="secondary" :disabled="store.recoveringUnknown || store.unknownInFlight" @click="store.recoverUnknownSend">{{ store.recoveringUnknown || store.unknownInFlight ? '正在确认…' : '查询发送状态' }}</UiButton>
        <UiButton v-if="store.requestPending && !store.polling && !store.unknownSend" variant="secondary" @click="store.resumePending()">重新读取回复状态</UiButton>
      </div>

      <div ref="thread" class="ai-thread" aria-label="辅导消息" aria-live="polite" :aria-busy="store.loadingMessages" @scroll="onThreadScroll">
        <UiButton v-if="store.hasEarlierMessages" class="ai-load-earlier" variant="quiet" :disabled="store.loadingEarlier" @click="store.loadEarlierMessages">{{ store.loadingEarlier ? '正在读取…' : '读取更早消息' }}</UiButton>
        <div v-if="store.loadingMessages && !store.messages.length" class="ai-thread-status">正在读取消息…</div>
        <div v-else-if="store.threadError" class="ai-thread-status" role="alert">当前会话未能读取。<span v-if="store.context?.scopeRef.scopeType === 'studentRecordsSummary'">如果可读课程发生变化，可新建对话获取当前记录。</span><span v-else-if="store.context?.scopeRef.scopeType === 'teacherOfferingAnalytics'">如果班级成员发生变化，可新建对话获取当前摘要。</span><UiButton variant="secondary" @click="store.refreshMessages">重新读取消息</UiButton></div>
        <div v-else-if="!store.messages.length && !store.requestPending" class="ai-thread-empty">
          <span v-if="modern" class="ai-welcome-mark" aria-hidden="true"><AppIcon name="spark" :size="36" /></span>
          <h3>{{ store.readOnly || closed ? '暂无历史消息' : modern && !assignment ? '今天想弄懂什么？' : '从你卡住的地方开始' }}</h3>
          <p v-if="!store.readOnly && !closed">{{ assignment ? '说说你试过什么，哪一步和预期不同？' : '写下你的疑问，我们一起梳理思路。' }}</p>
          <div v-if="starters.length" class="ai-starters" role="group" aria-label="填入提问示例">
            <button v-for="(starter, index) in starters" :key="starter.label" type="button" @click="chooseAction(starter.action, starter.text)">
              <AppIcon :name="index ? 'list' : 'book'" :size="18" />{{ starter.label }}<AppIcon name="arrowRight" :size="16" />
            </button>
          </div>
        </div>
        <ol v-else class="ai-message-list">
          <li v-for="{ message, joinsPrevious, joinsNext } in messageGroups" :key="message.id" class="ai-message" :data-message-id="message.id" :class="[`is-${message.role}`, { 'joins-previous': joinsPrevious, 'joins-next': joinsNext, 'is-arriving': animatedMessages.includes(message.id) }]">
            <div class="ai-message-meta" :class="{ 'sr-only': joinsPrevious }"><span>{{ message.role === 'user' ? '你' : '学习助手' }}</span><time :datetime="message.createdAt">{{ formatTime(message.createdAt) }}</time></div>
            <div class="ai-message-bubble">
              <span class="ai-bubble-fill" aria-hidden="true"></span>
              <p v-if="message.content !== null" class="ai-message-content"><template v-if="animatedReplyWords.has(message.id)"><span v-for="(word, index) in animatedReplyWords.get(message.id)" :key="index" class="ai-reply-word" :style="{ '--ai-word-delay': `${index * 14}ms` }">{{ word }}</span></template><template v-else>{{ message.content }}</template></p>
              <p v-else class="ai-message-unavailable">这条消息的内容已超过保留期限，无法恢复。</p>
              <ul v-if="message.role === 'assistant' && message.citations.length" class="ai-citations" aria-label="引用讲义"><li v-for="citation in message.citations" :key="citation.resourceId"><button type="button" @click="openCitation(citation, $event)">{{ citation.title }}<AppIcon name="arrowRight" :size="13" /></button></li></ul>
            </div>
          </li>
        </ol>
        <div v-if="store.requestPending" class="ai-pending" role="status"><span class="ai-loading-dot" aria-hidden="true"></span><div><b>{{ store.pendingRequest?.status === 'running' ? '正在整理引导' : '请求已接收，等待处理' }}</b><p>{{ pendingInAnotherConversation ? '该请求属于另一会话，回复不会写入当前对话。' : store.polling ? '可以留在此页，回复会自动更新。' : '等待重新读取回复状态。' }}</p></div></div>
      </div>

      <div v-if="!store.readOnly && !closed && store.enabled" class="ai-composer" :class="{ 'is-spent': quotaSpent }">
        <div v-if="store.workspaceUnavailable" class="ai-attachment-warning" role="status">
          <span>当前页面无法附上工作区，请返回编辑器。</span>
          <button type="button" class="ai-text-button" :disabled="editingBlocked" @click="detachWorkspace">取消附加</button>
        </div>
        <label class="ai-input-label" for="ai-message-input">{{ action === 'next_hint' ? '想提示哪一步？' : action === 'concept' ? '想弄懂什么？' : '你的问题' }}</label>
        <textarea id="ai-message-input" ref="messageInput" :value="draft.message" maxlength="4000" :rows="modern ? 2 : 3" :disabled="editingBlocked" :placeholder="modern ? '有什么想问的？' : '例如：为什么我的循环在这里多执行了一次？'" @input="store.setDraft({ message: ($event.target as HTMLTextAreaElement).value })" @keydown="onKeydown"></textarea>
        <div class="ai-composer-footer">
          <details v-if="hasComposerOptions" ref="composerOptions" class="ai-composer-options" data-ai-menu @keydown.esc="closeComposerOptionsOnEscape" @toggle="selectionNote = ''">
            <summary aria-label="提问选项"><AppIcon name="plus" :size="16" />选项</summary>
            <div class="ai-composer-options-body">
                <div v-if="store.allowedActions.length > 1" class="ai-action-seg" role="group" aria-label="提问方式">
                  <button v-for="item in store.allowedActions" :key="item" type="button" :aria-pressed="action === item" :aria-label="item === 'next_hint' && hintLevels.length > 0 ? `${actionLabels[item]}，已用 ${highestHintLevel ?? 0} 层，共 ${hintLevels.length} 层${levelSpent(item) ? '，这一项已用完' : ''}` : undefined" :disabled="editingBlocked || levelSpent(item)" @click="chooseAction(item)">{{ actionLabels[item] }}<span v-if="item === 'next_hint' && hintLevels.length > 0" class="ai-level-dots" aria-hidden="true"><i v-for="level in hintLevels" :key="level" :class="{ 'is-on': level <= (highestHintLevel ?? 0) }"></i></span></button>
                </div>
                <div v-if="store.context?.workspace" class="ai-workspace-tools">
                  <button class="ai-text-button" type="button" :disabled="editingBlocked" @click="insertSelection"><AppIcon name="code" :size="17" />插入选中代码</button>
                  <label class="ai-checkbox"><input :checked="draft.includeWorkspace" type="checkbox" :disabled="editingBlocked" @change="store.setDraft({ includeWorkspace: ($event.target as HTMLInputElement).checked })">保存并附上工作区</label>
                </div>
                <p v-if="selectionNote && store.context?.workspace" class="ai-selection-note" role="status">{{ selectionNote }}</p>
                <button v-if="!showAttempt && store.context?.scopeRef.scopeType === 'assignmentWork'" class="ai-text-button ai-attempt-toggle" type="button" :disabled="editingBlocked" @click="revealAttempt"><AppIcon name="plus" :size="17" />补充你的尝试</button>
                <div v-if="showAttempt" class="ai-attempt-inline">
                  <label for="ai-attempt-input">我的尝试<span>{{ attemptNeeded ? '必填' : '选填' }}</span></label>
                  <textarea id="ai-attempt-input" ref="attemptInput" aria-label="你尝试过什么，卡在哪里" :aria-required="attemptNeeded" :value="draft.attempt" maxlength="8000" rows="2" placeholder="你试过什么？卡在哪一步？" :disabled="editingBlocked" @input="store.setDraft({ attempt: ($event.target as HTMLTextAreaElement).value })"></textarea>
                </div>
                <button v-if="store.context?.workspace" class="ai-resume-link" type="button" @click="resumeEditing">返回工作区继续编辑<AppIcon name="arrowRight" :size="14" /></button>
            </div>
          </details>
          <div class="ai-composer-context" aria-label="本次提问选项" aria-live="polite">
            <span v-if="action && action !== 'ask'">{{ actionLabels[action] }}</span>
            <button v-if="draft.includeWorkspace && !store.workspaceUnavailable" type="button" aria-label="取消附加工作区" :disabled="editingBlocked" @click="detachWorkspace">工作区<AppIcon name="close" :size="13" /></button>
            <button v-if="draft.attempt.trim()" type="button" aria-label="编辑我的尝试" :disabled="editingBlocked" @click="revealAttempt">我的尝试</button>
          </div>
          <span v-if="draft.message.length >= 3600" class="ai-composer-count">{{ draft.message.length }}/4000</span>
          <UiButton variant="primary" :disabled="!canSend" :aria-label="sendLabel" title="Enter 发送，Shift + Enter 换行" @click="onSend">
            <AppIcon v-if="modern" name="arrowRight" :size="21" />
            <span :class="{ 'sr-only': modern }">{{ sendLabel }}</span>
          </UiButton>
        </div>
      </div>
      <p v-else-if="store.readOnly" class="ai-composer-closed">新消息已暂停发送。</p>
      <p v-else-if="closed" class="ai-composer-closed" role="status">此对话已关闭。请新建对话继续提问。</p>
      <div v-if="store.context?.helpAssignmentId || store.context?.citationOfferingId" class="ai-follow-up">
        <RouterLink v-if="store.context.helpAssignmentId && store.context.hasTeacher === true" :to="{ name: 'student-help-new', params: { id: store.context.helpAssignmentId } }" @click="leaveForPage">问老师</RouterLink>
        <RouterLink v-else-if="store.context.citationOfferingId" :to="{ name: 'course', params: { offeringId: store.context.citationOfferingId } }" @click="leaveForPage">查看课程讲义</RouterLink>
      </div>
    </template>
  </section>

  <TutoringResourceDialog v-if="citationResourceId !== null" :resource-id="citationResourceId" :title="store.citations[0]?.title ?? '课程讲义'" :offering-id="store.context?.citationOfferingId" :can-resume-editing="Boolean(store.context?.workspace)" @close="closeCitations" />
</template>
