import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { createMemoryHistory, type Router } from 'vue-router'
import App from '../src/app/App.vue'
import { createAppRouter } from '../src/app/router'
import { registerAssignmentsApi, registerAiApi, registerAuthApi, registerCoursesApi, registerTutoringApi } from '../src/api'
import { AuthApi } from '../src/api/auth'
import { ApiClient } from '../src/api/client'
import { AssignmentsApi } from '../src/api/assignments'
import { CoursesApi } from '../src/api/courses'
import { AiApi } from '../src/api/ai'
import { TutoringApi } from '../src/api/tutoring'
import { useAuthStore } from '../src/stores/auth'
import { clearWorkspaceRecovery } from '../src/features/assignments/workspace-recovery'
import { createScriptedTransport, DEMO_CONFIG, DEMO_USER, failEnvelope, okEnvelope, type ScriptedResponse, type ScriptedTransport, type ScriptHandler } from './helpers'

const ASSIGNMENT = '00000000-0000-4000-8000-000000000701'
const ASSIGNMENT_B = '00000000-0000-4000-8000-000000000702'
const CHECK_ID = '00000000-0000-4000-8000-000000000801'
const TUTOR_SESSION = '00000000-0000-4000-8000-000000000901'
const TUTOR_REQUEST = '00000000-0000-4000-8000-000000000902'
const FIRST_RESOURCE = { resourceId: '00000000-0000-4000-8000-000000000411', title: '响应式布局' }
const SECOND_RESOURCE = { resourceId: '00000000-0000-4000-8000-000000000412', title: '样式与盒模型' }

let scripted: ScriptedTransport
let wrapper: VueWrapper | undefined
let router: Router | undefined
let assignmentOverride: Record<string, unknown> = {}
let workspaceOverride: Record<string, unknown> = {}
let saveFails = false
let hasTeacher = false

function normalResponse(request: Parameters<ScriptHandler>[0]): ScriptedResponse {
  const body = request.body ? JSON.parse(request.body) as Record<string, unknown> : {}
  const assignment = request.path.includes(ASSIGNMENT_B) ? ASSIGNMENT_B : ASSIGNMENT
  switch (request.operationId) {
    case 'getOffering': return okEnvelope({ id: request.path.split('/').at(-1), teachers: hasTeacher ? [DEMO_USER] : [] })
    case 'getWorkspace': return okEnvelope({
      assignmentId: assignment, revision: 1, files: [{ path: 'index.html', content: '<p>v1</p>' }], activeFile: 'index.html',
      savedAt: '2026-10-14T02:00:00Z', canSave: true, saveBlockedReason: null,
      ...workspaceOverride,
    })
    case 'getAssignment': return okEnvelope({
      id: assignment, canSubmit: true, submissionBlockedReason: null,
      offeringId: '00000000-0000-4000-8000-000000000801', offeringStatus: 'active', publicationState: 'published',
      title: '卡片布局练习', type: 'web_lab', isRequired: true, estimatedMinutes: 30, maxScore: 100,
      description: '把卡片改成两列，窄屏时单列且不溢出。',
      requirements: ['使用 flex 布局', '窄屏不溢出'],
      rubric: [{ criterionId: 'c1', title: '布局正确性', description: '两列与单列切换正确', maxScore: 60 }],
      dueAt: '2026-10-20T02:00:00Z', overdue: false, lateUntil: null,
      assignmentState: 'IN_PROGRESS', attemptsUsed: 0, maxAttempts: 3, allowResubmit: true,
      ...assignmentOverride,
    })
    case 'getAssignmentCheck': return okEnvelope({ configured: false, check: null })
    case 'getAiCapabilities': return okEnvelope({
      scopeRef: { scopeType: 'assignmentWork', objectId: assignment }, enabled: true, historyAvailable: true,
      allowedActions: ['ask', 'concept', 'next_hint'], maxHintLevel: 3, boundaryText: '引导模式',
      highestDeliveredHintLevel: 0, requireAttemptFromLevel: 2, hintQuotaExhausted: false,
    })
    case 'listAiConversations': return okEnvelope({
      items: [{ conversationRef: `legacy:${TUTOR_SESSION}`, scopeRef: { scopeType: 'assignmentWork', objectId: assignment }, createdAt: '2026-10-14T02:00:00Z', status: 'active', pendingRequestRef: null, lastMessageAt: null }],
      page: 1, pageSize: 20, total: 1,
    })
    case 'listAiMessages': return okEnvelope({ items: [], page: 1, pageSize: 20, total: 0 })
    case 'sendAiMessage': return { status: 202, body: { data: { requestRef: `general:${TUTOR_REQUEST}`, status: 'queued' }, requestId: 'req-ai' } }
    case 'getAiRequest': return okEnvelope({
      requestRef: `general:${TUTOR_REQUEST}`, conversationRef: `legacy:${TUTOR_SESSION}`, status: 'completed', result: null, error: null,
      createdAt: '2026-10-14T02:00:00Z', completedAt: '2026-10-14T02:00:01Z',
    })
    case 'saveWorkspace':
      return saveFails
        ? failEnvelope(409, 'WORKSPACE_CONFLICT', {}, 'req-conflict')
        : okEnvelope({
          assignmentId: ASSIGNMENT, revision: Number(body['baseRevision']) + 1, files: body['files'], activeFile: body['activeFile'],
          savedAt: '2026-10-14T02:05:00Z', canSave: true, saveBlockedReason: null,
        })
    case 'submitAssignment': return failEnvelope(422, 'VALIDATION_ERROR', {}, 'req-submit')
    case 'listMyAssignments': return okEnvelope({ items: [], summary: { allCount: 0 } })
    default: return okEnvelope({ items: [], page: 1, pageSize: 20, total: 0 })
  }
}

const requestsOf = (operationId: string) => scripted.requests.filter(request => request.operationId === operationId)
const bodyOf = (request: { body?: string }) => JSON.parse(request.body ?? '{}') as Record<string, unknown>

