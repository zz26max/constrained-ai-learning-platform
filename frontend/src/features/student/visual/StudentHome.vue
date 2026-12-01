<script setup lang="ts">
import IntegratedTaskStatus from './CraftTaskState.vue'
import {taskContentTone} from './content-presentation'
import {chapterEntry} from './refinement'

import { computed, ref, watch, onMounted, onUnmounted } from 'vue'
import { useServerClock } from '../../dashboard/use-server-clock'
import { RouterLink, type RouteLocationRaw } from 'vue-router'
import { coursesApi } from '../../../api'
import { useStudentHome } from '../../../features/dashboard/use-student-home'
import { taskAction, deadlineLabel, canEnterWorkspace } from '../../../features/assignments/task-presentation'
import { isSelfStudyCourse, nextSelfStudyPractice, useSelfStudyPractices } from '../../assignments/self-study-practices'
import type { AssignmentDetailDTO } from '../../../api/assignments'
import { formatTime } from '../../../features/courses/format'

import ApiState from '../../../components/ApiState.vue'
import ActionNotice from '../../../components/ActionNotice.vue'
import AppIcon from '../../../components/AppIcon.vue'
import CourseProgress from '../../../components/CourseProgress.vue'
import UiButton from '../../../components/ui/UiButton.vue'
import { usePageQuery } from '../../../features/courses/use-page-query'
import { chapterOverview } from '../../../features/dashboard/bplus-presentation'
import { useAuthStore } from '../../../stores/auth'
import CourseCover from './CourseCover.vue'
import { useAiScope } from '../../ai/use-ai-scope'
import { onTablistKeydown } from '../../../components/tabs'

const auth = useAuthStore()
useAiScope(() => ({ scopeRef: { scopeType: 'studentHome' }, title: '学习首页', description: '根据当前可见课程、待办及截止时间建议学习安排；不代办、不评分或推断掌握程度。' }))
const home = useStudentHome({ includeSelfStudy: false })
const { query, tasksQuery, target, nextTask, recentTasks, recentCourse, excerpt } = home
const selfStudyCourse = computed(() => tasksQuery.data.value?.classes.find(isSelfStudyCourse))
const hasClassroom = computed(() => tasksQuery.data.value?.classes.some(course => !isSelfStudyCourse(course)))
const checksEnabled = computed(() => auth.config?.features.serverChecks === true)
const practiceQuery = useSelfStudyPractices(() => !nextTask.value ? selfStudyCourse.value?.offeringId : undefined)
const { practices, passedCount, checking } = practiceQuery
const nextPractice = computed(() => checksEnabled.value ? nextSelfStudyPractice(practices.value) : undefined)
const allPracticesPassed = computed(() => practices.value.length > 0 && passedCount.value === practices.value.length)
const now = useServerClock(computed(() => query.data.value?.serverTime))
let boundaryRefreshPending = false
watch(tasksQuery.status, status => {
  if (status === 'success' && boundaryRefreshPending) {
    boundaryRefreshPending = false
    void tasksQuery.load()
  }
})
watch(now, (current, previous) => {
  const crossedBoundary = tasksQuery.data.value?.actionable.some(task =>
    [task.dueAt, task.lateUntil].some(value => {
      const boundary = value ? Date.parse(value) : NaN
      return previous < boundary && current >= boundary
    }))
  if (!crossedBoundary) return
  if (tasksQuery.status.value === 'loading') boundaryRefreshPending = true
  else void tasksQuery.load()
})
function refreshOnReturn() {
  if (document.visibilityState !== 'visible') return
  if (query.status.value !== 'loading') void query.load()
  if (tasksQuery.status.value !== 'loading') void tasksQuery.load()
  if (selfStudyCourse.value && !nextTask.value && practiceQuery.status.value !== 'loading') void practiceQuery.load()
}
onMounted(() => document.addEventListener('visibilitychange', refreshOnReturn))
onUnmounted(() => document.removeEventListener('visibilitychange', refreshOnReturn))
const selectedCourse = computed(() => selfStudyCourse.value ?? recentCourse.value ?? tasksQuery.data.value?.classes[0])
const recentCourses = computed(() => (tasksQuery.data.value?.classes ?? [])
  .filter(course => course.status === 'active')
  .slice(0, 4))
