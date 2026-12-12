import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { createMemoryHistory, createRouter, RouterView, type Router } from 'vue-router'
import { defineComponent, h } from 'vue'
import { activityDays, activityTooltip } from '../src/features/analytics/activity-days'
import { ACTIVITY_FIELDS } from '../src/features/teacher/analytics/presentation'
import TeacherAnalyticsPage from '../src/features/teacher/TeacherAnalyticsPage.vue'
import TeacherAnalyticsEntryPage from '../src/features/teacher/analytics/TeacherAnalyticsEntryPage.vue'
import TeacherStudentProgressPage from '../src/features/teacher/TeacherStudentProgressPage.vue'
import AssignmentCommonIssues from '../src/features/assignments/AssignmentCommonIssues.vue'
import StudentRecords from '../src/features/student/visual/StudentRecords.vue'
import StudentRecordsHub from '../src/features/student/visual/StudentRecordsHub.vue'
import { registerAssignmentsApi, registerAuthApi, registerCoursesApi, registerDashboardApi, registerStatsApi } from '../src/api'
import { AssignmentsApi } from '../src/api/assignments'
import { AuthApi } from '../src/api/auth'
import { ApiClient } from '../src/api/client'
import { CoursesApi } from '../src/api/courses'
import { DashboardApi } from '../src/api/dashboard'
import { StatsApi } from '../src/api/stats'
import type { OfferingActivityDTO, OfferingKnowledgeMasteryDTO } from '../src/api/stats'
import type { MyActivityDTO } from '../src/api/dashboard'
import { useAuthStore } from '../src/stores/auth'
import { useAiStore } from '../src/features/ai/use-ai-store'
const evidenceHolder = vi.hoisted(() => ({ client: null as unknown }))

vi.mock('../src/api/evidence', async () => {
  const actual = await vi.importActual<typeof import('../src/api/evidence')>('../src/api/evidence')
  return {
    ...actual,
    evidenceApi: async () => new actual.EvidenceApi(evidenceHolder.client as never),
  }
})

import {
  DEMO_CONFIG, DEMO_USER, createScriptedTransport, failEnvelope, okEnvelope,
  type ScriptHandler, type ScriptedTransport,
} from './helpers'

vi.mock('../src/features/analytics/echarts', () => ({
  echarts: {
    init: () => ({ setOption: () => undefined, resize: () => undefined, dispose: () => undefined }),
  },
}))

const OFFERING = '00000000-0000-4000-8000-000000000201'
const CHAPTER = '00000000-0000-4000-8000-000000000301'
const RESOURCE = '00000000-0000-4000-8000-000000000401'
const KNOWLEDGE = '00000000-0000-4000-8000-000000000501'
const ASSIGNMENT = '00000000-0000-4000-8000-000000000701'
const STUDENT = '00000000-0000-4000-8000-000000000001'

const zeroDistribution = { basicallyMastered: 0, needsPractice: 0, learning: 0, insufficientEvidence: 0 }

function activityFixture(overrides: Partial<OfferingActivityDTO['totals']> = {}, empty = false): OfferingActivityDTO {
  const dates = Array.from({ length: 14 }, (_, index) => `2026-10-${String(18 + index).padStart(2, '0')}`)
  const day = (date: string, active: boolean) => ({
    date,
    activeStudentCount: active && !empty ? 2 : 0,
    chapterOpenedCount: active && !empty ? 3 : 0,
    resourceOpenedCount: 0,
    editorOpenedCount: active && !empty ? 2 : 0,
    previewOpenedCount: 0,
    workspaceSavedCount: active && !empty ? 2 : 0,
    assignmentSubmittedCount: active && !empty ? 1 : 0,
    helpRequestCreatedCount: 0,
    tutoringCompletedCount: active && !empty ? 1 : 0,
  })
  const days = dates.map((date, index) => day(date, index === 13))
  const totals = {
    activeStudentCount: empty ? 0 : 2, chapterOpenedCount: empty ? 0 : 3, resourceOpenedCount: 0,
    editorOpenedCount: empty ? 0 : 2, previewOpenedCount: 0, workspaceSavedCount: empty ? 0 : 2,
    assignmentSubmittedCount: empty ? 0 : 1, helpRequestCreatedCount: 0, tutoringCompletedCount: empty ? 0 : 1,
    ...overrides,
  }
  return { offeringId: OFFERING, from: dates[0]!, to: dates[13]!, days, totals }
}

function myActivityFixture(overrides: Partial<MyActivityDTO> = {}): MyActivityDTO {
  const dates = Array.from({ length: 14 }, (_, index) => `2026-10-${String(18 + index).padStart(2, '0')}`)
  const zero = {
    chapterOpenedCount: 0, resourceOpenedCount: 0, editorOpenedCount: 0, previewOpenedCount: 0,
    workspaceSavedCount: 0, assignmentSubmittedCount: 0, helpRequestCreatedCount: 0,
    tutoringCompletedCount: 0, checkCompletedCount: 0,
  }
  return {
    offeringId: OFFERING, from: dates[0]!, to: dates[13]!,
    days: dates.map(date => ({ date, ...zero })),
    totals: { ...zero },
    recentEvents: [],
    ...overrides,
  }
}

function masteryFixture(overrides: Partial<OfferingKnowledgeMasteryDTO> = {}): OfferingKnowledgeMasteryDTO {
  const distribution = { basicallyMastered: 1, needsPractice: 1, learning: 1, insufficientEvidence: 1 }
  return {
    offeringId: OFFERING, ruleVersion: 'knowledge-v2', asOf: '2026-10-31T02:00:00Z',
    studentCount: 4, assessedStudentCount: 2, knowledgePointCount: 1,
    summary: { assessmentCount: 4, distribution, masteryRate: 0.25 },
    items: [{
      knowledgePointId: KNOWLEDGE, title: 'HTML 语义结构', chapterId: CHAPTER,
      studentCount: 4, assessedStudentCount: 2, distribution, masteryRate: 0.25,
    }],
    ...overrides,
  }
}

let scripted: ScriptedTransport
let wrapper: VueWrapper | undefined
let router: Router | undefined

function analyticsRouter(): Router {
  const stub = { template: '<div />' }
  return createRouter({
    history: createMemoryHistory(),
    routes: [
      { name: 'teacher-analytics-entry', path: '/teacher/analytics', component: TeacherAnalyticsEntryPage },
      { name: 'teacher-analytics', path: '/teacher/offerings/:id/analytics', component: TeacherAnalyticsPage },
      { name: 'teacher-offering', path: '/teacher/offerings/:id', component: stub },
      { name: 'teacher-assignments', path: '/teacher/offerings/:offeringId/assignments', component: stub },
      { name: 'teacher-assignment', path: '/teacher/assignments/:id', component: stub },
      { name: 'teacher-student-progress', path: '/teacher/offerings/:offeringId/students/:studentId/progress', component: TeacherStudentProgressPage },
      { name: 'student-progress', path: '/student/progress/:offeringId', component: StudentRecordsHub },
      // 生产路由 router.ts:88 已注册；测试路由必须同步，否则「查看判题证据」链接无法解析
      { name: 'student-evidence', path: '/student/evidence', component: StudentRecordsHub },
      { name: 'student-progress-select', path: '/student/progress', component: StudentRecordsHub },
      { name: 'student-assignment', path: '/student/assignments/:id', component: stub },
      { name: 'student-assignments', path: '/student/assignments', component: stub },
      { name: 'student-workspace', path: '/student/workspaces/:id', component: stub },
      { name: 'resource', path: '/resource/:resourceId', component: stub },
      { name: 'chapter', path: '/course/:offeringId/chapter/:chapterId', component: stub },
      { name: 'courses', path: '/course', component: stub },
    ],
  })
}

