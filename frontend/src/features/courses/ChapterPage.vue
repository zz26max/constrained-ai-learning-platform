<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, shallowRef, watch } from 'vue'
import { RouterLink, useRoute } from 'vue-router'
import { coursesApi, type ProgressDTO } from '../../api'
import ApiState from '../../components/ApiState.vue'
import ActionNotice from '../../components/ActionNotice.vue'
import AppIcon from '../../components/AppIcon.vue'
import CourseProgress from '../../components/CourseProgress.vue'
import SafeMarkdown from '../../components/SafeMarkdown.vue'
import UiButton from '../../components/ui/UiButton.vue'
import UiNotice from '../../components/ui/UiNotice.vue'
import { usePageQuery } from './use-page-query'
import { useCourseActions } from './use-course-actions'
import { formatShortTime, isUuid, resourceBody, statusLabel } from './format'
import { trackLearningEvent } from '../analytics/reporter'
import TutoringPanel from '../tutoring/TutoringPanel.vue'
import { useAuthStore } from '../../stores/auth'
const route = useRoute(), api = coursesApi(), actions = useCourseActions()
const auth = useAuthStore()
const confirmedProgress = shallowRef<ProgressDTO | null>(null)
const directoryOpen = ref(false)
const toolsOpen = ref(false)
const toolsToggle = ref<HTMLButtonElement | null>(null)
const assistantHeading = ref<HTMLElement | null>(null)
const directoryViewport = ref<HTMLElement | null>(null)
const directoryMoreAbove = ref(false)
const directoryMoreBelow = ref(false)
const activeResourceId = ref<string | null>(null)
const sheetDialog = ref<HTMLDialogElement | null>(null)
const sheetMode = ref<'directory' | 'outline'>('directory')
const assistanceId = ref<string | null>(null)
const query = usePageQuery(async signal => {
  const offeringId = route.params['offeringId'], chapterId = route.params['chapterId']
  if (!isUuid(offeringId) || !isUuid(chapterId)) throw new Error('章节链接无效，请从课程目录重新选择。')
  const [offering, chapter] = await Promise.all([api.getOffering(offeringId, { signal }), api.getChapter(chapterId, { signal })])
  if (chapter.data.offeringId !== offeringId) throw new Error('章节不属于当前课程，请返回课程目录。')
  return { offering: offering.data, chapter: chapter.data }
})
const directory = usePageQuery(async signal => {
  const offeringId = route.params['offeringId']
  if (!isUuid(offeringId)) throw new Error('课程链接无效。')
  const result = (await api.listChapters(offeringId, { signal })).data
  if (result.offeringId !== offeringId) throw new Error('目录与当前课程不一致，请重新加载。')
  return result.items
})
watch([() => route.params['offeringId'], () => auth.identity?.id], ([offeringId]) => {
  directory.clear()
  if (isUuid(offeringId)) void directory.load()
}, { immediate: true })
// 学习事件：章节打开（DEVELOPMENT §8.1 客户端来源）；上报失败静默，不影响阅读。
watch(() => query.data.value, data => {
  if (data) trackLearningEvent({ type: 'chapter_opened', offeringId: data.offering.id, chapterId: data.chapter.id })
})
const readonly = computed(() => query.data.value?.offering.status !== 'active' || !query.data.value.chapter.studentProgress)
const inlineTutorAvailable = computed(() => auth.config?.features.aiTutoring === true && !readonly.value)
const assistance = computed(() => inlineTutorAvailable.value
  ? query.data.value?.chapter.assignments.find(assignment => assignment.id === assistanceId.value)
  : undefined)
