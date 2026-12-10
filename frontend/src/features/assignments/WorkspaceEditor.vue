<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, ref, watch } from 'vue'
import { onBeforeRouteLeave, onBeforeRouteUpdate, useRoute, useRouter, type RouteLocationNormalized } from 'vue-router'
import { API_MODE } from '../../app/api-mode'
import { assignmentsApi, coursesApi } from '../../api'
import type { WorkspaceWrite } from '../../api/assignments'
import ApiState from '../../components/ApiState.vue'
import ActionNotice from '../../components/ActionNotice.vue'
import SafeMarkdown from '../../components/SafeMarkdown.vue'
import UiButton from '../../components/ui/UiButton.vue'
import UiNotice from '../../components/ui/UiNotice.vue'
import { usePageQuery } from '../courses/use-page-query'
import { useAssignmentActions } from './use-assignment-actions'
import { useDebouncedSave } from './use-debounced-save'
import { useWorkspaceCheck } from './use-workspace-check'
import { useAuthStore } from '../../stores/auth'
import { assignmentStateLabel, assignmentTypeLabel, dueInfo, isUuid } from './format'
import { formatShortTime } from '../courses/format'
import { pageError } from '../courses/page-error'
import { retainWorkspace, takeWorkspace } from './workspace-recovery'
import { trackLearningEvent, EDITOR_FILES, type EditorFile } from '../analytics/reporter'
import { onTablistKeydown } from '../../components/tabs'
import WebPreview from './WebPreview.vue'
import AppIcon from '../../components/AppIcon.vue'
import { useAiScope } from '../ai/use-ai-scope'
import { useAiStore } from '../ai/use-ai-store'
import { indent, newline, outdent, type TextEdit } from './editor-text'
import { highlightEditorSource } from './editor-syntax'
import { canFormatEditorFile, formatEditorSource } from './editor-format'
import { isSelfStudyCourse, nextSelfStudyPractice, passedSelfCheck, useSelfStudyPractices } from './self-study-practices'

const route = useRoute()
const router = useRouter()
const api = assignmentsApi()
const auth = useAuthStore()
const actions = useAssignmentActions()
const ai = useAiStore()

const assignmentId = computed(() => {
  const id = route.params.id
  return isUuid(id) ? id : ''
})

const query = usePageQuery(async signal => {
  const id = assignmentId.value
  if (!id) throw new Error('作业ID无效')
  const result = await api.getWorkspace(id, { signal })
  return result.data
})

// 正式提交资格以服务端 getAssignment 的 canSubmit 为准；工作区的 canSave 只管练习保存。
const assignmentQuery = usePageQuery(async signal => {
  const id = assignmentId.value
  if (!id) throw new Error('作业ID无效')
  return (await api.getAssignment(id, { signal })).data
})

const activeTab = ref<string>('index.html')
const fileIcons: Partial<Record<string, string>> = {
  'index.html': 'code',
  'script.js': 'braces',
  'style.css': 'palette',
}
const activeTabIndex = computed(() => query.data.value?.files.findIndex(f => f.path === activeTab.value) ?? -1)
function activateFileTab(index: number) {
  const file = query.data.value?.files[index]
  if (file) activeTab.value = file.path
}
// 学习事件：编辑器/预览打开（DEVELOPMENT §8.1）；activeFile 只在契约白名单内上报。
watch([() => assignmentQuery.data.value, activeTab], ([assignment, tab]) => {
  if (assignment === null || tab === null || !EDITOR_FILES.includes(tab as EditorFile)) return
  trackLearningEvent({ type: 'editor_opened', offeringId: assignment.offeringId, assignmentId: assignment.id, activeFile: tab as EditorFile })
}, { immediate: true })
const fileContents = ref<Record<string, string>>({})
const submitDialog = ref<HTMLDialogElement | null>(null)
const reflection = ref('')
const confirmSubmit = ref(false)
const submitting = ref(false)
const submitFailure = ref<string | null>(null)
const outputOpen = ref(false)
const workspaceView = ref<'code' | 'preview'>('code')
const mobilePreview = ref(false)
const problemVisible = ref(true)
const previewRef = ref<{ run: () => void } | null>(null)
const editorRef = ref<HTMLTextAreaElement | null>(null)
const editorScroll = ref({ top: 0, left: 0 })
function syncEditorScroll(event: Event): void {
  const { scrollTop: top, scrollLeft: left } = event.target as HTMLTextAreaElement
  editorScroll.value = { top, left }
}

// 保存目标固定为已加载工作区的作业，不随路由参数变化，避免旧编辑写入新作业。
let editingAssignmentId = ''
let editingUserId = auth.identity?.id ?? ''
let loadGeneration = 0
const leaveDialog = ref<HTMLDialogElement | null>(null)
let leaveResolution: ((leave: boolean) => void) | null = null
const leaveBusy = ref(false)

const { state: saveState, scheduleSave, cancelPending, flush, recover, resolveConflict, reset, pause } = useDebouncedSave(
  async (data: WorkspaceWrite, token: string) => {
    if (auth.identity?.id !== editingUserId || auth.phase !== 'authenticated') throw new Error('请重新登录后恢复本地作品。')
    try { return await api.saveWorkspace(editingAssignmentId, data, { csrfToken: token }) }
    catch (error) { await pageError(error); throw error }
  },
  () => auth.ensureCsrfToken(),
  1500,
  async () => (await api.getWorkspace(editingAssignmentId)).data,
)