function auth(role: 'student' | 'teacher', serverChecks = false): void {
  useAuthStore().$patch({
    phase: 'authenticated', bootStatus: 'success', csrfToken: `csrf-${role}`,
    identity: { ...DEMO_USER, roles: [role] }, config: { ...DEMO_CONFIG, terms: [], features: { ...DEMO_CONFIG.features, serverChecks } },
  })
}

async function open(path: string, role: 'student' | 'teacher', serverChecks = false): Promise<VueWrapper> {
  const pinia = createPinia()
  setActivePinia(pinia)
  auth(role, serverChecks)
  router = analyticsRouter()
  await router.push(path)
  await router.isReady()
  return mount(router.currentRoute.value.matched[0]!.components!.default as never, {
    global: { plugins: [pinia, router] },
  })
}

beforeEach(() => {
  scripted = createScriptedTransport()
  const client = new ApiClient(scripted.transport)
  evidenceHolder.client = client
  registerAuthApi(new AuthApi(client))
  registerCoursesApi(new CoursesApi(client))
  registerAssignmentsApi(new AssignmentsApi(client))
  registerDashboardApi(new DashboardApi(client))
  registerStatsApi(new StatsApi(client))
})

afterEach(() => {
  wrapper?.unmount()
  router?.options.history.destroy()
  vi.restoreAllMocks()
})

describe('教师学习分析', () => {
  it('活动与掌握分布按契约渲染，图表带文字摘要和无障碍标签', async () => {
    scripted.setHandler(request => request.operationId === 'getOfferingActivity'
      ? okEnvelope(activityFixture())
      : okEnvelope(masteryFixture()))
    wrapper = await open(`/teacher/offerings/${OFFERING}/analytics`, 'teacher')
    await flushPromises()

    const operationIds = scripted.requests.map(request => request.operationId)
    expect(operationIds).toContain('getOfferingActivity')
    expect(operationIds).toContain('getOfferingKnowledgeMastery')
    expect(scripted.requests.find(request => request.operationId === 'getOfferingActivity')?.path)
      .toBe(`/api/v1/teacher/offerings/${OFFERING}/activity`)

    expect(wrapper.get('.ui-chart').attributes('aria-label')).toContain('14 天共 2 名学生活跃，产生 9 次学习事件。')
    const days = wrapper.findAll('.activity-days li')
    expect(days).toHaveLength(14)
    expect(days[0]!.get('b').text()).toBe('9 次')
    expect(days[0]!.text()).toContain('活跃 2 人')
    expect(days[0]!.text()).toContain('章节打开 3')
    expect(days[0]!.text()).toContain('打开编辑器 2')
    expect(days[1]!.text()).toContain('活跃 0 人')
    expect(wrapper.findAll('.ui-chart')[1]!.attributes('aria-label')).toContain('共 4 个学生与知识点组合，基本掌握 1，学习中 1，需要练习 1，证据不足 1。基本掌握率 25%。')
    expect(wrapper.text()).toContain('HTML 语义结构')

    const charts = wrapper.findAll('.ui-chart')
    expect(charts).toHaveLength(2)
    expect(charts[0]!.attributes('role')).toBe('img')
    expect(charts[0]!.attributes('aria-label')).toContain('最近 14 天学习活跃度图表')
    expect(charts[1]!.attributes('aria-label')).toContain('知识点掌握分布图表')
  })

  it('没有学习行为时显示趋势空状态，没有证据时显示掌握空状态', async () => {
    const masteryEmpty = masteryFixture({
      studentCount: 2, assessedStudentCount: 0, knowledgePointCount: 1,
      summary: { assessmentCount: 2, distribution: { ...zeroDistribution, insufficientEvidence: 2 }, masteryRate: 0 },
      items: [{
        knowledgePointId: KNOWLEDGE, title: 'HTML 语义结构', chapterId: CHAPTER,
        studentCount: 2, assessedStudentCount: 0,
        distribution: { ...zeroDistribution, insufficientEvidence: 2 }, masteryRate: 0,
      }],
    })
    scripted.setHandler(request => request.operationId === 'getOfferingActivity'
      ? okEnvelope(activityFixture({}, true))
      : okEnvelope(masteryEmpty))
    wrapper = await open(`/teacher/offerings/${OFFERING}/analytics`, 'teacher')
    await flushPromises()

    expect(wrapper.text()).toContain('最近 14 天还没有学习行为')
    expect(wrapper.text()).toContain('还没有知识点证据')
    expect(wrapper.findAll('.ui-chart')).toHaveLength(0)
  })

  it('活跃人数非零但八类事件为零时，保留逐日人数并说明两种计数', async () => {
    const activity = activityFixture({ activeStudentCount: 1 }, true)
    activity.days[13]!.activeStudentCount = 1
    const tooltip = activityTooltip(activityDays(activity.days, ACTIVITY_FIELDS), [{ dataIndex: 13 }])
    expect(tooltip).toContain('活跃学生 1 人')
    expect(tooltip).toContain('无计入统计的学习事件')
    scripted.setHandler(request => request.operationId === 'getOfferingActivity'
      ? okEnvelope(activity) : okEnvelope(masteryFixture()))
    wrapper = await open(`/teacher/offerings/${OFFERING}/analytics`, 'teacher')
    await flushPromises()
    expect(wrapper.text()).not.toContain('最近 14 天还没有学习行为')
    expect(wrapper.text()).toContain('没有计入图表的学习事件')
    expect(wrapper.get('.activity-days li').text()).toContain('活跃 1 人')
    expect(wrapper.get('.activity-days li b').text()).toBe('0 次')
  })

  it('两个请求互不影响，错误可单独重试', async () => {
    let failActivity = true
    const handler: ScriptHandler = request => {
      if (request.operationId === 'getOfferingActivity') {
        return failActivity ? failEnvelope(500, 'INTERNAL_ERROR', {}, 'req-activity') : okEnvelope(activityFixture())
      }
      return okEnvelope(masteryFixture())
    }
    scripted.setHandler(handler)
    wrapper = await open(`/teacher/offerings/${OFFERING}/analytics`, 'teacher')
    await flushPromises()

    expect(wrapper.text()).toContain('暂时无法完成请求')
    expect(wrapper.text()).toContain('基本掌握率')
    failActivity = false
    const retry = wrapper.findAll('button').find(button => button.text() === '重新加载')
    expect(retry).toBeDefined()
    await retry!.trigger('click')
    await flushPromises()
    expect(wrapper.get('.ui-chart').attributes('aria-label')).toContain('14 天共 2 名学生活跃')
    expect(scripted.requests.filter(request => request.operationId === 'getOfferingActivity')).toHaveLength(2)
  }, 15000)

  it('入口页先选教学班：未选不请求分析，选择后按授课范围加载', async () => {
    scripted.setHandler(request => {
      if (request.operationId === 'listTeacherOfferings') {
        return okEnvelope({ items: [{ id: OFFERING, title: 'Web 开发基础', groupName: '计算机 2301 班' }], page: 1, pageSize: 100, total: 1 })
      }
      return request.operationId === 'getOfferingActivity' ? okEnvelope(activityFixture()) : okEnvelope(masteryFixture())
    })
    wrapper = await open('/teacher/analytics', 'teacher')
    await flushPromises()

    expect(wrapper.text()).toContain('选择一个教学班，查看学习行为与知识点掌握分析。')
    expect(scripted.requests.some(request => request.operationId === 'getOfferingActivity')).toBe(false)

    await wrapper.find('select').setValue(OFFERING)
    await flushPromises()

    expect(router?.currentRoute.value.query.offering).toBe(OFFERING)
    expect(scripted.requests.some(request => request.operationId === 'getOfferingActivity')).toBe(true)
    expect(scripted.requests.find(request => request.operationId === 'getOfferingActivity')?.path)
      .toBe(`/api/v1/teacher/offerings/${OFFERING}/activity`)
    expect(wrapper.text()).toContain('学习活跃度')
    expect(wrapper.get('.ui-chart').attributes('aria-label')).toContain('14 天共 2 名学生活跃')
  }, 15000)

  it('入口页拒绝不在授课范围的教学班参数', async () => {
    scripted.setHandler(request => request.operationId === 'listTeacherOfferings'
      ? okEnvelope({ items: [{ id: OFFERING, title: 'Web 开发基础', groupName: '计算机 2301 班' }], page: 1, pageSize: 100, total: 1 })
      : okEnvelope(masteryFixture()))
    wrapper = await open('/teacher/analytics?offering=00000000-0000-4000-8000-000000000999', 'teacher')
    await flushPromises()

    expect(wrapper.text()).toContain('该教学班不在当前可访问范围，请重新选择。')
    expect(scripted.requests.some(request => request.operationId === 'getOfferingActivity')).toBe(false)
  }, 15000)
})