const chapters = computed(() => directory.data.value ?? [])
const currentChapterIndex = computed(() => chapters.value.findIndex(chapter => chapter.id === route.params['chapterId']))
const previousChapter = computed(() => currentChapterIndex.value > 0 ? chapters.value[currentChapterIndex.value - 1] : undefined)
const nextChapter = computed(() => currentChapterIndex.value >= 0 && currentChapterIndex.value < chapters.value.length - 1 ? chapters.value[currentChapterIndex.value + 1] : undefined)
const helpAssignment = computed(() => query.data.value?.chapter.assignments[0])
const resources = computed(() => query.data.value?.chapter.resources ?? [])
const activeResourceTitle = computed(() => resources.value.find(resource => resource.id === activeResourceId.value)?.title ?? resources.value[0]?.title ?? '本章资料')
function chapterReadingState(id: string, status: Parameters<typeof statusLabel>[0] | undefined) {
  const chapter = query.data.value?.chapter
  const state = chapter?.id === id ? chapter.studentProgress?.status : status
  return state ? statusLabel(state) : null
}
function directoryStorageKey(): string | null {
  const offeringId = route.params['offeringId']
  return isUuid(offeringId) ? `zhixue.chapter.directory.${offeringId}` : null
}
function updateDirectoryEdges(): void {
  const viewport = directoryViewport.value
  if (!viewport) return
  directoryMoreAbove.value = viewport.scrollTop > 1
  directoryMoreBelow.value = viewport.scrollTop + viewport.clientHeight < viewport.scrollHeight - 1
}
function saveDirectoryPosition(): void {
  const key = directoryStorageKey()
  if (key && directoryViewport.value) sessionStorage.setItem(key, String(Math.round(directoryViewport.value.scrollTop)))
}
function restoreDirectoryPosition(): void {
  const viewport = directoryViewport.value
  const key = directoryStorageKey()
  if (!viewport || !key) return
  const saved = Number(sessionStorage.getItem(key) ?? 0)
  if (Number.isFinite(saved) && saved >= 0) viewport.scrollTop = saved
  const current = viewport.querySelector<HTMLElement>('[aria-current="page"]')
  if (current) {
    const viewportRect = viewport.getBoundingClientRect()
    const currentRect = current.getBoundingClientRect()
    if (currentRect.top < viewportRect.top + 48) viewport.scrollTop += currentRect.top - viewportRect.top - 48
    else if (currentRect.bottom > viewportRect.bottom - 56) viewport.scrollTop += currentRect.bottom - viewportRect.bottom + 56
  }
  updateDirectoryEdges()
  saveDirectoryPosition()
}
function onDirectoryScroll(): void {
  updateDirectoryEdges()
  saveDirectoryPosition()
}
function scrollDirectory(direction: -1 | 1): void {
  const viewport = directoryViewport.value
  if (!viewport) return
  viewport.scrollBy({
    top: direction * viewport.clientHeight * .6,
    behavior: window.matchMedia('(prefers-reduced-motion: reduce)').matches ? 'auto' : 'smooth',
  })
}
watch(() => directory.data.value, async () => {
  await nextTick()
  restoreDirectoryPosition()
})
watch(() => query.data.value?.chapter.id, async () => {
  await nextTick()
  restoreDirectoryPosition()
})
watch(() => route.params['chapterId'], async () => {
  await nextTick()
  restoreDirectoryPosition()
})
async function loadChapter() {
  const path = route.fullPath
  confirmedProgress.value = null
  await query.load()
  if (route.fullPath !== path || query.status.value !== 'success') return
  const data = query.data.value
  if (data && !readonly.value) {
    await actions.run(token => api.recordLearningPosition({ offeringId: data.offering.id, chapterId: data.chapter.id }, { csrfToken: token }), '')
  }
}
watch(() => route.fullPath, () => {
  directoryOpen.value = false
  toolsOpen.value = false
  assistanceId.value = null
  closeSheet()
  actions.clearNotice()
  void loadChapter()
}, { immediate: true })
async function confirmCompleted() {
  const data = query.data.value
  if (!data || readonly.value) return
  const result = await actions.run(token => api.updateChapterProgress(data.chapter.id, { status: 'completed' }, { csrfToken: token }), '已确认阅读完成，进度已由服务器更新。')
  if (result && route.params['chapterId'] === data.chapter.id && route.params['offeringId'] === data.offering.id) {
    confirmedProgress.value = result.courseProgress
    data.chapter.studentProgress = result.studentProgress
  }
}
function goToResource(id: string): void {
  toolsOpen.value = false
  const heading = document.getElementById('resource-' + id)
  heading?.focus({ preventScroll: true })
  heading?.scrollIntoView?.({
    block: 'start',
    behavior: window.matchMedia('(prefers-reduced-motion: reduce)').matches ? 'auto' : 'smooth',
  })
}
let outlineFrame: number | null = null
function updateActiveOutline(): void {
  outlineFrame = null
  const readingLine = window.innerHeight * .2
  let current: string | null = null
  for (const resource of resources.value) {
    const heading = document.getElementById('resource-' + resource.id)
    if (heading && heading.getBoundingClientRect().top <= readingLine) current = resource.id
  }
  activeResourceId.value = current
}
function scheduleOutlineUpdate(): void {
  if (outlineFrame === null) outlineFrame = requestAnimationFrame(updateActiveOutline)
}
watch(resources, async () => {
  activeResourceId.value = null
  await nextTick()
  scheduleOutlineUpdate()
}, { immediate: true })
async function openSheet(mode: 'directory' | 'outline'): Promise<void> {
  sheetMode.value = mode
  await nextTick()
  const dialog = sheetDialog.value
  if (!dialog) return
  if (!dialog.open) dialog.showModal()
  await nextTick()
  const current = dialog.querySelector<HTMLElement>('[aria-current="page"]')
    ?? dialog.querySelector<HTMLElement>('[aria-current="location"]')
  const fallback = dialog.querySelector<HTMLElement>('.lesson-outline-list a, .lesson-sheet-list a')
  const target = current ?? fallback
  target?.scrollIntoView({ block: 'center' })
}
function closeSheet(): void {
  if (sheetDialog.value?.open) sheetDialog.value.close()
}
function onSheetClick(event: MouseEvent): void {
  if (event.target === sheetDialog.value) closeSheet()
}
async function goToResourceFromSheet(id: string): Promise<void> {
  closeSheet()
  await nextTick()
  goToResource(id)
}
let directoryResizeObserver: ResizeObserver | null = null
watch(directoryViewport, viewport => {
  directoryResizeObserver?.disconnect()
  if (viewport) directoryResizeObserver?.observe(viewport)
  updateDirectoryEdges()
})
onMounted(() => {
  window.addEventListener('scroll', scheduleOutlineUpdate, { passive: true })
  window.addEventListener('resize', updateDirectoryEdges)
  directoryResizeObserver = new ResizeObserver(updateDirectoryEdges)
  if (directoryViewport.value) directoryResizeObserver.observe(directoryViewport.value)
  scheduleOutlineUpdate()
})
onBeforeUnmount(() => {
  window.removeEventListener('scroll', scheduleOutlineUpdate)
  window.removeEventListener('resize', updateDirectoryEdges)
  directoryResizeObserver?.disconnect()
  if (outlineFrame !== null) cancelAnimationFrame(outlineFrame)
})
async function openTools(): Promise<void> {
  toolsOpen.value = true
  await nextTick()
  toolsToggle.value?.focus()
}
async function openAssistant(id: string): Promise<void> {
  assistanceId.value = id
  await nextTick()
  assistantHeading.value?.focus()
}
</script>
<template>
  <div class="workspace-page sr-chapter">
    <ApiState :status="query.status.value" :error="query.error.value" @retry="loadChapter" />
    <div v-if="query.status.value === 'success' && query.data.value" class="lesson-layout">
      <nav class="lesson-directory" aria-label="课程章节目录" :data-more-above="directoryMoreAbove || undefined" :data-more-below="directoryMoreBelow || undefined">
        <button type="button" class="lesson-toggle" aria-controls="lesson-directory-content" :aria-expanded="directoryOpen" @click="directoryOpen = !directoryOpen">
          <AppIcon name="book" :size="18" /> 章节目录
        </button>
        <div id="lesson-directory-content" class="lesson-panel-content" :class="{ 'is-open': directoryOpen }">
          <h2>课程目录</h2>
          <div class="lesson-directory-shell">
            <button type="button" class="lesson-directory-arrow is-above" tabindex="-1" aria-hidden="true" aria-label="向上滚动目录" @click="scrollDirectory(-1)"><AppIcon name="arrowRight" :size="14" /></button>
            <div ref="directoryViewport" class="lesson-directory-viewport" @scroll="onDirectoryScroll">
              <ApiState :status="directory.status.value" :error="directory.error.value" @retry="directory.load" />
              <ol v-if="directory.status.value === 'success' && directory.data.value?.length" class="lesson-index">
                <li v-for="chapter in directory.data.value" :key="chapter.id">
                  <RouterLink
                    :to="{ name: 'chapter', params: { offeringId: query.data.value.offering.id, chapterId: chapter.id } }"
                    :aria-current="chapter.id === query.data.value.chapter.id ? 'page' : undefined"
                  >
                    <span class="chapter-index-number">{{ chapter.number }}</span>
                    <span>
                      <strong>{{ chapter.title }}</strong>
                      <small v-if="chapterReadingState(chapter.id, chapter.studentProgress?.status)">{{ chapterReadingState(chapter.id, chapter.studentProgress?.status) }}</small>
                    </span>
                  </RouterLink>
                </li>
              </ol>
              <p v-else-if="directory.status.value === 'success'">暂无已发布章节。</p>
              <RouterLink class="lesson-panel-link" :to="{ name: 'course', params: { offeringId: query.data.value.offering.id } }">课程详情与公告 <AppIcon name="arrowRight" :size="15" /></RouterLink>
            </div>
            <button type="button" class="lesson-directory-arrow is-below" tabindex="-1" aria-hidden="true" aria-label="向下滚动目录" @click="scrollDirectory(1)"><AppIcon name="arrowRight" :size="14" /></button>
          </div>
        </div>
      </nav>

      <div class="lesson-main">
        <header class="lesson-heading">
          <p class="lesson-path">
            <RouterLink :to="{ name: 'course', params: { offeringId: query.data.value.offering.id } }">{{ query.data.value.offering.title }}</RouterLink>
            <span aria-hidden="true">/</span><span>第 {{ query.data.value.chapter.number }} 章</span>
          </p>
          <h1 class="page-title" tabindex="-1">{{ query.data.value.chapter.title }}</h1>
          <p v-if="query.data.value.chapter.summary" class="lesson-summary">{{ query.data.value.chapter.summary }}</p>
          <div class="lesson-reading-actions">
            <span>阅读状态：{{ query.data.value.chapter.studentProgress ? statusLabel(query.data.value.chapter.studentProgress.status) : '未提供' }}</span>
            <button type="button" class="lesson-tools-shortcut" aria-controls="lesson-tools-content" @click="openTools">查看学习工具</button>
            <UiButton
              variant="secondary"
              :disabled="readonly || actions.pending.value || query.data.value.chapter.studentProgress?.status === 'completed'"
              @click="confirmCompleted"
            >{{ query.data.value.chapter.studentProgress?.status === 'completed' ? '已确认阅读' : '确认已阅读' }}</UiButton>
          </div>
        </header>
        <UiNotice v-if="readonly" tone="info">本章节为只读，阅读进度和学习位置不再写入。</UiNotice>
        <ActionNotice :error="actions.error.value" :message="actions.message.value" />
        <article class="reader" aria-label="讲义正文">
          <section v-for="resource in query.data.value.chapter.resources" :key="resource.id" class="res">
            <header class="res-head">
              <h2 :id="'resource-' + resource.id" tabindex="-1">{{ resource.title }}</h2>
              <RouterLink :to="{ name: 'resource', params: { resourceId: resource.id } }">单独阅读 <AppIcon name="arrowRight" :size="15" /></RouterLink>
            </header>
            <SafeMarkdown :content="resourceBody(resource)" />
          </section>
          <p v-if="query.data.value.chapter.resources.length === 0" class="chapter-empty">本章还没有资料，可以先完成章内作业。</p>
          <section v-if="confirmedProgress" class="read-progress">
            <h2>阅读进度</h2>
            <p>已完成 {{ confirmedProgress.completed }}/{{ confirmedProgress.total }} 章</p>
            <CourseProgress :progress="confirmedProgress" :title="query.data.value.offering.title" compact />
            <p>完成确认表示你已阅读本章，不代表知识掌握评价。</p>
          </section>
        </article>
        <footer class="reader-footer">
          <section v-if="helpAssignment" class="reader-help" aria-labelledby="reader-help-title">
            <h2 id="reader-help-title">仍需帮助？</h2>
            <RouterLink class="button primary" :to="{ name: 'student-help-new', params: { id: helpAssignment.id } }">问老师</RouterLink>
          </section>
          <nav class="reader-pagination" aria-label="章节导航">
            <RouterLink v-if="previousChapter" class="reader-page-link" :to="{ name: 'chapter', params: { offeringId: query.data.value.offering.id, chapterId: previousChapter.id } }">
              <small>上一章</small>
              <strong>{{ previousChapter.title }}</strong>
            </RouterLink>
            <RouterLink v-else class="reader-page-link" :to="{ name: 'course', params: { offeringId: query.data.value.offering.id } }">
              <small>课程概览</small>
              <strong>{{ query.data.value.offering.title }}</strong>
            </RouterLink>
            <RouterLink v-if="nextChapter" class="reader-page-link is-next" :to="{ name: 'chapter', params: { offeringId: query.data.value.offering.id, chapterId: nextChapter.id } }">
              <small>下一章</small>
              <strong>{{ nextChapter.title }}</strong>
            </RouterLink>
          </nav>
        </footer>
      </div>

      <div class="lesson-side-rail">
        <aside class="lesson-outline" aria-label="本章资料目录">
          <h2>本章资料</h2>
          <ol class="mini-toc">
            <li v-for="resource in resources" :key="resource.id">
              <a :href="'#resource-' + resource.id" :aria-current="activeResourceId === resource.id ? 'location' : undefined" @click.prevent="goToResource(resource.id)">{{ resource.title }}</a>
            </li>
          </ol>
        </aside>
        <aside class="lesson-support" aria-label="章节学习工具">
        <button ref="toolsToggle" type="button" class="lesson-toggle" aria-controls="lesson-tools-content" :aria-expanded="toolsOpen" @click="toolsOpen = !toolsOpen">
          <AppIcon name="clipboard" :size="18" /> 学习工具
        </button>
        <div id="lesson-tools-content" class="lesson-panel-content" :class="{ 'is-open': toolsOpen }">
          <section v-if="query.data.value.chapter.assignments.length" id="lesson-assistant" class="lesson-support-section">
            <h2 ref="assistantHeading" tabindex="-1">AI 学习助手</h2>
            <template v-if="assistance">
              <p class="lesson-assignment-title">{{ assistance.title }}</p>
              <p><RouterLink :to="{ name: 'student-tutoring', params: { id: assistance.id } }">打开完整辅导页</RouterLink></p>
              <div class="sr-tutoring lesson-inline-tutor">
                <TutoringPanel :key="assistance.id" :assignment-id="assistance.id" :offering-id="query.data.value.offering.id" embedded />
              </div>
            </template>
            <p v-else-if="inlineTutorAvailable">从下方选一项作业，查看辅导。</p>
            <p v-else-if="auth.config?.features.aiTutoring === false">平台当前未开放 AI 辅导。可从作业打开辅导页。</p>
            <p v-else>可从作业的辅导页查看开放状态和记录。</p>
          </section>
          <section class="lesson-support-section">
            <h2>章内作业</h2>
            <p v-if="!query.data.value.chapter.assignments.length">本章没有作业。</p>
            <ul v-else class="lesson-exercises">
              <li v-for="assignment in query.data.value.chapter.assignments" :key="assignment.id">
                <RouterLink :to="{ name: 'student-assignment', params: { id: assignment.id } }">
                  <strong>{{ assignment.title }}</strong>
                  <small>{{ formatShortTime(assignment.dueAt) }} 截止</small>
                </RouterLink>
                <button v-if="inlineTutorAvailable" type="button" class="lesson-tutor-link" :aria-label="'AI 辅导：' + assignment.title" aria-controls="lesson-assistant" :aria-pressed="assistanceId === assignment.id" @click="openAssistant(assignment.id)">AI 辅导</button>
                <RouterLink v-else class="lesson-tutor-link" :aria-label="'AI 辅导：' + assignment.title" :to="{ name: 'student-tutoring', params: { id: assignment.id } }">AI 辅导</RouterLink>
              </li>
            </ul>
          </section>
          <section v-if="query.data.value.chapter.knowledgePoints.length" class="lesson-support-section">
            <h2>本章知识点</h2>
            <ul class="lesson-points"><li v-for="point in query.data.value.chapter.knowledgePoints" :key="point.id">{{ point.title }}</li></ul>
          </section>
        </div>
        </aside>
      </div>

      <nav v-if="resources.length" class="lesson-mobile-bar" aria-label="章节阅读导航">
        <button type="button" data-kubai-trigger @click="openSheet('directory')"><AppIcon name="book" trigger="parent" /><span>章节目录</span></button>
        <button type="button" class="lesson-mobile-current" data-kubai-trigger :title="activeResourceTitle" @click="openSheet('outline')"><AppIcon name="list" trigger="parent" /><span>{{ activeResourceTitle }}</span></button>
      </nav>

      <dialog ref="sheetDialog" class="lesson-sheet" :aria-label="sheetMode === 'directory' ? '章节目录' : '本章资料目录'" @click="onSheetClick" @cancel.prevent="closeSheet">
        <div class="lesson-sheet-panel">
          <div class="lesson-sheet-heading">
            <h2>{{ sheetMode === 'directory' ? '章节目录' : '本章资料' }}</h2>
            <button type="button" data-kubai-trigger :aria-label="sheetMode === 'directory' ? '关闭章节目录' : '关闭资料目录'" @click="closeSheet"><AppIcon name="close" :size="18" trigger="parent" /><span>关闭</span></button>
          </div>
          <ol v-if="sheetMode === 'directory'" class="lesson-sheet-list">
            <li v-for="chapter in chapters" :key="chapter.id">
              <RouterLink :to="{ name: 'chapter', params: { offeringId: query.data.value.offering.id, chapterId: chapter.id } }" :aria-current="chapter.id === query.data.value.chapter.id ? 'page' : undefined" @click="closeSheet">
                <span class="chapter-index-number">{{ chapter.number }}</span>
                <span><strong>{{ chapter.title }}</strong><small v-if="chapterReadingState(chapter.id, chapter.studentProgress?.status)">{{ chapterReadingState(chapter.id, chapter.studentProgress?.status) }}</small></span>
              </RouterLink>
            </li>
          </ol>
          <ol v-else class="lesson-sheet-list lesson-outline-list">
            <li v-for="resource in resources" :key="resource.id">
              <a :href="'#resource-' + resource.id" :aria-current="activeResourceId === resource.id ? 'location' : undefined" @click.prevent="goToResourceFromSheet(resource.id)">{{ resource.title }}</a>
            </li>
          </ol>
        </div>
      </dialog>
    </div>
  </div>
