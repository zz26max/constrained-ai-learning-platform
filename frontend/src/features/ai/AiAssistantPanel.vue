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
const contextMenu = ref<HTMLDetailsElement | null>(null)
const citationTrigger = ref<HTMLElement | null>(null)
const citationResourceId = computed(() => store.citations[0]?.resourceId ?? null)
const attemptDetails = ref<HTMLDetailsElement | null>(null)
const attemptInput = ref<HTMLTextAreaElement | null>(null)
const draft = computed(() => store.ensureDraft())
const action = computed(() => store.effectiveAction)
const actionLabels: Record<AiAction, string> = {
  ask: '追问', concept: '解释概念', next_hint: '下一层提示', explain: '解释', plan: '规划', review: '复盘', interpret: '分析', suggest: '建议',
}
const conversationLabel = (item: { conversationRef: string; createdAt: string; status: string }): string =>
  `${formatTime(item.createdAt)} · ${item.status === 'closed' ? '已关闭' : '进行中'} · ${item.conversationRef.slice(-6)}`
const pendingInAnotherConversation = computed(() => store.followedRequest?.conversationRef !== null
  && store.followedRequest?.conversationRef !== undefined
  && store.followedRequest.conversationRef !== store.activeConversationRef)
const canSend = computed(() => store.enabled && action.value !== null && !store.sending && !store.requestPending && !store.unknownSend
  && !store.creatingConversation && !store.loadingCapabilities && !store.loadingConversations && !store.loadingMessages
  && !store.threadError && store.activeConversation?.status !== 'closed'
  && (action.value !== 'ask' || draft.value.message.trim() !== ''))
const editingBlocked = computed(() => store.creatingConversation || store.loadingConversations || store.loadingMessages || store.threadError)
const sendLabel = computed(() => store.sending ? '发送中…' : store.requestPending ? '等待回复…' : '发送')
const canCreate = computed(() => store.enabled && !store.creatingConversation && !store.sending && !store.requestPending && !store.unknownSend)

function closeMenus(): void {
  if (historyMenu.value) historyMenu.value.open = false
  if (contextMenu.value) contextMenu.value.open = false
}