describe('作业常见问题', () => {
  it('首次展开才请求统计，并解释问题标签与知识点的共现关系', async () => {
    scripted.setHandler(() => okEnvelope({
      studentCount: 1, submittedStudentCount: 1, pendingReviewCount: 0, reviewedStudentCount: 1,
      commonIssues: [{
        issueTag: 'layout_overflow', title: '布局溢出', reportedStudentCount: 0, confirmedStudentCount: 1,
        distinctStudentCount: 1, description: '容器在窄屏或内容变化时溢出', sources: ['teacher_feedback'],
        timeRange: { from: '2026-10-20T02:00:00Z', to: '2026-10-21T02:00:00Z' },
        knowledgePointId: KNOWLEDGE, knowledgePointTitle: '盒模型',
      }],
    }))
    const pinia = createPinia()
    setActivePinia(pinia)
    auth('teacher')
    wrapper = mount(AssignmentCommonIssues, {
      props: { assignmentId: ASSIGNMENT }, global: { plugins: [pinia] },
    })
    expect(scripted.requests).toHaveLength(0)

    const details = wrapper.get('details')
    ;(details.element as HTMLDetailsElement).open = true
    await details.trigger('toggle')
    await flushPromises()

    expect(scripted.requests).toHaveLength(1)
    expect(wrapper.text()).toContain('布局溢出')
    expect(wrapper.text()).toContain('教师确认')
    expect(wrapper.text()).toContain('学生自报 0 · 教师确认 1 · 涉及 1 名学生')
    expect(wrapper.get('.assignment-issue-kp').text()).toContain('知识点「盒模型」与该标签曾出现在同一份评价中')
  })

  it('没有常见问题时显示空说明', async () => {
    scripted.setHandler(() => okEnvelope({
      studentCount: 1, submittedStudentCount: 1, pendingReviewCount: 1, reviewedStudentCount: 0, commonIssues: [],
    }))
    const pinia = createPinia()
    setActivePinia(pinia)
    auth('teacher')
    wrapper = mount(AssignmentCommonIssues, {
      props: { assignmentId: ASSIGNMENT }, global: { plugins: [pinia] },
    })
    const details = wrapper.get('details')
    ;(details.element as HTMLDetailsElement).open = true
    await details.trigger('toggle')
    await flushPromises()
    expect(wrapper.text()).toContain('暂未汇总常见问题')
  })
})

describe('教师查看学生的下一步建议', () => {
  it.each([
    { type: 'assignment', id: ASSIGNMENT, label: '查看作业', href: `/teacher/assignments/${ASSIGNMENT}` },
    { type: 'resource', id: RESOURCE, label: '查看班级资料', href: `/teacher/offerings/${OFFERING}` },
    { type: 'offering', id: OFFERING, label: '查看教学班', href: `/teacher/offerings/${OFFERING}` },
  ])('建议目标 $type 可从教师页面打开', async ({ type, id, label, href }) => {
    scripted.setHandler(() => okEnvelope({
      offeringId: OFFERING,
      summary: { completedLabCount: 0, publishedFeedbackCount: 0, needsPracticeCount: 1 },
      recentFeedback: null,
      feedbackPage: { items: [], page: 1, pageSize: 10, total: 0 },
      knowledgeEvidence: [],
      student: { id: STUDENT, displayName: '同学' },
      nextRecommendation: {
        knowledgePointId: KNOWLEDGE, title: '盒模型', reason: '复习关联内容。', sourceFeedbackId: null,
        evidenceIds: [], target: { type, id, offeringId: OFFERING },
      },
    }))
    wrapper = await open(`/teacher/offerings/${OFFERING}/students/${STUDENT}/progress`, 'teacher')
    await flushPromises()

    const link = wrapper.get('[aria-labelledby="progress-reco-title"] a')
    expect(link.text()).toBe(label)
    expect(link.attributes('href')).toBe(href)
    await link.trigger('click')
    await flushPromises()
    expect(router?.currentRoute.value.path).toBe(href)
  })
})