async function openWorkspace(serverChecks = false): Promise<VueWrapper> {
  const pinia = createPinia()
  setActivePinia(pinia)
  useAuthStore().$patch({
    phase: 'authenticated', bootStatus: 'success', csrfToken: 'csrf-student',
    identity: { ...DEMO_USER, roles: ['student'] }, config: { ...DEMO_CONFIG, terms: [...DEMO_CONFIG.terms], features: { ...DEMO_CONFIG.features, serverChecks } },
  })
  router = createAppRouter(createMemoryHistory())
  await router.push(`/student/workspaces/${ASSIGNMENT}`)
  await router.isReady()
  wrapper = mount(App, { attachTo: document.body, global: { plugins: [pinia, router] } })
  await flushPromises()
  return wrapper
}

const submitButton = (page: VueWrapper) => page.findAll('button').find(item => item.text() === '提交作业')

async function editAndConfirmSubmit(page: VueWrapper, content: string): Promise<void> {
  await page.find('textarea.workspace-editor').setValue(content)
  await submitButton(page)?.trigger('click')
  await page.find('#reflection').setValue('我的反思')
  await page.find('input[type="checkbox"]').setValue(true)
  await page.findAll('button').find(item => item.text() === '确认提交')?.trigger('click')
  await flushPromises()
}

beforeEach(() => {
  clearWorkspaceRecovery()
  assignmentOverride = {}
  workspaceOverride = {}
  saveFails = false
  hasTeacher = false
  if (typeof window.confirm !== 'function') window.confirm = () => false
  const dialog = HTMLDialogElement.prototype
  if (typeof dialog.showModal !== 'function') dialog.showModal = function showModal() { this.setAttribute('open', '') }
  if (typeof dialog.close !== 'function') dialog.close = function close() { this.removeAttribute('open') }
  scripted = createScriptedTransport()
  scripted.setHandler(normalResponse)
  const client = new ApiClient(scripted.transport)
  registerAuthApi(new AuthApi(client))
  registerCoursesApi(new CoursesApi(client))
  registerAssignmentsApi(new AssignmentsApi(client))
  registerTutoringApi(new TutoringApi(client))
  registerAiApi(new AiApi(client))
})

afterEach(() => {
  vi.restoreAllMocks()
  wrapper?.unmount()
  vi.useRealTimers()
  router?.options.history.destroy()
  wrapper = undefined
  router = undefined
  document.body.innerHTML = ''
})

describe('工作区立即提交（B1）', () => {
  it('防抖期内点提交：先保存最新内容，再用新 revision 提交', async () => {
    const page = await openWorkspace()
    await editAndConfirmSubmit(page, 'LATEST_MUST_BE_SUBMITTED')

    const saves = requestsOf('saveWorkspace')
    const submits = requestsOf('submitAssignment')
    expect(saves).toHaveLength(1)
    expect((bodyOf(saves[0]!)['files'] as { content: string }[])[0]?.content).toBe('LATEST_MUST_BE_SUBMITTED')
    expect(submits).toHaveLength(1)
    expect(bodyOf(submits[0]!)['workspaceRevision']).toBe(2)
    expect(scripted.requests.indexOf(saves[0]!)).toBeLessThan(scripted.requests.indexOf(submits[0]!))
  })

  it('最新修改保存失败时不提交，并显示原因', async () => {
    saveFails = true
    const page = await openWorkspace()
    await editAndConfirmSubmit(page, 'WILL_NOT_SAVE')

    expect(requestsOf('saveWorkspace')).toHaveLength(1)
    expect(requestsOf('submitAssignment')).toHaveLength(0)
    expect(page.text()).toContain('最新修改未能保存，已停止提交')
  })
})

describe('离开工作区保护（B2）', () => {
  it('有未保存修改时离开：先保存成功再放行，不弹确认', async () => {
    const confirm = vi.spyOn(window, 'confirm').mockReturnValue(false)
    const page = await openWorkspace()
    await page.find('textarea.workspace-editor').setValue('UNSAVED_ROUTE_CHANGE_MUST_WARN')
    await router!.push('/student/assignments')
    await flushPromises()

    const saves = requestsOf('saveWorkspace')
    expect(saves).toHaveLength(1)
    expect((bodyOf(saves[0]!)['files'] as { content: string }[])[0]?.content).toBe('UNSAVED_ROUTE_CHANGE_MUST_WARN')
    expect(confirm).not.toHaveBeenCalled()
    expect(router!.currentRoute.value.fullPath).toBe('/student/assignments')
  })

  it('保存失败且用户选择留下：停留在工作区并保留本地文字', async () => {
    saveFails = true
    const page = await openWorkspace()
    await page.find('textarea.workspace-editor').setValue('KEEP_ME')
    const navigation = router!.push('/student/assignments')
    await flushPromises()
    expect(page.find('#leave-title').text()).toBe('还有未保存的内容')
    await page.findAll('button').find(button => button.text() === '留在页面')!.trigger('click')
    await navigation
    expect(router!.currentRoute.value.fullPath).toBe(`/student/workspaces/${ASSIGNMENT}`)
    expect((page.find('textarea.workspace-editor').element as HTMLTextAreaElement).value).toBe('KEEP_ME')
  })

  it('保存失败且用户确认放弃：允许离开', async () => {
    saveFails = true
    const page = await openWorkspace()
    await page.find('textarea.workspace-editor').setValue('DISCARD_ME')
    const navigation = router!.push('/student/assignments')
    await flushPromises()
    await page.findAll('button').find(button => button.text() === '放弃修改并离开')!.trigger('click')
    await navigation

    expect(router!.currentRoute.value.fullPath).toBe('/student/assignments')
  })

  it('会话失效暂停写入；同账号重新登录后保留文字并要求比较恢复', async () => {
    const confirm = vi.spyOn(window, 'confirm').mockReturnValue(false)
    const page = await openWorkspace()
    await page.find('textarea.workspace-editor').setValue('AFTER_LOGOUT')
    useAuthStore().$patch({ phase: 'anonymous', identity: null })
    await router!.push('/login')
    await flushPromises()
    await new Promise(resolve => setTimeout(resolve, 1600))
    await flushPromises()

    expect(requestsOf('saveWorkspace')).toHaveLength(0)
    expect(confirm).not.toHaveBeenCalled()
    expect(router!.currentRoute.value.name).toBe('login')
    useAuthStore().$patch({ phase: 'authenticated', identity: { ...DEMO_USER, roles: ['student'] }, csrfToken: 'renewed' })
    await router!.push(`/student/workspaces/${ASSIGNMENT}`)
    await flushPromises()
    expect((page.find('textarea.workspace-editor').element as HTMLTextAreaElement).value).toBe('AFTER_LOGOUT')
    expect(page.text()).toContain('已恢复本账号的本地编辑')
    expect(requestsOf('saveWorkspace')).toHaveLength(0)
  })

  it('从作业 A 的工作区直接切到作业 B：A 的修改保存到 A，不写入 B', async () => {
    const page = await openWorkspace()
    await page.find('textarea.workspace-editor').setValue('BELONGS_TO_A')
    await router!.push(`/student/workspaces/${ASSIGNMENT_B}`)
    await flushPromises()

    const saves = requestsOf('saveWorkspace')
    expect(saves).toHaveLength(1)
    expect(saves[0]!.path).toContain(ASSIGNMENT)
    expect(saves.some(request => request.path.includes(ASSIGNMENT_B))).toBe(false)
    expect(router!.currentRoute.value.fullPath).toBe(`/student/workspaces/${ASSIGNMENT_B}`)
  })

  it('没有任何编辑时离开不请求保存也不弹确认', async () => {
    const confirm = vi.spyOn(window, 'confirm').mockReturnValue(false)
    await openWorkspace()
    await router!.push('/student/assignments')
    await flushPromises()

    expect(requestsOf('saveWorkspace')).toHaveLength(0)
    expect(confirm).not.toHaveBeenCalled()
    expect(router!.currentRoute.value.fullPath).toBe('/student/assignments')
  })
})