watch(() => route.params.id, async () => {
  const generation = ++loadGeneration
  outputOpen.value = false
  workspaceView.value = 'code'
  mobilePreview.value = false
  const loadingId = assignmentId.value
  void assignmentQuery.load()
  await query.load()
  if (query.data.value && generation === loadGeneration && loadingId === assignmentId.value) {
    editingAssignmentId = loadingId
    editingUserId = auth.identity?.id ?? ''
    reset(query.data.value.revision)
    fileContents.value = {}
    for (const file of query.data.value.files) {
      fileContents.value[file.path] = file.content
    }
    activeTab.value = query.data.value.activeFile
    const retained = takeWorkspace(editingUserId, loadingId)
    if (retained) {
      fileContents.value = Object.fromEntries(retained.draft.files.map(f => [f.path, f.content]))
      activeTab.value = retained.draft.activeFile
      reflection.value = retained.reflection
      scheduleSave(retained.draft)
      pause()
      saveState.value.serverSnapshot = query.data.value
      saveState.value.error = '已恢复本账号的本地编辑，请比较服务端内容后明确恢复或合并。'
    }
  }
}, { immediate: true })

const currentFile = computed(() => {
  return query.data.value?.files.find(f => f.path === activeTab.value)
})
const editorContent = computed(() => fileContents.value[activeTab.value] ?? currentFile.value?.content ?? '')
const formatting = ref(false)
const formatMessage = ref('')
watch([assignmentId, activeTab, editorContent], () => { formatMessage.value = '' })
// Textareas normalize CR and CRLF when displaying a value. Match that display without changing the saved source.
const editorDisplay = computed(() => editorContent.value.replace(/\r\n?/g, '\n'))
const syntax = computed(() => highlightEditorSource(activeTab.value, editorDisplay.value))
const lineCount = computed(() => editorDisplay.value.split('\n').length)
const lineNumbers = computed(() => Array.from({ length: lineCount.value }, (_, index) => index + 1).join('\n'))

const canSave = computed(() => {
  return query.data.value?.canSave ?? false
})

const detail = computed(() => assignmentQuery.data.value)
const isWebLab = computed(() => detail.value?.type === 'web_lab')
const offeringId = computed(() => detail.value?.id === assignmentId.value ? detail.value?.offeringId : undefined)
const offeringQuery = usePageQuery(async signal => {
  const id = offeringId.value
  return id ? (await coursesApi().getOffering(id, { signal })).data : null
})
watch(offeringId, () => { void offeringQuery.load() }, { immediate: true })
const selfStudy = computed(() => offeringQuery.status.value === 'success'
  && offeringQuery.data.value?.id === offeringId.value && isSelfStudyCourse(offeringQuery.data.value))
const requirements = computed(() => detail.value?.requirements ?? [])
const rubric = computed(() => detail.value?.rubric ?? [])
const typeLabel = computed(() => assignmentTypeLabel(detail.value?.type))
const stateLabel = computed(() => assignmentStateLabel(detail.value?.assignmentState ?? 'NOT_STARTED'))
const due = computed(() => dueInfo(detail.value?.dueAt, detail.value?.overdue ?? false))
const lateText = computed(() => detail.value?.lateUntil ? formatShortTime(detail.value.lateUntil) : '不接受补交')
const attemptsText = computed(() => {
  const data = detail.value
  if (typeof data?.attemptsUsed !== 'number' || typeof data?.maxAttempts !== 'number') return ''
  return `${data.attemptsUsed}/${data.maxAttempts}${data.allowResubmit ? ' · 批阅前可重交' : ''}`
})

const submitBlockedLabels: Record<string, string> = {
  OFFERING_ARCHIVED: '教学班已归档',
  ASSIGNMENT_ARCHIVED: '作业已归档',
  RESUBMIT_AFTER_REVIEW: '已评价，不能再次提交',
  RESUBMIT_NOT_ALLOWED: '本作业不允许重新提交',
  ATTEMPT_LIMIT_REACHED: '提交次数已用完',
  SUBMISSION_CLOSED: '提交窗口已关闭',
}

const submissionEligible = computed(() => assignmentQuery.data.value?.canSubmit === true)
const submitBlockedText = computed(() => {
  const data = assignmentQuery.data.value
  if (!data || data.canSubmit !== false) return null
  return submitBlockedLabels[data.submissionBlockedReason ?? ''] ?? '当前不可提交'
})

const hasUnsavedEdits = computed(() =>
  saveState.value.pendingSave || saveState.value.saving || saveState.value.error !== null)
const canRunChecks = computed(() => auth.config?.features.serverChecks === true)
const check = useWorkspaceCheck(
  () => assignmentId.value,
  () => query.status.value === 'success' && query.data.value?.assignmentId === assignmentId.value
    ? query.data.value.revision : null,
  () => API_MODE === 'real'
    && assignmentQuery.status.value === 'success' && detail.value?.id === assignmentId.value
    && (detail.value?.type === 'web_lab' || detail.value?.type === 'sql_text'),
)
const frozen = computed(() => submitting.value || actions.pending.value || check.preparing.value)
// 持久只读用 readonly：文字仍可选中复制（归档后学生要能取回自己的作品）。
// disabled 只留给提交、检查进行中的瞬时冻结。
const readOnly = computed(() => !canSave.value || auth.phase !== 'authenticated')
const checkIsStale = computed(() => check.checkedRevision.value !== null
  && (hasUnsavedEdits.value || check.checkedRevision.value !== saveState.value.lastSavedRevision))
const checkSummary = computed(() => {
  if (check.preparing.value) return '准备检查…'
  if (check.error.value || check.result.value?.error) return '检查未完成'
  if (check.status.value === 'queued') return '排队中…'
  if (check.status.value === 'running') return '正在检查…'
  const result = check.result.value?.result
  if (result) return `通过 ${result.passed} / ${result.total} 项${checkIsStale.value ? ' · 旧版本' : ''}`
  if (check.configured.value === false) return '未配置'
  return canRunChecks.value ? '尚未检查' : '服务不可用'
})
const passedPracticeOffering = computed(() => selfStudy.value && canSave.value && !checkIsStale.value && passedSelfCheck(check.result.value)
  ? offeringId.value : undefined)
const practiceQuery = useSelfStudyPractices(() => passedPracticeOffering.value)
const nextPractice = computed(() => canRunChecks.value
  ? nextSelfStudyPractice(practiceQuery.practices.value, assignmentId.value) : undefined)
