<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { RouterLink, useRoute, useRouter } from 'vue-router'
import { coursesApi, dashboardApi } from '../../../api'
import type { LearningRecordsDTO } from '../../../api/dashboard'
import { allPages } from '../../../api/pagination'
import ApiState from '../../../components/ApiState.vue'
import UiEmptyState from '../../../components/ui/UiEmptyState.vue'
import UiPager from '../../../components/ui/UiPager.vue'
import UiSelect from '../../../components/ui/UiSelect.vue'
import { useAuthStore } from '../../../stores/auth'
import { formatTime } from '../../../features/courses/format'
import { isUuid } from '../../../features/assignments/format'
import { isSelfStudyCourse, nextSelfStudyPractice, useSelfStudyPractices } from '../../assignments/self-study-practices'
import { byRecentStudy } from '../../../features/assignments/task-presentation'
import { reviewTarget } from '../records-analysis'
import { targetRoute } from '../../../features/notifications/target-route'
import { useAiScope } from '../../ai/use-ai-scope'
import { recordsViewOf } from '../records-navigation'
import { useRecordsTabQuery } from '../use-records-tab-query'
import StudentActivityPanel from '../behavior/StudentActivityPanel.vue'

type KnowledgeAssessment = LearningRecordsDTO['knowledgeEvidence'][number]
type EvidenceResult = KnowledgeAssessment['evidence'][number]['result']

const route = useRoute()
const router = useRouter()
const props = defineProps<{ offeringId?: string; page: number }>()
const active = computed(() => recordsViewOf(route) === 'behavior')
const auth = useAuthStore()
const dashApi = dashboardApi()
const courses = coursesApi()
const PAGE_SIZE = 10
const STATE_ORDER: KnowledgeAssessment['assessmentState'][] = ['needs_practice', 'learning', 'insufficient_evidence', 'basically_mastered']
const ASSESSMENT_LABELS: Record<KnowledgeAssessment['assessmentState'], string> = {
  basically_mastered: '基本掌握',
  needs_practice: '需要练习',
  learning: '学习中',
  insufficient_evidence: '证据不足',
}
const RESULT_LABELS: Record<EvidenceResult, string> = {
  meets_expectation: '达到预期',
  needs_practice: '需要练习',
  insufficient_evidence: '证据不足',
}

const rawId = computed(() => props.offeringId)
const selecting = computed(() => rawId.value === undefined)
const invalidLink = computed(() => !selecting.value && !isUuid(rawId.value))
const page = computed(() => props.page)
const offeringsQuery = useRecordsTabQuery(() => active.value, () => 'courses', async signal => ({items:(await allPages((page,pageSize,signal)=>courses.listMyCourses({status:'all',page,pageSize},{signal}).then(r=>r.data),signal)).sort(byRecentStudy)}))
const currentCourse = computed(() => offeringsQuery.data.value?.items.find(c => c.offeringId === rawId.value))
useAiScope(() => !active.value || rawId.value !== route.params.offeringId || currentCourse.value === undefined || !isUuid(rawId.value)
  ? null
  : { scopeRef: { scopeType: 'studentRecords', objectId: currentCourse.value.offeringId }, title: currentCourse.value.title, description: '解释本课程已有的教师评价规则状态与复习建议；不读取原始评价、分数或作答，也不改变掌握结论。' })
const selfStudy = computed(() => isSelfStudyCourse(currentCourse.value))
const checksEnabled = computed(() => auth.config?.features.serverChecks === true)
const selfStudyId = computed(() => active.value && selfStudy.value ? currentCourse.value?.offeringId : undefined)
const practiceQuery = useSelfStudyPractices(() => selfStudyId.value)
const { practices, checking, passedCount } = practiceQuery
const nextPractice = computed(() => checksEnabled.value ? nextSelfStudyPractice(practices.value) : undefined)
const selectedCourseId = computed(() => typeof rawId.value === 'string' ? rawId.value : '')
const courseOptions = computed(() => [
  ...(selecting.value || !currentCourse.value ? [{ value: '', label: '选择课程' }] : []),
  ...(offeringsQuery.data.value?.items ?? []).map(course => ({
    value: course.offeringId, label: course.title,
    hint: course.title.endsWith(course.groupName) ? undefined : course.groupName,
  })),
])
const progressLabel = computed(() => currentCourse.value?.progress.unit === 'assignment' ? '作业进度' : currentCourse.value?.progress.unit === 'chapter' ? '章节进度' : '课程进度')
const courseProgress = computed(() => {
  const progress = currentCourse.value?.progress
  return progress && !progress.notConfigured && progress.total > 0 ? { completed: progress.completed, total: progress.total } : null
})