function onPanelClick(event: MouseEvent): void {
  if (!(event.target instanceof Node)) return
  for (const menu of [historyMenu.value, contextMenu.value]) {
    if (menu?.open && !menu.contains(event.target)) menu.open = false
  }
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

function chooseAction(next: AiAction): void {
  if (editingBlocked.value || !store.allowedActions.includes(next)) return
  const teacherAnalytics = store.context?.scopeRef.scopeType === 'teacherOfferingAnalytics'
  const preset = next === 'concept' ? '请解释当前作业涉及的核心概念。' : next === 'next_hint' ? '请给我下一层提示，不要直接给出完整答案。' : next === 'explain' ? '请解释当前学习内容中的核心概念。' : next === 'plan' ? '请根据当前课程与待办建议今天的学习顺序。' : next === 'review' ? '请根据这份评价的文字反馈，建议一个复习和自查步骤。' : next === 'interpret' ? (teacherAnalytics ? '请解释班级可用聚合摘要并建议课堂检查方向。' : '请解释平台当前的知识点状态和证据时效。') : next === 'suggest' ? (teacherAnalytics ? '请根据班级聚合摘要建议一个课堂复习活动。' : '请根据平台已有复习建议，给我一个可执行的自查步骤。') : ''
  store.setDraft({ action: next, message: draft.value.message.trim() === '' ? preset : draft.value.message })
  messageInput.value?.focus()
}

function insertSelection(): void {
  const selected = store.context?.workspace?.selectedCode() ?? ''
  if (selected === '') return
  store.setDraft({ attempt: `${draft.value.attempt}${draft.value.attempt ? '\n' : ''}${selected}`.slice(0, 8000) })
}

async function resumeEditing(): Promise<void> {
  if (store.expanded) {
    store.toggleExpanded()
    await nextTick()
  }
  store.context?.workspace?.resumeEditing()
}

function onKeydown(event: KeyboardEvent): void {
  if (event.key === 'Enter' && !event.shiftKey && !event.isComposing) {
    event.preventDefault()
    if (canSend.value) void store.send()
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
watch(() => store.attemptRequired, async required => {
  if (!required) return
  await nextTick()
  if (attemptDetails.value) attemptDetails.value.open = true
  attemptInput.value?.focus()
})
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
  <section ref="panel" class="ai-panel" :class="{ 'ai-panel-embedded': embedded, 'ai-panel-modern': modern, 'ai-panel-fullscreen': fullscreen }" aria-labelledby="ai-panel-title" @click="onPanelClick">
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
                <span>{{ formatTime(item.createdAt) }}</span><small>{{ item.conversationRef === store.activeConversationRef ? '当前对话' : item.status === 'closed' ? '已关闭' : '继续对话' }}</small>
              </button>
            </div>
          </details>
          <button v-if="store.ready && store.enabled" class="ai-header-button ai-new-chat" type="button" aria-label="新对话" title="新对话" :disabled="!canCreate" @click="startConversation"><AppIcon name="plus" :size="20" /><span>新对话</span></button>
          <details ref="contextMenu" class="ai-header-menu" data-ai-menu>
            <summary class="ai-header-button ai-info-button" title="对话说明" aria-label="对话说明"><AppIcon name="help" :size="20" /></summary>
            <div class="ai-header-popover ai-context-popover">
              <h3>当前对话范围</h3>
              <p>{{ store.context?.description ?? '基于当前页面和你提供的尝试给出引导，不代替你完成作业。' }}</p>
              <p v-if="store.capabilities">{{ store.capabilities.boundaryText }}</p>
            </div>
          </details>
          <button v-if="expandable" class="ai-header-button ai-expand" type="button" :aria-label="fullscreen ? '退出全屏' : '全屏聊天'" :title="fullscreen ? '退出全屏' : '全屏聊天'" :aria-pressed="fullscreen" @click="closeMenus(); store.toggleExpanded()"><AppIcon :name="fullscreen ? 'shrink' : 'expand'" :size="20" /><span>{{ fullscreen ? '收起' : '全屏' }}</span></button>
        </div>
      </template>
      <UiButton v-else variant="quiet" aria-label="关闭学习助手" @click="store.closePanel(); emit('close')"><AppIcon name="close" :size="18" /></UiButton>
    </header>

    <div v-if="!modern" class="ai-scope-note">
      <p>{{ store.context?.description ?? '基于当前页面和你提供的尝试给出引导，不代替你完成作业。' }}</p>
      <button v-if="store.canChoosePage && store.context?.scopeRef.scopeType === 'studentChat'" type="button" class="button secondary" @click="store.usePageChat">结合当前页面</button>
      <button v-else-if="store.canChoosePage" type="button" class="button secondary" @click="store.useGeneralChat">回到通用对话</button>
      <span v-if="store.capabilities" class="ai-boundary">{{ store.capabilities.boundaryText }}</span>
    </div>

    <div v-if="store.loadingCapabilities || store.loadingConversations" class="ai-state" role="status"><span class="ai-loading-dot" aria-hidden="true"></span>正在读取当前场景…</div>
    <div v-else-if="store.capabilities === null && store.error" class="ai-inline-error" role="alert"><p>{{ store.error }}</p><UiButton variant="secondary" @click="store.loadCapabilities">重新读取</UiButton></div>

    <template v-else-if="store.unavailable">
      <div class="ai-state ai-empty">
        <span class="ai-empty-mark"><AppIcon name="spark" :size="22" /></span>
        <h3>当前场景尚未开放</h3>
        <p>{{ store.context?.description ?? '这里暂不支持 AI 对话。' }}</p>
        <p class="ai-muted">不会生成示例回答，也不会发送你的内容。</p>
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
          <h3>{{ store.readOnly ? '暂无历史消息' : modern ? '今天想弄懂什么？' : '从你卡住的地方开始' }}</h3>
          <p v-if="!store.readOnly">{{ modern ? '聊聊学习中的疑问，或从一次新的尝试开始。' : '先说明你想弄懂什么，或选择下面的动作。助手会依据你的尝试逐步引导。' }}</p>
        </div>
        <ol v-else class="ai-message-list">
          <li v-for="{ message, joinsPrevious, joinsNext } in messageGroups" :key="message.id" class="ai-message" :data-message-id="message.id" :class="[`is-${message.role}`, { 'joins-previous': joinsPrevious, 'joins-next': joinsNext, 'is-arriving': animatedMessages.includes(message.id) }]">
            <div class="ai-message-meta" :class="{ 'sr-only': joinsPrevious }"><span>{{ message.role === 'user' ? '你' : '学习助手' }}</span><time :datetime="message.createdAt">{{ formatTime(message.createdAt) }}</time></div>
            <div class="ai-message-bubble">
              <span class="ai-bubble-fill" aria-hidden="true"></span>
              <p v-if="message.content !== null" class="ai-message-content"><template v-if="animatedReplyWords.has(message.id)"><span v-for="(word, index) in animatedReplyWords.get(message.id)" :key="index" class="ai-reply-word" :style="{ '--ai-word-delay': `${index * 14}ms` }">{{ word }}</span></template><template v-else>{{ message.content }}</template></p>
              <p v-else class="ai-message-unavailable">这条消息的内容已超过保留期限，无法恢复。</p>
              <span v-if="message.mode" class="ai-message-tag">{{ message.mode === 'fallback' ? '引导' : message.mode === 'debug_hint' ? `提示 ${message.hintLevel ?? ''}`.trim() : '概念引导' }}</span>
              <ul v-if="message.citations.length" class="ai-citations" aria-label="引用讲义"><li v-for="citation in message.citations" :key="citation.resourceId"><button type="button" @click="openCitation(citation, $event)">{{ citation.title }}<AppIcon name="arrowRight" :size="13" /></button></li></ul>
            </div>
          </li>
        </ol>
        <div v-if="store.requestPending" class="ai-pending" role="status"><span class="ai-loading-dot" aria-hidden="true"></span><div><b>{{ store.pendingRequest?.status === 'running' ? '正在整理引导' : '请求已接收，等待处理' }}</b><p>{{ pendingInAnotherConversation ? '该请求属于另一会话，回复不会写入当前对话。' : store.polling ? '可以留在此页，回复会自动更新。' : '等待重新读取回复状态。' }}</p></div></div>
      </div>

      <div v-if="!store.readOnly && store.enabled" class="ai-composer">
        <div v-if="store.allowedActions.length > 1" class="ai-quick-actions" aria-label="推荐动作"><UiButton v-for="item in store.allowedActions" :key="item" :variant="action === item ? 'primary' : 'quiet'" :disabled="editingBlocked || store.sending || store.requestPending" :aria-pressed="action === item" @click="chooseAction(item)">{{ actionLabels[item] }}</UiButton></div>
        <label class="ai-input-label" for="ai-message-input">{{ action === 'next_hint' ? '想提示哪一步？' : action === 'concept' ? '想弄懂什么？' : '你的问题' }}</label>
        <textarea id="ai-message-input" ref="messageInput" :value="draft.message" maxlength="4000" :rows="modern ? 2 : 3" :disabled="editingBlocked || store.sending || store.requestPending || store.unknownSend" :placeholder="modern ? '有什么想问的？' : '例如：为什么我的循环在这里多执行了一次？'" @input="store.setDraft({ message: ($event.target as HTMLTextAreaElement).value })" @keydown="onKeydown"></textarea>
        <details v-if="store.context?.scopeRef.scopeType === 'assignmentWork'" ref="attemptDetails" class="ai-attempt"><summary>补充实际尝试（按辅导要求填写）</summary><div class="ai-attempt-body"><label for="ai-attempt-input">你尝试过什么，卡在哪里</label><textarea id="ai-attempt-input" ref="attemptInput" :value="draft.attempt" maxlength="8000" rows="3" placeholder="写下你的思路、报错或已尝试的修改。" :disabled="editingBlocked || store.sending || store.unknownSend" @input="store.setDraft({ attempt: ($event.target as HTMLTextAreaElement).value })"></textarea><template v-if="store.context.workspace"><button class="ai-text-button" type="button" :disabled="editingBlocked || store.sending || store.unknownSend" @click="insertSelection">插入编辑器中的选中内容</button><label class="ai-checkbox"><input :checked="draft.includeWorkspace" type="checkbox" :disabled="editingBlocked || store.sending || store.unknownSend" @change="store.setDraft({ includeWorkspace: ($event.target as HTMLInputElement).checked })">附上已保存的工作区版本</label></template></div></details>
        <div class="ai-composer-footer"><span>{{ draft.message.length }}/4000</span><UiButton variant="primary" :disabled="!canSend || store.creatingConversation" :aria-label="sendLabel" @click="store.send"><AppIcon v-if="modern" name="arrowRight" :size="21" /><span :class="{ 'sr-only': modern }">{{ sendLabel }}</span></UiButton></div>
        <button v-if="store.context?.workspace" class="ai-resume-link" type="button" @click="resumeEditing">返回工作区继续编辑<AppIcon name="arrowRight" :size="14" /></button>
      </div>
      <p v-else-if="store.readOnly" class="ai-composer-closed">新消息已暂停发送。</p>
      <div v-if="store.context?.helpAssignmentId || store.context?.citationOfferingId" class="ai-follow-up">
        <RouterLink v-if="store.context.helpAssignmentId && store.context.hasTeacher === true" :to="{ name: 'student-help-new', params: { id: store.context.helpAssignmentId } }" @click="leaveForPage">问老师</RouterLink>
        <RouterLink v-else-if="store.context.citationOfferingId" :to="{ name: 'course', params: { offeringId: store.context.citationOfferingId } }" @click="leaveForPage">查看课程讲义</RouterLink>
      </div>
    </template>
  </section>

  <TutoringResourceDialog v-if="citationResourceId !== null" :resource-id="citationResourceId" :title="store.citations[0]?.title ?? '课程讲义'" :offering-id="store.context?.citationOfferingId" :can-resume-editing="Boolean(store.context?.workspace)" @close="closeCitations" />
</template>