const allPracticesPassed = computed(() => practiceQuery.practices.value.length > 0
  && practiceQuery.passedCount.value === practiceQuery.practices.value.length)

function startCheck(): void {
  if (!canRunChecks.value || !canSave.value || frozen.value || saveState.value.paused) return
  void check.start(async () => {
    const version = saveState.value.lastSavedRevision
    const retryFailedVersion = check.status.value === 'error' && check.checkedRevision.value === version
    if ((version === 0 || retryFailedVersion) && !hasUnsavedEdits.value) {
      scheduleSave(currentDraft())
    }
    if (!await flush() || saveState.value.lastSavedRevision <= 0) {
      throw new Error('最新作品未能保存，请恢复保存后再运行自动检查。')
    }
    return saveState.value.lastSavedRevision
  })
}

function currentDraft(): WorkspaceWrite {
  return { baseRevision: saveState.value.lastSavedRevision, activeFile: activeTab.value as WorkspaceWrite['activeFile'],
    files: Object.entries(fileContents.value).map(([path, content]) => ({ path: path as WorkspaceWrite['activeFile'], content })) }
}
watch(() => auth.identity?.id, id => {
  if (id === editingUserId) return
  if (!id && editingAssignmentId && (hasUnsavedEdits.value || reflection.value)) {
    retainWorkspace({ userId: editingUserId, assignmentId: editingAssignmentId, draft: currentDraft(), reflection: reflection.value })
  }
  pause()
  if (id) { cancelPending(); fileContents.value = {}; reflection.value = ''; void query.load() }
}, { flush: 'sync' })

function finishLeave(leave: boolean): void {
  if (leave) { cancelPending(); reflection.value = '' }
  leaveDialog.value?.close()
  leaveResolution?.(leave)
  leaveResolution = null
}
async function waitAndLeave(): Promise<void> {
  leaveBusy.value = true
  const saved = saveState.value.paused ? await recover() : await flush()
  leaveBusy.value = false
  if (saved && !reflection.value) finishLeave(true)
}
function restoreServer(): void {
  const server = saveState.value.serverSnapshot
  if (!server || saveState.value.recovering) return
  fileContents.value = Object.fromEntries(server.files.map(f => [f.path, f.content]))
  activeTab.value = server.activeFile
  reset(server.revision)
}

const canSubmit = computed(() => {
  return canSave.value && submissionEligible.value && !frozen.value
    && (saveState.value.lastSavedRevision > 0 || hasUnsavedEdits.value)
})

async function guardUnsavedEdits(to: RouteLocationNormalized): Promise<boolean> {
  // 会话失效的内存恢复由身份监听保留；主动退出由认证层清除。
  if (auth.phase !== 'authenticated' || to.name === 'login') {
    cancelPending()
    return true
  }
  if (frozen.value) return false
  if (!hasUnsavedEdits.value && !reflection.value) return true
  if (!reflection.value && await flush()) return true
  await nextTick()
  leaveDialog.value?.showModal()
  return new Promise(resolve => { leaveResolution = resolve })
}

onBeforeRouteLeave(to => guardUnsavedEdits(to))
onBeforeRouteUpdate((to, from) => to.params['id'] === from.params['id'] ? true : guardUnsavedEdits(to))

function warnBeforeUnload(event: BeforeUnloadEvent): void {
  if (!hasUnsavedEdits.value && !reflection.value) return
  event.preventDefault()
  event.returnValue = ''
}
window.addEventListener('beforeunload', warnBeforeUnload)

function handleFileEdit(content: string): void {
  if (!query.data.value || !canSave.value || frozen.value) return
  fileContents.value[activeTab.value] = content

  const files = query.data.value.files.map(f => ({
    path: f.path,
    content: f.path === activeTab.value ? content : (fileContents.value[f.path] ?? f.content)
  }))

  const baseRevision = saveState.value.saving
    ? saveState.value.inflightBaseRevision
    : (saveState.value.lastSavedRevision > 0 ? saveState.value.lastSavedRevision : query.data.value.revision)

  scheduleSave({
    baseRevision,
    files,
    activeFile: activeTab.value as 'index.html' | 'style.css' | 'script.js' | 'answer.sql' | 'answer.md'
  })
}

async function formatCurrentFile(): Promise<void> {
  const file = activeTab.value
  if (!canFormatEditorFile(file) || readOnly.value || frozen.value || formatting.value) return
  const generation = loadGeneration
  const source = editorContent.value
  formatting.value = true
  formatMessage.value = ''
  try {
    const formatted = await formatEditorSource(file, source)
    if (generation !== loadGeneration || activeTab.value !== file || editorContent.value !== source
      || readOnly.value || frozen.value) return
    if (formatted !== source) handleFileEdit(formatted)
    else formatMessage.value = '代码已符合格式。'
  } catch {
    if (generation === loadGeneration && activeTab.value === file) formatMessage.value = '格式化失败，请重试。'
  } finally {
    formatting.value = false
  }
}

/** 把纯文本操作写回工作区，等 `:value` 应用到 DOM 后再恢复光标与选区。 */
function applyEdit(edit: TextEdit): void {
  handleFileEdit(edit.value)
  void nextTick(() => {
    const element = editorRef.value
    if (!element) return
    element.selectionStart = Math.min(edit.start, element.value.length)
    element.selectionEnd = Math.min(edit.end, element.value.length)
  })
}

// Tab 会被编辑器吃掉，所以沿用主流编辑器的「Esc 后再按 Tab 才移出焦点」约定，保住键盘可达性。
let tabEscape = false

