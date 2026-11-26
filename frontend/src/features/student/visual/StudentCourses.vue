<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue'
import { RouterLink } from 'vue-router'
import { coursesApi, type MyCoursesQuery } from '../../../api'
import { useAuthStore } from '../../../stores/auth'
import ApiState from '../../../components/ApiState.vue'
import ActionNotice from '../../../components/ActionNotice.vue'
import AppIcon from '../../../components/AppIcon.vue'
import CourseProgress from '../../../components/CourseProgress.vue'
import UiButton from '../../../components/ui/UiButton.vue'
import UiFilterTabs from '../../../components/ui/UiFilterTabs.vue'
import UiPager from '../../../components/ui/UiPager.vue'
import UiSelect from '../../../components/ui/UiSelect.vue'
import { usePageQuery } from '../../../features/courses/use-page-query'
import { useCourseActions } from '../../../features/courses/use-course-actions'
import type { CourseSummaryDTO } from '../../../api/courses'
import { formatShortTime } from '../../../features/courses/format'
import { allPages } from '../../../api/pagination'
import { byRecentStudy } from '../../../features/assignments/task-presentation'
import { chapterEntry } from './refinement'
import CourseCover from './CourseCover.vue'

const auth = useAuthStore(), api = coursesApi()
const props = withDefaults(defineProps<{ integrated?: boolean }>(), { integrated: true })
type CourseStatus = NonNullable<MyCoursesQuery['status']>
const termId = ref(''), courseStatus = ref<CourseStatus>('active'), page = ref(1)
const search = ref('')
const viewMode = ref<'grid' | 'list'>('grid')
const pageSize = 20
const query = usePageQuery(async signal => {
  const items = await allPages((page, pageSize, signal) => api.listMyCourses({ ...(termId.value ? { termId: termId.value } : {}), status: courseStatus.value, page, pageSize }, { signal }).then(r => r.data), signal)
  return items.sort(byRecentStudy)
})
const termOptions = computed(() => [
  { value: '', label: '当前学期' },
  ...(auth.config?.terms ?? []).map(term => ({ value: term.id, label: term.label })),
])
const statusOptions: readonly { key: CourseStatus; label: string }[] = [
  { key: 'all', label: '全部' },
  { key: 'active', label: '进行中' },
  { key: 'archived', label: '已归档' },
]
function selectStatus(value: string) {
  const status = statusOptions.find(option => option.key === value)
  if (status) courseStatus.value = status.key
}
const keyword = computed(() => search.value.trim().toLocaleLowerCase())
function courseContext(course: CourseSummaryDTO) {
  return [course.groupName, course.teachers.map(teacher => teacher.displayName).join('、'), course.termLabel].filter(Boolean).join(' · ')
}
const filteredCourses = computed(() => {
  const courses = query.data.value ?? []
  return keyword.value ? courses.filter(course =>
    [course.title, course.mark, courseContext(course)].some(value => value.toLocaleLowerCase().includes(keyword.value))) : courses
})
const visibleCourses = computed(() => filteredCourses.value.slice((page.value - 1) * pageSize, page.value * pageSize))
const totalPages = computed(() => Math.max(1, Math.ceil(filteredCourses.value.length / pageSize)))
function goToPage(next: number) { page.value = next }
function setViewMode(next: 'grid' | 'list') {
  if (viewMode.value === next) return
  const update = () => { viewMode.value = next }
  if (!document.startViewTransition || window.matchMedia('(prefers-reduced-motion: reduce)').matches) {
    update()
    return
  }
  document.startViewTransition(async () => {
    update()
    await nextTick()
  })
}
watch([termId, courseStatus, keyword], () => { page.value = 1 })
watch([termId, courseStatus], () => { void query.load() }, { immediate: true })
const actions = useCourseActions(), inviteCode = ref(''), joinDialog = ref<HTMLDialogElement | null>(null), joinTrigger = ref<HTMLButtonElement | null>(null)
function openJoin() { inviteCode.value = ''; actions.clearNotice(); joinDialog.value?.showModal() }
function closeJoin() { joinDialog.value?.close(); inviteCode.value = ''; joinTrigger.value?.focus() }
async function join() {
  if (!inviteCode.value.trim()) return
  const result = await actions.run(token => api.enroll({ inviteCode: inviteCode.value.trim() }, { csrfToken: token }), '')
  if (result) {
    actions.message.value = result.created ? '已加入课程，可以开始阅读。' : '你已加入这门课程。'
    closeJoin(); await query.load()
  }
}
function actionFor(course: CourseSummaryDTO) {
  if (course.status === 'archived' || !course.currentChapter) return '查看课程'
  return props.integrated ? integratedAction(course) : progressAction(course)
}
function learningEntry(course: CourseSummaryDTO) {
  return actionFor(course) !== '查看课程' && course.currentChapter
    ? { name: 'chapter', params: { offeringId: course.offeringId, chapterId: course.currentChapter.id } }
    : { name: 'course', params: { offeringId: course.offeringId } }
}
const chapterActions = usePageQuery(async signal => {
  const result: Record<string, string> = {}; const list = visibleCourses.value; let cursor = 0
  await Promise.all(Array.from({ length: Math.min(6, list.length) }, async () => {
    while (cursor < list.length) {
      signal.throwIfAborted(); const course = list[cursor++]!
      if (course.status === 'archived' || !course.currentChapter) continue
      const data = (await api.listChapters(course.offeringId, { signal })).data
      if (data.offeringId !== course.offeringId) throw new Error('章节与当前课程不一致')
      const chapter = data.items.find(c => c.id === course.currentChapter?.id)
      result[course.offeringId] = chapter && chapterEntry(chapter).allowed ? chapterEntry(chapter).label : '查看课程'
    }
  }))
  return result
})
watch(visibleCourses, () => { if (props.integrated && query.status.value === 'success') void chapterActions.load() })
function integratedAction(course: CourseSummaryDTO) {
  return course.status === 'archived' || !course.currentChapter ? '查看课程' : chapterActions.status.value === 'success' ? chapterActions.data.value?.[course.offeringId] ?? '查看章节' : '查看章节'
}
function progressAction(course: CourseSummaryDTO) {
  if (course.progress.total > 0 && course.progress.completed === course.progress.total) return '复习章节'
  return course.progress.completed === 0 ? '开始学习' : '继续学习'
}
</script>
<template>
  <div class="workspace-page sr-courses">
    <header class="page-head">
      <div>
        <h1 class="page-title" tabindex="-1">我的课程</h1>
        <p v-if="query.status.value === 'success'" class="page-summary">{{ keyword ? '搜索结果' : '课程' }} · {{ filteredCourses.length }} 门</p>
      </div>
      <div class="page-actions"><button ref="joinTrigger" class="button secondary" @click="openJoin">加入课程</button></div>
    </header>
    <div class="course-controls">
      <UiFilterTabs label="课程状态" :items="statusOptions" :model-value="courseStatus" @update:model-value="selectStatus" />
      <div class="course-tools">
        <div class="course-search">
          <AppIcon name="search" :size="17" />
          <input v-model="search" type="search" aria-label="搜索课程" placeholder="搜索课程" />
        </div>
        <UiSelect v-model="termId" :options="termOptions" label="学期" />
        <div class="course-views" role="group" aria-label="课程显示方式">
          <button type="button" aria-label="网格视图" :aria-pressed="viewMode === 'grid'" @click="setViewMode('grid')"><AppIcon name="grid" :size="17" /></button>
          <button type="button" aria-label="列表视图" :aria-pressed="viewMode === 'list'" @click="setViewMode('list')"><AppIcon name="list" :size="18" /></button>
        </div>
      </div>
    </div>
    <p v-if="integrated && chapterActions.status.value === 'error'" class="course-chapter-error" role="alert">
      章节状态未能读取，可查看章节或重试。
      <UiButton variant="quiet" @click="chapterActions.load">重新读取章节状态</UiButton>
    </p>
    <ActionNotice :error="actions.error.value" :message="actions.message.value" />
    <ApiState :status="query.status.value" :error="query.error.value" @retry="query.load" />
    <template v-if="query.status.value === 'success' && query.data.value">
      <section v-if="!filteredCourses.length" class="course-empty">
        <h2>暂无符合条件的课程</h2>
        <p>{{ keyword ? '可以清除搜索，查看当前筛选范围内的课程。' : '调整学期或状态，或用教师提供的邀请码加入课程。' }}</p>
        <UiButton v-if="keyword" variant="secondary" @click="search = ''">清除搜索</UiButton>
      </section>
      <ul v-else class="course-list" :class="'course-list--' + viewMode" aria-label="我的课程">
        <li v-for="course in visibleCourses" :key="course.offeringId" class="course" :style="{ viewTransitionName: `course-${course.offeringId}` }">
          <CourseCover :mark="course.mark" class="course-art" />
          <div class="course-body">
            <div class="course-copy vx-course-copy">
              <h2><RouterLink :to="{ name: 'course', params: { offeringId: course.offeringId } }">{{ course.title }}</RouterLink></h2>
              <p class="course-meta">{{ courseContext(course) }}</p>
              <span v-if="course.status === 'archived'" class="course-archive">已归档</span>
            </div>
            <div class="course-learning-info">
              <CourseProgress :progress="course.progress" :title="course.title" compact />
              <p class="course-chapter">
                <template v-if="course.currentChapter">第 {{ course.currentChapter.number }} 章 · {{ course.currentChapter.title }}</template>
                <template v-else>尚未开始</template>
              </p>
            </div>
            <div class="course-footer">
              <div class="course-state">
                <!-- 课程列表接口的零值可能是默认值。 -->
                <RouterLink v-if="course.pendingAssignmentCount" :to="{ path: '/student/assignments', query: { offering: course.offeringId } }">{{ course.pendingAssignmentCount }} 项待办</RouterLink>
                <RouterLink v-if="course.unreadFeedbackCount" :to="{ name: 'student-progress', params: { offeringId: course.offeringId } }">{{ course.unreadFeedbackCount }} 条未读反馈</RouterLink>
                <span v-if="course.lastStudiedAt">最近学习 {{ formatShortTime(course.lastStudiedAt) }}</span>
              </div>
              <RouterLink class="course-go vx-course-primary" :to="learningEntry(course)" :aria-label="'学习课程：' + course.title">{{ actionFor(course) }} <AppIcon name="arrowRight" :size="15" /></RouterLink>
            </div>
          </div>
        </li>
      </ul>
      <UiPager :page="page" :total="totalPages" label="课程分页" :meta="`第 ${page} / ${totalPages} 页`" @update:page="goToPage" />
    </template>
    <dialog ref="joinDialog" class="workspace-dialog" aria-labelledby="join-title" @cancel="inviteCode = ''" @close="joinTrigger?.focus()"><form @submit.prevent="join"><h2 id="join-title">加入课程</h2><label>课程邀请码<input v-model="inviteCode" autocomplete="off" required :disabled="actions.pending.value" /></label><p class="muted">请输入教师提供的邀请码。无效、过期或撤销的邀请码都会显示为不可用。</p><ActionNotice :error="actions.error.value" :message="null" /><div class="form-actions"><UiButton type="submit" :disabled="actions.pending.value || !inviteCode.trim()">{{ actions.pending.value ? '正在加入…' : '确认加入' }}</UiButton><UiButton variant="secondary" @click="closeJoin">取消</UiButton></div></form></dialog>
  </div>