const recordsQuery = useRecordsTabQuery(() => active.value, () => isUuid(rawId.value) ? `${rawId.value}/${page.value}` : null, async signal => {
  if (!isUuid(rawId.value)) throw new Error('链接无效')
  return (await dashApi.getMyLearningRecords(rawId.value, { page: page.value, pageSize: PAGE_SIZE }, { signal })).data
})
watch([active, selecting, offeringsQuery.status, offeringsQuery.refreshing, () => offeringsQuery.data.value?.items[0]?.offeringId], ([visible, select, status, refreshing, first]) => {
  if (visible && select && status === 'success' && !refreshing && first) void router.replace({ name: 'student-progress', params: { offeringId: first } })
}, { immediate: true, flush: 'post' })

const records = computed(() => recordsQuery.data.value)
// 本人行为区块只在课程标识有效时渲染；无效链接由页面级空状态处理。
const activityOfferingId = computed(() => (isUuid(rawId.value) ? rawId.value : ''))
const restricted = computed(() => {
  const kind = recordsQuery.error.value?.kind
  return recordsQuery.status.value === 'error' && (kind === 'forbidden' || kind === 'not-found')
})
const knowledge = computed(() => [...(records.value?.knowledgeEvidence ?? [])]
  .sort((a, b) => STATE_ORDER.indexOf(a.assessmentState) - STATE_ORDER.indexOf(b.assessmentState)))
const OVERVIEW_ORDER: KnowledgeAssessment['assessmentState'][] = ['basically_mastered', 'learning', 'needs_practice', 'insufficient_evidence']
const masterySegments = computed(() => OVERVIEW_ORDER.map(state => ({
  state, label: ASSESSMENT_LABELS[state], count: knowledge.value.filter(item => item.assessmentState === state).length,
})).filter(segment => segment.count > 0))
type KnowledgeFilter = KnowledgeAssessment['assessmentState'] | 'all'
const chosenFilter = ref<KnowledgeFilter | null>(null)
watch([rawId, () => auth.identity?.id], () => { chosenFilter.value = null })
const activeFilter = computed<KnowledgeFilter>(() => {
  const selected = chosenFilter.value
  if (selected && (selected === 'all' || masterySegments.value.some(s => s.state === selected))) return selected
  return masterySegments.value.some(s => s.state === 'needs_practice') ? 'needs_practice' : 'all'
})
const recommendation = computed(() => records.value?.nextRecommendation)
const recommendedPoint = computed(() => knowledge.value.find(item => item.knowledgePointId === recommendation.value?.knowledgePointId))
const feedbackItems = computed(() => records.value?.feedbackPage.items ?? [])
const totalPages = computed(() => Math.max(1, Math.ceil((records.value?.feedbackPage.total ?? 0) / PAGE_SIZE)))
const recommendationLink = computed(() => {
  const target = records.value?.nextRecommendation?.target ?? null
  if (target === null) return null
  const routeTo = targetRoute(target)
  return typeof routeTo === 'string' || routeTo === null ? null : routeTo
})
const recommendationLabel = computed(() => {
  const type = records.value?.nextRecommendation?.target?.type
  return type === 'assignment' ? '去练习' : type === 'resource' ? '查看讲义' : '查看课程'
})