function onEditorKeydown(event: KeyboardEvent): void {
  if (event.isComposing) return
  if (event.key === 'Escape') { tabEscape = true; return }
  const modified = event.ctrlKey || event.metaKey
  if (modified && event.key.toLowerCase() === 's') {
    event.preventDefault()
    if (!saveState.value.paused && !frozen.value && auth.phase === 'authenticated') void flush()
    return
  }
  if (event.key === 'Tab') {
    const leave = tabEscape
    tabEscape = false
    // 只读或冻结时不能改内容，这时必须放行 Tab，否则焦点被永久困在编辑器里。
    if (leave || readOnly.value || frozen.value) return
    event.preventDefault()
    const element = editorRef.value
    if (!element) return
    applyEdit(event.shiftKey
      ? outdent(element.value, element.selectionStart, element.selectionEnd)
      : indent(element.value, element.selectionStart, element.selectionEnd))
    return
  }
  tabEscape = false
  if (event.key !== 'Enter' || event.shiftKey || modified || event.altKey) return
  const element = editorRef.value
  if (!element || readOnly.value || frozen.value) return
  event.preventDefault()
  applyEdit(newline(element.value, element.selectionStart, element.selectionEnd))
}

/** 执行器的通用文案没有信息量（见 backend/check-runner/web-check.mjs），重复渲染只是噪音。 */
const GENERIC_CHECK_MESSAGES = new Set(['未通过，请检查对应结构、内容或样式。', '符合此项要求。'])

function itemDetail(message: string): string {
  return GENERIC_CHECK_MESSAGES.has(message) ? '' : message
}

function openSubmitDialog(): void {
  if (!canSubmit.value) return
  confirmSubmit.value = false
  submitFailure.value = null
  submitDialog.value?.showModal()
}

async function runPreview(): Promise<void> {
  const generation = loadGeneration
  if (window.matchMedia('(max-width: 1100px)').matches) problemVisible.value = false
  outputOpen.value = true
  workspaceView.value = 'preview'
  await nextTick()
  if (generation === loadGeneration && outputOpen.value) previewRef.value?.run()
}

async function closePreview(): Promise<void> {
  outputOpen.value = false
  workspaceView.value = 'code'
  await nextTick()
  if (!outputOpen.value) editorRef.value?.focus({ preventScroll: true })
}

function disableLeavingPreview(element: Element): void {
  (element as HTMLElement).inert = true
}

async function resumeEditing(): Promise<void> {
  if (window.matchMedia('(max-width: 767px)').matches) ai.closePanel()
  workspaceView.value = 'code'
  await nextTick()
  editorRef.value?.focus()
}

/** AI 求助前先把工作区落到服务端：后端按 revision 快照，提问才能带上最新代码。 */
async function prepareWorkspaceForAi(): Promise<number> {
  if (frozen.value) throw new Error('正在提交作业，请稍后再求助。')
  if (!canSave.value) throw new Error('当前工作区为只读，不能请求 AI 辅导。')
  if (saveState.value.paused) throw new Error('工作区有未处理的冲突或保存错误，请先恢复保存再求助。')
  const files = Object.entries(fileContents.value).map(([path, content]) => ({ path, content }))
  if (new TextEncoder().encode(JSON.stringify(files)).byteLength > 16_384) {
    throw new Error('工作区超过 16 KiB。请取消附带工作区，或选中需要讨论的代码后插入问题。')
  }
  if (saveState.value.lastSavedRevision === 0 && !hasUnsavedEdits.value) scheduleSave(currentDraft())
  if (!await flush() || saveState.value.lastSavedRevision <= 0) {
    throw new Error('最新修改尚未保存，暂不能请求 AI 辅导。')
  }
  return saveState.value.lastSavedRevision
}

function selectedCodeForAi(): string {
  const editor = editorRef.value
  return editor ? editor.value.slice(editor.selectionStart, editor.selectionEnd) : ''
}

useAiScope(() => {
  const assignment = detail.value
  if (assignment?.id !== assignmentId.value || !assignmentId.value) return null
  return {
    scopeRef: { scopeType: 'assignmentWork', objectId: assignment.id },
    title: assignment.title,
    description: '辅导会参考你的问题、实际尝试和课程资料。附上工作区时会先保存最新代码。',
    citationOfferingId: assignment.offeringId,
    helpAssignmentId: assignment.id,
    hasTeacher: offeringQuery.status.value === 'success' && offeringQuery.data.value?.id === assignment.offeringId
      ? offeringQuery.data.value.teachers.length > 0 : undefined,
    workspace: canSave.value && !readOnly.value ? {
      label: assignment.title,
      prepare: prepareWorkspaceForAi,
      selectedCode: selectedCodeForAi,
      resumeEditing,
    } : undefined,
  }
})

function closeSubmitDialog(): void {
  if (frozen.value) return
  submitDialog.value?.close()
  confirmSubmit.value = false
}

async function submitAssignment(): Promise<void> {
  if (!canSubmit.value || !confirmSubmit.value) return

  submitFailure.value = null
  submitting.value = true
  const frozenReflection = reflection.value
  const saved = await flush()
  if (!saved || saveState.value.lastSavedRevision <= 0) {
    submitting.value = false
    submitFailure.value = `最新修改未能保存，已停止提交。${saveState.value.error ?? ''}`
    return
  }

  const result = await actions.run(
    token => api.submitAssignment(assignmentId.value, {
      workspaceRevision: saveState.value.lastSavedRevision,
      reflection: frozenReflection
    }, { csrfToken: token }),
    '作业已提交成功'
  )

  submitting.value = false
  if (result) {
    reflection.value = ''
    closeSubmitDialog()
    await router.push({ name: 'student-assignment', params: { id: assignmentId.value } })
  }
}

onBeforeUnmount(() => {
  loadGeneration++
  leaveResolution?.(false)
  window.removeEventListener('beforeunload', warnBeforeUnload)
  cancelPending()
  closeSubmitDialog()
})
</script>