describe('正式提交资格以服务端 canSubmit 为准（B6）', () => {
  it('canSubmit 为 false：提交按钮禁用并显示后端原因，但仍可编辑保存', async () => {
    assignmentOverride = { canSubmit: false, submissionBlockedReason: 'SUBMISSION_CLOSED' }
    const page = await openWorkspace()

    expect(submitButton(page)?.attributes('disabled')).toBeDefined()
    expect(page.text()).toContain('提交窗口已关闭')
    expect(page.find('textarea.workspace-editor').attributes('disabled')).toBeUndefined()
  })

  it('canSubmit 为 true：提交按钮可点', async () => {
    const page = await openWorkspace()
    expect(submitButton(page)?.attributes('disabled')).toBeUndefined()
  })

  it('getAssignment 失败：按钮禁用且页面显示错误与 requestId', async () => {
    scripted.setHandler(request => request.operationId === 'getAssignment'
      ? failEnvelope(500, 'INTERNAL_ERROR', {}, 'req-assign-fail')
      : normalResponse(request))
    const page = await openWorkspace()

    expect(submitButton(page)?.attributes('disabled')).toBeDefined()
    expect(page.text()).toContain('req-assign-fail')
  })
})

const aiButton = (page: VueWrapper) => page.findAll('button').find(item => item.attributes('aria-label') === '学习助手')

async function openTutor(page: VueWrapper): Promise<void> {
  const panel = page.get('#ai-assistant-panel')
  if (!panel.isVisible()) {
    await aiButton(page)!.trigger('click')
    await flushPromises()
  }
  await flushPromises()
}

