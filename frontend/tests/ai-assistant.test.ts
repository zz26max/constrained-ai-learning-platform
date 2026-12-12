import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { AiApi } from '../src/api/ai'
import { ApiClient, TransportError } from '../src/api/client'
import { registerAiApi, registerAuthApi } from '../src/api'
import { AuthApi } from '../src/api/auth'
import AiAssistantHost from '../src/features/ai/AiAssistantHost.vue'
import AiAssistantPanel from '../src/features/ai/AiAssistantPanel.vue'
import { useAiStore, type AiPageContext } from '../src/features/ai/use-ai-store'
import { useAuthStore } from '../src/stores/auth'
import { createScriptedTransport, DEMO_USER, failEnvelope, okEnvelope, type ScriptHandler, type ScriptedResponse, type ScriptedTransport } from './helpers'

const ASSIGNMENT = '00000000-0000-4000-8000-000000000701'
const OTHER_ASSIGNMENT = '00000000-0000-4000-8000-000000000702'
const OFFERING = '00000000-0000-4000-8000-000000000703'
const CONVERSATION = 'legacy:00000000-0000-4000-8000-000000000704'
const REQUEST = 'general:00000000-0000-4000-8000-000000000705'
const DATE = '2026-11-16T02:00:00Z'

const scope = (objectId = ASSIGNMENT) => ({ scopeType: 'assignmentWork' as const, objectId })
const context = (objectId = ASSIGNMENT): AiPageContext => ({
  scopeRef: scope(objectId), title: objectId === ASSIGNMENT ? '作业甲' : '作业乙',
  citationOfferingId: OFFERING, helpAssignmentId: objectId, hasTeacher: true,
})
const workspaceContext = (prepare = async () => 7, selectedCode = () => ''): AiPageContext => ({
  ...context(), workspace: { label: '作业甲', prepare, selectedCode, resumeEditing: () => {} },
})
const capabilities = (enabled = true, historyAvailable = true) => ({
  scopeRef: scope(), enabled, historyAvailable, allowedActions: ['ask', 'concept', 'next_hint'] as const,
  maxHintLevel: 3, boundaryText: '引导模式',
  highestDeliveredHintLevel: 0, requireAttemptFromLevel: 2, hintQuotaExhausted: false,
})
const conversation = (objectId = ASSIGNMENT, pendingRequestRef: string | null = null) => ({
  conversationRef: objectId === ASSIGNMENT ? CONVERSATION : `legacy:${OTHER_ASSIGNMENT}`,
  scopeRef: scope(objectId), createdAt: DATE, status: 'active', pendingRequestRef, lastMessageAt: null,
})
const message = (sequence: number, content: string) => ({
  id: `message-${sequence}`, requestRef: sequence === 1 ? null : REQUEST, sequence, role: 'assistant', mode: 'concept', hintLevel: 1,
  createdAt: DATE, policyVersion: 1, contentUnavailableReason: null, content, citations: [],
})
const messagePage = (items: ReturnType<typeof message>[], page = 1, pageSize = 20) => ({ items, page, pageSize, total: items.length })
const requestStatus = (status: 'queued' | 'running' | 'completed' | 'fallback' | 'failed') => ({
  requestRef: REQUEST, conversationRef: CONVERSATION, status, result: null,
  error: status === 'failed' ? { code: 'AI_UNAVAILABLE', message: '甲请求失败' } : null,
  createdAt: DATE, completedAt: status === 'completed' || status === 'fallback' || status === 'failed' ? DATE : null,
})

function deferred<T>() {
  let resolve!: (value: T) => void
  const promise = new Promise<T>(finish => { resolve = finish })
  return { promise, resolve }
}

let scripted: ScriptedTransport
let store: ReturnType<typeof useAiStore>
let wrapper: VueWrapper | undefined

function normalResponse(request: Parameters<ScriptHandler>[0]): ScriptedResponse {
  const objectId = new URL(request.path, 'http://localhost').searchParams.get('objectId') ?? ASSIGNMENT
  switch (request.operationId) {
    case 'getAiCapabilities': return okEnvelope({ ...capabilities(), scopeRef: scope(objectId) })
    case 'listAiConversations': return okEnvelope({ items: [conversation(objectId)], page: 1, pageSize: 20, total: 1 })
    case 'createAiConversation': return okEnvelope(conversation(objectId))
    case 'listAiMessages': return okEnvelope(messagePage([]))
    case 'sendAiMessage': return { status: 202, body: { data: { requestRef: REQUEST, status: 'queued' }, requestId: 'req-send' } }
    case 'getAiRequest': return okEnvelope(requestStatus('completed'))
    default: return failEnvelope(404, 'NOT_FOUND')
  }
}

async function activate(next = context()): Promise<ReturnType<typeof useAiStore>> {
  store.setContext(next)
  await flushPromises()
  return store
}

beforeEach(() => {
  vi.useFakeTimers()
  scripted = createScriptedTransport()
  scripted.setHandler(normalResponse)
  registerAiApi(new AiApi(new ApiClient(scripted.transport)))
  registerAuthApi(new AuthApi(new ApiClient(scripted.transport)))
  const pinia = createPinia()
  setActivePinia(pinia)
  useAuthStore().$patch({ phase: 'authenticated', csrfToken: 'csrf-test', identity: { ...DEMO_USER, roles: ['student'] } })
  store = useAiStore()
})

afterEach(() => {
  wrapper?.unmount()
  wrapper = undefined
  vi.useRealTimers()
})

describe('统一 AI API 契约', () => {
  it('编码不透明引用并序列化分页与作用域查询', async () => {
    const api = new AiApi(new ApiClient(scripted.transport))
    await api.listMessages('legacy:a/b?c', { page: 2, pageSize: 50 })
    await api.getRequest('general:a/b?c')
    await api.listConversations(scope(), { page: 3, pageSize: 10 })
    const [messages, request, conversations] = scripted.requests
    expect(messages?.path).toContain('/conversations/legacy%3Aa%2Fb%3Fc/messages')
    expect(new URL(messages!.path, 'http://localhost').searchParams.get('page')).toBe('2')
    expect(new URL(messages!.path, 'http://localhost').searchParams.get('pageSize')).toBe('50')
    expect(request?.path).toContain('/requests/general%3Aa%2Fb%3Fc')
    expect(new URL(conversations!.path, 'http://localhost').searchParams.get('scopeType')).toBe('assignmentWork')
    expect(new URL(conversations!.path, 'http://localhost').searchParams.get('page')).toBe('3')
  })
})

describe('学生跨页对话', () => {
  it('保留通用草稿，显式选择才带入页面，离开时恢复通用聊天', async () => {
    const home: AiPageContext = { scopeRef: { scopeType: 'studentHome' }, title: '学习首页' }
    const chapter: AiPageContext = { scopeRef: { scopeType: 'courseChapter', objectId: ASSIGNMENT, offeringId: OFFERING }, title: '章节' }
    store.configureStudentChat(true)
    store.registerPage(home)
    expect(store.context?.scopeRef).toEqual({ scopeType: 'studentChat' })
    expect(scripted.requests).toHaveLength(0)
    store.setDraft({ message: '解释一下语义标签' })
    store.removePage(home)
    store.registerPage(chapter)
    expect(store.ensureDraft().message).toBe('解释一下语义标签')
    store.usePageChat()
    expect(store.context?.scopeRef).toEqual(chapter.scopeRef)
    expect(store.ensureDraft().message).toBe('')
    store.removePage(chapter)
    expect(store.ensureDraft().message).toBe('解释一下语义标签')
    await flushPromises()
  })

  it('进入作业辅导后使用作业策略，不提供通用模式切换', async () => {
    store.configureStudentChat(true)
    store.registerPage(context())
    store.useGeneralChat()
    expect(store.canChoosePage).toBe(false)
    expect(store.context?.scopeRef.scopeType).toBe('assignmentWork')
    await flushPromises()
  })
})