describe('学生知识点掌握概览', () => {
  it('个人学习展示当前版本的自测并优先推荐同章节的后续题', async () => {
    const first = '00000000-0000-4000-8000-000000000610'
    const other = '00000000-0000-4000-8000-000000000611'
    const transfer = '00000000-0000-4000-8000-000000000612'
    const html = '00000000-0000-4000-8000-000000000310'
    const sql = '00000000-0000-4000-8000-000000000314'
    const tasks = [
      { id: first, title: '基础练习', chapterId: html, type: 'web_lab' },
      { id: other, title: 'SQL 练习', chapterId: sql, type: 'sql_text' },
      { id: transfer, title: '迁移练习', chapterId: html, type: 'web_lab' },
    ].map(task => ({ ...task, offeringId: OFFERING, publicationState: 'published', description: '' }))
    let checkingTransfer = true
    scripted.setHandler(request => {
      switch (request.operationId) {
        case 'listMyCourses': return okEnvelope({ items: [{ offeringId: OFFERING, title: '个人课程', status: 'active', teachers: [], progress: { unit: 'chapter', completed: 1, total: 2 } }], page: 1, pageSize: 100, total: 1 })
        case 'listMyAssignments': return okEnvelope({ items: tasks, page: 1, pageSize: 100, total: 3 })
        case 'getWorkspace': return okEnvelope({ revision: request.path.includes(first) ? 2 : 0 })
        case 'getAssignmentCheck': return okEnvelope({ configured: true, check: request.path.includes(first) ? { status: 'completed', result: { total: 2, passed: 2 } } : request.path.includes(transfer) && checkingTransfer ? { status: 'running', result: null } : null })
        case 'getMyActivity': return okEnvelope(myActivityFixture())
        default: return okEnvelope({ offeringId: OFFERING, summary: { completedLabCount: 0, publishedFeedbackCount: 0, needsPracticeCount: null }, recentFeedback: null, feedbackPage: { items: [], total: 0 }, knowledgeEvidence: [], nextRecommendation: null })
      }
    })
    wrapper = await open(`/student/progress/${OFFERING}`, 'student', true)
    await flushPromises()
    const section = wrapper.get('[aria-labelledby="practice-title"]')
    expect(section.text()).toContain('1 / 3 项已通过')
    expect(wrapper.get('.records-next strong').text()).toBe('SQL 练习')
    checkingTransfer = false
    await section.get('button').trigger('click')
    await flushPromises()
    expect(wrapper.get('.records-next strong').text()).toBe('迁移练习')
    expect(wrapper.get('.records-next a').attributes('href')).toContain(transfer)
    expect(scripted.requests.find(request => request.operationId === 'getAssignmentCheck' && request.path.includes(first))?.path).toContain('workspaceRevision=2')
  })

  it.each(['chapter', 'assignment'] as const)('按四种状态计数并正确展示 %s 进度单位', async unit => {
    const course = {
      offeringId: OFFERING, courseId: '00000000-0000-4000-8000-000000000101', title: 'Web 前端开发技术',
      mark: 'WEB', groupName: '计算机 2301 班', termId: null,
      termLabel: '2026 秋季学期', status: 'active',
      teachers: [{ id: DEMO_USER.id, displayName: '李老师' }],
      currentChapter: null, progress: { unit, completed: 1, total: 2, percent: 50, notConfigured: false, asOf: '2026-10-14T02:00:00Z' },
      lastStudiedAt: null, pendingAssignmentCount: 0, unreadFeedbackCount: 0,
    }
    const assessment = (id: string, title: string, state: string) => ({
      knowledgePointId: id, title, assessmentState: state, ruleVersion: 'knowledge-v2', asOf: '2026-10-31T02:00:00Z',
      latestEvidenceAt: null, evidenceCount: 0, freshness: 'none', evidenceIds: [], explanation: '', evidence: [],
    })
    scripted.setHandler(request => {
      if (request.operationId === 'listMyCourses') return okEnvelope({ items: [course], page: 1, pageSize: 100, total: 1 })
      if (request.operationId === 'getMyActivity') return okEnvelope(myActivityFixture())
      return okEnvelope({
        offeringId: OFFERING,
        summary: { completedLabCount: 0, publishedFeedbackCount: 0, needsPracticeCount: null },
        recentFeedback: null,
        feedbackPage: { items: [], page: 1, pageSize: 10, total: 0 },
        knowledgeEvidence: [
          assessment('00000000-0000-4000-8000-000000000511', '基本点', 'basically_mastered'),
          assessment('00000000-0000-4000-8000-000000000512', '学习点', 'learning'),
          assessment('00000000-0000-4000-8000-000000000513', '练习点', 'needs_practice'),
          assessment('00000000-0000-4000-8000-000000000514', '证据点', 'insufficient_evidence'),
        ],
        nextRecommendation: null,
      })
    })
    wrapper = await open(`/student/progress/${OFFERING}`, 'student')
    await flushPromises()

    expect(wrapper.get('.mastery-overview').attributes('aria-label')).toBe('知识点掌握概览')
    const legend = wrapper.get('.mastery-legend').text()
    expect(legend).toContain('基本掌握1')
    expect(legend).toContain('学习中1')
    expect(legend).toContain('需要练习1')
    expect(legend).toContain('证据不足1')
    expect(wrapper.findAll('.mastery-bar button')).toHaveLength(4)
    expect(wrapper.findAll('.mastery-legend button[data-state]').map(swatch => swatch.attributes('data-state')))
      .toEqual(['basically_mastered', 'learning', 'needs_practice', 'insufficient_evidence'])
    expect(wrapper.text()).toContain('评价信息不足，不代表尚未掌握')
    expect(wrapper.get('.stats dt').text()).toBe(unit === 'assignment' ? '作业进度' : '章节进度')
  })
})