describe('工作区题面与实时求助', () => {
  it.each([
    ['index.html', '<main><section><p>正文</p></section></main>', '<main>\n  <section>\n    <p>正文</p>\n  </section>\n</main>'],
    ['style.css', 'main{color:blue;padding:8px;}', 'main {\n  color: blue;\n  padding: 8px;\n}'],
    ['script.js', 'if(ready){run();next();}', 'if (ready) {\n  run();\n  next();\n}'],
  ])('点击格式化时按 %s 的代码结构换行并走普通保存', async (path, source, formatted) => {
    workspaceOverride = { files: [{ path, content: source }], activeFile: path }
    const page = await openWorkspace()
    const editor = page.get<HTMLTextAreaElement>('textarea.workspace-editor')
    expect(editor.element.value).toBe(source)
    expect(editor.attributes('wrap')).toBe('off')
    expect(requestsOf('saveWorkspace')).toHaveLength(0)

    await page.get('.file-format').trigger('click')
    await vi.waitFor(() => expect(editor.element.value).toBe(formatted))
    await editor.trigger('keydown', { key: 's', ctrlKey: true })
    await flushPromises()
    expect(bodyOf(requestsOf('saveWorkspace')[0]!)).toMatchObject({ files: [{ path, content: formatted }] })
  })

  it('行号与语法预览随编辑和滚动同步，编辑器保留原文', async () => {
    const page = await openWorkspace()
    const editor = page.get<HTMLTextAreaElement>('textarea.workspace-editor')
    const value = '<!-- 注释 -->\n<p>第一段</p>\n'
    await editor.setValue(value)
    expect(editor.element.value).toBe(value)
    expect(page.get('.editor-lines').element.textContent).toBe('1\n2\n3')
    expect(page.get('.editor-code').element.textContent).toBe(value)
    expect(page.get('.editor-code [data-kind="tag"]').text()).toBe('<p>')
    expect(page.get('.editor-highlight').attributes('aria-hidden')).toBe('true')
    editor.element.scrollTop = 48
    editor.element.scrollLeft = 16
    await editor.trigger('scroll')
    expect(page.get('.editor-lines').attributes('style')).toContain('translateY(-48px)')
    expect(page.get('.editor-code').attributes('style')).toContain('translate(-16px, -48px)')
  })

  it('左侧题面展示说明、要求与评分标准，右侧保留编辑器与运行入口', async () => {
    const page = await openWorkspace()

    const problem = page.find('.ws-problem')
    expect(problem.exists()).toBe(true)
    expect(problem.text()).toContain('把卡片改成两列')
    expect(problem.text()).toContain('使用 flex 布局')
    expect(problem.text()).toContain('布局正确性')
    expect(problem.text()).toContain('60')
    expect(page.find('.ws-work').exists()).toBe(true)
    expect(page.findAll('button').some(item => item.text() === '运行')).toBe(true)
    expect(page.find('.ws-head-actions').text()).not.toContain('AI')
    expect(page.find('.ws-head-actions .ws-view-tools').exists()).toBe(false)
    expect(page.find('.ws-head-actions .ws-submit').exists()).toBe(true)
    expect(page.find('.ws-head-actions .ws-problem-toggle').exists()).toBe(true)
  })

  it('收起题目面板后从工具栏重新展开', async () => {
    const page = await openWorkspace()
    const problem = page.get('.ws-problem')
    const toggle = page.get('.ws-head-actions .ws-problem-toggle')

    await toggle.trigger('click')
    expect(page.get('.ws-problem-slot').attributes('inert')).toBeDefined()
    expect(toggle.attributes('aria-expanded')).toBe('false')

    await toggle.trigger('click')
    expect(page.get('.ws-problem-slot').attributes('inert')).toBeUndefined()
    expect(problem.text()).toContain('把卡片改成两列')
    expect(toggle.attributes('aria-expanded')).toBe('true')
  })

  it('窄屏首次运行加载隔离预览，切回代码保留编辑器与选区', async () => {
    vi.spyOn(window, 'matchMedia').mockImplementation(query => ({ matches: query === '(max-width: 1100px)' }) as MediaQueryList)
    const page = await openWorkspace()
    const editor = page.get<HTMLTextAreaElement>('textarea.workspace-editor')
    await editor.setValue('<p>保留的代码</p>')
    editor.element.setSelectionRange(3, 8)

    await page.findAll('button').find(button => button.text() === '运行')!.trigger('click')
    expect(page.get('.ws-problem-slot').attributes('inert')).toBeDefined()
    expect(page.get('.ws-work-inner').attributes('data-view')).toBe('preview')
    const frame = page.get('iframe[title="学生作品隔离预览"]')
    expect(frame.attributes('sandbox')).toBe('allow-scripts')
    expect(frame.attributes('srcdoc')).toContain('\\u003cp\\u003e保留的代码\\u003c/p\\u003e')
    await page.get('button[aria-label="390px 预览宽度"]').trigger('click')
    expect(frame.classes()).toContain('is-mobile')

    await page.get('button[aria-controls="workspace-code-pane"]').trigger('click')
    expect(page.get('.ws-work-inner').attributes('data-view')).toBe('code')
    expect(page.get('textarea.workspace-editor').element).toBe(editor.element)
    expect(editor.element.selectionStart).toBe(3)
    expect(editor.element.selectionEnd).toBe(8)

    await page.get('button[aria-label="关闭运行结果"]').trigger('click')
    expect(page.find('button[aria-label="关闭运行结果"]').exists()).toBe(false)
    expect(editor.element.value).toBe('<p>保留的代码</p>')
  })

  it('首次打开时加载 AI 求助，收起后保留提问草稿与附带选项', async () => {
    const page = await openWorkspace()
    expect(page.get('#ai-assistant-panel').isVisible()).toBe(false)
    expect(requestsOf('getAiCapabilities')).toHaveLength(1)
    expect(requestsOf('listAiConversations')).toHaveLength(1)

    await openTutor(page)
    expect(page.get('#ai-assistant-panel').isVisible()).toBe(true)
    expect(requestsOf('getAiCapabilities')).toHaveLength(2)
    expect(requestsOf('listAiConversations')).toHaveLength(2)

    const question = page.get<HTMLTextAreaElement>('#ai-message-input')
    const attachment = page.get<HTMLInputElement>('.ai-workspace-tools input[type="checkbox"]')
    await question.setValue('还没发送的问题')
    await attachment.setValue(true)
    await page.get<HTMLTextAreaElement>('.ai-attempt-inline textarea').setValue('已经检查过一列布局')
    await page.get('#ai-assistant-panel button[aria-label="关闭学习助手"]').trigger('click')
    expect(page.get('#ai-assistant-panel').isVisible()).toBe(false)
    await openTutor(page)
    expect(page.get('#ai-assistant-panel').isVisible()).toBe(true)
    expect(page.get<HTMLTextAreaElement>('#ai-message-input').element.value).toBe('还没发送的问题')
    expect(page.get<HTMLTextAreaElement>('.ai-attempt-inline textarea').element.value).toBe('已经检查过一列布局')
    expect(page.get<HTMLInputElement>('.ai-workspace-tools input[type="checkbox"]').element.checked).toBe(true)
    expect(requestsOf('getAiCapabilities')).toHaveLength(3)
    expect(requestsOf('listAiConversations')).toHaveLength(3)
  })

  it('发送求助前先保存最新内容，并以保存后的 revision 请求 AI', async () => {
    const page = await openWorkspace()
    await page.find('textarea.workspace-editor').setValue('AI_LATEST_CODE')
    await openTutor(page)
    await page.get('.ai-workspace-tools input[type="checkbox"]').setValue(true)
    await page.get('.ai-attempt-inline textarea').setValue('已经检查过 flex 方向')
    await page.get('#ai-message-input').setValue('这段代码为什么没生效？')
    await page.findAll('.ai-composer button').find(button => button.text() === '发送')!.trigger('click')
    await flushPromises()

    const saves = requestsOf('saveWorkspace')
    expect(saves).toHaveLength(1)
    expect((bodyOf(saves[0]!)['files'] as { content: string }[])[0]?.content).toBe('AI_LATEST_CODE')
    const sends = requestsOf('sendAiMessage')
    expect(sends).toHaveLength(1)
    expect(bodyOf(sends[0]!)['workspaceRevision']).toBe(2)
    expect(scripted.requests.indexOf(saves[0]!)).toBeLessThan(scripted.requests.indexOf(sends[0]!))
  })

  it('明确附上未编辑的初始文件时先保存首版，并展示教师求助链接', async () => {
    workspaceOverride = { revision: 0, savedAt: null }
    hasTeacher = true
    const page = await openWorkspace()
    await openTutor(page)
    const followUp = page.get('.ai-follow-up a')
    expect(followUp.text()).toBe('问老师')
    expect(followUp.attributes('href')).toContain(`/student/assignments/${ASSIGNMENT}/help`)
    await page.get('.ai-workspace-tools input[type="checkbox"]').setValue(true)
    await page.get('.ai-attempt-inline textarea').setValue('还没确定从哪里开始')
    await page.get('#ai-message-input').setValue('应该从哪里开始检查？')
    await page.findAll('.ai-composer button').find(button => button.text() === '发送')!.trigger('click')
    await flushPromises()
    expect(bodyOf(requestsOf('saveWorkspace')[0]!)).toMatchObject({ baseRevision: 0, files: [{ path: 'index.html', content: '<p>v1</p>' }] })
    expect(bodyOf(requestsOf('sendAiMessage')[0]!)['workspaceRevision']).toBe(1)
  })

  it('最新修改保存失败时不发送求助，并在侧边栏内提示原因', async () => {
    saveFails = true
    const page = await openWorkspace()
    await page.find('textarea.workspace-editor').setValue('WILL_NOT_SAVE')
    await openTutor(page)
    await page.get('.ai-workspace-tools input[type="checkbox"]').setValue(true)
    await page.get('.ai-attempt-inline textarea').setValue('保存时遇到了冲突')
    await page.get('#ai-message-input').setValue('先保存再问我')
    await page.findAll('.ai-composer button').find(button => button.text() === '发送')!.trigger('click')
    await flushPromises()

    expect(requestsOf('sendAiMessage')).toHaveLength(0)
    expect(page.get('.ai-messages-status').text()).toContain('最新修改尚未保存，暂不能请求 AI 辅导。')
  })

  it('较大工作区仍可只提问或插入选中代码，不附带整个工作区', async () => {
    const page = await openWorkspace()
    const editor = page.get<HTMLTextAreaElement>('textarea.workspace-editor')
    const snippet = '.layout { display: grid }'
    await editor.setValue(`${snippet}\n${'填充内容'.repeat(5000)}`)
    editor.element.setSelectionRange(0, snippet.length)
    await openTutor(page)
    const question = page.get('#ai-message-input')
    await question.setValue('为什么布局没有变化？')
    await page.get('.ai-workspace-tools input[type="checkbox"]').setValue(true)
    await page.get('.ai-attempt-inline textarea').setValue('只讨论选中的布局代码')
    await page.findAll('.ai-composer button').find(button => button.text() === '发送')!.trigger('click')
    expect(page.get('.ai-messages-status').text()).toContain('工作区超过 16 KiB')
    expect(requestsOf('sendAiMessage')).toHaveLength(0)

    await page.findAll('.ai-workspace-tools button').find(button => button.text() === '插入编辑器中的选中内容')!.trigger('click')
    await page.get('.ai-workspace-tools input[type="checkbox"]').setValue(false)
    await page.findAll('.ai-composer button').find(button => button.text() === '发送')!.trigger('click')
    await flushPromises()
    const body = bodyOf(requestsOf('sendAiMessage')[0]!)
    expect(body['studentAttempt']).toContain(snippet)
    expect(body['studentAttempt']).not.toContain('填充内容')
    expect(body['workspaceRevision']).toBeNull()
  })
})

