<script setup lang="ts">
import { computed, ref } from 'vue'
import { RouterLink, type RouteLocationRaw } from 'vue-router'
import type { MyActivityDTO } from '../../../api/dashboard'
import { formatTime } from '../../courses/format'

type ActivityEvent = MyActivityDTO['recentEvents'][number]

const props = defineProps<{ offeringId: string; events: ActivityEvent[] }>()

const TYPE_LABELS: Record<ActivityEvent['type'], string> = {
  chapter_opened: '打开章节',
  resource_opened: '打开资料',
  editor_opened: '打开编辑器',
  preview_opened: '预览页面',
  workspace_saved: '保存工作区',
  assignment_submitted: '提交作业',
  help_request_created: '发起求助',
  tutoring_completed: '完成 AI 辅导',
  check_completed: '完成判题',
}
const SOURCE_LABELS: Record<ActivityEvent['source'], string> = {
  client: '页面记录',
  server: '平台记录',
  checker: '平台记录',
}

/** 标题为空说明对象已归档或删除，此时只展示文案，不给出会失败的链接。 */
function target(event: ActivityEvent): { to: RouteLocationRaw; title: string; action: string } | null {
  switch (event.type) {
    case 'chapter_opened':
      return event.chapterId !== null && event.chapterTitle !== null
        ? { to: { name: 'chapter', params: { offeringId: props.offeringId, chapterId: event.chapterId } }, title: event.chapterTitle, action: '查看章节' }
        : null
    case 'resource_opened':
      return event.resourceId !== null && event.resourceTitle !== null
        ? { to: { name: 'resource', params: { resourceId: event.resourceId } }, title: event.resourceTitle, action: '查看资料' }
        : null
    case 'editor_opened':
    case 'preview_opened':
    case 'workspace_saved':
      return event.assignmentId !== null && event.assignmentTitle !== null
        ? { to: { name: 'student-workspace', params: { id: event.assignmentId } }, title: event.assignmentTitle, action: '打开工作区' }
        : null
    default:
      return event.assignmentId !== null && event.assignmentTitle !== null
        ? { to: { name: 'student-assignment', params: { id: event.assignmentId } }, title: event.assignmentTitle, action: '查看作业' }
        : null
  }
}

const PREVIEW_COUNT = 5
const expanded = ref(false)
const rows = computed(() => (expanded.value ? props.events : props.events.slice(0, PREVIEW_COUNT)).map(event => ({
  event,
  label: TYPE_LABELS[event.type],
  source: SOURCE_LABELS[event.source],
  target: target(event),
})))
</script>

<template>
  <div v-if="events.length" class="sa-recent">
    <header>
      <h3>最近行为</h3>
      <span>共显示 {{ rows.length }} / {{ events.length }} 条，可包含更早记录</span>
    </header>
    <ul>
      <li v-for="row in rows" :key="row.event.id">
        <span class="sa-what">{{ row.label }}</span>
        <RouterLink v-if="row.target" :to="row.target.to"><span>{{ row.target.title }}</span><span class="sa-destination">{{ row.target.action }} →</span></RouterLink>
        <span v-else class="sa-missing">对象已不可用</span>
        <time :datetime="row.event.receivedAt">{{ formatTime(row.event.receivedAt) }}</time>
        <span class="sa-source">{{ row.source }}</span>
      </li>
    </ul>
    <button v-if="events.length > PREVIEW_COUNT" type="button" class="sa-more" :aria-expanded="expanded" @click="expanded = !expanded">
      {{ expanded ? '收起记录' : `查看全部 ${events.length} 条记录` }}
    </button>
  </div>
</template>

<style scoped>
.sa-recent { margin-top: var(--space-5); }
header {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-1) var(--space-3);
  align-items: baseline;
  margin-bottom: var(--space-2);
  font-size: var(--fs-micro);
  color: var(--muted);
}
h3 { margin: 0; font-size: var(--fs-body); color: var(--ink); }
ul { list-style: none; margin: 0; padding: 0; }
li {
  display: grid;
  grid-template-columns: 7em minmax(0, 1fr) auto auto;
  align-items: center;
  gap: var(--space-1) var(--space-4);
  min-height: var(--min-touch);
  border-top: 1px solid var(--line);
  font-size: var(--fs-meta);
  color: var(--muted);
}
.sa-what { font-weight: 600; color: var(--ink); }
time, .sa-source { font-size: var(--fs-micro); }
a {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-2);
  min-height: var(--min-touch);
  max-width: 100%;
  overflow-wrap: anywhere;
  color: var(--blue-text);
}
.sa-destination { flex: none; font-size: var(--fs-micro); }
.sa-recent a:focus-visible, .sa-more:focus-visible { outline: 2px solid var(--focus-ring); outline-offset: 2px; }
.sa-more:hover, .sa-recent li a:hover { text-decoration: underline; text-underline-offset: 3px; }
.sa-more {
  min-height: var(--min-touch);
  font-size: var(--fs-meta);
  color: var(--blue-text);
  background: transparent;
  border: 0;
  padding: 0;
  cursor: pointer;
}
@container (max-width: 620px) {
  li { grid-template-columns: minmax(0, 1fr) auto; gap: 0 var(--space-2); padding-top: var(--space-3); }
  .sa-source { grid-area: 1 / 2; }
  time { grid-column: 1 / -1; margin-top: var(--space-1); }
  a, .sa-missing { grid-column: 1 / -1; grid-row: 3; }
  .sa-missing { padding: var(--space-2) 0; }
}
</style>