describe('学习记录 → 判题证据导航', () => {
  const KP = '00000000-0000-4000-8000-000000000513'

  function recordsWithNeeds() {
    return {
      offeringId: OFFERING,
      summary: { completedLabCount: 1, publishedFeedbackCount: 2, needsPracticeCount: 1 },
      recentFeedback: null,
      feedbackPage: { items: [], page: 1, pageSize: 10, total: 0 },
      knowledgeEvidence: [
        {
          knowledgePointId: KP, title: '循环语句', assessmentState: 'needs_practice',
          ruleVersion: 'knowledge-v2', asOf: '2026-10-31T02:00:00Z', latestEvidenceAt: '2026-10-30T02:00:00Z',
          evidenceCount: 2, freshness: 'fresh', evidenceIds: [],
          explanation: '循环边界判断仍有错误',
          evidence: [
            { id: 'e2', assignmentId: 'a-9', feedbackId: 'f-9', assignmentTitle: '循环练习', result: 'needs_practice', occurredAt: '2026-10-30T02:00:00.500Z', note: '边界少一次' },
            { id: 'e1', assignmentId: 'a-1', feedbackId: 'f-1', assignmentTitle: '入门作业', result: 'meets_expectation', occurredAt: '2026-10-29T02:00:00Z', note: '' },
          ],
        },
        {
          knowledgePointId: '00000000-0000-4000-8000-000000000512', title: '变量', assessmentState: 'learning',
          ruleVersion: 'knowledge-v2', asOf: '2026-10-31T02:00:00Z', latestEvidenceAt: null,
          evidenceCount: 0, freshness: 'none', evidenceIds: [], explanation: '', evidence: [],
        },
      ],
      nextRecommendation: null,
    }
  }

  function evidencePage() {
    return {
      items: [],
      summary: {
        matrix: {
          passedUnobserved: 0, passedObserved: 0, passedUnknown: 0,
          failedUnobserved: 0, failedObserved: 0, failedUnknown: 0,
          invalidUnobserved: 0, invalidObserved: 0, invalidUnknown: 0,
          total: 0,
        },
        unresolvedCount: 0,
        unassistedCorrect: 0,
        unassistedWrong: 0,
        hintedCorrect: 0,
        unknownIndependenceCount: 0,
      },
      page: 1,
      pageSize: 20,
      total: 0,
    }
  }

  it('判题摘要区分无有效结论和未通过，待核对只作为总数的子集', async () => {
    const response = evidencePage()
    Object.assign(response.summary.matrix, { passedUnobserved: 2, failedObserved: 1, invalidUnknown: 1, total: 4 })
    response.summary.unresolvedCount = 1
    scripted.setHandler(() => okEnvelope(response))
    wrapper = await open('/student/progress?view=evidence', 'student')
    await flushPromises()
    const summary = wrapper.get('.matrix-summary').text()
    for (const value of ['共 4 条', '全部规则通过 2 条', '有规则没通过 1 条', '没有有效结论 1 条', '其中 1 条待核对']) {
      expect(summary).toContain(value)
    }
    expect(wrapper.get('.evidence-matrix').attributes('open')).toBeUndefined()
    expect(wrapper.findAll('.records-guide')).toHaveLength(1)
  })

  it('首次课程列表仍在请求时离开行为页，取消后续分页读取', async () => {
    const course = {
      offeringId: OFFERING, courseId: '00000000-0000-4000-8000-000000000101', title: 'Web 前端开发技术',
      mark: 'WEB', groupName: '计算机 2301 班', termId: null, termLabel: '2026 秋季学期', status: 'active',
      teachers: [{ id: DEMO_USER.id, displayName: '李老师' }], currentChapter: null,
      progress: { unit: 'assignment', completed: 1, total: 2, percent: 50, notConfigured: false, asOf: '2026-10-14T02:00:00Z' },
      lastStudiedAt: null, pendingAssignmentCount: 0, unreadFeedbackCount: 0,
    }
    let release!: () => void
    const firstPage = new Promise<void>(resolve => { release = resolve })
    scripted.setHandler(async request => {
      if (request.operationId === 'listMyCourses') {
        await firstPage
        return okEnvelope({ items: [course], page: 1, pageSize: 100, total: 2 })
      }
      if (request.operationId === 'listMyKnowledgeEvidence') return okEnvelope(evidencePage())
      if (request.operationId === 'getMyActivity') return okEnvelope(myActivityFixture())
      return okEnvelope(recordsWithNeeds())
    })
    wrapper = await open(`/student/progress/${OFFERING}`, 'student')
    await flushPromises()
    expect(scripted.requests.filter(request => request.operationId === 'listMyCourses')).toHaveLength(1)
    await wrapper.findAll('.records-tabs button').find(button => button.text() === '学习证据')!.trigger('click')
    await flushPromises()
    expect(wrapper.find('.evidence-matrix').exists()).toBe(true)
    release()
    await flushPromises()
    expect(scripted.requests.filter(request => request.operationId === 'listMyCourses')).toHaveLength(1)
    expect(useAiStore().context?.scopeRef.scopeType).toBe('studentRecordsSummary')
    expect(router!.currentRoute.value.query.view).toBe('evidence')
  })

  it('页签共享容器，同键返回立即显示并重新校验；失败不恢复旧记录', async () => {
    const course = {
      offeringId: OFFERING, courseId: '00000000-0000-4000-8000-000000000101', title: 'Web 前端开发技术',
      mark: 'WEB', groupName: '计算机 2301 班', termId: null, termLabel: '2026 秋季学期', status: 'active',
      teachers: [{ id: DEMO_USER.id, displayName: '李老师' }], currentChapter: null,
      progress: { unit: 'assignment', completed: 1, total: 2, percent: 50, notConfigured: false, asOf: '2026-10-14T02:00:00Z' },
      lastStudiedAt: null, pendingAssignmentCount: 0, unreadFeedbackCount: 0,
    }
    let recordsGate: Promise<void> | null = null, evidenceGate: Promise<void> | null = null
    let releaseRecords!: () => void, releaseEvidence!: () => void
    let refuse = false
    scripted.setHandler(async request => {
      if (request.operationId === 'listMyCourses') return okEnvelope({ items: [course], page: 1, pageSize: 100, total: 1 })
      if (request.operationId === 'listMyKnowledgeEvidence') {
        if (evidenceGate) await evidenceGate
        return okEnvelope(evidencePage())
      }
      if (request.operationId === 'getMyLearningRecords') {
        if (recordsGate) await recordsGate
        return refuse ? failEnvelope(403, 'FORBIDDEN', {}, 'req-denied-records') : okEnvelope(recordsWithNeeds())
      }
      if (request.operationId === 'getMyActivity') return okEnvelope(myActivityFixture())
      return okEnvelope(recordsWithNeeds())
    })
    wrapper = await open(`/student/progress/${OFFERING}`, 'student')
    await flushPromises()
    const tabs = wrapper.get('.records-tabs').element
    const oldRecords = wrapper.get('.sr-records').element
    const selectView = async (label: string) => {
      await wrapper!.findAll('.records-tabs button').find(button => button.text() === label)!.trigger('click')
      await flushPromises()
    }
    const count = (operationId: string) => scripted.requests.filter(request => request.operationId === operationId).length
    expect(wrapper.get('.point-list').text()).toContain('循环语句')
    expect(useAiStore().context?.scopeRef).toMatchObject({ scopeType: 'studentRecords', objectId: OFFERING })
    await selectView('学习证据')
    const matrix = wrapper.get('.evidence-matrix').element
    expect(count('getMyLearningRecords')).toBe(1)
    expect(count('listMyCourses')).toBe(1)
    expect(useAiStore().context?.scopeRef.scopeType).toBe('studentRecordsSummary')
    expect(wrapper.get('.records-tabs').element).toBe(tabs)
    expect(router!.currentRoute.value.query.returnOfferingId).toBe(OFFERING)

    recordsGate = new Promise<void>(resolve => { releaseRecords = resolve })
    refuse = true
    await selectView('学习行为')
    expect(wrapper.get('.sr-records').element).toBe(oldRecords)
    expect(wrapper.get('.point-list').text()).toContain('循环语句')
    expect(wrapper.get('.sr-records').attributes('aria-busy')).toBe('true')
    expect(count('getMyLearningRecords')).toBe(2)
    expect(useAiStore().context?.scopeRef).toMatchObject({ scopeType: 'studentRecords', objectId: OFFERING })
    releaseRecords()
    await flushPromises()
    expect(wrapper.find('.point-list').exists()).toBe(false)
    expect(wrapper.text()).toContain('无法查看该教学班的学习记录')

    evidenceGate = new Promise<void>(resolve => { releaseEvidence = resolve })
    await selectView('学习证据')
    expect(wrapper.get('.evidence-matrix').element).toBe(matrix)
    expect(wrapper.get('.evidence-page').attributes('aria-busy')).toBe('true')
    expect(count('listMyKnowledgeEvidence')).toBe(2)
    releaseEvidence()
    await flushPromises()

    recordsGate = new Promise<void>(resolve => { releaseRecords = resolve })
    refuse = false
    await selectView('学习行为')
    expect(wrapper.find('.point-list').exists()).toBe(false)
    expect(wrapper.text()).toContain('正在加载')
    releaseRecords()
    await flushPromises()
    expect(wrapper.get('.point-list').text()).toContain('循环语句')

    // 不同分页键不显示上一页的快照，仍等待本次服务端结果。
    recordsGate = new Promise<void>(resolve => { releaseRecords = resolve })
    await router!.push({ query: { page: '2' } })
    await flushPromises()
    expect(wrapper.find('.point-list').exists()).toBe(false)
    expect(wrapper.text()).toContain('正在加载')
    expect(scripted.requests.filter(request => request.operationId === 'getMyLearningRecords').at(-1)?.path).toContain('page=2')
    releaseRecords()
    await flushPromises()
    expect(wrapper.get('.point-list').text()).toContain('循环语句')

    // 切换身份时立即清空当前视图中的旧数据，不以同一 URL 作为授权依据。
    recordsGate = new Promise<void>(resolve => { releaseRecords = resolve })
    useAuthStore().$patch({ identity: { ...DEMO_USER, roles: ['student'], id: '00000000-0000-4000-8000-000000000002' } })
    await flushPromises()
    expect(wrapper.find('.point-list').exists()).toBe(false)
    releaseRecords()
    await flushPromises()
    expect(wrapper.get('.point-list').text()).toContain('循环语句')
  })

  it('从「查看判题证据」进入证据视图，再点「学习行为」返回并清理筛选', async () => {
    const course = {
      offeringId: OFFERING, courseId: '00000000-0000-4000-8000-000000000101', title: 'Web 前端开发技术',
      mark: 'WEB', groupName: '计算机 2301 班', termId: null, termLabel: '2026 秋季学期', status: 'active',
      teachers: [{ id: DEMO_USER.id, displayName: '李老师' }], currentChapter: null,
      progress: { unit: 'assignment', completed: 1, total: 2, percent: 50, notConfigured: false, asOf: '2026-10-14T02:00:00Z' },
      lastStudiedAt: null, pendingAssignmentCount: 0, unreadFeedbackCount: 0,
    }
    scripted.setHandler(request => {
      if (request.operationId === 'listMyCourses') return okEnvelope({ items: [course], page: 1, pageSize: 100, total: 1 })
      if (request.operationId === 'listMyKnowledgeEvidence') return okEnvelope(evidencePage())
      if (request.operationId === 'getMyActivity') return okEnvelope(myActivityFixture())
      return okEnvelope(recordsWithNeeds())
    })

    // 独立 RouterView 宿主：导航后旧组件会真正卸载
    const pinia = createPinia()
    setActivePinia(pinia)
    auth('student')
    const hostRouter = analyticsRouter()
    await hostRouter.push(`/student/progress/${OFFERING}?page=2&returnOfferingId=stale`)
    await hostRouter.isReady()
    const host = mount(defineComponent({ render: () => h(RouterView) }), { global: { plugins: [pinia, hostRouter] } })
    wrapper = host
    await flushPromises()
    await flushPromises()

    // 1. 需要巩固区域只显示 needs_practice，并给出原因
    expect(host.find('.point-list').text()).toContain('循环语句')
    expect(host.find('.point-list').text()).toContain('循环边界判断仍有错误')
    expect(host.find('.point-list').text()).not.toContain('变量')

    // 2. 复盘评价深链指向后端稳定排序的首条
    const review = host.findAll('a').find(a => a.text().includes('复盘评价'))!
    expect(review.attributes('href')).toContain('/student/assignments/a-9')
    expect(review.attributes('href')).toContain('feedbackId=f-9')

    // 3. 真实点击进入证据视图
    const evidenceLink = host.findAll('a').find(a => a.text().includes('查看判题证据'))!
    expect(evidenceLink.exists()).toBe(true)
    await evidenceLink.trigger('click')
    await flushPromises()
    await flushPromises()

    expect(hostRouter.currentRoute.value.name).toBe('student-evidence')
    expect(hostRouter.currentRoute.value.query.knowledgePointId).toBeUndefined()
    expect(hostRouter.currentRoute.value.query.returnOfferingId).toBe(OFFERING)
    const evidenceRequests = () => scripted.requests.filter(r => r.operationId === 'listMyKnowledgeEvidence')
    expect(new URLSearchParams(evidenceRequests().at(-1)!.path.split('?')[1]).has('knowledgePointId')).toBe(false)
    expect(host.find('.point-list').exists()).toBe(false)
    expect(host.text()).toContain('还没有判题证据')

    // 已保存的按知识点筛选链接仍可打开。返回教学班只属于前端导航。
    await hostRouter.push({ name: 'student-evidence', query: { knowledgePointId: KP, returnOfferingId: OFFERING } })
    await flushPromises()
    const params = new URLSearchParams(evidenceRequests().at(-1)!.path.split('?')[1])
    expect(params.get('knowledgePointId')).toBe(KP)
    expect(params.has('returnOfferingId')).toBe(false)
    expect(host.text()).toContain('这个知识点还没有判题证据')

    // 4. 点 Hub 的「学习行为」返回
    const behaviorTab = host.findAll('button').find(b => b.text().includes('学习行为'))!
    expect(behaviorTab.exists()).toBe(true)
    await behaviorTab.trigger('click')
    await flushPromises()
    await flushPromises()

    expect(hostRouter.currentRoute.value.name).toBe('student-progress')
    expect(hostRouter.currentRoute.value.params.offeringId).toBe(OFFERING)
    expect(hostRouter.currentRoute.value.query.knowledgePointId).toBeUndefined()
    expect(hostRouter.currentRoute.value.query.page).toBeUndefined()
    expect(hostRouter.currentRoute.value.query.returnOfferingId).toBeUndefined()
  })
})