describe('能力驱动的助手行为', () => {
  it('未开放场景不读取会话、不创建、不发送、不轮询', async () => {
    scripted.setHandler(request => request.operationId === 'getAiCapabilities'
      ? okEnvelope(capabilities(false, false)) : normalResponse(request))
    await activate()
    expect(store.unavailable).toBe(true)
    expect(store.enabled).toBe(false)
    await store.send()
    await store.loadConversations()
    await vi.advanceTimersByTimeAsync(10_000)
    expect(scripted.requests.map(item => item.operationId)).toEqual(['getAiCapabilities'])
  })

  it('未开放场景只说明状态，不展示场景说明与限制文字', async () => {
    scripted.setHandler(request => request.operationId === 'getAiCapabilities'
      ? okEnvelope(capabilities(false, false)) : normalResponse(request))
    await activate({ ...context(), description: '基于作业要求和你的实际尝试给出引导，不直接生成可提交答案。' })
    wrapper = mount(AiAssistantPanel, { global: { stubs: { RouterLink: true } } })
    expect(wrapper.get('.ai-empty h3').text()).toBe('当前场景尚未开放')
    expect(wrapper.find('.ai-empty p').exists()).toBe(false)
    expect(wrapper.text()).not.toContain('不直接生成可提交答案')
  })

  it('关闭新消息时保留只读历史且不渲染输入区', async () => {
    scripted.setHandler(request => request.operationId === 'getAiCapabilities'
      ? okEnvelope(capabilities(false, true)) : normalResponse(request))
    await activate()
    expect(store.readOnly).toBe(true)
    expect(store.messages).toEqual([])
    wrapper = mount(AiAssistantPanel, { global: { stubs: { RouterLink: true } } })
    expect(wrapper.text()).toContain('历史记录仍可查看')
    expect(wrapper.find('.ai-composer').exists()).toBe(false)
    expect(scripted.requests.some(item => item.operationId === 'sendAiMessage')).toBe(false)
  })

  it('已关闭会话只能阅读历史，可新建对话继续提问', async () => {
    scripted.setHandler(request => request.operationId === 'listAiConversations'
      ? okEnvelope({ items: [{ ...conversation(), status: 'closed' }], page: 1, pageSize: 20, total: 1 })
      : normalResponse(request))
    await activate(workspaceContext())
    wrapper = mount(AiAssistantPanel, { props: { expandable: true }, global: { stubs: { RouterLink: true } } })
    expect(wrapper.get('.ai-composer-closed').text()).toContain('新建对话')
    expect(wrapper.get('.ai-history-item').text()).toContain('已关闭')
    expect(wrapper.find('.ai-starters').exists()).toBe(false)
    expect(wrapper.find('.ai-composer').exists()).toBe(false)
    expect(wrapper.get('.ai-new-chat').attributes('disabled')).toBeUndefined()
  })

  it('消息始终按纯文本渲染，不执行不透明引用或 HTML', async () => {
    scripted.setHandler(request => request.operationId === 'listAiMessages'
      ? okEnvelope(messagePage([message(1, '<img src=x onerror=alert(1)> legacy:secret')])) : normalResponse(request))
    await activate()
    wrapper = mount(AiAssistantPanel, { global: { stubs: { RouterLink: true } } })
    expect(wrapper.get('.ai-message-content').text()).toContain('<img src=x onerror=alert(1)>')
    expect(wrapper.find('.ai-message-content img').exists()).toBe(false)
  })

  it('非工作区辅导可填写必需尝试；服务端拒绝时展开输入后再次提交', async () => {
    let attempts = 0
    scripted.setHandler(request => request.operationId === 'sendAiMessage' && ++attempts === 1
      ? failEnvelope(422, 'ATTEMPT_REQUIRED', {}, 'req-attempt') : normalResponse(request))
    await activate()
    wrapper = mount(AiAssistantPanel, { global: { stubs: { RouterLink: true } } })
    expect(wrapper.find('.ai-attempt-inline textarea').exists()).toBe(false)
    expect(wrapper.find('.ai-workspace-tools').exists()).toBe(false)
    store.setDraft({ action: 'next_hint', message: '下一层提示' })
    expect(await store.send()).toBe(false)
    await flushPromises()
    expect(store.attemptRequired).toBe(true)
    expect(wrapper.get('.ai-attempt-inline textarea').attributes('aria-required')).toBe('true')
    expect(wrapper.get('.ai-attempt-inline label').text()).toContain('必填')
    await wrapper.get('.ai-attempt-inline textarea').setValue('已检查前一层建议')
    expect(await store.send()).toBe(true)
    const sent = scripted.requests.filter(item => item.operationId === 'sendAiMessage')
    expect(JSON.parse(sent[1]!.body!)).toMatchObject({ action: 'next_hint', studentAttempt: '已检查前一层建议', workspaceRevision: null })
  })

  it('旧会话收到必填要求后，新会话按当前提问方式判断是否需要尝试', async () => {
    scripted.setHandler(request => {
      if (request.operationId === 'sendAiMessage') return failEnvelope(422, 'ATTEMPT_REQUIRED', {}, 'req-attempt')
      if (request.operationId === 'createAiConversation') return okEnvelope({ ...conversation(), conversationRef: 'legacy:new' })
      return normalResponse(request)
    })
    await activate()
    store.setDraft({ action: 'next_hint', message: '请提示下一步' })
    expect(await store.send()).toBe(false)
    await flushPromises()
    expect(store.attemptRequired).toBe(true)
    expect(await store.createConversation()).toBe('legacy:new')
    expect(store.attemptRequired).toBe(false)
    wrapper = mount(AiAssistantPanel, { global: { stubs: { RouterLink: true } } })
    expect(wrapper.find('#ai-attempt-input').exists()).toBe(false)
  })

  it('层级达到门槛时尝试输入随点阵出现，发送被拦下并把焦点交给它', async () => {
    scripted.setHandler(request => request.operationId === 'getAiCapabilities'
      ? okEnvelope({ ...capabilities(), highestDeliveredHintLevel: 1, requireAttemptFromLevel: 2 }) : normalResponse(request))
    await activate()
    wrapper = mount(AiAssistantPanel, { attachTo: document.body, global: { stubs: { RouterLink: true } } })
    const options = wrapper.get<HTMLDetailsElement>('.ai-composer-options')
    const hint = () => wrapper!.findAll('.ai-action-seg button').find(button => button.text() === '下一层提示')!
    expect(options.element.open).toBe(false)
    options.element.open = true
    expect(wrapper.findAll('.ai-level-dots i.is-on')).toHaveLength(1)
    expect(hint().attributes('aria-label')).toContain('已用 1 层，共 3 层')
    expect(wrapper.find('.ai-attempt-inline textarea').exists()).toBe(false)
    await hint().trigger('click')
    expect(options.element.open).toBe(false)
    expect(wrapper.get('.ai-composer-context').text()).toBe('下一层提示')
    expect(wrapper.find('.ai-attempt-inline textarea').exists()).toBe(true)
    await wrapper.findAll('.ai-composer button').find(button => button.text() === '发送')!.trigger('click')
    await flushPromises()
    expect(scripted.requests.filter(item => item.operationId === 'sendAiMessage')).toHaveLength(0)
    expect(options.element.open).toBe(true)
    expect(document.activeElement).toBe(wrapper.get('#ai-attempt-input').element)
  })

  it('层级用尽时该动作置灰且不可发送', async () => {
    scripted.setHandler(request => request.operationId === 'getAiCapabilities'
      ? okEnvelope({ ...capabilities(), highestDeliveredHintLevel: 3 }) : normalResponse(request))
    await activate()
    wrapper = mount(AiAssistantPanel, { global: { stubs: { RouterLink: true } } })
    const hint = wrapper.findAll('.ai-action-seg button').find(button => button.text() === '下一层提示')!
    expect(wrapper.findAll('.ai-level-dots i.is-on')).toHaveLength(3)
    expect(hint.attributes('disabled')).toBeDefined()
    expect(hint.attributes('aria-label')).toContain('这一项已用完')
    store.setDraft({ action: 'next_hint', message: '下一层提示' })
    await wrapper.findAll('.ai-composer button').find(button => button.text() === '发送')!.trigger('click')
    await flushPromises()
    expect(scripted.requests.filter(item => item.operationId === 'sendAiMessage')).toHaveLength(0)
  })

  it('未达门槛时仍可自愿展开尝试输入', async () => {
    await activate()
    wrapper = mount(AiAssistantPanel, { global: { stubs: { RouterLink: true } } })
    expect(wrapper.find('.ai-attempt-inline textarea').exists()).toBe(false)
    await wrapper.get('.ai-attempt-toggle').trigger('click')
    expect(wrapper.find('.ai-attempt-inline textarea').exists()).toBe(true)
  })

  it('空对话的示例只填入可编辑草稿，隐藏耗尽的提示并保护手写内容', async () => {
    scripted.setHandler(request => request.operationId === 'getAiCapabilities'
      ? okEnvelope({ ...capabilities(), highestDeliveredHintLevel: 3 }) : normalResponse(request))
    await activate()
    wrapper = mount(AiAssistantPanel, { attachTo: document.body, props: { expandable: true }, global: { stubs: { RouterLink: true } } })
    expect(wrapper.findAll('.ai-starters button')).toHaveLength(1)
    await wrapper.get('.ai-starters button').trigger('click')
    const question = wrapper.get<HTMLTextAreaElement>('#ai-message-input')
    expect(question.element.value).toContain('核心概念')
    expect(document.activeElement).toBe(question.element)
    await question.setValue('我的想法')
    expect(wrapper.find('.ai-starters').exists()).toBe(false)
    expect(scripted.requests.some(item => item.operationId === 'sendAiMessage')).toBe(false)
  })

  it('切换动作只替换未编辑的预设，保留用户自己写的提问', async () => {
    await activate()
    wrapper = mount(AiAssistantPanel, { global: { stubs: { RouterLink: true } } })
    const select = (label: string) => wrapper!.findAll('.ai-action-seg button').find(item => item.text() === label)!.trigger('click')
    const question = wrapper.get<HTMLTextAreaElement>('#ai-message-input')
    await select('解释概念')
    expect(question.element.value).toContain('核心概念')
    await select('下一层提示')
    expect(question.element.value).toBe('请给我下一层提示。')
    await select('追问')
    expect(question.element.value).toBe('')
    await select('解释概念')
    await question.setValue('想弄懂为什么布局会被挤到第二行')
    await select('下一层提示')
    expect(question.element.value).toBe('想弄懂为什么布局会被挤到第二行')
  })

  it('仅附工作区也需要实际尝试，点击发送或按回车会展开选项并聚焦', async () => {
    const prepare = vi.fn(async () => 7)
    await activate(workspaceContext(prepare))
    wrapper = mount(AiAssistantPanel, { attachTo: document.body, global: { stubs: { RouterLink: true } } })
    const options = wrapper.get<HTMLDetailsElement>('.ai-composer-options')
    const question = wrapper.get('#ai-message-input')
    await question.setValue('这段代码哪里有问题？')
    await wrapper.get('.ai-workspace-tools input').setValue(true)
    await wrapper.get('button[aria-label="发送"]').trigger('click')
    await flushPromises()
    expect(options.element.open).toBe(true)
    expect(document.activeElement).toBe(wrapper.get('#ai-attempt-input').element)
    await wrapper.get('#ai-attempt-input').trigger('keydown', { key: 'Escape' })
    expect(options.element.open).toBe(false)
    expect(document.activeElement).toBe(options.get('summary').element)
    await question.trigger('keydown', { key: 'Enter' })
    await flushPromises()
    expect(options.element.open).toBe(true)
    expect(document.activeElement).toBe(wrapper.get('#ai-attempt-input').element)
    expect(prepare).not.toHaveBeenCalled()
    expect(scripted.requests.some(request => request.operationId === 'sendAiMessage')).toBe(false)
  })

  it('同作业的详情页不能静默移除附件，取消附加后保留原问题和尝试', async () => {
    await activate(workspaceContext())
    store.setDraft({ message: '代码哪里有问题？', includeWorkspace: true, attempt: '已检查宽度' })
    wrapper = mount(AiAssistantPanel, { attachTo: document.body, global: { stubs: { RouterLink: true } } })
    await activate(context())
    expect(wrapper.get('.ai-composer-context').text()).not.toContain('工作区')
    expect(wrapper.get('button[aria-label="发送"]').attributes('disabled')).toBeDefined()
    expect(await store.send()).toBe(false)
    expect(scripted.requests.some(request => request.operationId === 'sendAiMessage')).toBe(false)
    await wrapper.get('.ai-attachment-warning button').trigger('click')
    expect(document.activeElement).toBe(wrapper.get('#ai-message-input').element)
    expect(wrapper.find('.ai-attachment-warning').exists()).toBe(false)
    expect(await store.send()).toBe(true)
    const sent = scripted.requests.find(request => request.operationId === 'sendAiMessage')!
    expect(JSON.parse(sent.body!)).toMatchObject({ message: '代码哪里有问题？', studentAttempt: '已检查宽度', workspaceRevision: null })
  })

  it('保存期间离开编辑器，旧版本不会随同一作业的消息发出，返回后可再次确认发送', async () => {
    const saving = deferred<number>()
    await activate(workspaceContext(() => saving.promise))
    store.setDraft({ message: '请看这一版', includeWorkspace: true, attempt: '已检查' })
    const previous = store.send()
    await activate({ ...context(), inline: true })
    saving.resolve(5)
    expect(await previous).toBe(false)
    expect(store.workspaceUnavailable).toBe(true)
    expect(scripted.requests.some(request => request.operationId === 'sendAiMessage')).toBe(false)
    await activate(workspaceContext())
    expect(store.workspaceUnavailable).toBe(false)
    expect(await store.send()).toBe(true)
    const sent = scripted.requests.find(request => request.operationId === 'sendAiMessage')!
    expect(JSON.parse(sent.body!)).toMatchObject({ message: '请看这一版', studentAttempt: '已检查', workspaceRevision: 7 })
  })

  it('无选中片段和超长时给出提示，保留原尝试且不截断代码', async () => {
    let selected = ''
    await activate(workspaceContext(async () => 7, () => selected))
    wrapper = mount(AiAssistantPanel, { global: { stubs: { RouterLink: true } } })
    store.setDraft({ attempt: '已有内容' })
    const insert = wrapper.get('.ai-workspace-tools button')
    await insert.trigger('click')
    expect(wrapper.get('.ai-selection-note').text()).toContain('请先在编辑器中选中')
    selected = 'a'.repeat(8000)
    await insert.trigger('click')
    expect(wrapper.get('.ai-selection-note').text()).toContain('太长')
    expect(store.activeDraft?.attempt).toBe('已有内容')
    selected = '.card { display: grid; }'
    await insert.trigger('click')
    expect(wrapper.find('.ai-selection-note').exists()).toBe(false)
    expect(store.activeDraft?.attempt).toBe(`已有内容\n${selected}`)
  })

  it('当日额度用尽时输入区整体置灰且不可发送', async () => {
    scripted.setHandler(request => request.operationId === 'getAiCapabilities'
      ? okEnvelope({ ...capabilities(), hintQuotaExhausted: true }) : normalResponse(request))
    await activate()
    wrapper = mount(AiAssistantPanel, { global: { stubs: { RouterLink: true } } })
    expect(wrapper.find('.ai-composer.is-spent').exists()).toBe(true)
    expect(wrapper.find('#ai-message-input').attributes('disabled')).toBeDefined()
    store.setDraft({ action: 'ask', message: '还能问吗？' })
    await wrapper.findAll('.ai-composer button').find(button => button.text() === '发送')!.trigger('click')
    await flushPromises()
    expect(scripted.requests.filter(item => item.operationId === 'sendAiMessage')).toHaveLength(0)
  })

  it('策略单一动作及策略刷新后发送实际有效动作，不发送隐藏的 ask', async () => {
    let allowedActions = ['concept']
    scripted.setHandler(request => request.operationId === 'getAiCapabilities'
      ? okEnvelope({ ...capabilities(), allowedActions }) : normalResponse(request))
    await activate()
    wrapper = mount(AiAssistantPanel, { global: { stubs: { RouterLink: true } } })
    expect(wrapper.get('.ai-input-label').text()).toBe('想弄懂什么？')
    store.setDraft({ action: 'ask', message: '说明概念' })
    expect(await store.send()).toBe(true)
    await flushPromises()
    expect(JSON.parse(scripted.requests.find(item => item.operationId === 'sendAiMessage')!.body!).action).toBe('concept')
    allowedActions = ['next_hint']
    await store.loadCapabilities()
    store.setDraft({ message: '下一步', attempt: '已尝试' })
    expect(await store.send()).toBe(true)
    expect(JSON.parse(scripted.requests.filter(item => item.operationId === 'sendAiMessage').at(-1)!.body!).action).toBe('next_hint')
  })

  it('未确认有教师时提供讲义入口，不虚构问老师能力', async () => {
    await activate({ ...context(), hasTeacher: false })
    wrapper = mount(AiAssistantPanel, { global: { stubs: { RouterLink: { template: '<a><slot /></a>' } } } })
    expect(wrapper.get('.ai-follow-up').text()).toBe('查看课程讲义')
  })

  it('课程场景使用 explain 与 general 会话，不发送作业专属字段', async () => {
    const courseScope = { scopeType: 'courseChapter' as const, objectId: ASSIGNMENT, offeringId: OFFERING }
    const generalConversation = { ...conversation(), conversationRef: `general:${OTHER_ASSIGNMENT}`, scopeRef: courseScope }
    scripted.setHandler(request => {
      if (request.operationId === 'getAiCapabilities') return okEnvelope({
        ...capabilities(), scopeRef: courseScope, allowedActions: ['ask', 'explain'], maxHintLevel: null,
      })
      if (request.operationId === 'listAiConversations') return okEnvelope({ items: [generalConversation], page: 1, pageSize: 20, total: 1 })
      return normalResponse(request)
    })
    await activate({ scopeRef: courseScope, title: '课程章节', citationOfferingId: OFFERING })
    wrapper = mount(AiAssistantPanel, { global: { stubs: { RouterLink: true } } })
    expect(wrapper.find('.ai-attempt-inline').exists()).toBe(false)
    const explain = wrapper.findAll('.ai-action-seg button').find(button => button.text() === '解释')
    expect(explain).toBeDefined()
    await explain!.trigger('click')
    expect(store.activeDraft?.message).toContain('核心概念')
    store.setDraft({ attempt: '不应外发的作业字段' })
    expect(await store.send()).toBe(true)
    const sent = scripted.requests.find(item => item.operationId === 'sendAiMessage')!
    expect(sent.path).toContain(encodeURIComponent(generalConversation.conversationRef))
    expect(JSON.parse(sent.body!)).toMatchObject({ action: 'explain', studentAttempt: null, workspaceRevision: null })
  })

  it('学生首页规划使用本人无对象 ID 的作用域及 plan 动作', async () => {
    const homeScope = { scopeType: 'studentHome' as const }
    const generalConversation = { ...conversation(), conversationRef: `general:${OTHER_ASSIGNMENT}`, scopeRef: homeScope }
    scripted.setHandler(request => {
      if (request.operationId === 'getAiCapabilities') return okEnvelope({
        ...capabilities(), scopeRef: homeScope, allowedActions: ['ask', 'plan'], maxHintLevel: null,
      })
      if (request.operationId === 'listAiConversations') return okEnvelope({ items: [generalConversation], page: 1, pageSize: 20, total: 1 })
      return normalResponse(request)
    })
    await activate({ scopeRef: homeScope, title: '学习首页' })
    wrapper = mount(AiAssistantPanel, { global: { stubs: { RouterLink: true } } })
    expect(wrapper.find('.ai-attempt-inline').exists()).toBe(false)
    const plan = wrapper.findAll('.ai-action-seg button').find(button => button.text() === '规划')
    expect(plan).toBeDefined()
    await plan!.trigger('click')
    expect(store.activeDraft?.message).toContain('学习顺序')
    expect(await store.send()).toBe(true)
    const sent = scripted.requests.find(item => item.operationId === 'sendAiMessage')!
    expect(sent.path).toContain(encodeURIComponent(generalConversation.conversationRef))
    expect(JSON.parse(sent.body!)).toMatchObject({ action: 'plan', studentAttempt: null, workspaceRevision: null })
    const cap = scripted.requests.find(item => item.operationId === 'getAiCapabilities')!
    const query = new URL(cap.path, 'http://localhost').searchParams
    expect(query.get('scopeType')).toBe('studentHome')
    expect(query.has('objectId')).toBe(false)
    expect(query.has('offeringId')).toBe(false)
  })

  it('发布评价复盘使用评价 ID 的独立 general 作用域且不提交作答', async () => {
    const reviewScope = { scopeType: 'publishedReview' as const, objectId: OTHER_ASSIGNMENT }
    const generalConversation = { ...conversation(), conversationRef: `general:${OTHER_ASSIGNMENT}`, scopeRef: reviewScope }
    scripted.setHandler(request => {
      if (request.operationId === 'getAiCapabilities') return okEnvelope({
        ...capabilities(), scopeRef: reviewScope, allowedActions: ['ask', 'review'], maxHintLevel: null,
      })
      if (request.operationId === 'listAiConversations') return okEnvelope({ items: [generalConversation], page: 1, pageSize: 20, total: 1 })
      return normalResponse(request)
    })
    await activate({ scopeRef: reviewScope, title: '教师评价复盘' })
    wrapper = mount(AiAssistantPanel, { global: { stubs: { RouterLink: true } } })
    expect(wrapper.find('.ai-attempt-inline').exists()).toBe(false)
    const action = wrapper.findAll('.ai-action-seg button').find(button => button.text() === '复盘')
    expect(action).toBeDefined()
    await action!.trigger('click')
    expect(store.activeDraft?.message).toContain('文字反馈')
    expect(await store.send()).toBe(true)
    const sent = scripted.requests.find(item => item.operationId === 'sendAiMessage')!
    expect(sent.path).toContain(encodeURIComponent(generalConversation.conversationRef))
    expect(JSON.parse(sent.body!)).toMatchObject({ action: 'review', studentAttempt: null, workspaceRevision: null })
    const cap = scripted.requests.find(item => item.operationId === 'getAiCapabilities')!
    const query = new URL(cap.path, 'http://localhost').searchParams
    expect(query.get('scopeType')).toBe('publishedReview')
    expect(query.get('objectId')).toBe(OTHER_ASSIGNMENT)
    expect(query.has('offeringId')).toBe(false)
  })

  it('学习记录总览的分析与建议动作不传对象或作答', async () => {
    const recordsScope = { scopeType: 'studentRecordsSummary' as const }
    const generalConversation = { ...conversation(), conversationRef: `general:${OTHER_ASSIGNMENT}`, scopeRef: recordsScope }
    scripted.setHandler(request => {
      if (request.operationId === 'getAiCapabilities') return okEnvelope({
        ...capabilities(), scopeRef: recordsScope, allowedActions: ['ask', 'interpret', 'suggest'], maxHintLevel: null,
      })
      if (request.operationId === 'listAiConversations') return okEnvelope({ items: [generalConversation], page: 1, pageSize: 20, total: 1 })
      return normalResponse(request)
    })
    await activate({ scopeRef: recordsScope, title: '学习记录总览' })
    wrapper = mount(AiAssistantPanel, { global: { stubs: { RouterLink: true } } })
    expect(wrapper.find('.ai-attempt-inline').exists()).toBe(false)
    const interpret = wrapper.findAll('.ai-action-seg button').find(button => button.text() === '分析')
    const suggest = wrapper.findAll('.ai-action-seg button').find(button => button.text() === '建议')
    expect(interpret).toBeDefined(); expect(suggest).toBeDefined()
    await interpret!.trigger('click')
    expect(store.activeDraft?.message).toContain('证据时效')
    store.setDraft({ message: '' })
    await suggest!.trigger('click')
    expect(store.activeDraft?.message).toContain('复习建议')
    expect(await store.send()).toBe(true)
    const sent = scripted.requests.find(item => item.operationId === 'sendAiMessage')!
    expect(JSON.parse(sent.body!)).toMatchObject({ action: 'suggest', studentAttempt: null, workspaceRevision: null })
    const cap = scripted.requests.find(item => item.operationId === 'getAiCapabilities')!
    const query = new URL(cap.path, 'http://localhost').searchParams
    expect(query.get('scopeType')).toBe('studentRecordsSummary')
    expect(query.has('objectId')).toBe(false)
    expect(query.has('offeringId')).toBe(false)
  })

  it('教师分析使用授权班级作用域及课堂建议，不提交作业上下文', async () => {
    useAuthStore().$patch({ identity: { ...DEMO_USER, roles: ['teacher'] } })
    const teacherScope = { scopeType: 'teacherOfferingAnalytics' as const, objectId: OFFERING }
    const generalConversation = { ...conversation(), conversationRef: `general:${OFFERING}`, scopeRef: teacherScope }
    scripted.setHandler(request => {
      if (request.operationId === 'getAiCapabilities') return okEnvelope({
        ...capabilities(), scopeRef: teacherScope, allowedActions: ['ask', 'interpret', 'suggest'], maxHintLevel: null,
      })
      if (request.operationId === 'listAiConversations') return okEnvelope({ items: [generalConversation], page: 1, pageSize: 20, total: 1 })
      return normalResponse(request)
    })
    await activate({ scopeRef: teacherScope, title: '教师分析' })
    wrapper = mount(AiAssistantPanel, { global: { stubs: { RouterLink: true } } })
    expect(wrapper.find('.ai-attempt-inline').exists()).toBe(false)
    await wrapper.findAll('.ai-action-seg button').find(button => button.text() === '分析')!.trigger('click')
    expect(store.activeDraft?.message).toContain('班级的学习情况')
    store.setDraft({ message: '' })
    await wrapper.findAll('.ai-action-seg button').find(button => button.text() === '建议')!.trigger('click')
    expect(store.activeDraft?.message).toContain('课堂复习活动')
    expect(await store.send()).toBe(true)
    const sent = scripted.requests.find(item => item.operationId === 'sendAiMessage')!
    expect(JSON.parse(sent.body!)).toMatchObject({ action: 'suggest', studentAttempt: null, workspaceRevision: null })
    const cap = scripted.requests.find(item => item.operationId === 'getAiCapabilities')!
    const query = new URL(cap.path, 'http://localhost').searchParams
    expect(query.get('scopeType')).toBe('teacherOfferingAnalytics')
    expect(query.get('objectId')).toBe(OFFERING)
    expect(query.has('offeringId')).toBe(false)
  })

  it('旧总览不可读时新会话建立完成之前禁用草稿编辑，完成后可发送', async () => {
    const recordsScope = { scopeType: 'studentRecordsSummary' as const }
    const oldConversation = { ...conversation(), conversationRef: `general:${OTHER_ASSIGNMENT}`, scopeRef: recordsScope }
    const newConversation = { ...oldConversation, conversationRef: `general:${OFFERING}` }
    const pending = deferred<ScriptedResponse>()
    scripted.setHandler(request => {
      if (request.operationId === 'getAiCapabilities') return okEnvelope({
        ...capabilities(), scopeRef: recordsScope, allowedActions: ['ask', 'interpret', 'suggest'], maxHintLevel: null,
      })
      if (request.operationId === 'listAiConversations') return okEnvelope({ items: [oldConversation], page: 1, pageSize: 20, total: 1 })
      if (request.operationId === 'listAiMessages') return request.path.includes(OTHER_ASSIGNMENT) ? failEnvelope(404, 'NOT_FOUND') : okEnvelope(messagePage([]))
      if (request.operationId === 'createAiConversation') return pending.promise
      return normalResponse(request)
    })
    await activate({ scopeRef: recordsScope, title: '学习记录总览' })
    wrapper = mount(AiAssistantPanel, { global: { stubs: { RouterLink: true } } })
    expect(store.threadError).toBe(true)
    const suggestion = () => wrapper!.findAll('.ai-action-seg button').find(button => button.text() === '建议')!
    expect(wrapper.find('#ai-message-input').attributes('disabled')).toBeDefined()
    const creating = store.createConversation()
    await flushPromises()
    expect(store.creatingConversation).toBe(true)
    expect(suggestion().attributes('disabled')).toBeDefined()
    expect(wrapper.find('#ai-message-input').attributes('disabled')).toBeDefined()
    pending.resolve(okEnvelope(newConversation))
    expect(await creating).toBe(newConversation.conversationRef)
    await flushPromises()
    expect(store.activeConversationRef).toBe(newConversation.conversationRef)
    expect(store.threadError).toBe(false)
    expect(wrapper.find('#ai-message-input').attributes('disabled')).toBeUndefined()
    await suggestion().trigger('click')
    expect(store.activeDraft?.message).toContain('复习建议')
    expect(await store.send()).toBe(true)
    const sent = scripted.requests.find(item => item.operationId === 'sendAiMessage')!
    expect(sent.path).toContain(encodeURIComponent(newConversation.conversationRef))
  })
})