const pointRows = computed(() => {
  const preferred = recommendedPoint.value
  const ordered = preferred ? [preferred, ...knowledge.value.filter(item => item !== preferred)] : knowledge.value
  return ordered.filter(item => activeFilter.value === 'all' || item.assessmentState === activeFilter.value).map(item => {
    const suggested = item === preferred ? recommendation.value : null
    const review = reviewTarget(item)
    const action = suggested && recommendationLink.value
      ? { to: recommendationLink.value, label: recommendationLabel.value, primary: true }
      : review && { to: { name: 'student-assignment', params: { id: review.assignmentId }, query: { feedbackId: review.feedbackId } }, label: '复盘评价', primary: false }
    // 通用的「证据不足」解释统一放在页头；有实际评价时保留该点的具体依据。
    const showExplanation = item.evidenceCount > 0 || item.assessmentState !== 'insufficient_evidence'
    const reason = suggested?.reason ?? ''
    const explanation = showExplanation && !reason.includes(item.explanation) ? item.explanation : ''
    return { item, action, explanation, reason, expandable: Boolean(reason || explanation || item.evidence.length) }
  })
})

function goToPage(next: number): void {
  if (next < 1 || next > totalPages.value) return
  void router.push({ query: { ...route.query, page: String(next) } })
}
function chooseCourse(offeringId: string): void {
  if (!offeringId || offeringId === selectedCourseId.value) return
  void router.push({ name: 'student-progress', params: { offeringId } })
}
</script>