describe('在辅导中阅读引用讲义', () => {
  const resourceDialog = '.tutoring-resource-dialog'

  function withCitations(request: Parameters<ScriptHandler>[0]): ScriptedResponse {
    if (request.operationId === 'listAiMessages') return okEnvelope({
      items: [{
        id: 'answer-1', requestRef: 'general:answer-1', sequence: 1, role: 'assistant', mode: 'debug_hint', hintLevel: 1,
        createdAt: '2026-10-14T02:00:00Z', policyVersion: 1, contentUnavailableReason: null,
        content: '先检查父容器的布局。', citations: [FIRST_RESOURCE, SECOND_RESOURCE],
      }],
      page: 1, pageSize: 20, total: 1,
    })
    return normalResponse(request)
  }

  function lecture(citation: typeof FIRST_RESOURCE) {
    return okEnvelope({
      id: citation.resourceId, offeringId: CHECK_ID, title: citation.title,
      content: `## ${citation.title}\n\n检查容器宽度、边距和换行设置。`,
    })
  }

  async function openFirstLecture(page: VueWrapper): Promise<void> {
    const citation = page.get<HTMLButtonElement>('.ai-citations button:first-of-type')
    citation.element.focus()
    await citation.trigger('click')
    await flushPromises()
  }

  it('讲义就地打开，返回辅导或继续编辑都保留问题草稿和代码选区', async () => {
    vi.spyOn(window, 'matchMedia').mockReturnValue({ matches: false } as MediaQueryList)
    scripted.setHandler(request => request.operationId === 'getResource' ? lecture(FIRST_RESOURCE) : withCitations(request))
    const page = await openWorkspace()
    const editor = page.get<HTMLTextAreaElement>('textarea.workspace-editor')
    await openTutor(page)
    expect(requestsOf('getResource')).toHaveLength(0)
    const question = page.get<HTMLTextAreaElement>('.ai-panel textarea')
    await question.setValue('还有一段没想明白，先留着问题。')
    await editor.setValue('<p>还在编辑</p>')
    editor.element.setSelectionRange(3, 8)
    const routeBefore = router!.currentRoute.value.fullPath

    await openFirstLecture(page)
    const dialog = page.get(resourceDialog)
    expect(dialog.attributes('open')).toBeDefined()
    expect(dialog.get('h2').text()).toBe(FIRST_RESOURCE.title)
    expect(dialog.get('.safe-markdown').text()).toBe('检查容器宽度、边距和换行设置。')
    expect(router!.currentRoute.value.fullPath).toBe(routeBefore)
    await dialog.get('button.secondary').trigger('click')
    expect(page.find(resourceDialog).exists()).toBe(false)
    expect(document.activeElement).toBe(page.get('.ai-citations button:first-of-type').element)

    await page.get('#ai-assistant-panel button[aria-label="全屏聊天"]').trigger('click')
    expect(page.get('#ai-assistant-panel').attributes('aria-modal')).toBe('true')
    await openFirstLecture(page)
    await page.get(`${resourceDialog} button.primary`).trigger('click')
    await flushPromises()
    expect(page.find(resourceDialog).exists()).toBe(false)
    expect(page.get('#ai-assistant-panel').isVisible()).toBe(true)
    expect(page.get('#ai-assistant-panel').classes()).toContain('ai-host-docked')
    expect(document.activeElement).toBe(editor.element)
    expect(editor.element.value).toBe('<p>还在编辑</p>')
    expect([editor.element.selectionStart, editor.element.selectionEnd]).toEqual([3, 8])
    expect(question.element.value).toBe('还有一段没想明白，先留着问题。')
    expect(requestsOf('getWorkspace')).toHaveLength(1)
    expect(requestsOf('sendAiMessage')).toHaveLength(0)
  })

  it('窄屏继续编辑时收起底部辅导，重新打开后仍有未发送的草稿', async () => {
    vi.spyOn(window, 'matchMedia').mockImplementation(query => ({ matches: query === '(max-width: 767px)' }) as MediaQueryList)
    scripted.setHandler(request => request.operationId === 'getResource' ? lecture(FIRST_RESOURCE) : withCitations(request))
    const page = await openWorkspace()
    const editor = page.get<HTMLTextAreaElement>('textarea.workspace-editor')
    await openTutor(page)
    const question = page.get<HTMLTextAreaElement>('#ai-message-input')
    await question.setValue('暂存的窄屏提问')
    editor.element.setSelectionRange(2, 5)

    await openFirstLecture(page)
    await page.get(`${resourceDialog} button.primary`).trigger('click')

    expect(page.get('#ai-assistant-panel').isVisible()).toBe(false)
    expect(document.activeElement).toBe(editor.element)
    expect([editor.element.selectionStart, editor.element.selectionEnd]).toEqual([2, 5])
    await openTutor(page)
    expect(question.element.value).toBe('暂存的窄屏提问')
    expect(requestsOf('getWorkspace')).toHaveLength(1)
  })

  it('关闭加载中的讲义后，迟到的响应不会覆盖随后打开的资料', async () => {
    let completeFirst: ((response: ScriptedResponse) => void) | undefined
    const pending = new Promise<ScriptedResponse>(resolve => { completeFirst = resolve })
    scripted.setHandler(request => request.operationId === 'getResource'
      ? (request.path.endsWith(FIRST_RESOURCE.resourceId) ? pending : lecture(SECOND_RESOURCE))
      : withCitations(request))
    const page = await openWorkspace()
    await openTutor(page)
    await openFirstLecture(page)
    expect(page.get(`${resourceDialog} [role="status"]`).text()).toContain('正在加载')
    await page.get(`${resourceDialog} button.secondary`).trigger('click')
    await page.get('.ai-citations li:last-of-type button').trigger('click')
    await flushPromises()
    completeFirst?.(lecture(FIRST_RESOURCE))
    await flushPromises()
    expect(page.get(`${resourceDialog} h2`).text()).toBe(SECOND_RESOURCE.title)
    expect(page.get(resourceDialog).text()).not.toContain(FIRST_RESOURCE.title)
  })

  it('讲义服务失败时可就地重试，只读工作区显示返回辅导', async () => {
    workspaceOverride = { canSave: false, saveBlockedReason: 'OFFERING_ARCHIVED' }
    let available = false
    scripted.setHandler(request => request.operationId === 'getResource'
      ? (available ? lecture(FIRST_RESOURCE) : failEnvelope(503, 'SERVICE_UNAVAILABLE'))
      : withCitations(request))
    const page = await openWorkspace()
    await openTutor(page)
    await openFirstLecture(page)
    const dialog = page.get(resourceDialog)
    expect(dialog.get('[role="alert"]').text()).toContain('暂时无法完成请求')
    expect(dialog.text()).not.toContain('继续编辑')
    available = true
    await dialog.get('[role="alert"] button').trigger('click')
    await flushPromises()
    expect(dialog.get('.safe-markdown').text()).toContain('检查容器宽度')
  })
})