</template>

<style scoped>
.sr-chapter { container-type: inline-size; }
.lesson-layout { display: grid; align-items: start; gap: var(--space-4); }
.lesson-directory, .lesson-main, .lesson-support, .lesson-side-rail, .lesson-outline { min-width: 0; }
.lesson-directory, .lesson-support, .lesson-main, .lesson-outline {
  border: 1px solid var(--line);
  border-radius: var(--radius-panel);
  background: var(--surface);
}
.lesson-side-rail { display: grid; align-content: start; gap: var(--space-4); }
.lesson-outline { position: sticky; top: calc(var(--shell-topbar-height) + var(--space-3)); padding: var(--space-3); }
.lesson-outline h2 { margin: 0 0 var(--space-2); font-size: var(--fs-control); font-weight: 650; }
.lesson-heading, .reader { padding: var(--space-5); }
.lesson-heading { border-bottom: 1px solid var(--line); }
.lesson-path {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-2);
  margin: 0 0 var(--space-3);
  color: var(--muted);
  font-size: var(--fs-meta);
  overflow-wrap: anywhere;
}
.lesson-path a { color: var(--accent); }
.lesson-summary {
  max-width: 68ch;
  margin: var(--space-2) 0 0;
  color: var(--muted);
  font-size: var(--fs-body);
  overflow-wrap: anywhere;
}
.lesson-reading-actions {
  display: flex;
  flex-wrap: wrap;
  justify-content: space-between;
  align-items: center;
  gap: var(--space-2);
  margin-top: var(--space-3);
  color: var(--muted);
  font-size: var(--fs-meta);
}
.lesson-reading-actions > span { margin-inline-end: auto; }
.reader { min-width: 0; line-height: var(--lh-body); overflow-wrap: anywhere; }
.res { margin: 0 0 var(--space-6); }
.res:last-child { margin-bottom: 0; }
.res-head {
  display: flex;
  align-items: start;
  justify-content: space-between;
  gap: var(--space-2);
  margin-bottom: var(--space-3);
}
.res-head h2 {
  font-size: var(--fs-h3);
  line-height: var(--lh-tight);
  scroll-margin-top: calc(var(--shell-topbar-height) + var(--space-4));
}
.res-head a, .lesson-panel-link {
  display: inline-flex;
  align-items: center;
  gap: var(--space-1);
  color: var(--accent);
  font-size: var(--fs-meta);
}
.res-head a { flex-shrink: 0; }
.res-head a:hover, .lesson-panel-link:hover, .mini-toc a:hover { text-decoration: underline; text-underline-offset: 3px; }
.reader :deep(pre) { max-width: 100%; overflow-x: auto; }
.chapter-empty { margin: 0; color: var(--muted); }
.read-progress { padding-top: var(--space-3); border-top: 1px solid var(--line); }
.read-progress p { color: var(--muted); font-size: var(--fs-meta); }
.read-progress :deep(.compact-course-progress) { max-width: 280px; }
.reader-footer { padding: 0 var(--space-5) var(--space-5); }
.reader-help { display: flex; align-items: center; justify-content: space-between; gap: var(--space-3); margin-bottom: var(--space-3); padding: var(--space-3) var(--space-4); border-radius: var(--radius-panel); background: var(--sunken); }
.reader-help h2 { margin: 0; font-size: var(--fs-h3); }
.reader-pagination { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: var(--space-3); }
.reader-page-link { display: flex; min-width: 0; flex-direction: column; gap: var(--space-1); padding: var(--space-3) var(--space-4); border: 1px solid var(--line); border-radius: var(--radius-panel); color: var(--ink); text-decoration: none; }
.reader-page-link:hover { border-color: var(--line-strong); background: var(--sunken); }
.reader-page-link small { color: var(--muted); font-size: var(--fs-meta); }
.reader-page-link strong { overflow-wrap: anywhere; }
.reader-page-link.is-next { align-items: flex-end; text-align: end; }