describe('长对话与请求恢复', () => {
  it('刷新时保留既有气泡，连续发送者分组，仅新到达的回复播放入场', async () => {
    const first = message(1, '已有回答')
    const second = message(2, '第二条回答，中英文 HTML 混排。')
    scripted.setHandler(request => request.operationId === 'listAiMessages'
      ? okEnvelope(messagePage([first])) : normalResponse(request))
    await activate()
    wrapper = mount(AiAssistantPanel, { global: { stubs: { RouterLink: true } } })
    const original = wrapper.get('[data-message-id="message-1"]').element
    const response = deferred<ScriptedResponse>()
    scripted.setHandler(request => request.operationId === 'listAiMessages'
      ? response.promise : normalResponse(request))
    const refreshing = store.refreshMessages()
    await flushPromises()
    expect(wrapper.get('[data-message-id="message-1"]').element).toBe(original)
    expect(wrapper.find('.ai-thread-status').exists()).toBe(false)
    response.resolve(okEnvelope(messagePage([first, second])))
    await refreshing
    await flushPromises()
    expect(wrapper.get('[data-message-id="message-1"]').classes()).toContain('joins-next')
    expect(wrapper.get('[data-message-id="message-1"]').classes()).not.toContain('is-arriving')
    const added = wrapper.get('[data-message-id="message-2"]')
    expect(added.classes()).toContain('joins-previous')
    expect(added.classes()).toContain('is-arriving')
    expect(added.get('.ai-message-content').text()).toBe(second.content)
    expect(added.findAll('.ai-reply-word').length).toBeGreaterThan(1)
  })

  it('先读尾页，再向前合并且保留跨页新消息', async () => {
    const history = Array.from({ length: 45 }, (_, index) => message(index + 1, `消息 ${index + 1}`))
    scripted.setHandler(request => {
      if (request.operationId === 'listAiMessages') {
        const page = Number(new URL(request.path, 'http://localhost').searchParams.get('page'))
        const start = (page - 1) * 20
        return okEnvelope({ items: history.slice(start, start + 20), page, pageSize: 20, total: history.length })
      }
      return normalResponse(request)
    })
    await activate()
    expect(store.messages).toHaveLength(5)
    expect(store.messages[0]?.sequence).toBe(41)
    expect(store.hasEarlierMessages).toBe(true)
    await store.loadEarlierMessages()
    expect(store.messages).toHaveLength(25)
    expect(store.messages[0]?.sequence).toBe(21)
    expect(store.messages.at(-1)?.sequence).toBe(45)
    await store.loadEarlierMessages()
    expect(store.messages[0]?.sequence).toBe(1)
    expect(store.hasEarlierMessages).toBe(false)
  })

  it('轮询按 1、2、3 秒退避，完成后刷新消息并停止', async () => {
    const statuses = ['queued', 'running', 'running', 'completed'] as const
    let polls = 0
    scripted.setHandler(request => request.operationId === 'getAiRequest'
      ? okEnvelope(requestStatus(statuses[Math.min(polls++, 3)]!)) : normalResponse(request))
    await activate()
    const timer = vi.spyOn(globalThis, 'setTimeout')
    store.setDraft({ message: '为什么？' })
    expect(await store.send()).toBe(true)
    await flushPromises()
    expect(timer.mock.calls.map(call => call[1])).toEqual([1000])
    await vi.advanceTimersByTimeAsync(1000)
    expect(timer.mock.calls.map(call => call[1])).toEqual([1000, 2000])
    await vi.advanceTimersByTimeAsync(2000)
    expect(timer.mock.calls.map(call => call[1])).toEqual([1000, 2000, 3000])
    await vi.advanceTimersByTimeAsync(3000)
    expect(scripted.requests.filter(item => item.operationId === 'getAiRequest')).toHaveLength(4)
    expect(store.notice).toBe('回答已更新。')
    expect(store.requestPending).toBe(false)
    expect(store.activeDraft?.message).toBe('')
    expect(scripted.requests.filter(item => item.operationId === 'listAiMessages').length).toBeGreaterThan(1)
  })

  it('409 恢复原会话待处理请求并保留本次草稿', async () => {
    scripted.setHandler(request => request.operationId === 'sendAiMessage'
      ? failEnvelope(409, 'AI_REQUEST_IN_PROGRESS', { pendingRequestRef: REQUEST })
      : request.operationId === 'getAiRequest' ? okEnvelope(requestStatus('running')) : normalResponse(request))
    await activate()
    store.setDraft({ message: '继续问' })
    expect(await store.send()).toBe(false)
    await flushPromises()
    expect(store.notice).toContain('已恢复回复进度')
    expect(store.activeDraft?.message).toBe('继续问')
    expect(store.followedRequest).toEqual({ requestRef: REQUEST, conversationRef: CONVERSATION })
  })

  it('跨会话在途请求明确标注归属，不伪装成当前会话回复', async () => {
    await activate()
    store.followedRequest = { requestRef: REQUEST, conversationRef: `legacy:${OTHER_ASSIGNMENT}` }
    store.pendingRequest = { ...requestStatus('running'), result: null, error: null }
    wrapper = mount(AiAssistantPanel, { global: { stubs: { RouterLink: true } } })
    expect(wrapper.get('.ai-pending').text()).toContain('该请求属于另一会话')
    expect(wrapper.get('.ai-pending').text()).not.toContain('可以留在此页')
  })

  it('网络结果未知时不自动重发，查询后明确再次发送', async () => {
    let sends = 0
    scripted.setHandler(request => request.operationId === 'sendAiMessage'
      ? (++sends === 1 ? Promise.reject(new TransportError('网络中断')) : normalResponse(request))
      : normalResponse(request))
    await activate()
    store.setDraft({ message: '只发送一次' })
    expect(await store.send()).toBe(false)
    await flushPromises()
    expect(store.unknownSend).toBe(true)
    expect(sends).toBe(1)
    expect(store.activeDraft?.message).toBe('只发送一次')
    await store.recoverUnknownSend()
    expect(sends).toBe(1)
    expect(await store.send()).toBe(true)
    expect(sends).toBe(2)
  })

  it('无法确认发送结果时保留保护，只有成功查询后才允许用户重试', async () => {
    let readsFail = false
    scripted.setHandler(request => {
      if (request.operationId === 'sendAiMessage') return Promise.reject(new TransportError('连接中断'))
      if (readsFail && request.operationId === 'listAiMessages') return Promise.reject(new TransportError('读取失败'))
      return normalResponse(request)
    })
    await activate()
    store.setDraft({ message: '待确认的消息' })
    expect(await store.send()).toBe(false)
    readsFail = true
    await store.recoverUnknownSend()
    expect(store.unknownSend).toBe(true)
    expect(store.error).toContain('仍无法确认')
    expect(await store.send()).toBe(false)
    expect(scripted.requests.filter(item => item.operationId === 'sendAiMessage')).toHaveLength(1)
    readsFail = false
    await store.recoverUnknownSend()
    expect(store.unknownSend).toBe(false)
    expect(store.activeDraft?.message).toBe('待确认的消息')
  })

  it('查询到已接收的新增学生消息时清除原草稿，不重发', async () => {
    let sent = false
    scripted.setHandler(request => {
      if (request.operationId === 'sendAiMessage') { sent = true; return Promise.reject(new TransportError('连接中断')) }
      if (request.operationId === 'listAiMessages' && sent) return okEnvelope(messagePage([{ ...message(2, '已经接收的问题'), role: 'user', requestRef: REQUEST }]))
      return normalResponse(request)
    })
    await activate()
    store.setDraft({ message: '已经接收的问题' })
    expect(await store.send()).toBe(false)
    await store.recoverUnknownSend()
    await flushPromises()
    expect(store.unknownSend).toBe(false)
    expect(store.activeDraft?.message).toBe('')
    expect(scripted.requests.filter(item => item.operationId === 'sendAiMessage')).toHaveLength(1)
  })

  it('查询未知发送覆盖分页边界，用户消息在前一页也不会重复发送', async () => {
    let accepted = false
    const history = Array.from({ length: 19 }, (_, i) => message(i + 1, `旧消息 ${i + 1}`))
    scripted.setHandler(request => {
      if (request.operationId === 'sendAiMessage') { accepted = true; return Promise.reject(new TransportError('连接中断')) }
      if (request.operationId === 'listAiMessages') {
        const items = accepted ? [...history, { ...message(20, '分页边界问题'), role: 'user', requestRef: REQUEST }, message(21, '分页边界回复')] : history
        const page = Number(new URL(request.path, 'http://localhost').searchParams.get('page'))
        return okEnvelope({ items: items.slice((page - 1) * 20, page * 20), total: items.length, page, pageSize: 20 })
      }
      return normalResponse(request)
    })
    await activate()
    store.setDraft({ message: '分页边界问题' })
    expect(await store.send()).toBe(false)
    await store.recoverUnknownSend()
    await flushPromises()
    expect(store.unknownSend).toBe(false)
    expect(store.activeDraft?.message).toBe('')
    expect(scripted.requests.filter(item => item.operationId === 'sendAiMessage')).toHaveLength(1)
  })

  it('收起暂停轮询，重新展开后从真实在途引用恢复并更新消息', async () => {
    let status: 'running' | 'completed' = 'running'
    scripted.setHandler(request => {
      if (request.operationId === 'getAiRequest') return okEnvelope(requestStatus(status))
      if (request.operationId === 'listAiMessages' && status === 'completed') return okEnvelope(messagePage([message(2, '收起期间完成的回复')]))
      return normalResponse(request)
    })
    await activate()
    store.openPanel()
    await flushPromises()
    store.setDraft({ message: '需要回复' })
    expect(await store.send()).toBe(true)
    await flushPromises()
    const numberOfPolls = scripted.requests.filter(item => item.operationId === 'getAiRequest').length
    store.closePanel()
    await vi.advanceTimersByTimeAsync(6000)
    expect(scripted.requests.filter(item => item.operationId === 'getAiRequest')).toHaveLength(numberOfPolls)
    expect(store.requestPending).toBe(true)
    status = 'completed'
    store.openPanel()
    await flushPromises()
    expect(store.requestPending).toBe(false)
    expect(store.messages[0]?.content).toBe('收起期间完成的回复')
  })
})

