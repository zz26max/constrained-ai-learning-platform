<script setup lang="ts">
import { computed, watch } from 'vue'
import { RouterLink, useRoute } from 'vue-router'
import { coursesApi, type CourseSummaryDTO } from '../../api'
import { allPages } from '../../api/pagination'
import ApiState from '../../components/ApiState.vue'
import UiNotice from '../../components/ui/UiNotice.vue'
import { usePageQuery } from './use-page-query'
import type { ChapterSummaryDTO } from '../../api/courses'
import { formatShortTime, isUuid } from './format'
import { useAiScope } from '../ai/use-ai-scope'
const route = useRoute(), api = coursesApi()
const query = usePageQuery(async signal => {
  const id = route.params['offeringId']
  if (!isUuid(id)) throw new Error('课程链接无效，请返回我的课程。')
  const [offering, chapters] = await Promise.all([api.getOffering(id, { signal }), api.listChapters(id, { signal })])
  if (chapters.data.offeringId !== id) throw new Error('章节目录与课程不一致，请重新加载。')
  return { offering: offering.data, chapters: chapters.data }
})
useAiScope(() => {
  const offering = query.data.value?.offering
  return offering && offering.id === route.params['offeringId']
    ? { scopeRef: { scopeType: 'courseOffering', objectId: offering.id }, title: offering.title, description: '围绕已发布课程内容和阅读顺序提问；不会根据页面内容推断你的掌握程度。' }
    : null
})
const offeringMeta = computed(() => {
  const offering = query.data.value?.offering
  if (!offering) return ''
  return [offering.title.endsWith(offering.groupName) ? '' : offering.groupName, ...offering.teachers.map(t => t.displayName)].filter(Boolean).join(' · ')
})
const resume = usePageQuery(async signal => {  const offering = query.data.value?.offering
  if (!offering) return null
  const courses = await allPages(async (page, pageSize, signal) => (await api.listMyCourses({ page, pageSize, termId: offering.termId, status: 'all' }, { signal })).data, signal)
  return courses.find(c => c.offeringId === offering.id) ?? null
})
const continueChapter = computed(() => {
  const id = resume.data.value?.currentChapter?.id
  return query.data.value?.chapters.items.find(c => c.id === id) ?? null
})
watch(() => route.params.offeringId, async () => {
  await query.load()
  if (query.status.value === 'success') await resume.load()
}, { immediate: true })
function chapterStatus(chapter: ChapterSummaryDTO): string {
  const progress = chapter.studentProgress
  if (progress?.status === 'completed') return '已完成'
  if (progress?.status === 'in_progress') return '学习中'
  if (progress?.status === 'not_started') return '未开始'
  return '阅读状态未提供'
}
function progressText(course: CourseSummaryDTO): string {
  if (course.progress.notConfigured) return '进度未配置'
  if (!course.progress.total) return '暂无学习进度'
  return `已完成 ${course.progress.completed}/${course.progress.total} ${course.progress.unit === 'assignment' ? '项作业' : '章'}`
}
</script>
<template>
  <div class="workspace-page sr-course-home">
    <ApiState :status="query.status.value" :error="query.error.value" @retry="query.load" />
    <template v-if="query.status.value === 'success' && query.data.value">
      <header class="page-head">
        <div>
          <h1 class="page-title" tabindex="-1">{{ query.data.value.offering.title }}</h1>
          <p class="page-summary">{{ [offeringMeta, resume.data.value ? progressText(resume.data.value) : null].filter(Boolean).join(' · ') }}</p>
          <progress v-if="resume.data.value && !resume.data.value.progress.notConfigured && resume.data.value.progress.total > 0"
            class="offering-progress" :aria-label="progressText(resume.data.value)" :value="resume.data.value.progress.completed" :max="resume.data.value.progress.total" />
        </div>
        <div class="page-actions">
          <RouterLink v-if="continueChapter" class="button" :to="{ name: 'chapter', params: { offeringId: query.data.value.offering.id, chapterId: continueChapter.id } }">{{ query.data.value.offering.status === 'archived' ? '查看' : '继续' }}第 {{ continueChapter.number }} 章</RouterLink>
          <RouterLink class="button secondary" to="/course">← 我的课程</RouterLink>
        </div>
      </header>
      <UiNotice v-if="query.data.value.offering.status !== 'active'" tone="info">已归档 · 仍可阅读课程，进度已停止更新。</UiNotice>
      <ApiState v-if="resume.status.value === 'error'" :status="resume.status.value" :error="resume.error.value" @retry="resume.load" />
      <nav class="subnav" aria-label="课程"><RouterLink class="on" aria-current="page" :to="{ name: 'course', params: { offeringId: query.data.value.offering.id } }">章节</RouterLink><RouterLink :to="{ name: 'student-assignments', query: { offering: query.data.value.offering.id } }">作业</RouterLink><RouterLink :to="{ name: 'student-progress', params: { offeringId: query.data.value.offering.id } }">学习记录</RouterLink><RouterLink :to="{ name: 'student-notices', params: { offeringId: query.data.value.offering.id } }">公告</RouterLink></nav>
      <ol v-if="query.data.value.chapters.items.length" class="toc" aria-label="课程目录">
        <li v-for="chapter in query.data.value.chapters.items" :key="chapter.id" class="toc-row" :data-state="chapter.studentProgress?.status ?? 'unknown'" :data-current="continueChapter?.id === chapter.id ? 'true' : undefined">
          <span class="toc-n" aria-hidden="true"><template v-if="chapter.studentProgress?.status === 'completed'">✓</template><template v-else>{{ chapter.number }}</template></span>
          <div class="toc-main"><RouterLink :to="{ name: 'chapter', params: { offeringId: query.data.value.offering.id, chapterId: chapter.id } }"><b><span class="sr-only">第 {{ chapter.number }} 章 · </span>{{ chapter.title }}</b></RouterLink><span class="meta">{{ chapter.summary }}</span></div>
          <span v-if="chapter.assignmentCount" class="toc-asg"><RouterLink :to="{ name: 'student-assignments', query: { offering: query.data.value.offering.id } }">{{ chapter.assignmentCount }} 项作业 →</RouterLink></span>
          <span class="meta toc-st" :title="chapter.studentProgress?.completedAt ? formatShortTime(chapter.studentProgress.completedAt) : undefined">{{ chapterStatus(chapter) }}</span>
        </li>
      </ol>
      <section v-else class="toc-empty"><h2>还没有已发布的章节</h2><p>教师发布章节后会出现在这里。</p></section>
    </template>
  </div>
</template>

<style scoped>
.offering-progress { display:block; width:min(100%, 18rem); height:8px; margin-top:8px; accent-color:var(--accent); }
</style>