<template>
  <div class="workspace-page sr-workspace">
    <header class="ws-head">
      <div class="grow">
        <p class="page-eyebrow"><RouterLink :to="{ name: 'student-assignment', params: { id: assignmentId } }">← 作业详情</RouterLink></p>
        <h1 class="page-title" tabindex="-1">{{ assignmentQuery.data.value?.title ?? '工作区' }}</h1>
      </div>
      <span v-if="query.data.value" class="save-st" role="status" aria-live="polite">
        <span v-if="saveState.error || saveState.paused">未保存</span>
        <span v-else-if="saveState.saving">保存中…</span>
        <span v-else-if="saveState.pendingSave">待保存</span>
        <span v-else-if="saveState.lastSavedRevision > 0">r{{ saveState.lastSavedRevision }}</span>
      </span>
      <div class="ws-head-actions">
        <UiButton
          v-if="query.status.value === 'success' && query.data.value"
          class="ws-problem-toggle"
          variant="secondary"
          :aria-expanded="problemVisible"
          aria-controls="workspace-problem"
          :aria-label="problemVisible ? '收起题目' : '展开题目'"
          @click="problemVisible = !problemVisible"
        >
          <AppIcon :name="problemVisible ? 'panelLeftClose' : 'panelLeftOpen'" :size="17" />
          <span>题目</span>
        </UiButton>
        <UiButton v-if="isWebLab" class="ws-run" variant="secondary" title="预览网页效果" @click="runPreview">
          <AppIcon name="play" :size="15" />
          <span>运行</span>
        </UiButton>
        <UiButton
          v-if="check.configured.value"
          :variant="selfStudy ? 'primary' : 'secondary'"
          :disabled="!canRunChecks || !canSave || frozen || saveState.paused || check.running.value"
          @click="startCheck"
        >
          {{ check.preparing.value ? '准备检查…' : check.status.value === 'error' ? '重新检查' : '自动检查' }}
        </UiButton>
        <UiButton
          class="ws-submit"
          :variant="selfStudy ? 'secondary' : 'primary'"
          :disabled="!canSubmit"
          @click="openSubmitDialog"
        >
          <span>提交作业</span>
          <AppIcon name="arrowRight" :size="17" />
        </UiButton>
      </div>
    </header>

    <ApiState :status="query.status.value" :error="query.error.value" @retry="query.load" />
    <ApiState v-if="assignmentQuery.status.value === 'error'" :status="assignmentQuery.status.value" :error="assignmentQuery.error.value" @retry="assignmentQuery.load" />
    <ActionNotice :error="actions.error.value" :message="actions.message.value" />

    <UiNotice v-if="saveState.error" tone="error">
      {{ saveState.error }}
    </UiNotice>
    <UiButton v-if="saveState.paused" variant="secondary" :disabled="saveState.recovering || saveState.saving || auth.phase !== 'authenticated'" @click="recover">读取服务端并恢复保存</UiButton>
    <section v-if="saveState.serverSnapshot" class="conflict" aria-label="比较工作区版本">
      <h2>服务端版本 r{{ saveState.serverSnapshot.revision }}</h2>
      <p class="meta">本地作品保留在下方编辑器。比较后可编辑合并，再明确保存。</p>
      <details v-for="file in saveState.serverSnapshot.files" :key="file.path" class="snap-file">
        <summary><code>{{ file.path }}</code></summary>
        <pre>{{ file.content }}</pre>
      </details>
      <div class="conflict-actions">
        <UiButton :disabled="!saveState.serverSnapshot.canSave || saveState.recovering" @click="resolveConflict(currentDraft())">确认保存编辑器中的合并结果</UiButton>
        <UiButton variant="secondary" :disabled="saveState.recovering" @click="restoreServer">放弃本地文件，恢复服务端版本</UiButton>
      </div>
    </section>

    <UiNotice v-if="canSave && submitBlockedText" tone="info" role="status">
      暂不能正式提交：{{ submitBlockedText }}。仍可保存练习内容。
    </UiNotice>

    <UiNotice v-if="query.data.value && !canSave" tone="info">
      {{ query.data.value.saveBlockedReason === 'OFFERING_ARCHIVED' ? '教学班已归档' : '作业已归档' }}，工作区为只读。
    </UiNotice>

    <template v-if="query.status.value === 'success' && query.data.value">
      <div class="ws-ide-grid" :class="{ 'is-problem-collapsed': !problemVisible }">
        <div class="ws-problem-slot" :inert="!problemVisible">
          <aside id="workspace-problem" class="ws-problem" aria-label="题目与要求">
            <div class="ws-problem-head">题目</div>
            <div class="ws-problem-body">
              <div class="ws-prob-compact">
                <span v-if="due.hasDue" class="ws-prob-due" :data-tone="due.overdue ? 'late' : ''">{{ due.relative }}</span>
                <span v-if="attemptsText" class="ws-prob-attempts">{{ attemptsText }}</span>
              </div>

              <section class="ws-prob-block">
                <SafeMarkdown v-if="detail?.description" :content="detail.description" />
                <p v-else class="meta">按下面的要求完成作答。</p>
              </section>

              <section v-if="requirements.length" class="ws-prob-block">
                <h3 class="ws-prob-section-title">要求</h3>
                <ol class="ws-req"><li v-for="(req, index) in requirements" :key="index"><SafeMarkdown :content="req" /></li></ol>
              </section>

              <section v-if="rubric.length" class="ws-prob-block">
                <h3 class="ws-prob-section-title">评分标准</h3>
                <table class="ws-rubric">
                  <thead><tr><th>评分项</th><th class="r">分值</th></tr></thead>
                  <tbody><tr v-for="criterion in rubric" :key="criterion.criterionId"><td>{{ criterion.title }}<span v-if="criterion.description" class="crit-desc">{{ criterion.description }}</span></td><td class="r num">{{ criterion.maxScore }}</td></tr></tbody>
                </table>
              </section>

              <RouterLink class="ws-prob-link" :to="{ name: 'student-assignment', params: { id: assignmentId } }">提交记录与评价 →</RouterLink>
            </div>
          </aside>
        </div>

        <section class="ws-work" aria-label="作答区">
          <div v-if="isWebLab" class="ws-view-switch" role="group" aria-label="作答视图">
            <button type="button" aria-controls="workspace-code-pane" :aria-pressed="workspaceView === 'code'" @click="workspaceView = 'code'">代码</button>
            <button type="button" :aria-controls="outputOpen ? 'workspace-preview-pane' : undefined" :aria-pressed="workspaceView === 'preview'" @click="outputOpen ? workspaceView = 'preview' : runPreview()">预览</button>
          </div>
          <div class="ws-work-inner" :class="{ 'has-output': outputOpen }" :data-view="workspaceView">
            <div id="workspace-code-pane" class="ws-code-shell">
              <div class="file-tabs">
                <div class="file-tab-list" role="tablist" aria-label="文件切换">
                  <button
                    v-for="(file, index) in query.data.value.files"
                    :id="`workspace-file-tab-${index}`"
                    :key="file.path"
                    type="button"
                    role="tab"
                    class="file-tab"
                    :aria-selected="activeTab === file.path"
                    :tabindex="activeTab === file.path ? 0 : -1"
                    @click="activeTab = file.path"
                    @keydown="onTablistKeydown($event, activateFileTab)"
                  >
                    <AppIcon class="file-tab-icon" :name="fileIcons[file.path] ?? 'fileText'" :size="15" aria-hidden="true" />
                    <span>{{ file.path }}</span>
                  </button>
                </div>
                <UiButton
                  v-if="canFormatEditorFile(activeTab)"
                  class="file-format"
                  variant="secondary"
                  aria-label="格式化代码"
                  title="格式化当前文件"
                  :aria-busy="formatting"
                  :disabled="readOnly || frozen || formatting"
                  @click="formatCurrentFile"
                >
                  <AppIcon name="alignLeft" :size="15" aria-hidden="true" />
                  <span>{{ formatting ? '格式化中…' : '格式化' }}</span>
                </UiButton>
              </div>
              <p v-if="formatMessage" class="file-format-message" role="status">{{ formatMessage }}</p>

              <section class="editor" role="tabpanel" :aria-labelledby="activeTabIndex >= 0 ? `workspace-file-tab-${activeTabIndex}` : undefined"
                :style="{ '--gutter-columns': String(lineCount).length }">
                <div class="editor-gutter" aria-hidden="true">
                  <div class="editor-lines" :style="{ transform: `translateY(${-editorScroll.top}px)` }">{{ lineNumbers }}</div>
                </div>
                <div class="editor-input" :class="{ 'has-syntax': syntax.length, 'is-readonly': readOnly, 'is-frozen': frozen }">
                  <div v-if="syntax.length" class="editor-highlight" aria-hidden="true">
                    <div class="editor-code" :style="{ transform: `translate(${-editorScroll.left}px, ${-editorScroll.top}px)` }"><span v-for="(token, index) in syntax" :key="index" :data-kind="token.kind">{{ token.text }}</span></div>
                  </div>
                  <textarea
                    ref="editorRef"
                    :value="editorContent"
                    :readonly="readOnly"
                    :disabled="frozen"
                    class="workspace-editor"
                    :aria-label="activeTab"
                    title="Tab 缩进，Shift+Tab 反缩进，Esc 后 Tab 可移出编辑器"
                    rows="20"
                    wrap="off"
                    spellcheck="false"
                    @scroll="syncEditorScroll"
                    @keydown="onEditorKeydown"
                    @input="handleFileEdit(($event.target as HTMLTextAreaElement).value)"
                  />
                </div>
              </section>
            </div>

            <Transition name="ws-preview" @before-leave="disableLeavingPreview">
              <section v-if="isWebLab && outputOpen" id="workspace-preview-pane" class="ws-output" aria-label="运行结果">
                <div class="ws-output-head">
                  <span class="ws-output-title">运行结果</span>
                  <div class="ws-output-actions">
                    <button type="button" :aria-pressed="mobilePreview" aria-label="390px 预览宽度" @click="mobilePreview = !mobilePreview">390px</button>
                    <button type="button" @click="previewRef?.run()">重新运行</button>
                    <button type="button" @click="closePreview" aria-label="关闭运行结果">关闭</button>
                  </div>
                </div>
                <WebPreview
                  ref="previewRef"
                  :key="editingAssignmentId"
                  :files="fileContents"
                  :offering-id="detail?.offeringId"
                  :assignment-id="editingAssignmentId"
                  :mobile="mobilePreview"
                />
              </section>
            </Transition>
          </div>

          <details v-if="check.configured.value !== null || check.error.value" :key="assignmentId" class="ws-check" aria-label="自动检查结果">
            <summary>
              <span>自动检查</span>
              <span class="ws-check-summary" role="status">{{ checkSummary }}</span>
            </summary>
            <div class="ws-check-body">
              <p v-if="isWebLab && check.configured.value" class="meta">检查 HTML/CSS 静态结构与样式，不执行 JavaScript。</p>
              <p v-if="check.configured.value && !canRunChecks" class="meta">自动检查服务当前不可用。</p>
              <p v-if="check.checkedRevision.value !== null" class="meta">
                检查版本 r{{ check.checkedRevision.value }}。{{ checkIsStale ? '此结果对应旧版本。重新检查可更新判题结果和 AI 排错依据。' : '' }}
              </p>
              <ApiState v-if="check.error.value" status="error" :error="check.error.value" @retry="check.retry" />
              <UiNotice v-else-if="check.result.value?.error" tone="error" role="alert">
                检查未完成。{{ check.result.value.error.message }}
                <span v-if="canRunChecks && canSave">可重新检查当前作品。</span>
              </UiNotice>
              <template v-else-if="check.result.value?.result">
                <p>{{ selfStudy ? '这是练习自测结果。' : '正式成绩以教师评价为准。' }}</p>
                <div v-if="passedPracticeOffering" class="ws-practice-next">
                  <ApiState :status="practiceQuery.status.value" :error="practiceQuery.error.value" @retry="practiceQuery.load" />
                  <RouterLink v-if="nextPractice" class="button primary" :to="{ name: 'student-workspace', params: { id: nextPractice.task.id } }">
                    下一题 · {{ nextPractice.task.title }}
                  </RouterLink>
                  <RouterLink v-else-if="allPracticesPassed" class="button primary" :to="{ name: 'course', params: { offeringId: passedPracticeOffering } }">回课程继续学</RouterLink>
                  <RouterLink :to="{ name: 'student-progress', params: { offeringId: passedPracticeOffering } }">查看自测记录</RouterLink>
                </div>
                <ol class="ws-check-items">
                  <li v-for="(item, index) in check.result.value.result.items" :key="item.ruleId" :data-status="item.status">
                    <span class="ws-check-no">第 {{ index + 1 }} 项</span>
                    <span class="ws-check-state">{{ item.status === 'pass' ? '通过' : '未通过' }}</span>
                    <span v-if="item.title" class="ws-check-detail">{{ item.title }}</span>
                    <span v-else-if="itemDetail(item.message)" class="ws-check-detail">{{ itemDetail(item.message) }}</span>
                  </li>
                </ol>
                <pre v-if="check.result.value.result.output">{{ check.result.value.result.output }}</pre>
                <p v-if="check.result.value.result.truncated" class="meta">输出已截断。</p>
              </template>
              <p v-else-if="check.configured.value === false">此作业尚未配置自动检查。</p>
            </div>
          </details>
        </section>
      </div>
    </template>

    <dialog
      ref="submitDialog"
      class="teacher-dialog teacher-confirm"
      aria-labelledby="submit-title"
      @close="confirmSubmit = false"
      @cancel="frozen && $event.preventDefault()"
    >
      <h2 id="submit-title">提交作业</h2>
      <p>提交前会保存最新编辑，教师收到的是这一版不可变内容。</p>
      <p class="meta">提交后仍可继续编辑，但本次提交版本不变。</p>

      <label for="reflection">完成反思（必填）：</label>
      <textarea
        id="reflection"
        v-model="reflection"
        rows="4"
        placeholder="简述你的实现思路、遇到的问题及解决方法..."
        :disabled="frozen"
      />

      <label class="teacher-checkbox">
        <input
          v-model="confirmSubmit"
          type="checkbox"
          :disabled="frozen"
        />
        我确认提交这个版本
      </label>

      <ActionNotice :error="actions.error.value" :message="null" />
      <UiNotice v-if="submitFailure" tone="error">{{ submitFailure }}</UiNotice>

      <div class="teacher-dialog-actions">
        <UiButton
          variant="secondary"
          :disabled="frozen"
          @click="closeSubmitDialog"
        >
          取消
        </UiButton>
        <UiButton
          variant="primary"
          :disabled="actions.pending.value || submitting || !confirmSubmit || !reflection.trim()"
          @click="submitAssignment"
        >
          {{ submitting ? '正在保存最新修改...' : actions.pending.value ? '正在提交...' : '确认提交' }}
        </UiButton>
      </div>
    </dialog>
    <dialog ref="leaveDialog" class="teacher-dialog" aria-labelledby="leave-title" @cancel.prevent="finishLeave(false)">
      <h2 id="leave-title">还有未保存的内容</h2>
      <p>可以等待文件保存、留在页面处理，或明确放弃本地修改。</p>
      <p v-if="reflection">反思只随正式提交保存。请留在页面完成提交，或明确放弃反思。</p>
      <p v-if="saveState.error" role="alert">{{ saveState.error }}</p>
      <UiButton :disabled="leaveBusy" @click="waitAndLeave">等待保存</UiButton>
      <UiButton variant="secondary" :disabled="leaveBusy" @click="finishLeave(false)">留在页面</UiButton>
      <UiButton variant="secondary" :disabled="leaveBusy" @click="finishLeave(true)">放弃修改并离开</UiButton>
    </dialog>
  </div>
