<script setup lang="ts">
import { computed } from 'vue'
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
  client: '本机上报',
  server: '平台记录',
  checker: '平台记录',
}

/** 标题为空说明对象已归档或删除，此时只展示文案，不给出会失败的链接。 */
function target(event: ActivityEvent): { to: RouteLocationRaw; title: string } | null {
  switch (event.type) {
    case 'chapter_opened':
      return event.chapterId !== null && event.chapterTitle !== null
        ? { to: { name: 'chapter', params: { offeringId: props.offeringId, chapterId: event.chapterId } }, title: event.chapterTitle }
        : null
    case 'resource_opened':
      return event.resourceId !== null && event.resourceTitle !== null
        ? { to: { name: 'resource', params: { resourceId: event.resourceId } }, title: event.resourceTitle }
        : null
    case 'editor_opened':
    case 'preview_opened':
    case 'workspace_saved':
      return event.assignmentId !== null && event.assignmentTitle !== null
        ? { to: { name: 'student-workspace', params: { id: event.assignmentId } }, title: event.assignmentTitle }
        : null
    default:
      return event.assignmentId !== null && event.assignmentTitle !== null
        ? { to: { name: 'student-assignment', params: { id: event.assignmentId } }, title: event.assignmentTitle }
        : null
  }
}

const rows = computed(() => props.events.map(event => ({
  event,
  label: TYPE_LABELS[event.type],
  source: SOURCE_LABELS[event.source],
  target: target(event),
})))
</script>

<template>
  <div v-if="rows.length" class="sa-recent">
    <h3>最近行为</h3>
    <ul>
      <li v-for="row in rows" :key="row.event.id">
        <span class="sa-time">{{ formatTime(row.event.receivedAt) }}</span>
        <span class="sa-what">{{ row.label }}</span>
        <RouterLink v-if="row.target" :to="row.target.to">{{ row.target.title }}</RouterLink>
        <span v-else class="sa-missing">对象已不可用</span>
        <span class="sa-source">{{ row.source }}</span>
      </li>
    </ul>
    <p class="sa-note">明细为最近 {{ rows.length }} 条本人记录，不限于最近 14 天。</p>
  </div>
</template>

<style scoped>
.sa-recent {
  margin-top: 16px;
}
.sa-recent h3 {
  margin: 0 0 6px;
  font-size: 14px;
}
.sa-recent ul {
  list-style: none;
  margin: 0;
  padding: 0;
}
.sa-recent li {
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  gap: 4px 12px;
  padding: 8px 0;
  border-top: 1px solid var(--line);
  font-size: 13px;
}
.sa-time {
  color: var(--muted);
  font-variant-numeric: tabular-nums;
}
.sa-what {
  font-weight: 600;
}
.sa-missing {
  color: var(--muted);
}
.sa-source {
  margin-left: auto;
  font-size: 12px;
  color: var(--muted);
}
.sa-note {
  margin: 10px 0 0;
  font-size: 12px;
  line-height: 1.7;
  color: var(--muted);
}
</style>