const focusCourse = computed(() => nextTask.value ? courseById(nextTask.value.offeringId) : selectedCourse.value)
const hasLearningUpdates = computed(() => !selfStudyCourse.value || hasClassroom.value ||
  Boolean(query.data.value?.recentFeedback || query.data.value?.recentNotice))
const updateTabs = computed(() => [
  ...(!selfStudyCourse.value || hasClassroom.value ? [{ key: 'next', label: '近期任务' }] : []),
  ...(!selfStudyCourse.value || hasClassroom.value || query.data.value?.recentFeedback ? [{ key: 'feedback', label: '最新评价' }] : []),
  ...(query.data.value?.recentNotice ? [{ key: 'notice', label: '近期公告' }] : []),
])
const selectedUpdateTab = ref('next')
const activeUpdateTab = computed(() => updateTabs.value.some(tab => tab.key === selectedUpdateTab.value)
  ? selectedUpdateTab.value : updateTabs.value[0]?.key)
function selectUpdateTab(index: number) {
  const tab = updateTabs.value[index]
  if (tab) selectedUpdateTab.value = tab.key
}
const chaptersQuery = usePageQuery(async signal => {
  const id = selectedCourse.value?.offeringId
  if (!id) throw new Error('没有可读取章节的课程')
  const data = (await coursesApi().listChapters(id, { signal })).data
  if (data.offeringId !== id) throw new Error('章节与当前课程不一致，请重新加载')
  return data
})
watch(() => selectedCourse.value?.offeringId, () => {
  if (selectedCourse.value && chaptersQuery.data.value?.offeringId !== selectedCourse.value.offeringId) void chaptersQuery.load()
}, { immediate: true })
const chapterProgress = computed(() => chapterOverview(chaptersQuery.data.value?.items ?? []))
const chaptersFailed = computed(() => chaptersQuery.status.value === 'error')
const resumeChapter = computed(() => {
  const course = selectedCourse.value
  if (!course || course.status === 'archived' || chaptersQuery.status.value !== 'success' ||
    chaptersQuery.data.value?.offeringId !== course.offeringId) return undefined
  const progress = chapterProgress.value
  return progress.next ?? (progress.allRead
    ? progress.chapters.find(chapter => chapter.id === course.currentChapter?.id) ?? progress.chapters[0]
    : undefined)
})
const bplusCourseAction = computed<{ label: string; to: RouteLocationRaw }>(() => {
  const course = selectedCourse.value
  if (!course) return { label: '查看课程', to: { name: 'courses' } }
  const chapter = resumeChapter.value
  return chapter
    ? { label: chapterEntry(chapter).label, to: { name: 'chapter', params: { offeringId: course.offeringId, chapterId: chapter.id } } }
    : { label: '查看课程', to: { name: 'course', params: { offeringId: course.offeringId } } }
})

function courseById(id: string | null | undefined) {
  return tasksQuery.data.value?.classes.find(c => c.offeringId === id)
}
function taskEntry(task: AssignmentDetailDTO | null | undefined) {
  if (!task) return { name: 'student-assignments' } as const
  return canEnterWorkspace(task, task)
    ? { name: 'student-workspace' as const, params: { id: task.id } }
    : { name: 'student-assignment' as const, params: { id: task.id } }
}