</template>

<style scoped>
.ws-head-actions {
  flex-wrap: wrap;
  justify-content: flex-end;
}
.ws-problem-toggle {
  gap: 6px;
  white-space: nowrap;
}
.ws-work { flex: 1; min-width: 0; container: workspace / inline-size; }
.ws-work-inner {
  display: grid;
  grid-template: minmax(0, 1fr) / minmax(0, 1fr);
  height: max(440px, calc(100dvh - 320px));
}
.ws-code-shell { display: flex; flex-direction: column; min-width: 0; min-height: 0; }
.ws-view-switch {
  display: flex;
  gap: var(--space-1);
  margin-bottom: var(--space-2);
}
.ws-view-switch button, .ws-output-actions button {
  min-height: var(--min-touch);
  padding-inline: var(--space-2);
  border: 0;
  border-radius: var(--radius-control);
  background: transparent;
  color: var(--muted);
  font: inherit;
  cursor: pointer;
}
.ws-view-switch button { flex: 1; font-size: var(--fs-control); }
.ws-view-switch button:hover, .ws-output-actions button:hover { background: var(--accent-subtle); color: var(--accent); }
.ws-view-switch button[aria-pressed="true"], .ws-output-actions button[aria-pressed="true"] {
  background: var(--accent-subtle);
  color: var(--accent);
  font-weight: 600;
}
.ws-output {
  display: flex;
  flex-direction: column;
  min-width: 0;
  min-height: 0;
  overflow: hidden;
  border: 1px solid var(--line);
  border-radius: var(--radius-panel);
  background: var(--surface);
}
.ws-output-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 0 var(--space-2);
  padding: 0 var(--space-2) 0 var(--space-3);
  border-bottom: 1px solid var(--line);
  background: var(--sunken);
  font-size: var(--fs-meta);
}
.ws-output-title { font-weight: 600; }
.ws-output-actions { display: flex; flex-wrap: wrap; align-items: center; gap: var(--space-1); }
.ws-output-actions button { min-height: 36px; white-space: nowrap; }
.ws-output-actions button:focus-visible { outline-offset: -2px; }
@media (pointer: coarse) {
  .ws-output-actions button { min-height: var(--min-touch); }
}
@container workspace (width < 820px) {
  .ws-work-inner > :is(.ws-code-shell, .ws-output) { grid-area: 1 / 1; }
  .ws-work-inner[data-view="preview"] > .ws-code-shell,
  .ws-work-inner[data-view="code"] > .ws-output { visibility: hidden; }
}
@container workspace (min-width: 820px) {
  .ws-view-switch { display: none; }
  .ws-work-inner { grid-template-columns: minmax(0, 1fr) 0%; column-gap: 0; }
  .ws-work-inner.has-output {
    grid-template-columns: minmax(0, 1fr) calc(50% - var(--space-3) / 2);
    column-gap: var(--space-3);
  }
}
@media (max-width: 760px) {
  .ws-work-inner { height: clamp(360px, 62dvh, 560px); }
}
.file-tab-list {
  display: flex;
  align-items: center;
  gap: var(--space-1);
  min-width: 0;
  padding-block: 3px;
  overflow-x: auto;
  scrollbar-width: none;
}
.file-tab {
  display: inline-flex;
  flex: none;
  align-items: center;
  gap: var(--space-1);
  min-height: 30px;
  padding: 0 var(--space-2);
  border: 1px solid transparent;
  border-radius: var(--radius-control);
  background: transparent;
  color: var(--muted);
  font: 13px / 1.4 Consolas, 'Cascadia Code', monospace;
  white-space: nowrap;
  cursor: pointer;
}
.file-tab:hover { background: var(--surface); color: var(--ink); }
.file-tab[aria-selected="true"] {
  background: var(--accent-subtle);
  color: var(--accent);
  font-weight: 600;
}
.file-tab-list .file-tab:focus-visible { outline-width: 2px; outline-offset: -1px; }
@media (max-width: 640px) {
  .file-tab { padding-inline: var(--space-1); }
  .file-tab-icon { display: none; }
}
.file-tabs .file-format.button {
  flex: none;
  align-self: center;
  min-height: 30px;
  margin: 3px 0 3px auto;
  padding: 0 var(--space-2);
  gap: var(--space-1);
  border-radius: var(--radius-control);
  font-size: var(--fs-meta);
  font-weight: 600;
}
.file-tabs .file-format.button:focus-visible { outline-offset: -2px; }
@media (pointer: coarse) {
  .file-tab, .file-tabs .file-format.button { min-height: var(--min-touch); }
}
.file-format-message { margin: 0; padding: var(--space-1) var(--space-3); color: var(--muted); font-size: var(--fs-meta); }
.editor {
  display: grid;
  grid-template-columns: calc(var(--gutter-columns) * 1ch + 1.25rem) minmax(0, 1fr);
  font: 14px / 1.65 Consolas, 'Cascadia Code', monospace;
  color: var(--ink);
}
.editor-gutter, .editor-input { position: relative; min-width: 0; overflow: hidden; }
.editor-gutter { border-inline-end: 1px solid var(--line); background: var(--sunken); }
.editor-lines, .editor-code, .workspace-editor {
  box-sizing: border-box;
  font: inherit;
  font-variant-ligatures: none;
  letter-spacing: normal;
  white-space: pre;
  tab-size: 2;
}
.editor-lines { position: absolute; inset-inline: 0; padding: 14px 7px; text-align: end; color: var(--muted); user-select: none; }
.editor-input.is-readonly, .editor-input.is-frozen { background: var(--sunken); }
.editor-highlight { position: absolute; inset: 0; overflow: hidden; pointer-events: none; }
.editor-code { width: max-content; padding: 14px 16px; }
.workspace-editor {
  position: relative;
  display: block;
  width: 100%;
  height: 100%;
  min-height: 0;
  margin: 0;
  padding: 14px 16px;
  border: 0;
  border-radius: 0;
  background: transparent;
  color: inherit;
  caret-color: var(--ink);
  overflow: auto;
  resize: none;
}
.workspace-editor:focus-visible { outline: 2px solid var(--sr-brand, var(--blue)); outline-offset: -2px; }
.workspace-editor[readonly] { cursor: default; }
.workspace-editor:disabled { cursor: not-allowed; }
.has-syntax .workspace-editor { color: transparent; }
.has-syntax .workspace-editor::selection { color: transparent; background: #2467c23d; }
.editor-code [data-kind='comment'] { color: var(--muted); }
.editor-code [data-kind='tag'] { color: #075b86; }
.editor-code [data-kind='keyword'] { color: #62379a; }
.editor-code [data-kind='string'] { color: #17614d; }
.editor-code [data-kind='number'] { color: #934716; }
@media (forced-colors: active) {
  .editor-highlight { display: none; }
  .has-syntax .workspace-editor { color: CanvasText; caret-color: CanvasText; }
  .has-syntax .workspace-editor::selection { color: HighlightText; background: Highlight; }
}
.ws-check {
  margin-top: var(--space-3);
  border: 1px solid var(--line);
  border-radius: var(--radius-panel);
  background: var(--surface);
  overflow-wrap: anywhere;
}
.ws-check > summary {
  min-height: var(--min-touch);
  padding: var(--space-2) var(--space-3);
  font-size: var(--fs-control);
  font-weight: 600;
  cursor: pointer;
}
.ws-check-summary { margin-inline-start: var(--space-2); color: var(--muted); font-size: var(--fs-meta); font-weight: 400; }
.ws-check-body { padding: var(--space-2) var(--space-3) var(--space-3); border-top: 1px solid var(--line); }
.ws-check p {
  margin: 4px 0;
}
.ws-check-items {
  display: grid;
  gap: 4px;
  margin: 8px 0 0;
  padding: 0;
  list-style: none;
}
.ws-check-items li {
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  gap: 4px 10px;
  font-size: 13px;
}
.ws-check-no {
  color: var(--muted);
  font-variant-numeric: tabular-nums;
}
.ws-check-state {
  font-weight: 600;
}
.ws-check-items li[data-status='fail'] .ws-check-state {
  color: var(--red);
}
.ws-check-detail {
  color: var(--muted);
}
.ws-check pre {
  white-space: pre-wrap;
  max-height: 12rem;
  overflow: auto;
}
.ws-practice-next {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px 12px;
}
</style>