describe('作用域与账号隔离', () => {
  it('慢响应不能覆盖新作用域，草稿按作业与会话分别保留', async () => {
    const oldCapabilities = deferred<ScriptedResponse>()
    scripted.setHandler(request => request.operationId === 'getAiCapabilities'
      && new URL(request.path, 'http://localhost').searchParams.get('objectId') === ASSIGNMENT
      ? oldCapabilities.promise : normalResponse(request))
    store.setContext(context())
    await activate(context(OTHER_ASSIGNMENT))
    store.setDraft({ message: '乙的问题' })
    oldCapabilities.resolve(okEnvelope(capabilities()))
    await flushPromises()
    expect(store.capabilities?.scopeRef.objectId).toBe(OTHER_ASSIGNMENT)
    expect(store.activeDraft?.message).toBe('乙的问题')
    expect(store.messages).toEqual([])
    store.setContext(context())
    await flushPromises()
    expect(store.activeDraft).toBeNull()
    expect(store.capabilities?.scopeRef.objectId).toBe(ASSIGNMENT)
  })

  it('账号变化清空草稿、会话、错误与待处理状态', async () => {
    await activate()
    store.setDraft({ message: '账号私密草稿', attempt: '私有尝试' })
    store.openPanel()
    useAuthStore().identity = { ...DEMO_USER, id: '00000000-0000-4000-8000-000000000999', roles: ['student'] }
    await flushPromises()
    expect(store.activeDraft).toBeNull()
    expect(store.conversations).toHaveLength(1)
    expect(store.open).toBe(false)
    expect(store.error).toBeNull()
    expect(scripted.requests.filter(item => item.operationId === 'getAiCapabilities').length).toBeGreaterThanOrEqual(2)
  })

  it('同一作用域更新页面元数据不会丢弃能力响应', async () => {
    const pending = deferred<ScriptedResponse>()
    scripted.setHandler(request => request.operationId === 'getAiCapabilities' ? pending.promise : normalResponse(request))
    store.setContext(context())
    store.setContext({ ...context(), title: '更新后的作业标题' })
    pending.resolve(okEnvelope(capabilities()))
    await flushPromises()
    expect(store.scopeLabel).toBe('更新后的作业标题')
    expect(store.enabled).toBe(true)
    expect(store.conversations).toHaveLength(1)
  })

  it('作用域切换后迟到的发送错误不覆盖新状态或草稿', async () => {
    const pending = deferred<ScriptedResponse>()
    scripted.setHandler(request => request.operationId === 'sendAiMessage' ? pending.promise : normalResponse(request))
    await activate()
    store.setDraft({ message: '旧作用域问题' })
    const sending = store.send()
    await activate(context(OTHER_ASSIGNMENT))
    store.setDraft({ message: '新作用域问题' })
    pending.resolve(failEnvelope(409, 'AI_REQUEST_IN_PROGRESS', { pendingRequestRef: REQUEST }))
    expect(await sending).toBe(false)
    await flushPromises()
    expect(store.error).toBeNull()
    expect(store.notice).toBeNull()
    expect(store.followedRequest).toBeNull()
    expect(store.activeDraft?.message).toBe('新作用域问题')
    expect(store.sending).toBe(false)
    expect(scripted.requests.filter(item => item.operationId === 'getAiRequest')).toHaveLength(0)
  })

  it('切离再切回时迟到的发送成功仍接管同一作用域请求，不开放重复发送', async () => {
    const pending = deferred<ScriptedResponse>()
    scripted.setHandler(request => {
      if (request.operationId === 'sendAiMessage') return pending.promise
      if (request.operationId === 'getAiRequest') return okEnvelope(requestStatus('running'))
      return normalResponse(request)
    })
    await activate()
    store.openPanel()
    await flushPromises()
    store.setDraft({ message: '等待真实发送记录' })
    const sending = store.send()
    await flushPromises()
    await activate(context(OTHER_ASSIGNMENT))
    await activate(context())
    expect(store.unknownSend).toBe(true)
    expect(await store.send()).toBe(false)
    pending.resolve(okEnvelope({ requestRef: REQUEST, status: 'queued' }))
    expect(await sending).toBe(false)
    await flushPromises()
    expect(store.unknownSend).toBe(false)
    expect(store.requestPending).toBe(true)
    expect(store.followedRequest).toEqual({ requestRef: REQUEST, conversationRef: CONVERSATION })
    expect(store.activeDraft?.message).toBe('')
    expect(scripted.requests.filter(item => item.operationId === 'sendAiMessage')).toHaveLength(1)
  })

  it('会话切换保留同一业务作用域的在途轮询，旧回答不更新另一会话，切回读取实际结果', async () => {
    const pendingPoll = deferred<ScriptedResponse>()
    const otherConversation = conversation(OTHER_ASSIGNMENT)
    scripted.setHandler(request => {
      if (request.operationId === 'listAiConversations') return okEnvelope({ items: [conversation(), otherConversation], page: 1, pageSize: 20, total: 2 })
      if (request.operationId === 'getAiRequest') return pendingPoll.promise
      if (request.operationId === 'listAiMessages' && request.path.includes(encodeURIComponent(otherConversation.conversationRef))) return okEnvelope(messagePage([message(1, '乙会话内容')]))
      return normalResponse(request)
    })
    await activate()
    store.setDraft({ message: '继续问' })
    expect(await store.send()).toBe(true)
    await store.selectConversation(otherConversation.conversationRef)
    expect(store.requestPending).toBe(true)
    expect(store.followedRequest?.conversationRef).toBe(CONVERSATION)
    expect(await store.send()).toBe(false)
    pendingPoll.resolve(okEnvelope(requestStatus('completed')))
    await flushPromises()
    expect(store.activeConversationRef).toBe(otherConversation.conversationRef)
    expect(store.notice).toContain('另一会话')
    expect(store.messages[0]?.content).toBe('乙会话内容')
    expect(store.followedRequest).toBeNull()
    expect(store.polling).toBe(false)
    await store.selectConversation(CONVERSATION)
    expect(store.messages).toEqual([])
  })

  it('切换会话后读取失败不展示上一会话正文，旧页码也不得残留', async () => {
    const other = conversation(OTHER_ASSIGNMENT)
    scripted.setHandler(request => {
      if (request.operationId === 'listAiConversations') return okEnvelope({ items: [conversation(), other], page: 1, pageSize: 20, total: 2 })
      if (request.operationId === 'listAiMessages') {
        return request.path.includes(encodeURIComponent(other.conversationRef))
          ? failEnvelope(404, 'NOT_FOUND') : okEnvelope(messagePage([message(1, '上一会话内容')]))
      }
      return normalResponse(request)
    })
    await activate()
    expect(store.messages[0]?.content).toBe('上一会话内容')
    expect(await store.selectConversation(other.conversationRef)).toBe(false)
    expect(store.messages).toEqual([])
    expect(store.threadError).toBe(true)
    expect(store.hasEarlierMessages).toBe(false)
    expect(await store.send()).toBe(false)
    wrapper = mount(AiAssistantPanel, { global: { stubs: { RouterLink: true } } })
    expect(wrapper.text()).not.toContain('上一会话内容')
    expect(wrapper.text()).toContain('当前会话未能读取')
  })

  it('能力变为不可用后，迟到的会话列表响应不能恢复旧会话', async () => {
    const pendingList = deferred<ScriptedResponse>()
    let capabilityReads = 0
    scripted.setHandler(request => {
      if (request.operationId === 'getAiCapabilities') return okEnvelope(++capabilityReads === 1 ? capabilities() : capabilities(false, false))
      if (request.operationId === 'listAiConversations') return pendingList.promise
      return normalResponse(request)
    })
    store.setContext(context())
    await flushPromises()
    expect(scripted.requests.some(item => item.operationId === 'listAiConversations')).toBe(true)
    await store.loadCapabilities()
    pendingList.resolve(okEnvelope({ items: [conversation()], page: 1, pageSize: 20, total: 1 }))
    await flushPromises()
    expect(store.unavailable).toBe(true)
    expect(store.conversations).toEqual([])
    expect(store.activeConversationRef).toBeNull()
  })

  it('创建会话遇到 CSRF 失效时恢复令牌并保留草稿且不自动重试', async () => {
    const auth = useAuthStore()
    const recover = vi.spyOn(auth, 'recoverCsrfFailure').mockResolvedValue('安全令牌已刷新，请重新操作。')
    scripted.setHandler(request => request.operationId === 'listAiConversations'
      ? okEnvelope({ items: [], page: 1, pageSize: 20, total: 0 })
      : request.operationId === 'createAiConversation' ? failEnvelope(403, 'CSRF_INVALID', {}, 'req-csrf') : normalResponse(request))
    await activate()
    store.setDraft({ message: '保留这个问题' })
    expect(await store.createConversation()).toBeNull()
    expect(recover).toHaveBeenCalledWith('req-csrf')
    expect(store.error).toContain('安全令牌已刷新')
    expect(store.activeDraft?.message).toBe('保留这个问题')
    expect(scripted.requests.filter(item => item.operationId === 'createAiConversation')).toHaveLength(1)
    recover.mockRestore()
  })

  it('角色工作空间切换清空会话与草稿，新页面重新读取能力', async () => {
    await activate()
    store.setDraft({ message: '学生私密草稿', attempt: '私有尝试' })
    store.openPanel()
    store.resetSession()
    expect(store.context).toBeNull()
    expect(store.activeDraft).toBeNull()
    expect(store.conversations).toEqual([])
    expect(store.open).toBe(false)
    await activate(context(OTHER_ASSIGNMENT))
    expect(store.enabled).toBe(true)
    expect(store.activeDraft).toBeNull()
    expect(scripted.requests.filter(item => item.operationId === 'getAiCapabilities').length).toBeGreaterThanOrEqual(2)
  })

  it('附上工作区时先保存真实 revision，再携带该版本发送', async () => {
    const events: string[] = []
    const bridgeContext = workspaceContext(async () => { events.push('save'); return 7 })
    scripted.setHandler(request => {
      if (request.operationId === 'sendAiMessage') events.push('send')
      return normalResponse(request)
    })
    await activate(bridgeContext)
    store.setDraft({ message: '请检查', attempt: '已试过', includeWorkspace: true })
    expect(await store.send()).toBe(true)
    expect(events).toEqual(['save', 'send'])
    expect(JSON.parse(scripted.requests.find(item => item.operationId === 'sendAiMessage')?.body ?? '{}').workspaceRevision).toBe(7)
  })
})