const greeting = computed(() => {
  const serverTime = query.data.value?.serverTime
  if (!serverTime) return '学习首页'
  const hour = Number(new Intl.DateTimeFormat('en-GB', { timeZone: 'Asia/Shanghai', hour: '2-digit', hour12: false }).format(new Date(serverTime)))
  if (!Number.isFinite(hour)) return '学习首页'
  return hour < 11 ? '早上好' : hour < 14 ? '中午好' : hour < 18 ? '下午好' : '晚上好'
})
const displayName = computed(() => auth.identity?.displayName ?? null)

const upcomingTasks = computed(() => recentTasks.value
  .filter(task => !task.overdue && Date.parse(task.dueAt) > now.value)
  .slice(0, 3))

const dueCountdown = computed(() => nextTask.value ? countdown(nextTask.value.dueAt) : null)
type Tone = '' | 'urgent' | 'late'
function countdown(value: string): { label: string; value: string; tone: Tone } {
  const diff = Date.parse(value) - now.value
  if (!Number.isFinite(diff)) return { label: '截止时间', value: '待确认', tone: '' }
  if (diff <= 0) {
    return { label: '已逾期', value: `${Math.max(1, Math.ceil(-diff / 86400000))} 天`, tone: 'late' }
  }
  const days = Math.floor(diff / 86400000)
  const hours = Math.floor((diff % 86400000) / 3600000)
  if (days >= 3) return { label: '距离截止', value: `${days} 天`, tone: '' }
  const minutes = Math.max(1, Math.floor((diff % 3600000) / 60000))
  const text = days > 0 ? `${days} 天 ${hours} 小时` : hours > 0 ? `${hours} 小时 ${minutes} 分` : `${minutes} 分钟`
  return { label: '距离截止', value: text, tone: 'urgent' }
}
const dayFormat = new Intl.DateTimeFormat('zh-CN', { timeZone: 'Asia/Shanghai', month: 'long', day: 'numeric' })
const timeFormat = new Intl.DateTimeFormat('zh-CN', { timeZone: 'Asia/Shanghai', weekday: 'short', hour: '2-digit', minute: '2-digit', hour12: false })
function dueDay(value: string) { return dayFormat.format(new Date(value)) }
function dueWeekdayTime(value: string) { return timeFormat.format(new Date(value)) }
</script>