describe('工作区自动检查', () => {
  function checkResponse(status: 'queued' | 'running' | 'completed', workspaceRevision = 2) {
    const completed = status === 'completed'
    return okEnvelope({
      id: CHECK_ID, assignmentId: ASSIGNMENT, workspaceRevision, checkerVersion: 'mvp-v1',
      status, result: completed ? {
        passed: 0, total: 1, items: [{ ruleId: 'title', status: 'fail', message: '标题缺失' }], output: '', truncated: false,
      } : null, error: null, createdAt: '2026-10-14T02:00:00Z', completedAt: completed ? '2026-10-14T02:00:01Z' : null,
    })
  }

  function withCheck(request: Parameters<ScriptHandler>[0]): ScriptedResponse {
    if (request.operationId === 'getAssignmentCheck') return okEnvelope({ configured: true, check: null })
    if (request.operationId === 'createCheck') return {
      status: 202, body: { data: { checkId: CHECK_ID, status: 'queued' }, requestId: 'req-check' },
    }
    if (request.operationId === 'getCheck') return checkResponse('completed')
    return normalResponse(request)
  }

  it('立即检查先落最新修改，再检查服务端版本，随后编辑时标明旧结果', async () => {
    scripted.setHandler(withCheck)
    const page = await openWorkspace(true)
    await page.get('textarea.workspace-editor').setValue('latest code')
    await page.findAll('button').find(button => button.text() === '自动检查')!.trigger('click')
    await flushPromises()

    const save = requestsOf('saveWorkspace')[0]!
    const check = requestsOf('createCheck')[0]!
    expect(scripted.requests.indexOf(save)).toBeLessThan(scripted.requests.indexOf(check))
    expect(bodyOf(check)).toEqual({ workspaceRevision: 2 })
    const result = page.get<HTMLDetailsElement>('details.ws-check')
    expect(result.element.open).toBe(false)
    expect(result.get('summary').text()).toContain('通过 0 / 1 项')
    expect(page.text()).toContain('标题缺失')
    await page.get('textarea.workspace-editor').setValue('new edit')
    expect(page.text()).toContain('此结果对应旧版本')
  })

  it('保存冲突时不创建检查', async () => {
    scripted.setHandler(withCheck)
    saveFails = true
    const page = await openWorkspace(true)
    await page.get('textarea.workspace-editor').setValue('unconfirmed code')
    await page.findAll('button').find(button => button.text() === '自动检查')!.trigger('click')
    await flushPromises()
    expect(requestsOf('saveWorkspace')).toHaveLength(1)
    expect(requestsOf('createCheck')).toHaveLength(0)
    expect(page.text()).toContain('最新作品未能保存')
  })

  it('切换作业时忽略迟到的检查响应', async () => {
    let resolveCheck: ((response: ScriptedResponse) => void) | undefined
    scripted.setHandler(request => request.operationId === 'getCheck'
      ? new Promise(resolve => { resolveCheck = resolve })
      : withCheck(request))
    const page = await openWorkspace(true)
    await page.findAll('button').find(button => button.text() === '自动检查')!.trigger('click')
    await flushPromises()
    expect(requestsOf('getCheck')).toHaveLength(1)
    await router!.push(`/student/workspaces/${ASSIGNMENT_B}`)
    await flushPromises()
    expect(requestsOf('getAssignmentCheck').map(request => request.path)).toEqual([
      `/api/v1/assignments/${ASSIGNMENT}/checks?workspaceRevision=1`,
      `/api/v1/assignments/${ASSIGNMENT_B}/checks?workspaceRevision=1`,
    ])
    resolveCheck?.(withCheck(requestsOf('getCheck')[0]!))
    await flushPromises()
    expect(router!.currentRoute.value.params.id).toBe(ASSIGNMENT_B)
    expect(page.text()).not.toContain('标题缺失')
  })

  it('排队后进入执行，读取失败可恢复原检查且不重新提交', async () => {
    const responses = [
      checkResponse('queued'), checkResponse('running'),
      failEnvelope(503, 'SERVICE_UNAVAILABLE'), checkResponse('completed'),
    ]
    scripted.setHandler(request => request.operationId === 'getCheck'
      ? responses.shift() ?? checkResponse('completed')
      : withCheck(request))
    const page = await openWorkspace(true)
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] })
    await page.findAll('button').find(button => button.text() === '自动检查')!.trigger('click')
    await flushPromises()
    const result = page.get('.ws-check')
    expect(result.text()).toContain('排队中')
    await vi.advanceTimersByTimeAsync(1500)
    expect(result.text()).toContain('正在检查')
    await vi.advanceTimersByTimeAsync(1500)
    expect(result.text()).toContain('暂时无法完成请求')
    await result.get('button').trigger('click')
    await flushPromises()
    expect(result.text()).toContain('通过 0 / 1 项')
    expect(requestsOf('createCheck')).toHaveLength(1)
    expect(requestsOf('getCheck')).toHaveLength(4)
    await vi.advanceTimersByTimeAsync(3000)
    expect(requestsOf('getCheck')).toHaveLength(4)
  })

  it('没有规则时明确显示不可检查，并保留网页预览', async () => {
    scripted.setHandler(request => request.operationId === 'getAssignmentCheck'
      ? okEnvelope({ configured: false, check: null })
      : normalResponse(request))
    const page = await openWorkspace(true)
    expect(page.get('.ws-check').text()).toContain('此作业尚未配置自动检查')
    expect(page.findAll('button').some(button => button.text() === '自动检查')).toBe(false)
    expect(page.findAll('button').some(button => button.text() === '运行')).toBe(true)
  })

  it('隔离执行错误显示未完成，不显示规则得分', async () => {
    scripted.setHandler(request => request.operationId === 'getCheck' ? okEnvelope({
      id: CHECK_ID, assignmentId: ASSIGNMENT, workspaceRevision: 1, checkerVersion: 'mvp-v1',
      status: 'error', result: null, error: { code: 'RUNNER_UNAVAILABLE', message: '运行服务暂不可用' },
      createdAt: '2026-10-14T02:00:00Z', completedAt: '2026-10-14T02:00:01Z',
    }) : withCheck(request))
    const page = await openWorkspace(true)
    await page.findAll('button').find(button => button.text() === '自动检查')!.trigger('click')
    await flushPromises()
    expect(page.text()).toContain('检查未完成。运行服务暂不可用')
    expect(page.text()).not.toMatch(/通过 \d+ \/ \d+ 项/)
  })

  it('服务关闭仍显示已有结果，并禁止创建新检查', async () => {
    const completed = checkResponse('completed', 1).body as { data: unknown }
    scripted.setHandler(request => request.operationId === 'getAssignmentCheck'
      ? okEnvelope({ configured: true, check: completed.data })
      : normalResponse(request))
    const page = await openWorkspace(false)
    expect(page.get('.ws-check').text()).toContain('通过 0 / 1 项')
    expect(page.get('.ws-check').text()).toContain('自动检查服务当前不可用')
    expect(page.findAll('button').find(button => button.text() === '自动检查')?.attributes('disabled')).toBeDefined()
    expect(requestsOf('createCheck')).toHaveLength(0)
  })

  it('执行失败后重新检查会先保存新版本', async () => {
    scripted.setHandler(request => {
      if (request.operationId === 'getCheck' && requestsOf('createCheck').length === 1) {
        return okEnvelope({
          id: CHECK_ID, assignmentId: ASSIGNMENT, workspaceRevision: 1, checkerVersion: 'mvp-v1',
          status: 'error', result: null, error: { code: 'RUNNER_UNAVAILABLE', message: '运行服务暂不可用' },
          createdAt: '2026-10-14T02:00:00Z', completedAt: '2026-10-14T02:00:01Z',
        })
      }
      return withCheck(request)
    })
    const page = await openWorkspace(true)
    await page.findAll('button').find(button => button.text() === '自动检查')!.trigger('click')
    await flushPromises()
    await page.findAll('button').find(button => button.text() === '重新检查')!.trigger('click')
    await flushPromises()
    expect(requestsOf('saveWorkspace').map(bodyOf)).toEqual([{
      baseRevision: 1, files: [{ path: 'index.html', content: '<p>v1</p>' }], activeFile: 'index.html',
    }])
    expect(requestsOf('createCheck').map(bodyOf)).toEqual([{ workspaceRevision: 1 }, { workspaceRevision: 2 }])
    expect(page.get('.ws-check').text()).toContain('通过 0 / 1 项')
  })
})