describe('移动端宿主', () => {
  it('未开放场景打开抽屉时把焦点移入关闭按钮', async () => {
    vi.spyOn(window, 'matchMedia').mockReturnValue({ matches: true } as MediaQueryList)
    scripted.setHandler(request => request.operationId === 'getAiCapabilities'
      ? okEnvelope(capabilities(false, false)) : normalResponse(request))
    await activate()
    wrapper = mount(AiAssistantHost, { attachTo: document.body, global: { stubs: { RouterLink: true } } })
    await wrapper.get('.ai-launcher').trigger('click')
    await flushPromises()
    expect(document.activeElement).toBe(wrapper.get('button[aria-label="关闭学习助手"]').element)
  })

  it('Escape 关闭抽屉并恢复启动按钮焦点', async () => {
    vi.spyOn(window, 'matchMedia').mockReturnValue({ matches: true } as MediaQueryList)
    await activate()
    wrapper = mount(AiAssistantHost, { attachTo: document.body, global: { stubs: { RouterLink: true } } })
    const launcher = wrapper.get<HTMLButtonElement>('.ai-launcher')
    launcher.element.focus()
    await launcher.trigger('click')
    expect(wrapper.get('#ai-assistant-panel').attributes('aria-modal')).toBe('true')
    expect(wrapper.get('.ai-launcher').isVisible()).toBe(false)
    window.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }))
    await flushPromises()
    expect(wrapper.get('#ai-assistant-panel').isVisible()).toBe(false)
    expect(wrapper.get('#ai-assistant-panel').attributes('aria-hidden')).toBe('true')
    expect(wrapper.get('#ai-assistant-panel').attributes()).toHaveProperty('inert')
    expect(wrapper.get('.ai-launcher').isVisible()).toBe(true)
    expect(document.activeElement).toBe(launcher.element)
  })

  it('桌面默认侧栏，同一组件全屏／收回并保留草稿，Escape 分层返回', async () => {
    vi.spyOn(window, 'matchMedia').mockReturnValue({ matches: false } as MediaQueryList)
    await activate()
    wrapper = mount(AiAssistantHost, { attachTo: document.body, global: { stubs: { RouterLink: true } } })
    const launcher = wrapper.get<HTMLButtonElement>('.ai-launcher')
    await launcher.trigger('click')
    await flushPromises()
    expect(wrapper.get('#ai-assistant-panel').attributes('aria-modal')).toBe('false')
    expect(wrapper.find('.ai-host-docked').exists()).toBe(true)
    const input = wrapper.get<HTMLTextAreaElement>('#ai-message-input')
    await input.setValue('继续学习的草稿')
    const originalPanel = wrapper.get('#ai-assistant-panel').element
    await wrapper.get('button[aria-label="全屏聊天"]').trigger('click')
    expect(wrapper.get('#ai-assistant-panel').attributes('aria-modal')).toBe('true')
    expect(wrapper.find('.ai-panel-fullscreen').exists()).toBe(true)
    expect(wrapper.get('#ai-assistant-panel').element).toBe(originalPanel)
    expect(wrapper.get('#ai-message-input').element).toBe(input.element)
    expect(input.element.value).toBe('继续学习的草稿')
    const history = wrapper.get<HTMLDetailsElement>('details.ai-header-menu')
    history.element.open = true
    window.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }))
    await flushPromises()
    expect(history.element.open).toBe(false)
    expect(wrapper.get('#ai-assistant-panel').isVisible()).toBe(true)
    window.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }))
    await flushPromises()
    expect(wrapper.find('.ai-host-docked').exists()).toBe(true)
    expect(wrapper.get('#ai-assistant-panel').isVisible()).toBe(true)
    expect(input.element.value).toBe('继续学习的草稿')
    window.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }))
    await flushPromises()
    expect(wrapper.get('#ai-assistant-panel').isVisible()).toBe(false)
    expect(wrapper.get('.ai-launcher').isVisible()).toBe(true)
    expect(document.activeElement).toBe(launcher.element)
  })

  it.each([false, true])('存在原生讲义弹窗时 Escape 留给弹窗，不收起助手（窄屏=%s）', async compact => {
    vi.spyOn(window, 'matchMedia').mockReturnValue({ matches: compact } as MediaQueryList)
    await activate()
    wrapper = mount(AiAssistantHost, { attachTo: document.body, global: { stubs: { RouterLink: true } } })
    await wrapper.get('.ai-launcher').trigger('click')
    const dialog = document.createElement('dialog')
    dialog.setAttribute('open', '')
    wrapper.get('#ai-assistant-panel').element.appendChild(dialog)
    try {
      const escape = new KeyboardEvent('keydown', { key: 'Escape', bubbles: true, cancelable: true })
      dialog.dispatchEvent(escape)
      await flushPromises()
      expect(escape.defaultPrevented).toBe(false)
      expect(store.open).toBe(true)
      expect(wrapper.get('#ai-assistant-panel').isVisible()).toBe(true)
    } finally {
      dialog.remove()
    }
    window.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true, cancelable: true }))
    await flushPromises()
    expect(store.open).toBe(false)
  })

  it('快速关闭再展开复用同一面板节点', async () => {
    vi.spyOn(window, 'matchMedia').mockReturnValue({ matches: false } as MediaQueryList)
    await activate()
    wrapper = mount(AiAssistantHost, { attachTo: document.body, global: { stubs: { RouterLink: true } } })
    const launcher = wrapper.get<HTMLButtonElement>('.ai-launcher')
    await launcher.trigger('click')
    const panel = wrapper.get<HTMLElement>('#ai-assistant-panel').element
    expect(wrapper.get('.ai-launcher').isVisible()).toBe(false)
    await wrapper.get('button[aria-label="关闭学习助手"]').trigger('click')
    expect(wrapper.get('#ai-assistant-panel').isVisible()).toBe(false)
    expect(wrapper.get('.ai-launcher').isVisible()).toBe(true)
    await launcher.trigger('click')
    expect(wrapper.get('#ai-assistant-panel').isVisible()).toBe(true)
    expect(wrapper.get('#ai-assistant-panel').element).toBe(panel)
    expect(wrapper.get('#ai-assistant-panel').attributes('aria-hidden')).toBe('false')
    expect(wrapper.get('#ai-assistant-panel').attributes()).not.toHaveProperty('inert')
    expect(wrapper.get('.ai-launcher').isVisible()).toBe(false)
  })

  it('Tab 循环包含问老师链接，不会把焦点留在抽屉外', async () => {
    vi.spyOn(window, 'matchMedia').mockReturnValue({ matches: true } as MediaQueryList)
    vi.spyOn(Element.prototype, 'getClientRects').mockReturnValue([{}] as unknown as DOMRectList)
    await activate()
    wrapper = mount(AiAssistantHost, { attachTo: document.body, global: { stubs: { RouterLink: { template: '<a href="/student/help"><slot /></a>' } } } })
    await wrapper.get('.ai-launcher').trigger('click')
    await flushPromises()
    const drawer = wrapper.get<HTMLElement>('#ai-assistant-panel')
    const first = drawer.get<HTMLButtonElement>('button').element
    const help = drawer.get<HTMLAnchorElement>('a[href]').element
    expect(help.textContent).toContain('问老师')
    help.focus()
    window.dispatchEvent(new KeyboardEvent('keydown', { key: 'Tab', bubbles: true, cancelable: true }))
    expect(document.activeElement).toBe(first)
    first.focus()
    window.dispatchEvent(new KeyboardEvent('keydown', { key: 'Tab', shiftKey: true, bubbles: true, cancelable: true }))
    expect(document.activeElement).toBe(help)
  })
})