<template>
  <div class="workspace-page sr-home" data-design="bplus">
    <header class="home-head">
      <div>
        <h1 tabindex="-1">{{ greeting }}<template v-if="displayName">，{{ displayName }}</template></h1>
        <p v-if="query.status.value === 'success' && query.data.value?.termId === null" class="home-note">当前没有进行中的学期</p>
      </div>
    </header>

    <ApiState :status="query.status.value" :error="query.error.value" @retry="query.load" />

    <div v-if="query.status.value === 'success' && query.data.value" class="home" :class="{ 'home--with-aside': hasLearningUpdates }">
      <section class="home-current" :aria-label="nextTask ? '当前任务' : selfStudyCourse ? '个人自学' : '继续学习'">
        <section class="explore-focus" aria-labelledby="explore-focus-title">
          <CourseCover v-if="focusCourse && tasksQuery.status.value === 'success'" :mark="focusCourse.mark" class="focus-cover" />
          <ApiState :status="tasksQuery.status.value" :error="tasksQuery.error.value" @retry="tasksQuery.load" />
          <template v-if="tasksQuery.status.value === 'success'">
            <template v-if="nextTask">
              <div class="focus-top">
                <p class="explore-label">{{ courseById(nextTask.offeringId)?.title ?? '当前任务' }}</p>
                <IntegratedTaskStatus :task="nextTask" :detail="nextTask" :show-deadline="false" :show-permission="nextTask.overdue" />
              </div>
              <h2 id="explore-focus-title" :title="nextTask.title">{{ nextTask.title }}</h2>
              <p v-if="nextTask.title.includes('�')" class="focus-course focus-data-warning">原始标题存在乱码，请联系教师修正。</p>
              <div class="focus-foot">
                <div class="focus-side">
                  <div class="focus-actions">
                    <RouterLink class="button primary" data-home-action="primary" :data-task-id="nextTask.id" :to="taskEntry(nextTask)">{{ taskAction(nextTask, nextTask) }}</RouterLink>
                    <RouterLink :to="{ name: 'student-assignment', params: { id: nextTask.id } }">查看要求</RouterLink>
                  </div>
                </div>
                <div v-if="dueCountdown" class="due" :data-tone="dueCountdown.tone">
                  <span class="due-summary">{{ dueCountdown.label }} <b class="due-value" :class="dueCountdown.tone">{{ dueCountdown.value }}</b></span>
                  <span class="due-date" :title="formatTime(nextTask.dueAt) + '（北京时间）'">{{ dueDay(nextTask.dueAt) }} {{ dueWeekdayTime(nextTask.dueAt) }} 截止</span>
                </div>
              </div>
              <p v-if="tasksQuery.data.value?.unconfirmed" class="focus-unconfirmed" role="status">
                另有 {{ tasksQuery.data.value.unconfirmed }} 项任务状态未能确认，已按可确认结果展示。
                <UiButton variant="quiet" @click="tasksQuery.load">重试</UiButton>
              </p>
            </template>

            <template v-else-if="tasksQuery.data.value?.unconfirmed">
              <h2 id="explore-focus-title">任务状态未能完全确认</h2>
              <p class="focus-empty-text">另有 {{ tasksQuery.data.value.unconfirmed }} 项待办的提交资格未能确认，确认前不假设其可提交或不可提交。</p>
              <div class="focus-actions">
                <UiButton variant="secondary" @click="tasksQuery.load">重试确认</UiButton>
                <RouterLink to="/student/assignments">查看全部待办</RouterLink>
              </div>
              <p v-if="chaptersFailed" class="focus-unconfirmed">章节进度未能确认。<template v-if="chaptersQuery.error.value?.requestId">requestId: {{ chaptersQuery.error.value.requestId }}。 </template><UiButton variant="quiet" @click="chaptersQuery.load">重新加载</UiButton></p>
            </template>

            <template v-else-if="selfStudyCourse">
              <p class="explore-label">{{ selfStudyCourse.title }}</p>
              <ApiState :status="practiceQuery.status.value" :error="practiceQuery.error.value" @retry="practiceQuery.load" />
              <h2 id="explore-focus-title">{{ nextPractice?.task.title ?? (allPracticesPassed ? '已通过全部自测' : '继续课程学习') }}</h2>
              <p v-if="practices.length" class="focus-course">自测已通过 {{ passedCount }} / {{ practices.length }} 项</p>
              <p v-if="checking" class="focus-empty-text" role="status">
                有自测正在运行。<UiButton variant="quiet" @click="practiceQuery.load">刷新结果</UiButton>
              </p>
              <p v-else-if="!checksEnabled && !allPracticesPassed" class="focus-empty-text">自动检查当前不可用，可以先阅读课程。</p>
              <div class="focus-actions">
                <RouterLink v-if="nextPractice" class="button primary" data-home-action="primary" :data-task-id="nextPractice.task.id" :to="{ name: 'student-workspace', params: { id: nextPractice.task.id } }">
                  {{ passedCount ? '做下一题' : '去自测' }}
                </RouterLink>
                <RouterLink v-else class="button primary bplus-course-action" data-home-action="primary" :to="bplusCourseAction.to">
                  {{ allPracticesPassed ? '回课程继续学' : bplusCourseAction.label }}
                </RouterLink>
                <RouterLink v-if="nextPractice?.task.chapterId" :to="{ name: 'chapter', params: { offeringId: selfStudyCourse.offeringId, chapterId: nextPractice.task.chapterId } }">查看本章</RouterLink>
                <RouterLink :to="{ name: 'student-progress', params: { offeringId: selfStudyCourse.offeringId } }">学习记录</RouterLink>
              </div>
            </template>

            <template v-else>
              <h2 id="explore-focus-title">{{ resumeChapter && selectedCourse ? selectedCourse.title : '当前没有可提交的待办' }}</h2>
              <template v-if="resumeChapter && selectedCourse">
                <p class="focus-course">第 {{ resumeChapter.number }} 章 · {{ resumeChapter.title }}</p>
                <CourseProgress :progress="selectedCourse.progress" :title="selectedCourse.title" compact class="focus-progress" />
                <p class="focus-empty-text">当前没有可提交的待办。</p>
              </template>
              <p v-else class="focus-empty-text">已截止任务与历史提交仍可查看。</p>
              <div class="focus-actions">
                <RouterLink class="button primary bplus-course-action" data-home-action="primary" :to="bplusCourseAction.to">{{ bplusCourseAction.label }}</RouterLink>
                <RouterLink to="/student/assignments">查看全部待办</RouterLink>
              </div>
              <p v-if="chaptersFailed" class="focus-unconfirmed">章节进度未能确认，已按课程页入口处理。<template v-if="chaptersQuery.error.value?.requestId">requestId: {{ chaptersQuery.error.value.requestId }}。 </template><UiButton variant="quiet" @click="chaptersQuery.load">重新加载</UiButton></p>
            </template>
          </template>
        </section>
      </section>

      <aside v-if="hasLearningUpdates" class="home-aside" aria-label="学习动态">
        <div class="home-update-tabs" role="tablist" aria-label="学习动态分类" @keydown="onTablistKeydown($event, selectUpdateTab)">
          <button v-for="tab in updateTabs" :id="'home-update-tab-' + tab.key" :key="tab.key" type="button" role="tab"
            :aria-controls="'home-update-panel-' + tab.key" :aria-selected="activeUpdateTab === tab.key"
            :tabindex="activeUpdateTab === tab.key ? 0 : -1" @click="selectedUpdateTab = tab.key">{{ tab.label }}</button>
        </div>
        <section v-if="!selfStudyCourse || hasClassroom" v-show="activeUpdateTab === 'next'" id="home-update-panel-next" class="home-panel" role="tabpanel" aria-labelledby="home-update-tab-next">
          <div v-if="upcomingTasks.length" class="next-list">
            <RouterLink v-for="task in upcomingTasks" :key="task.id" class="next-row" :to="{ name: 'student-assignment', params: { id: task.id } }" :data-task-id="task.id" :data-tone="taskContentTone(task, task)">
              <span class="next-date"><b>{{ dueDay(task.dueAt) }}</b><span>{{ dueWeekdayTime(task.dueAt) }}</span></span>
              <span class="next-main"><b>{{ task.title }}</b><span>{{ courseById(task.offeringId)?.title }}</span></span>
              <span class="next-rel" :data-tone="taskContentTone(task, task)">{{ deadlineLabel(task.dueAt) }}</span>
            </RouterLink>
          </div>
          <p v-else-if="tasksQuery.status.value === 'loading'" class="home-empty" role="status">正在读取近期任务…</p>
          <p v-else-if="tasksQuery.status.value === 'error'" class="home-empty">任务未完整加载，请在上方重试。</p>
          <p v-else class="home-empty">近期没有新的截止。</p>
          <RouterLink class="home-panel-link" to="/student/assignments">全部任务</RouterLink>
        </section>

        <section v-if="!selfStudyCourse || hasClassroom || query.data.value.recentFeedback" v-show="activeUpdateTab === 'feedback'" id="home-update-panel-feedback" class="home-panel" role="tabpanel" aria-labelledby="home-update-tab-feedback">
          <RouterLink v-if="query.data.value.recentFeedback" class="home-fb" :to="{ name: 'student-assignment', params: { id: query.data.value.recentFeedback.assignmentId }, query: { feedbackId: query.data.value.recentFeedback.id } }">
            <span class="home-fb-score">{{ query.data.value.recentFeedback.score }}<small>/{{ query.data.value.recentFeedback.maxScore }}</small></span>
            <span class="home-fb-main">
              <b>{{ query.data.value.recentFeedback.assignmentTitle }}</b>
              <span class="home-fb-meta">{{ courseById(query.data.value.recentFeedback.offeringId)?.title }} · {{ formatTime(query.data.value.recentFeedback.publishedAt) }}</span>
              <span class="home-fb-comment">{{ excerpt(query.data.value.recentFeedback.comment, 120) }}</span>
            </span>
          </RouterLink>
          <p v-else class="home-empty">还没有已发布的评价。教师发布后会在这里显示。</p>
          <RouterLink v-if="query.data.value.recentFeedback" class="home-panel-link" :to="{ name: 'student-progress', params: { offeringId: query.data.value.recentFeedback.offeringId } }">学习记录</RouterLink>
        </section>
        <section v-if="query.data.value.recentNotice" v-show="activeUpdateTab === 'notice'" id="home-update-panel-notice" class="home-panel" role="tabpanel" aria-labelledby="home-update-tab-notice">
          <button v-if="target.canOpen(query.data.value.recentNotice.target)" type="button" class="home-notice-link" @click="target.open(query.data.value.recentNotice.target)">
            {{ query.data.value.recentNotice.title }}
          </button>
          <RouterLink v-else class="home-notice-link" to="/student/messages">{{ query.data.value.recentNotice.title }}</RouterLink>
          <p class="home-fb-meta">
            {{ query.data.value.recentNotice.sender?.displayName ?? '系统' }} · {{ formatTime(query.data.value.recentNotice.createdAt) }}
          </p>
          <ActionNotice :error="target.error.value" :message="null" />
          <RouterLink class="home-panel-link" to="/student/messages">消息通知</RouterLink>
        </section>
      </aside>

      <section v-if="tasksQuery.status.value === 'success'" class="home-courses" aria-labelledby="home-courses-title">
        <header class="sec-head"><h2 id="home-courses-title">我的课程</h2><RouterLink to="/course">全部课程</RouterLink></header>
        <ul v-if="recentCourses.length" class="home-course-list">
          <li v-for="course in recentCourses" :key="course.offeringId">
            <RouterLink class="home-course-row" :to="{ name: 'course', params: { offeringId: course.offeringId } }">
              <CourseCover :mark="course.mark" thumbnail />
              <span class="home-course-info">
                <strong>{{ course.title }}</strong>
                <small>{{ course.currentChapter ? '第 ' + course.currentChapter.number + ' 章 · ' + course.currentChapter.title : course.groupName }}</small>
              </span>
              <CourseProgress :progress="course.progress" :title="course.title" compact />
              <AppIcon name="arrowRight" :size="17" />
            </RouterLink>
          </li>
        </ul>
        <p v-else class="home-empty">当前没有进行中的课程。</p>
      </section>
    </div>
  </div>