.lesson-toggle {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  width: 100%;
  min-height: var(--min-touch);
  padding: var(--space-2) var(--space-3);
  border: 0;
  border-radius: var(--radius-panel);
  color: var(--ink);
  background: transparent;
  text-align: start;
  font-weight: 600;
}
.lesson-toggle[aria-expanded="true"] { border-bottom: 1px solid var(--line); background: var(--sunken); }
.lesson-panel-content { display: none; padding: var(--space-3); }
.lesson-panel-content.is-open { display: block; }
.lesson-panel-content h2 { margin: 0 0 var(--space-2); font-size: var(--fs-control); font-weight: 650; }
.lesson-panel-content p { margin: 0; color: var(--muted); font-size: var(--fs-meta); }
.lesson-panel-link { min-height: var(--min-touch); }
.lesson-directory-shell { position: relative; }
.lesson-directory-viewport {
  max-height: calc(100dvh - var(--shell-topbar-height) - 150px);
  overflow-y: auto;
  overscroll-behavior: contain;
  scrollbar-width: none;
}
.lesson-directory-viewport::-webkit-scrollbar { display: none; }
.lesson-directory-arrow {
  display: none;
  position: absolute;
  left: 50%;
  z-index: 2;
  width: 28px;
  height: 28px;
  place-items: center;
  padding: 0;
  border: 1px solid var(--line-strong);
  border-radius: 50%;
  background: var(--surface);
  color: var(--accent);
  box-shadow: var(--shadow-hairline);
  transform: translateX(-50%);
  cursor: pointer;
}
.lesson-directory-arrow.is-above { top: 4px; }
.lesson-directory-arrow.is-below { bottom: 4px; }
.lesson-directory-arrow.is-above svg { transform: rotate(-90deg); }
.lesson-directory-arrow.is-below svg { transform: rotate(90deg); }
.lesson-directory[data-more-above] .lesson-directory-arrow.is-above,
.lesson-directory[data-more-below] .lesson-directory-arrow.is-below { display: grid; }
.lesson-directory[data-more-above] .lesson-directory-viewport {
  mask-image: linear-gradient(to bottom, transparent 0 4px, #000 40px, #000 100%);
}
.lesson-directory[data-more-below] .lesson-directory-viewport {
  mask-image: linear-gradient(to bottom, #000 0, #000 calc(100% - 60px), transparent calc(100% - 4px));
}
.lesson-directory[data-more-above][data-more-below] .lesson-directory-viewport {
  mask-image: linear-gradient(to bottom, transparent 0 4px, #000 40px, #000 calc(100% - 60px), transparent calc(100% - 4px));
}
.lesson-index, .mini-toc, .lesson-exercises, .lesson-points { margin: 0; padding: 0; list-style: none; }
.lesson-index { display: grid; gap: var(--space-1); margin-bottom: var(--space-2); }
.lesson-index a {
  display: grid;
  grid-template-columns: 24px minmax(0, 1fr);
  align-items: center;
  gap: var(--space-2);
  min-height: var(--min-touch);
  padding: var(--space-2);
  border-radius: var(--radius-control);
  color: var(--ink);
  overflow-wrap: anywhere;
}
.lesson-index a:hover { background: var(--sunken); }
.lesson-index a[aria-current="page"] { color: var(--accent); background: var(--accent-subtle); }
.lesson-index a[aria-current="page"] :is(.chapter-index-number, small) { color: var(--accent); }
.chapter-index-number { color: var(--muted); font-size: var(--fs-meta); font-variant-numeric: tabular-nums; }
.lesson-index strong, .lesson-exercises strong { display: block; font-size: var(--fs-meta); font-weight: 600; }
.lesson-index small, .lesson-exercises small { display: block; color: var(--muted); font-size: var(--fs-micro); }
.lesson-support-section + .lesson-support-section { margin-top: var(--space-4); padding-top: var(--space-3); border-top: 1px solid var(--line); }
.mini-toc { display: grid; gap: var(--space-1); }
.mini-toc a {
  display: block;
  min-height: var(--min-touch);
  padding: var(--space-2) var(--space-3);
  border-left: 2px solid transparent;
  border-radius: 0 var(--radius-control) var(--radius-control) 0;
  color: var(--muted);
  text-decoration: none;
  overflow-wrap: anywhere;
}
.mini-toc a[aria-current="location"] { border-left-color: var(--accent); background: var(--accent-subtle); color: var(--accent); }
.lesson-tutor-link, .lesson-tools-shortcut {
  display: inline-flex;
  align-items: center;
  min-height: var(--min-touch);
  padding: 0;
  border: 0;
  color: var(--accent);
  background: transparent;
  text-align: start;
  font-size: var(--fs-meta);
  overflow-wrap: anywhere;
}
.lesson-tools-shortcut:hover { text-decoration: underline; text-underline-offset: 3px; }
#lesson-assistant h2, .lesson-toggle, .res-head h2 { scroll-margin-top: calc(var(--shell-topbar-height) + var(--space-4)); }
.lesson-exercises li { display: grid; gap: var(--space-1); padding: var(--space-2) 0 0; }
.lesson-exercises li + li { border-top: 1px solid var(--line); }
.lesson-exercises li > a:first-child { color: var(--ink); overflow-wrap: anywhere; }
.lesson-exercises li > a:first-child:hover { text-decoration: underline; }
.lesson-tutor-link { justify-self: start; }
.lesson-tutor-link[aria-pressed="true"] { font-weight: 650; }
.lesson-points { display: flex; flex-wrap: wrap; gap: var(--space-1); }
.lesson-points li { padding: var(--space-1) var(--space-2); background: var(--sunken); border-radius: var(--radius-control); color: var(--muted); font-size: var(--fs-micro); }
.lesson-support-section .lesson-assignment-title { color: var(--ink); font-weight: 600; overflow-wrap: anywhere; }
.lesson-inline-tutor { margin-top: var(--space-2); }
.sr-chapter .lesson-inline-tutor :deep(.tutor-grid) { grid-template-columns: minmax(0, 1fr); gap: var(--space-4); }
.sr-chapter .lesson-inline-tutor :deep(.chat-col) { gap: var(--space-2); }
.sr-chapter .lesson-inline-tutor :deep(.chat) { min-height: 0; max-height: min(280px, 42dvh); }
.sr-chapter .lesson-inline-tutor :deep(.chat-empty-text) { padding: var(--space-2) 0; text-align: start; font-size: var(--fs-meta); }
.sr-chapter .lesson-inline-tutor :deep(.chat-empty) { padding: var(--space-2) 0; }
.sr-chapter .lesson-inline-tutor :deep(.composer) { padding: var(--space-3); }
.lesson-inline-tutor :deep(.quick-asks) { display: flex; flex-wrap: wrap; gap: var(--space-1); }
.lesson-inline-tutor :deep(.quick-ask) {
  min-height: var(--min-touch);
  padding: var(--space-1) var(--space-2);
  border: 1px solid var(--line-control);
  border-radius: var(--radius-control);
  color: var(--ink);
  background: var(--surface);
  font-size: var(--fs-micro);
}
.lesson-inline-tutor :deep(.quick-ask:hover:not(:disabled)) { background: var(--accent-subtle); color: var(--accent); }

@container (min-width: 720px) {
  .lesson-layout { grid-template-columns: 186px minmax(0, 1fr); }
  .lesson-main { grid-column: 2; grid-row: 1; }
  .lesson-side-rail { grid-column: 2; }
  .lesson-outline { display: none; }
  .lesson-directory { position: sticky; top: calc(var(--shell-topbar-height) + var(--space-3)); max-height: calc(100dvh - var(--shell-topbar-height) - var(--space-5)); overflow: hidden; }
  .lesson-directory .lesson-toggle { display: none; }
  .lesson-directory .lesson-panel-content { display: block; }
}
@container (min-width: 1060px) {
  .lesson-layout { grid-template-columns: minmax(190px, 20%) minmax(0, 1fr) minmax(240px, 23%); }
  .lesson-side-rail { grid-column: 3; grid-row: 1; }
  .lesson-outline { display: block; }
  .lesson-support .lesson-toggle, .lesson-tools-shortcut { display: none; }
  .lesson-support .lesson-panel-content { display: block; }
}
@container (max-width: 560px) {
  .lesson-heading, .reader { padding: var(--space-4); }
  .res-head { flex-wrap: wrap; }
  .reader-footer { padding: 0 var(--space-4) var(--space-4); }
  .reader-pagination { grid-template-columns: 1fr; }
  .reader-page-link.is-next { align-items: flex-start; text-align: start; }
}
.lesson-mobile-bar { display: none; }
.lesson-sheet {
  position: fixed;
  inset: 0;
  width: 100%;
  max-width: none;
  height: 100%;
  max-height: none;
  margin: 0;
  padding: 0;
  border: 0;
  background: transparent;
  overflow: hidden;
}
.lesson-sheet[open] { display: grid; align-items: end; }
.lesson-sheet::backdrop { background: transparent; }
.lesson-sheet-panel {
  display: flex;
  width: 100%;
  max-height: min(72dvh, 640px);
  flex-direction: column;
  overflow: hidden;
  padding-bottom: env(safe-area-inset-bottom);
  border-radius: var(--radius-dialog) var(--radius-dialog) 0 0;
  background: var(--surface);
  box-shadow: var(--shadow-dialog);
}
.lesson-sheet-heading { display: flex; align-items: center; justify-content: space-between; gap: var(--space-3); padding: var(--space-2) var(--space-4); border-bottom: 1px solid var(--line); }
.lesson-sheet-heading h2 { margin: 0; font-size: var(--fs-h3); }
.lesson-sheet-heading button { display: inline-flex; align-items: center; gap: var(--space-1); min-height: var(--min-touch); padding: 0 var(--space-2); border: 0; background: transparent; color: var(--muted); white-space: nowrap; cursor: pointer; }
.lesson-sheet-list { margin: 0; padding: var(--space-2) var(--space-4) var(--space-4); overflow-y: auto; list-style: none; overscroll-behavior: contain; }
.lesson-sheet-list > li + li { margin-top: var(--space-1); }
.lesson-sheet-list a { display: grid; grid-template-columns: 24px minmax(0, 1fr); align-items: center; gap: var(--space-2); min-height: 52px; padding: var(--space-2) var(--space-3); border-radius: var(--radius-control); color: var(--ink); text-decoration: none; overflow-wrap: anywhere; }
.lesson-sheet-list a:hover { background: var(--sunken); }
.lesson-sheet-list a[aria-current="page"] { background: var(--accent-subtle); color: var(--accent); }
.lesson-sheet-list a[aria-current="page"] :is(.chapter-index-number, small) { color: var(--accent); }
.lesson-outline-list a { display: block; min-height: 52px; padding: var(--space-3); border-left: 2px solid transparent; border-radius: 0 var(--radius-control) var(--radius-control) 0; color: var(--muted); }
.lesson-outline-list a[aria-current="location"] { border-left-color: var(--accent); background: var(--accent-subtle); color: var(--accent); }
@media (max-width: 767px) {
  .lesson-directory, .lesson-outline { display: none; }
  .lesson-side-rail { display: block; }
  .lesson-mobile-bar {
    position: fixed;
    right: 0;
    bottom: 0;
    left: 0;
    z-index: 35;
    display: flex;
    gap: var(--space-1);
    padding: var(--space-1) var(--space-2) calc(var(--space-1) + env(safe-area-inset-bottom));
    border-top: 1px solid var(--line);
    background: var(--surface);
  }
  .lesson-mobile-bar button { display: flex; min-width: 0; min-height: 52px; flex: 1; align-items: center; justify-content: center; gap: var(--space-2); padding: 0 var(--space-2); border: 0; border-radius: var(--radius-control); background: transparent; color: var(--muted); font-size: var(--fs-control); cursor: pointer; }
  .lesson-mobile-bar button span { min-width: 0; overflow: hidden; white-space: nowrap; text-overflow: ellipsis; }
  .lesson-mobile-bar .lesson-mobile-current { color: var(--accent); }
}
</style>