describe('编辑器只读语义与按键（C1）', () => {
  it('canSave 为 false 时用 readonly 保留正文，不再整块 disabled', async () => {
    workspaceOverride = { canSave: false, saveBlockedReason: 'OFFERING_ARCHIVED' }
    const page = await openWorkspace()

    const editor = page.find('textarea.workspace-editor')
    expect(editor.attributes('readonly')).toBeDefined()
    expect(editor.attributes('disabled')).toBeUndefined()
    expect(page.text()).toContain('教学班已归档')
  })

  it('Tab 插入一级缩进而不是把焦点移出编辑器', async () => {
    const page = await openWorkspace()
    const editor = page.find('textarea.workspace-editor')
    await editor.setValue('<p></p>')
    const element = editor.element as HTMLTextAreaElement
    element.setSelectionRange(3, 3)

    await editor.trigger('keydown', { key: 'Tab' })
    await flushPromises()

    expect((page.find('textarea.workspace-editor').element as HTMLTextAreaElement).value).toBe('<p>  </p>')
  })

  it('只读时不拦截 Tab，焦点可以正常移出编辑器', async () => {
    workspaceOverride = { canSave: false, saveBlockedReason: 'OFFERING_ARCHIVED' }
    const page = await openWorkspace()
    const editor = page.find('textarea.workspace-editor')
    const element = editor.element as HTMLTextAreaElement
    const tab = new KeyboardEvent('keydown', { key: 'Tab', bubbles: true, cancelable: true })

    element.dispatchEvent(tab)

    expect(tab.defaultPrevented).toBe(false)
    expect(element.value).toBe('<p>v1</p>')
  })

  it('Shift+Tab 收回一级缩进', async () => {
    const page = await openWorkspace()
    const editor = page.find('textarea.workspace-editor')
    await editor.setValue('    <p></p>')
    const element = editor.element as HTMLTextAreaElement
    element.setSelectionRange(6, 6)

    await editor.trigger('keydown', { key: 'Tab', shiftKey: true })
    await flushPromises()

    expect((page.find('textarea.workspace-editor').element as HTMLTextAreaElement).value).toBe('  <p></p>')
  })

  it('先按 Esc 再按 Tab 时放行焦点移动，不改动内容', async () => {    const page = await openWorkspace()
    const editor = page.find('textarea.workspace-editor')
    await editor.setValue('<p></p>')
    const element = editor.element as HTMLTextAreaElement
    element.setSelectionRange(3, 3)

    await editor.trigger('keydown', { key: 'Escape' })
    await editor.trigger('keydown', { key: 'Tab' })
    await flushPromises()

    expect((page.find('textarea.workspace-editor').element as HTMLTextAreaElement).value).toBe('<p></p>')
  })

  it('Ctrl+S 立即保存，不等防抖', async () => {
    const page = await openWorkspace()
    const editor = page.find('textarea.workspace-editor')
    await editor.setValue('<p>saved-by-hotkey</p>')

    await editor.trigger('keydown', { key: 's', ctrlKey: true })
    await flushPromises()

    const saves = requestsOf('saveWorkspace')
    expect(saves).toHaveLength(1)
    expect((bodyOf(saves[0]!)['files'] as { content: string }[])[0]?.content).toBe('<p>saved-by-hotkey</p>')
  })

  it('检查结果按条编号，执行器的通用文案不重复渲染', async () => {
    scripted.setHandler(request => {
      if (request.operationId === 'getAssignmentCheck') return okEnvelope({ configured: true, check: null })
      if (request.operationId === 'createCheck') return {
        status: 202, body: { data: { checkId: CHECK_ID, status: 'queued' }, requestId: 'req-check' },
      }
      if (request.operationId === 'getCheck') return okEnvelope({
        id: CHECK_ID, assignmentId: ASSIGNMENT, workspaceRevision: 2, checkerVersion: 'mvp-v1',
        status: 'completed', error: null, createdAt: '2026-10-14T02:00:00Z', completedAt: '2026-10-14T02:00:01Z',
        result: {
          passed: 0, total: 2, output: '', truncated: false,
          items: [
            { ruleId: 'viewport', title: '移动端适配', status: 'fail', message: '未通过，请检查对应结构、内容或样式。' },
            { ruleId: 'h1-title', title: null, status: 'fail', message: '未通过，请检查对应结构、内容或样式。' },
          ],
        },
      })
      return normalResponse(request)
    })
    const page = await openWorkspace(true)
    await page.findAll('button').find(button => button.text() === '自动检查')!.trigger('click')
    await flushPromises()

    const items = page.get('.ws-check').findAll('.ws-check-items li')
    expect(items).toHaveLength(2)
    expect(items[0]!.text()).toContain('第 1 项')
    expect(items[0]!.attributes('data-status')).toBe('fail')
    expect(items[0]!.text()).toContain('移动端适配')
    expect(items[1]!.text()).toContain('第 2 项')
    expect(items[1]!.text()).not.toContain('请检查对应结构、内容或样式')
  })
})