</template>

<style scoped>
.sr-home { container-type: inline-size; }
.home-head { margin-bottom: var(--space-5); }
.home-head h1 { font-weight: 650; line-height: var(--lh-tight); }
.home-note { margin: var(--space-2) 0 0; color: var(--muted); font-size: var(--fs-meta); }
.home { display: grid; align-items: start; gap: var(--space-5); }
.home-current, .home-courses, .home-aside { min-width: 0; }
.home-aside {
  display: grid;
  border: 1px solid var(--line);
  border-radius: var(--radius-panel);
  background: var(--surface);
}
.sec-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-2);
  margin-bottom: var(--space-2);
}
.sec-head h2 { margin: 0; font-size: 16px; font-weight: 650; }
.sec-head a { color: var(--accent); font-size: var(--fs-micro); white-space: nowrap; }
.sec-head a:hover { text-decoration: underline; text-underline-offset: 3px; }

.explore-focus {
  position: relative;
  isolation: isolate;
  padding: var(--space-5);
  border: 1px solid var(--line);
  border-radius: var(--radius-hero);
  background: var(--surface);
}
.focus-cover {
  position: absolute;
  z-index: -1;
  inset-block: 0;
  inset-inline-end: 0;
  width: 40%;
  aspect-ratio: auto;
  border-radius: 0 var(--radius-hero) var(--radius-hero) 0;
  mask-image: linear-gradient(to right, transparent, black);
  opacity: .66;
  pointer-events: none;
}
.focus-top {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-2);
}
.explore-label { margin: 0 0 var(--space-1); color: var(--accent); font-size: var(--fs-meta); }
.explore-focus h2 {
  margin: 0;
  color: var(--ink);
  font-size: var(--fs-h2);
  font-weight: 650;
  line-height: var(--lh-tight);
  overflow-wrap: anywhere;
}
.focus-course, .focus-empty-text {
  margin: var(--space-2) 0 0;
  color: var(--muted);
  font-size: var(--fs-meta);
  overflow-wrap: anywhere;
}
.focus-data-warning { color: var(--red); }
.focus-progress { max-width: 250px; margin-top: var(--space-3); }
.focus-foot {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-end;
  justify-content: space-between;
  gap: var(--space-3);
  margin-top: var(--space-3);
  padding-top: var(--space-3);
  border-top: 1px solid var(--line);
}
.focus-side { display: grid; gap: var(--space-2); min-width: 0; }
.focus-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--space-2) var(--space-3);
  margin-top: var(--space-3);
}
.focus-foot .focus-actions { margin: 0; }
.focus-actions > a:not(.button) { color: var(--accent); font-size: var(--fs-meta); }
.focus-actions > a:not(.button):hover { text-decoration: underline; text-underline-offset: 3px; }
.due {
  display: grid;
  gap: var(--space-1);
  justify-items: start;
  font-variant-numeric: tabular-nums;
}
.due-date { color: var(--muted); font-size: var(--fs-micro); }
.due-summary { font-size: var(--fs-control); line-height: var(--lh-tight); }
.due-value { font-size: var(--fs-control); font-weight: 650; line-height: var(--lh-tight); }
.due-value.urgent, .due-value.late { color: var(--orange); }
.focus-unconfirmed {
  margin: var(--space-3) 0 0;
  padding-top: var(--space-2);
  border-top: 1px solid var(--line);
  color: var(--muted);
  font-size: var(--fs-meta);
}
.explore-focus :deep(.vc-task-state) { font-size: var(--fs-meta); }
.explore-focus :deep(.vc-process) { color: var(--accent); font-weight: 600; }
.explore-focus :deep(.vc-permission) { color: var(--muted); }
.explore-focus :deep(.vc-permission.is-late) { color: var(--orange); }

