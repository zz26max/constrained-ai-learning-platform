<script setup lang="ts">
import { computed } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { MATRIX_NOTES } from '../../evidence/presentation'
import StudentRecords from './StudentRecords.vue'
import StudentEvidencePage from '../../evidence/StudentEvidencePage.vue'
import { recordsPageOf, recordsViewOf } from '../records-navigation'

/**
 * 学习记录统一入口：学习行为 / 学习证据 两个视图。
 *
 * 视图判定顺序（**路由名优先于 query**）：
 * 1. 路由名为 `student-evidence` → 强制 `evidence`（旧入口不会被错显成行为视图）
 * 2. 否则看 `?view=evidence|behavior`
 * 3. 都不是 → `behavior`（保持既有书签语义）
 *
 * `returnOfferingId` 只是前端导航状态，用于从课程记录进入证据后能切回去，
 * **不会**传给后端（证据接口本身与学生维度一致，不接受课程参数）。
 */
const route = useRoute()
const router = useRouter()

const view = computed(() => recordsViewOf(route) ?? 'behavior')
const page = computed(() => recordsPageOf(route.query.page))
const knowledgePointId = computed(() => typeof route.query.knowledgePointId === 'string' && route.query.knowledgePointId !== '' ? route.query.knowledgePointId : null)

const offeringId = computed(() => {
  const value = route.params['offeringId']
  return typeof value === 'string' && value !== '' ? value : null
})

const returnOfferingId = computed(() => {
  const value = route.query.returnOfferingId
  return typeof value === 'string' && value !== '' ? value : null
})

function cleanedQuery(): Record<string, string> {
  // 证据视图有自己的 page/knowledgePointId，行为视图不认这些键，切换时清掉避免串味。
  const next: Record<string, string> = {}
  for (const [key, value] of Object.entries(route.query)) {
    if (typeof value !== 'string') continue
    if (key === 'view' || key === 'returnOfferingId' || key === 'page' || key === 'knowledgePointId') continue
    next[key] = value
  }
  return next
}

function showEvidence(): void {
  if (view.value === 'evidence') return
  const context = offeringId.value ?? returnOfferingId.value
  const query: Record<string, string> = { ...cleanedQuery(), view: 'evidence' }
  if (context) query['returnOfferingId'] = context
  // 规范 URL：去掉课程段，避免让学生以为证据已按课程筛选
  void router.replace({ name: 'student-progress-select', query })
}

function showBehavior(): void {
  if (view.value === 'behavior') return
  const query = cleanedQuery()
  const context = returnOfferingId.value
  if (context) void router.replace({ name: 'student-progress', params: { offeringId: context }, query })
  else void router.replace({ name: 'student-progress-select', query })
}
</script>

<template>
  <div class="records-hub">
    <nav class="records-tabs" :data-view="view" aria-label="学习记录视图">
      <button
        type="button"
        :aria-current="view === 'behavior' ? 'page' : undefined"
        :aria-pressed="view === 'behavior'"
        @click="showBehavior()"
      >学习行为</button>
      <button
        type="button"
        :aria-current="view === 'evidence' ? 'page' : undefined"
        :aria-pressed="view === 'evidence'"
        @click="showEvidence()"
      >学习证据</button>
    </nav>

    <KeepAlive>
      <StudentRecords v-if="view === 'behavior'" :offering-id="offeringId ?? undefined" :page="page" />
      <StudentEvidencePage v-else :page="page" :knowledge-point-id="knowledgePointId" />
    </KeepAlive>

    <details :key="view" class="records-guide">
      <summary>怎么看这页</summary>
      <p>知识点状态依据教师已发布的评价。“证据不足”表示评价信息不足，不代表尚未掌握。判题可以先于正式提交，全部通过只表示本次达到作业要求。</p>
      <ul><li v-for="note in MATRIX_NOTES" :key="note">{{ note }}</li></ul>
    </details>
  </div>
</template>

<style scoped>
:global(html:has(.records-hub)) {
  scrollbar-gutter: stable;
}

.records-guide { margin:16px 0 0; color:var(--muted); font-size:13px; }
.records-guide summary { width:fit-content; cursor:pointer; padding:10px 0; }
.records-guide p, .records-guide ul {max-width:68ch;line-height:1.65}
.records-hub {
  display: block;
  width: 100%;
  max-width: var(--content-max, 1200px);
  min-width: 0;
  margin: 0 auto;
}

.records-hub :deep(.workspace-page) {
  animation: none;
}

.records-tabs {
  position: relative;
  display: flex;
  margin: 0 0 var(--space-4);
  border-bottom: 1px solid var(--line);
  --records-tab-width: 96px;
}

.records-tabs::after {
  content: '';
  position: absolute;
  inset-inline-start: 0;
  bottom: -1px;
  width: var(--records-tab-width);
  height: 2px;
  background: var(--accent);
  pointer-events: none;
  transition: transform var(--dur-fast) var(--ease-out);
}

.records-tabs[data-view='evidence']::after {
  transform: translateX(100%);
}

.records-tabs button {
  width: var(--records-tab-width);
  min-height: var(--min-touch);
  padding: 8px 12px;
  font-family: var(--font-sans);
  font-size: 13px;
  color: var(--muted);
  background: transparent;
  border: none;
  cursor: pointer;
}

.records-tabs button[aria-pressed='true'] {
  color: var(--accent);
  font-weight: 600;
}

.records-tabs button:hover {
  color: var(--ink);
}

.records-tabs button:focus-visible {
  outline: 2px solid var(--focus-ring);
  outline-offset: -2px;
}

@media (prefers-reduced-motion: reduce) {
  .records-tabs::after { transition: none; }
}
</style>