<template>
  <div class="workspace-page sr-records" :aria-busy="offeringsQuery.refreshing.value || recordsQuery.refreshing.value">
    <header class="page-head">
      <div>
        <h1 class="page-title" tabindex="-1">学习记录</h1>
      </div>
      <div class="page-actions">
        <UiSelect :model-value="selectedCourseId" :options="courseOptions" :disabled="offeringsQuery.status.value !== 'success'" aria-label="课程" @update:model-value="chooseCourse" />
      </div>
    </header>

    <ApiState v-if="offeringsQuery.status.value === 'error'" :status="offeringsQuery.status.value" :error="offeringsQuery.error.value" @retry="offeringsQuery.load" />
    <UiEmptyState v-else-if="invalidLink || restricted" role="alert" title="无法查看该教学班的学习记录" :description="invalidLink ? '链接无效，请从课程列表重新进入。' : '目标不是你可查看的教学班。'">
      <RouterLink class="button secondary" to="/student/progress">返回学习记录</RouterLink>
    </UiEmptyState>
    <UiEmptyState v-else-if="offeringsQuery.status.value === 'success' && !offeringsQuery.data.value?.items.length" title="还没有课程记录" description="加入课程后，就能在这里查看进度和评价。">
      <RouterLink class="button secondary" to="/course">查看我的课程 →</RouterLink>
    </UiEmptyState>
    <template v-else-if="!selecting">
      <ApiState :status="recordsQuery.status.value" :error="recordsQuery.error.value" @retry="recordsQuery.load" />
      <template v-if="recordsQuery.status.value === 'success' && records">
        <dl class="stats vx-results" aria-label="学习概览">
          <div><dt>{{ progressLabel }}</dt><dd><template v-if="courseProgress"><i class="progress-ring" aria-hidden="true" :style="{ '--fill': currentCourse!.progress.percent + '%' }"></i><b>{{ courseProgress.completed }}</b>/{{ courseProgress.total }}</template><span v-else class="stat-note">未配置</span></dd></div>
          <template v-if="selfStudy">
            <div><dt>已通过自测</dt><dd><b v-if="practiceQuery.status.value === 'success'">{{ passedCount }}</b><span v-else class="stat-note">待读取</span></dd></div>
            <div><dt>待完成自测</dt><dd><b v-if="practiceQuery.status.value === 'success'">{{ practices.length - passedCount }}</b><span v-else class="stat-note">待读取</span></dd></div>
          </template>
          <template v-else>
            <div><dt>已完成实验</dt><dd><b>{{ records.summary.completedLabCount ?? 0 }}</b><small>个</small></dd></div>
            <div><dt>已发布评价</dt><dd><b>{{ records.summary.publishedFeedbackCount ?? 0 }}</b><small>份</small></dd></div>
          </template>
        </dl>
        <section v-if="selfStudy && nextPractice" class="records-next" aria-label="下一步">
          <div><span>下一步</span><strong>{{ nextPractice.task.title }}</strong><p>{{ nextPractice.task.description }}</p></div>
          <RouterLink class="button primary" :to="{ name: 'student-workspace', params: { id: nextPractice.task.id } }">去练习</RouterLink>
        </section>
        <section v-else-if="!selfStudy && recommendation" class="records-next" aria-label="下一步">
          <div><span>下一步</span><strong>{{ recommendation.title }}</strong><p>{{ recommendation.reason }}</p></div>
          <RouterLink v-if="recommendationLink" class="button primary" :to="recommendationLink">{{ recommendationLabel }}</RouterLink>
        </section>
        <StudentActivityPanel v-if="activityOfferingId !== ''" :offering-id="activityOfferingId" :active="active" />
        <section v-if="selfStudy" class="col knowledge" aria-labelledby="practice-title">
          <div class="col-head"><h2 id="practice-title">自测练习</h2><span v-if="practices.length" class="meta">{{ passedCount }} / {{ practices.length }} 项已通过</span></div>
          <p class="mastery-note">自测结果对应每道题当前保存的版本。</p>
          <ApiState :status="practiceQuery.status.value" :error="practiceQuery.error.value" @retry="practiceQuery.load" />
          <p v-if="practiceQuery.status.value === 'success' && !practices.length" class="col-empty">本课程暂未配置自动检查练习。</p>
          <p v-if="practices.length && !checksEnabled" class="col-empty">自动检查服务当前不可用。可以查看已有自测结果和课程讲义。</p>
          <p v-if="checking" class="col-empty">有自测正在运行。<button class="button secondary" type="button" @click="practiceQuery.load">刷新检查结果</button></p>
          <ul v-if="practices.length" class="kp-list">
            <li v-for="item in practices" :key="item.task.id" class="kp">
              <RouterLink :to="{ name: 'student-workspace', params: { id: item.task.id } }">{{ item.task.title }}</RouterLink>
              <span class="meta"> · {{ item.passed ? '已通过自测' : item.check?.status === 'completed' ? '需要再练' : item.check?.status === 'error' ? '检查未完成' : item.check ? '检查中' : '当前版本未检查' }}</span>
              <RouterLink v-if="item.task.chapterId" :to="{ name: 'chapter', params: { offeringId: item.task.offeringId, chapterId: item.task.chapterId } }"> · 查看章节</RouterLink>
            </li>
          </ul>
        </section>

        <details v-if="!selfStudy || records.summary.publishedFeedbackCount > 0" class="col feedback vx-feedback records-disclosure" open>
          <summary class="records-disclosure-head">
            <h2 id="feedback-title">评价历史</h2>
            <span class="meta">{{ records.feedbackPage.total }} 份</span>
          </summary>
          <div class="records-disclosure-body" aria-labelledby="feedback-title">
            <p v-if="!feedbackItems.length" class="col-empty">还没有已发布的评价。</p>
            <template v-else>
              <ul class="fb-rows">
                <li v-for="item in feedbackItems" :key="item.id">
                  <RouterLink class="fb-row" :class="{ 'is-recent': item.id === records.recentFeedback?.id }" :to="{ name: 'student-assignment', params: { id: item.assignmentId }, query: { feedbackId: item.id } }">
                    <span class="fb-score">
                      {{ item.score }}<small>/{{ item.maxScore }}</small>
                      <span v-if="item.maxScore > 0" class="score-track" aria-hidden="true"><i :style="{ width: (100 * item.score / item.maxScore) + '%' }" /></span>
                    </span>
                    <div class="fb-main">
                      <b>{{ item.assignmentTitle }}</b>
                      <span class="meta">{{ item.teacher.displayName }} · {{ formatTime(item.publishedAt) }}</span>
                      <p class="fb-comment">{{ item.comment }}</p>
                    </div>
                  </RouterLink>
                </li>
              </ul>
              <UiPager :page="page" :total="totalPages" label="评价历史分页" :meta="`第 ${page} / ${totalPages} 页`" @update:page="goToPage" />
            </template>
          </div>
        </details>

        <section v-if="!selfStudy || (records.summary.publishedFeedbackCount > 0 && knowledge.length > 0)" class="knowledge-panel" aria-labelledby="knowledge-title">
          <header class="knowledge-head">
            <h2 id="knowledge-title">知识点</h2>
            <RouterLink :to="{ name: 'student-evidence', query: { returnOfferingId: selectedCourseId } }">查看判题证据 →</RouterLink>
          </header>
          <p v-if="!knowledge.length" class="col-empty">这门课还没有设置知识点。</p>
          <template v-else>
            <div class="mastery-overview" role="group" aria-label="知识点掌握概览">
              <div class="mastery-bar">
                <button v-for="segment in masterySegments" :key="segment.state" type="button"
                  :data-state="segment.state" :style="{ flexGrow: segment.count }"
                  :aria-label="segment.label + '，' + segment.count + ' 个知识点'" :title="segment.label + ' · ' + segment.count"
                  :aria-pressed="activeFilter === segment.state" aria-controls="point-list" @click="chosenFilter = segment.state"></button>
              </div>
              <div class="mastery-legend">
                <button type="button" :aria-pressed="activeFilter === 'all'" aria-controls="point-list" @click="chosenFilter = 'all'">全部</button>
                <button v-for="segment in masterySegments" :key="segment.state" type="button" :aria-pressed="activeFilter === segment.state"
                  :data-state="segment.state" aria-controls="point-list" @click="chosenFilter = segment.state">
                  <i aria-hidden="true"></i>{{ segment.label }}<b>{{ segment.count }}</b>
                </button>
              </div>
            </div>
            <ul id="point-list" class="point-list" aria-label="知识点列表">
              <li v-for="row in pointRows" :key="row.item.knowledgePointId" class="point-row">
                <component :is="row.expandable ? 'details' : 'div'" class="point-detail">
                  <component :is="row.expandable ? 'summary' : 'div'" class="point-heading">
                    <span class="point-state" :data-state="row.item.assessmentState">{{ ASSESSMENT_LABELS[row.item.assessmentState] }}</span>
                    <b>{{ row.item.title }}</b>
                    <span class="point-count" :title="row.item.ruleVersion + ' · ' + formatTime(row.item.asOf) + ' 计算'">
                      {{ row.item.evidenceCount }} 条证据
                      <small v-if="row.item.freshness === 'stale'" aria-label="最近证据已超过 90 天">90天+</small>
                    </span>
                  </component>
                  <div v-if="row.expandable" class="kp-body">
                    <p v-if="row.explanation">{{ row.explanation }}</p>
                    <p v-if="row.reason">{{ row.reason }}</p>
                    <ul v-if="row.item.evidence.length" class="kp-evidence">
                      <li v-for="evidence in row.item.evidence" :key="evidence.id">
                        <span class="kres" :data-result="evidence.result">{{ RESULT_LABELS[evidence.result] }}</span>
                        <RouterLink :to="{ name: 'student-assignment', params: { id: evidence.assignmentId }, query: { feedbackId: evidence.feedbackId } }">{{ evidence.assignmentTitle }}</RouterLink>
                        <span class="meta">{{ formatTime(evidence.occurredAt) }}<template v-if="evidence.note"> · {{ evidence.note }}</template></span>
                      </li>
                    </ul>
                  </div>
                </component>
                <RouterLink v-if="row.action" class="point-action" :class="{ primary: row.action.primary }"
                  :to="row.action.to" :aria-label="row.action.label + '：' + row.item.title">{{ row.action.label }}</RouterLink>
              </li>
            </ul>
          </template>
        </section>
      </template>
    </template>
  </div>
</template>

<style scoped>
.records-next {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--space-3) var(--space-4);
  padding: var(--space-4);
  margin-bottom: var(--space-4);
  background: var(--accent-subtle);
  border-radius: var(--radius-panel);
}
.records-next div { flex: 1 1 18rem; min-width: 0; overflow-wrap: anywhere; }
.records-next span { margin-right: var(--space-3); color: var(--blue-text); font-size: var(--fs-meta); }
.records-next strong { font-size: var(--fs-body); }
.records-next p { margin: var(--space-1) 0 0; font-size: var(--fs-meta); color: var(--muted); line-height: var(--lh-body); }
</style>