describe('学生本人学习行为', () => {
  const course = {
    offeringId: OFFERING, courseId: '00000000-0000-4000-8000-000000000101', title: 'Web 前端开发技术',
    mark: 'WEB', groupName: '计算机 2301 班', termId: null, termLabel: '2026 秋季学期', status: 'active',
    teachers: [{ id: DEMO_USER.id, displayName: '李老师' }], currentChapter: null,
    progress: { unit: 'assignment', completed: 1, total: 2, percent: 50, notConfigured: false, asOf: '2026-10-14T02:00:00Z' },
    lastStudiedAt: null, pendingAssignmentCount: 0, unreadFeedbackCount: 0,
  }
  const records = {
    offeringId: OFFERING,
    summary: { completedLabCount: 0, publishedFeedbackCount: 0, needsPracticeCount: null },
    recentFeedback: null,
    feedbackPage: { items: [], page: 1, pageSize: 10, total: 0 },
    knowledgeEvidence: [],
    nextRecommendation: null,
  }

  async function openWith(activity: MyActivityDTO | null): Promise<VueWrapper> {
    scripted.setHandler(request => {
      if (request.operationId === 'listMyCourses') return okEnvelope({ items: [course], page: 1, pageSize: 100, total: 1 })
      if (request.operationId === 'getMyActivity') {
        return activity === null ? failEnvelope(403, 'FORBIDDEN') : okEnvelope(activity)
      }
      return okEnvelope(records)
    })
    const mounted = await open(`/student/progress/${OFFERING}`, 'student')
    await flushPromises()
    return mounted
  }

  it('展示 14 天趋势、分类计数与可跳转的最近行为明细', async () => {
    const base = myActivityFixture()
    const days = base.days.map((day, index) => (index === 13
      ? { ...day, chapterOpenedCount: 2, workspaceSavedCount: 3, checkCompletedCount: 1 }
      : day))
    wrapper = await openWith(myActivityFixture({
      days,
      totals: {
        chapterOpenedCount: 2, resourceOpenedCount: 0, editorOpenedCount: 0, previewOpenedCount: 0,
        workspaceSavedCount: 3, assignmentSubmittedCount: 0, helpRequestCreatedCount: 0,
        tutoringCompletedCount: 0, checkCompletedCount: 1,
      },
      recentEvents: [
        { id: 'e-1', type: 'workspace_saved', source: 'server', receivedAt: '2026-10-31T02:00:00Z', chapterId: CHAPTER, chapterTitle: '弹性布局', assignmentId: ASSIGNMENT, assignmentTitle: '卡片布局练习', resourceId: null, resourceTitle: null },
        { id: 'e-2', type: 'resource_opened', source: 'client', receivedAt: '2026-10-31T01:00:00Z', chapterId: CHAPTER, chapterTitle: '弹性布局', assignmentId: null, assignmentTitle: null, resourceId: RESOURCE, resourceTitle: '弹性布局讲义' },
        { id: 'e-3', type: 'check_completed', source: 'checker', receivedAt: '2026-10-30T02:00:00Z', chapterId: null, chapterTitle: null, assignmentId: null, assignmentTitle: null, resourceId: null, resourceTitle: null },
      ],
    }))
    const section = wrapper.get('.sa-activity')
    expect(section.text()).toContain('我的学习行为')
    expect(section.get('.ui-chart').attributes('aria-label')).toContain('14 天共 6 次学习行为，保存工作区最多（3 次）。')
    expect(section.get('.sa-totals').text()).toContain('1 天有记录')
    expect(section.get('.sa-stats dt').text()).toBe('保存工作区')
    const dates = section.findAll('.activity-days li')
    expect(dates).toHaveLength(14)
    expect(dates[0]!.text()).toContain('完成判题 1')
    expect(dates[0]!.get('b').text()).toBe('6 次')
    expect(dates[1]!.get('b').text()).toBe('0 次')
    expect(section.get('.sa-stats').text()).toContain('打开章节2')
    expect(section.findAll('.ui-chart')).toHaveLength(1)
    const rows = section.findAll('.sa-recent li')
    expect(rows).toHaveLength(3)
    expect(rows[0]!.text()).toContain('保存工作区')
    expect(rows[0]!.text()).toContain('平台记录')
    expect(rows[0]!.get('a').attributes('href')).toContain(`/student/workspaces/${ASSIGNMENT}`)
    expect(rows[1]!.text()).toContain('页面记录')
    expect(rows[1]!.get('a').attributes('href')).toContain(`/resource/${RESOURCE}`)
    // 标题为空的对象只展示文案，不给出会失败的链接。
    expect(rows[2]!.text()).toContain('对象已不可用')
    expect(rows[2]!.find('a').exists()).toBe(false)
    expect(section.text()).toContain('行为记录不代表掌握程度')
    expect(scripted.requests.find(request => request.operationId === 'getMyActivity')?.path)
      .toBe(`/api/v1/me/offerings/${OFFERING}/activity?limit=20`)
  })

  it('较长的近期记录可展开与收起，区间外的记录仍可返回学习对象', async () => {
    wrapper = await openWith(myActivityFixture({
      recentEvents: Array.from({ length: 8 }, (_, i) => ({
        id: 'event-' + i, type: 'chapter_opened', source: 'client', receivedAt: '2026-09-01T02:00:00Z',
        chapterId: CHAPTER, chapterTitle: '章节' + i, assignmentId: null, assignmentTitle: null, resourceId: null, resourceTitle: null,
      })),
    }))
    const more = wrapper.get('.sa-more')
    expect(wrapper.findAll('.sa-recent li')).toHaveLength(5)
    await more.trigger('click')
    expect(more.attributes('aria-expanded')).toBe('true')
    expect(wrapper.findAll('.sa-recent li')).toHaveLength(8)
    expect(wrapper.get('.sa-recent a').text()).toContain('查看章节')
    await more.trigger('click')
    expect(wrapper.findAll('.sa-recent li')).toHaveLength(5)
  })

  it('没有行为记录时只显示空状态，不渲染图表与明细', async () => {
    wrapper = await openWith(myActivityFixture())
    const section = wrapper.get('.sa-activity')
    expect(section.text()).toContain('最近 14 天还没有学习行为')
    expect(section.findAll('.ui-chart')).toHaveLength(0)
    expect(section.find('.sa-recent').exists()).toBe(false)
  })

  it('本人行为读取失败只提示该区块，学习记录主体不受影响', async () => {
    wrapper = await openWith(null)
    const section = wrapper.get('.sa-activity')
    expect(section.text()).toContain('暂时无法完成请求')
    expect(section.find('.sa-stats').exists()).toBe(false)
    expect(wrapper.find('.stats').exists()).toBe(true)
  })
})