</template>

<style scoped>
.sr-courses { container-type: inline-size; }
.sr-courses .page-head { margin-bottom: var(--space-4); }
.sr-courses .course-controls {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-3);
  margin-block: var(--space-3) var(--space-4);
  padding-block-end: var(--space-3);
  border-bottom: 1px solid var(--line);
}
.course-controls :deep(.filter-tabs) { flex-wrap: wrap; gap: var(--space-1); margin: 0; padding: 0; }
.course-controls :deep(.filter-tabs button) {
  min-height: var(--min-touch);
  padding-inline: var(--space-3);
  border: 0;
  border-bottom: 2px solid transparent;
  border-radius: 0;
  background: transparent;
  font-size: var(--fs-control);
}
.course-controls :deep(.filter-tabs button[aria-pressed="true"]) {
  border-bottom-color: var(--accent);
  color: var(--ink);
  background: transparent;
}
.course-tools {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--space-2);
  min-width: 0;
}
.course-search { position: relative; flex: 1 1 156px; min-width: 124px; }
.course-search svg {
  position: absolute;
  inset: 14px auto auto var(--space-3);
  color: var(--muted);
  pointer-events: none;
}
.course-search input { width: 100%; padding-inline-start: var(--space-6); }
.course-tools :deep(.ui-select) { flex: 1 1 150px; min-width: 126px; }
.course-tools :deep(.ui-select-label) {
  position: absolute;
  width: 1px;
  height: 1px;
  overflow: hidden;
  clip-path: inset(50%);
}
.course-views {
  display: flex;
  flex: 0 0 auto;
  border: 1px solid var(--line);
  border-radius: var(--radius-control);
  background: var(--surface);
}
.course-views button {
  display: grid;
  place-items: center;
  min-width: var(--min-touch);
  min-height: var(--min-touch);
  padding: 0;
  border: 0;
  border-radius: var(--radius-control);
  color: var(--muted);
  background: transparent;
}
.course-views button[aria-pressed="true"] { color: var(--accent); background: var(--accent-subtle); }
.course-views button { transition: color var(--dur-fast) ease, background-color var(--dur-fast) ease; }
.sr-courses .course-list {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  margin: 0;
  padding: 0;
  list-style: none;
}
.sr-courses .course-list--grid { gap: var(--space-4); }
.course {
  min-width: 0;
  border: 1px solid var(--line);
  border-radius: var(--radius-panel);
  background: var(--surface);
}
.course-list--grid .course { display: flex; flex-direction: column; }
.course-list--grid .course-art { border-radius: var(--radius-panel) var(--radius-panel) 0 0; }
.course-body {
  display: grid;
  flex: 1;
  align-content: start;
  gap: var(--space-3);
  min-width: 0;
  padding: var(--space-3);
}
.course-copy h2 {
  margin: 0;
  font-size: 16px;
  line-height: 1.45;
  overflow-wrap: anywhere;
}
.course-copy a { color: var(--ink); }
.course-copy a:hover { color: var(--accent); text-decoration: underline; }
.course-meta, .course-chapter, .course-state {
  margin: 0;
  color: var(--muted);
  font-size: var(--fs-micro);
  overflow-wrap: anywhere;
}
.course-meta { margin-block-start: var(--space-1); }
.course-learning-info { display: grid; gap: var(--space-1); min-width: 0; }
.course-archive {
  display: inline-block;
  margin-block-start: var(--space-1);
  padding-inline: var(--space-2);
  border-radius: var(--radius-control);
  color: var(--muted);
  background: var(--sunken);
  font-size: var(--fs-micro);
}
.course-footer {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 0 var(--space-2);
  border-top: 1px solid var(--line);
}
.course-state { display: flex; flex-wrap: wrap; gap: var(--space-1) var(--space-2); }
.course-state a { color: var(--accent); text-decoration: underline; text-underline-offset: 3px; }
.course-go {
  display: inline-flex;
  align-items: center;
  gap: var(--space-1);
  min-height: var(--min-touch);
  color: var(--accent);
  font-size: var(--fs-meta);
  font-weight: 600;
}
.course-go:hover { text-decoration: underline; text-underline-offset: 3px; }
.course-list--list { gap: var(--space-2); }
.course-list--list .course {
  display: grid;
  grid-template-columns: 76px minmax(0, 1fr);
  align-items: center;
  padding-inline-start: var(--space-3);
}
.course-list--list .course-art { border-radius: var(--radius-control); }
.course-list--list .course-art :deep(svg) { width: 24px; height: 24px; }
.course-list--list .course-art :deep(.vx-glyph > span) { display: none; }
.course-chapter-error, .course-empty { color: var(--muted); }
.course-chapter-error :deep(button) { margin-inline-start: var(--space-2); }
.course-empty { padding: var(--space-6); border: 1px solid var(--line); border-radius: var(--radius-panel); text-align: center; }

@container (min-width: 540px) {
  .sr-courses .course-list--grid { grid-template-columns: repeat(2, minmax(0, 1fr)); }
}
@container (min-width: 790px) {
  .sr-courses .course-list--grid { grid-template-columns: repeat(3, minmax(0, 1fr)); }
  .course-list--list .course-body { grid-template-columns: minmax(0, 1.4fr) minmax(0, 1fr) minmax(0, 1fr); align-items: center; }
  .course-list--list .course-footer { border: 0; }
}
@container (min-width: 1024px) {
  .sr-courses .course-list--grid { grid-template-columns: repeat(4, minmax(0, 1fr)); }
}
@container (max-width: 539px) {
  .course-tools { width: 100%; }
  .course-search { flex-basis: 100%; }
}
@media (max-width: 767px) {
  .sr-courses .page-head { grid-template-columns: minmax(0, 1fr) auto; }
  .sr-courses .page-head > .page-actions { grid-column: 2; grid-row: 1; margin-top: 0; }
}
</style>