.home-panel {
  display: grid;
  gap: var(--space-1);
  padding: var(--space-4);
}
.home-update-tabs {
  display: flex;
  gap: var(--space-3);
  padding-inline: var(--space-4);
  border-bottom: 1px solid var(--line);
}
.home-update-tabs button {
  position: relative;
  flex: 1;
  min-width: 0;
  min-height: var(--min-touch);
  padding: var(--space-2) 0;
  border: 0;
  background: transparent;
  color: var(--muted);
  font-size: var(--fs-meta);
  white-space: nowrap;
}
.home-update-tabs button[aria-selected="true"] { color: var(--accent); font-weight: 650; }
.home-update-tabs button[aria-selected="true"]::after {
  content: '';
  position: absolute;
  inset: auto 0 -1px;
  height: 2px;
  background: var(--accent);
}
.home-update-tabs button:focus-visible { outline: 2px solid var(--focus-ring); outline-offset: -2px; }
.home-panel-link { justify-self: end; padding-top: var(--space-2); color: var(--accent); font-size: var(--fs-meta); }
.home-panel-link:hover { text-decoration: underline; }
.next-list { display: grid; }
.next-row {
  display: grid;
  grid-template-columns: 72px minmax(0, 1fr);
  gap: var(--space-1) var(--space-2);
  min-height: var(--min-touch);
  padding: var(--space-2) 0;
  border-bottom: 1px solid var(--line);
  color: var(--ink);
}
.next-row:last-child { border-bottom: 0; }
.next-row:hover .next-main b, .home-fb:hover .home-fb-main b { text-decoration: underline; }
.next-date, .next-main { display: grid; min-width: 0; align-content: start; }
.next-date { font-variant-numeric: tabular-nums; }
.next-row b { color: var(--ink); font-size: var(--fs-meta); font-weight: 600; overflow-wrap: anywhere; }
.next-date, .next-main span, .next-rel { color: var(--muted); font-size: var(--fs-micro); }
.next-rel { grid-column: 2; }
.next-rel[data-tone="soon"] { color: var(--accent); font-weight: 600; }
.next-rel[data-tone="overdue"] { color: var(--orange); font-weight: 600; }
.home-fb {
  display: grid;
  grid-template-columns: auto minmax(0, 1fr);
  gap: var(--space-3);
  align-items: start;
  padding-top: var(--space-2);
  color: var(--ink);
}
.home-fb-score { font-size: var(--fs-h2); font-weight: 650; font-variant-numeric: tabular-nums; }
.home-fb-score small { color: var(--muted); font-size: var(--fs-micro); font-weight: 400; }
.home-fb-main { display: grid; gap: var(--space-1); min-width: 0; overflow-wrap: anywhere; }
.home-fb-main b { font-size: var(--fs-meta); font-weight: 600; }
.home-fb-meta, .home-fb-comment, .home-empty { margin: 0; color: var(--muted); font-size: var(--fs-micro); }
.home-fb-comment {
  display: -webkit-box;
  overflow: hidden;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 2;
}
.home-notice-link {
  display: flex;
  align-items: center;
  min-height: var(--min-touch);
  padding: 0;
  border: 0;
  background: transparent;
  color: var(--ink);
  text-align: start;
  font-size: var(--fs-meta);
  font-weight: 600;
  overflow-wrap: anywhere;
}
.home-notice-link:hover { color: var(--accent); text-decoration: underline; }