describe('教师教学决策支持', () => {
  const CLASS_SIZE = 4

  /**
   * 构造契约合法的 mastery 响应：
   * - 每个知识点四态人数之和 = 班级人数
   * - 汇总分布 = 各知识点分布之和
   * - assessmentCount = 学生数 × 知识点数
   * - 总体已有证据人数 = 各知识点已有证据人数的最大值
   */
  function buildMastery(opts: {
    studentCount: number
    assessedStudentCount: number
    points: Array<{
      id: string
      title: string
      needsPractice: number
      assessed: number
      insufficientEvidence: number
      basicallyMastered?: number
    }>
  }): OfferingKnowledgeMasteryDTO {
    const sum = { basicallyMastered: 0, needsPractice: 0, learning: 0, insufficientEvidence: 0 }
    const items = opts.points.map(point => {
      const basicallyMastered = point.basicallyMastered ?? 0
      const learning = opts.studentCount - basicallyMastered - point.needsPractice - point.insufficientEvidence
      if (learning < 0) throw new Error('夹具四态人数之和超过班级人数: ' + point.title)
      const distribution = {
        basicallyMastered,
        needsPractice: point.needsPractice,
        learning,
        insufficientEvidence: point.insufficientEvidence,
      }
      sum.basicallyMastered += distribution.basicallyMastered
      sum.needsPractice += distribution.needsPractice
      sum.learning += distribution.learning
      sum.insufficientEvidence += distribution.insufficientEvidence
      return {
        knowledgePointId: point.id,
        title: point.title,
        chapterId: CHAPTER,
        studentCount: opts.studentCount,
        assessedStudentCount: point.assessed,
        distribution,
        masteryRate: basicallyMastered / opts.studentCount,
      }
    })
    const combos = opts.studentCount * items.length
    return {
      offeringId: OFFERING,
      ruleVersion: 'knowledge-v2',
      asOf: '2026-10-31T02:00:00Z',
      studentCount: opts.studentCount,
      assessedStudentCount: opts.assessedStudentCount,
      knowledgePointCount: items.length,
      summary: {
        assessmentCount: combos,
        distribution: sum,
        masteryRate: combos > 0 ? sum.basicallyMastered / combos : 0,
      },
      items,
    }
  }

  const point6 = (id: string, title: string, opts: {
    needsPractice: number
    assessed: number
    insufficientEvidence: number
  }) => ({
    id,
    title,
    needsPractice: opts.needsPractice,
    assessed: opts.assessed,
    insufficientEvidence: opts.insufficientEvidence,
  })

  it('有知识点评价的班级：展示覆盖率、优先清单与各自分母', async () => {
    const payload = buildMastery({
      studentCount: CLASS_SIZE,
      assessedStudentCount: 2,
      points: [
        point6('00000000-0000-4000-8000-000000000601', '低优先', { needsPractice: 1, assessed: 1, insufficientEvidence: 3 }),
        point6('00000000-0000-4000-8000-000000000602', '高优先', { needsPractice: 2, assessed: 2, insufficientEvidence: 2 }),
      ],
    })
    scripted.setHandler(request => request.operationId === 'getOfferingActivity'
      ? okEnvelope(activityFixture())
      : okEnvelope(payload))
    wrapper = await open(`/teacher/offerings/${OFFERING}/analytics`, 'teacher')
    await flushPromises()
    await flushPromises()

    const text = wrapper.text()
    expect(text).toContain('评价覆盖')
    expect(text).toContain('2 / 4')
    expect(text).toContain('优先需要巩固')
    expect(text.indexOf('高优先')).toBeLessThan(text.indexOf('低优先'))
    expect(text).toContain('2 / 2 名已评价学生')
    expect(text).toContain('证据不足 2 / 4 人（全班）')
    const guide = wrapper.get('.analytics-guide')
    expect(guide.attributes('open')).toBeUndefined()
    expect(guide.text()).toContain('需练习人数按学生计数')
    expect(guide.text()).toContain('不能推断错误次数或班级共性错误')
    expect(guide.text()).toContain('以该知识点已评价学生为分母')
    expect(guide.text()).toContain('以全班学生为分母')
  })

  it('教师主动展开后才加载学生，优先巩固与全部明细共用一个展开位置', async () => {
    scripted.setHandler(request => {
      switch (request.operationId) {
        case 'getOfferingActivity': return okEnvelope(activityFixture())
        case 'listMembers': return okEnvelope({
          items: [{ role: 'student', userId: STUDENT, displayName: '同学甲' }], page: 1, pageSize: 20, total: 1,
        })
        case 'getStudentLearningRecords': return okEnvelope({
          offeringId: OFFERING, student: { id: STUDENT },
          knowledgeEvidence: [{ knowledgePointId: KNOWLEDGE, assessmentState: 'needs_practice' }],
        })
        default: return okEnvelope(masteryFixture())
      }
    })
    wrapper = await open(`/teacher/offerings/${OFFERING}/analytics`, 'teacher')
    await flushPromises()
    expect(scripted.requests.some(r => r.operationId === 'listMembers')).toBe(false)
    const priority = wrapper.get('.analytics-priority button')
    await priority.trigger('click')
    await flushPromises()
    expect(priority.attributes('aria-expanded')).toBe('true')
    expect(wrapper.get('.analytics-priority a').attributes('href')).toContain(`/students/${STUDENT}/progress`)
    const details = wrapper.get<HTMLDetailsElement>('.mastery-details')
    details.element.open = true
    await details.get('button').trigger('click')
    await flushPromises()
    expect(priority.attributes('aria-expanded')).toBe('false')
    expect(wrapper.findAll('.practice-students')).toHaveLength(1)
    details.element.open = false
    await details.trigger('toggle')
    expect(wrapper.find('.practice-students').exists()).toBe(false)
  })

  it('无知识点评价证据：不称“已发布评价”，掌握率不显示 0%', async () => {
    const payload = buildMastery({
      studentCount: CLASS_SIZE,
      assessedStudentCount: 0,
      points: [
        point6('00000000-0000-4000-8000-000000000603', '未评价点', { needsPractice: 0, assessed: 0, insufficientEvidence: 4 }),
      ],
    })
    scripted.setHandler(request => request.operationId === 'getOfferingActivity'
      ? okEnvelope(activityFixture())
      : okEnvelope(payload))
    wrapper = await open(`/teacher/offerings/${OFFERING}/analytics`, 'teacher')
    await flushPromises()
    await flushPromises()

    const text = wrapper.text()
    expect(text).toContain('本班尚无教师知识点评价证据')
    expect(text).toContain('证据不足不等于未掌握')
    expect(text).not.toContain('本班尚无教师已发布评价')
    expect(text).not.toContain('优先需要巩固')
    // 回归：不可判断时不得以 0% 表达
    expect(text).not.toContain('0.0%')
    expect(text).toContain('—')
  })

  it('真实联调样例：3 名学生 × 4 个知识点 = 12 个组合，需练习 3、证据不足 9', async () => {
    const payload = buildMastery({
      studentCount: 3,
      assessedStudentCount: 2,
      points: [
        point6('00000000-0000-4000-8000-000000000611', '事件绑定', { needsPractice: 2, assessed: 2, insufficientEvidence: 1 }),
        point6('00000000-0000-4000-8000-000000000612', '条件分支', { needsPractice: 1, assessed: 1, insufficientEvidence: 2 }),
        point6('00000000-0000-4000-8000-000000000613', '循环', { needsPractice: 0, assessed: 0, insufficientEvidence: 3 }),
        point6('00000000-0000-4000-8000-000000000614', '函数', { needsPractice: 0, assessed: 0, insufficientEvidence: 3 }),
      ],
    })
    // 契约不变量自检
    expect(payload.summary.assessmentCount).toBe(3 * 4)
    expect(payload.summary.distribution.needsPractice).toBe(3)
    expect(payload.summary.distribution.insufficientEvidence).toBe(9)
    expect(payload.items.every(item => item.distribution.basicallyMastered + item.distribution.needsPractice
      + item.distribution.learning + item.distribution.insufficientEvidence === 3)).toBe(true)

    scripted.setHandler(request => request.operationId === 'getOfferingActivity'
      ? okEnvelope(activityFixture())
      : okEnvelope(payload))
    wrapper = await open(`/teacher/offerings/${OFFERING}/analytics`, 'teacher')
    await flushPromises()
    await flushPromises()

    const text = wrapper.text()
    expect(text).toContain('2 / 3')
    expect(text).toContain('事件绑定')
    expect(text.indexOf('事件绑定')).toBeLessThan(text.indexOf('条件分支'))
    expect(text).toContain('2 / 2 名已评价学生')
  })

  it('课程切换：旧班级数据消失，新班级数据实际呈现', async () => {
    const other = '00000000-0000-4000-8000-000000000999'
    scripted.setHandler(request => {
      if (request.operationId === 'getOfferingActivity') return okEnvelope(activityFixture())
      return okEnvelope(request.path.includes(other)
        ? buildMastery({
          studentCount: CLASS_SIZE,
          assessedStudentCount: 1,
          points: [point6('00000000-0000-4000-8000-000000000604', '新班级知识点', { needsPractice: 1, assessed: 1, insufficientEvidence: 3 })],
        })
        : buildMastery({
          studentCount: CLASS_SIZE,
          assessedStudentCount: 1,
          points: [point6('00000000-0000-4000-8000-000000000605', '旧班级知识点', { needsPractice: 1, assessed: 1, insufficientEvidence: 3 })],
        }))
    })
    wrapper = await open(`/teacher/offerings/${OFFERING}/analytics`, 'teacher')
    await flushPromises()
    await flushPromises()
    expect(wrapper.text()).toContain('旧班级知识点')
    expect(wrapper.text()).not.toContain('新班级知识点')

    const routerRef = router!
    await routerRef.push(`/teacher/offerings/${other}/analytics`)
    await flushPromises()
    await flushPromises()

    expect(wrapper.text()).toContain('新班级知识点')
    expect(wrapper.text()).not.toContain('旧班级知识点')
    const requested = scripted.requests
      .filter(r => r.operationId === 'getOfferingKnowledgeMastery')
      .map(r => r.path)
    expect(requested.some(path => path.includes(other))).toBe(true)
  })

  it('加载失败：mastery 报错时显示错误态且不渲染优先清单', async () => {
    scripted.setHandler(request => request.operationId === 'getOfferingActivity'
      ? okEnvelope(activityFixture())
      : failEnvelope(500, 'INTERNAL_ERROR', {}, 'req-mastery'))
    wrapper = await open(`/teacher/offerings/${OFFERING}/analytics`, 'teacher')
    await flushPromises()
    await flushPromises()

    const text = wrapper.text()
    expect(text).not.toContain('优先需要巩固')
    expect(wrapper.find('.state-block[role=alert]').exists() || text.includes('重试')).toBe(true)
  })
})
