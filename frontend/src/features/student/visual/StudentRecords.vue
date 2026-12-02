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
import { evidenceQuery as evidenceQueryOf, latestEvidence as latestOf, reviewTarget as reviewTargetOf, selectNeedsPractice } from '../records-analysis'
import { targetRoute } from '../../../features/notifications/target-route'
import { useAiScope } from '../../ai/use-ai-scope'
import { recordsViewOf } from '../records-navigation'
import { useRecordsTabQuery } from '../use-records-tab-query'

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
const FRESHNESS_LABELS: Record<KnowledgeAssessment['freshness'], string> = {
  fresh: '证据较新',
  stale: '证据超过 90 天',
  none: '暂无证据',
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
const feedbackExpanded = ref(page.value > 1)
watch(page, value => { if (value > 1) feedbackExpanded.value = true })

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
const restricted = computed(() => {
  const kind = recordsQuery.error.value?.kind
  return recordsQuery.status.value === 'error' && (kind === 'forbidden' || kind === 'not-found')
})
const knowledge = computed(() => [...(records.value?.knowledgeEvidence ?? [])]
  .sort((a, b) => STATE_ORDER.indexOf(a.assessmentState) - STATE_ORDER.indexOf(b.assessmentState)))
const OVERVIEW_ORDER: KnowledgeAssessment['assessmentState'][] = ['basically_mastered', 'learning', 'needs_practice', 'insufficient_evidence']
const masteryLegend = computed(() => OVERVIEW_ORDER.map(state => ({
  state,
  label: ASSESSMENT_LABELS[state],
  count: knowledge.value.filter(item => item.assessmentState === state).length,
})))
const masterySegments = computed(() => masteryLegend.value.filter(segment => segment.count > 0))
  const needsPractice = computed(() => selectNeedsPractice(knowledge.value))
const recommendationPoint = computed(() => needsPractice.value.find(item =>
  item.knowledgePointId === records.value?.nextRecommendation?.knowledgePointId))
  const latestEvidence = (item: KnowledgeAssessment) => latestOf(item)
  const evidenceLink = (item: KnowledgeAssessment) => {
    const query = evidenceQueryOf(item, selectedCourseId.value)
    return query === null ? null : { name: 'student-evidence', query }
  }
  const reviewLink = (item: KnowledgeAssessment) => {
    const target = reviewTargetOf(item)
    return target === null
      ? null
      : { name: 'student-assignment', params: { id: target.assignmentId }, query: { feedbackId: target.feedbackId } }
  }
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
            <div><dt>待巩固知识点</dt><dd><template v-if="records.summary.needsPracticeCount !== null"><b>{{ records.summary.needsPracticeCount }}</b></template><span v-else class="stat-note">暂无统计</span></dd></div>
          </template>
        </dl>
        <figure v-if="!selfStudy && knowledge.length" class="mastery-overview" aria-label="知识点掌握概览">
          <figcaption>知识点分布</figcaption>
          <div class="mastery-bar" aria-hidden="true">
            <span v-for="segment in masterySegments" :key="segment.state" :data-state="segment.state" :style="{ flexGrow: segment.count }"></span>
          </div>
          <ul class="mastery-legend">
            <li v-for="segment in masterySegments" :key="segment.state" :data-state="segment.state"><i :data-state="segment.state" aria-hidden="true"></i>{{ segment.label }}<b>{{ segment.count }}</b></li>
          </ul>
        </figure>

        <section v-if="selfStudy" class="col knowledge" aria-labelledby="practice-title">
          <div class="col-head"><h2 id="practice-title">自测练习</h2><span v-if="practices.length" class="meta">{{ passedCount }} / {{ practices.length }} 项已通过</span></div>
          <p class="mastery-note">自测结果对应每道题当前保存的版本。</p>
          <ApiState :status="practiceQuery.status.value" :error="practiceQuery.error.value" @retry="practiceQuery.load" />
          <p v-if="practiceQuery.status.value === 'success' && !practices.length" class="col-empty">本课程暂未配置自动检查练习。</p>
          <p v-if="practices.length && !checksEnabled" class="col-empty">自动检查服务当前不可用。可以查看已有自测结果和课程讲义。</p>
          <p v-if="checking" class="col-empty">有自测正在运行。<button class="button secondary" type="button" @click="practiceQuery.load">刷新检查结果</button></p>
          <div v-if="nextPractice" class="reco">
            <div class="reco-main"><p class="eyebrow">下一步</p><h3>{{ nextPractice.task.title }}</h3><p>{{ nextPractice.task.description }}</p></div>
            <RouterLink class="button primary" :to="{ name: 'student-workspace', params: { id: nextPractice.task.id } }">去练习</RouterLink>
          </div>
          <ul v-if="practices.length" class="kp-list">
            <li v-for="item in practices" :key="item.task.id" class="kp">
              <RouterLink :to="{ name: 'student-workspace', params: { id: item.task.id } }">{{ item.task.title }}</RouterLink>
              <span class="meta"> · {{ item.passed ? '已通过自测' : item.check?.status === 'completed' ? '需要再练' : item.check?.status === 'error' ? '检查未完成' : item.check ? '检查中' : '当前版本未检查' }}</span>
              <RouterLink v-if="item.task.chapterId" :to="{ name: 'chapter', params: { offeringId: item.task.offeringId, chapterId: item.task.chapterId } }"> · 查看章节</RouterLink>
            </li>
          </ul>
        </section>

        <section v-else-if="records.nextRecommendation && !recommendationPoint" class="reco" aria-labelledby="reco-title">
          <div class="reco-main">
            <p class="eyebrow">下一步</p>
            <h2 id="reco-title">{{ records.nextRecommendation.title }}</h2>
            <p>{{ records.nextRecommendation.reason }}</p>
          </div>
          <RouterLink v-if="recommendationLink !== null" class="button primary" :to="recommendationLink">{{ recommendationLabel }}</RouterLink>
        </section>

          <section v-if="!selfStudy && needsPractice.length" class="col knowledge" aria-labelledby="needs-title">
            <div class="col-head">
              <h2 id="needs-title">需要巩固</h2>
            </div>
            <ul class="needs-list">
              <li v-for="item in needsPractice" :key="item.knowledgePointId" class="needs-row">
                <div class="needs-copy">
                  <b>{{ item.title }}</b>
                  <details class="needs-detail">
                    <summary>查看依据</summary>
                    <template v-if="item === recommendationPoint && records.nextRecommendation">
                      <b v-if="records.nextRecommendation.title !== item.title">{{ records.nextRecommendation.title }}</b>
                      <p>{{ records.nextRecommendation.reason }}</p>
                    </template>
                    <p>{{ item.explanation }}</p>
                    <span class="meta">
                      {{ item.evidenceCount }} 条评价 · <template v-if="latestEvidence(item)">最近 {{ formatTime(latestEvidence(item)!.occurredAt) }} · </template>{{ FRESHNESS_LABELS[item.freshness] }}
                    </span>
                  </details>
                </div>
                <div class="needs-actions">
                  <RouterLink v-if="item === recommendationPoint && recommendationLink" class="button primary" :to="recommendationLink">{{ recommendationLabel }}</RouterLink>
                  <RouterLink v-if="reviewLink(item)" class="button secondary" :to="reviewLink(item)!">复盘评价</RouterLink>
                  <RouterLink v-if="evidenceLink(item)" class="button secondary" :to="evidenceLink(item)!">查看判题证据</RouterLink>
                </div>
              </li>
            </ul>
          </section>
          <p v-else-if="!selfStudy && knowledge.length" class="col-empty">目前没有标为「需要练习」的知识点。</p>

        <div v-if="!selfStudy || records.summary.publishedFeedbackCount > 0" class="records-grid">
          <details class="col knowledge records-disclosure">
            <summary class="records-disclosure-head">
              <h2 id="knowledge-title">知识点</h2>
              <span class="meta">{{ knowledge.length }} 个</span>
            </summary>
            <div class="records-disclosure-body" aria-labelledby="knowledge-title">
            <p v-if="!knowledge.length" class="col-empty">这门课还没有设置知识点。</p>
            <template v-else>
                <p class="mastery-note">掌握判断依据教师已发布的知识点评价，自动判题证据不计入该判断，也不代表考试成绩。“证据不足”表示评价信息不足，不代表尚未掌握。</p>
                <p class="mastery-note">规则 {{ knowledge[0]?.ruleVersion }} · {{ formatTime(knowledge[0]!.asOf) }} 计算</p>
              <div class="kp-list">
                <details v-for="item in knowledge" :key="item.knowledgePointId" class="kp">
                  <summary>
                    <span class="kstate" :data-state="item.assessmentState">{{ ASSESSMENT_LABELS[item.assessmentState] }}</span>
                    <b>{{ item.title }}</b>
                    <span class="meta">{{ item.evidenceCount }} 条证据 · {{ FRESHNESS_LABELS[item.freshness] }}</span>
                  </summary>
                  <div class="kp-body">
                    <p>{{ item.explanation }}</p>
                    <ul v-if="item.evidence.length" class="kp-evidence">
                      <li v-for="evidence in item.evidence" :key="evidence.id">
                          <span class="meta">教师评价</span>
                        <span class="kres" :data-result="evidence.result">{{ RESULT_LABELS[evidence.result] }}</span>
                        <RouterLink :to="{ name: 'student-assignment', params: { id: evidence.assignmentId }, query: { feedbackId: evidence.feedbackId } }">{{ evidence.assignmentTitle }}</RouterLink>
                        <span class="meta">{{ formatTime(evidence.occurredAt) }}<template v-if="evidence.note"> · {{ evidence.note }}</template></span>
                      </li>
                    </ul>
                  </div>
                </details>
              </div>
            </template>
            </div>
          </details>

          <details class="col feedback vx-feedback records-disclosure" :open="feedbackExpanded" @toggle="feedbackExpanded = ($event.currentTarget as HTMLDetailsElement).open">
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
                    <span class="fb-score">{{ item.score }}<small>/{{ item.maxScore }}</small></span>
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
        </div>
      </template>
    </template>
  </div>
</template>