.home-course-list { display: grid; margin: 0; padding: 0; list-style: none; }
.home-course-list li { border-top: 1px solid var(--line); }
.home-course-row {
  display: grid;
  grid-template-columns: 52px minmax(0, 1fr) minmax(68px, 26%) auto;
  align-items: center;
  gap: var(--space-2) var(--space-3);
  min-height: 60px;
  padding: var(--space-2) 0;
  color: var(--ink);
}
.home-course-row:hover { color: var(--accent); }
.home-course-info { display: grid; min-width: 0; overflow-wrap: anywhere; }
.home-course-info strong { font-size: var(--fs-control); font-weight: 600; }
.home-course-info small { color: var(--muted); font-size: var(--fs-micro); }

@container (min-width: 880px) {
  .home--with-aside { grid-template-columns: minmax(0, 7fr) minmax(0, 3fr); column-gap: var(--space-6); }
  .home-current { grid-column: 1; grid-row: 1; }
  .home-courses { grid-column: 1; grid-row: 2; }
  .home-aside { grid-column: 2; grid-row: 1 / span 2; }
  .due { justify-items: end; text-align: end; }
}
@container (max-width: 480px) {
  .explore-focus { padding: var(--space-4); }
  .focus-cover { width: 34%; opacity: .45; }
  .focus-cover :deep(svg) { width: 32px; height: 32px; }
  .home-course-row { grid-template-columns: 52px minmax(0, 1fr) auto; }
  .home-course-row :deep(.compact-course-progress) { grid-column: 2; grid-row: 2; }
  .home-course-row > svg { grid-column: 3; grid-row: 1 / span 2; }
}
</style>
