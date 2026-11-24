<script setup lang="ts">
import { computed } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import StudentRecords from './StudentRecords.vue'
import StudentEvidencePage from '../../evidence/StudentEvidencePage.vue'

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

type View = 'behavior' | 'evidence'

const view = computed<View>(() => {
  if (route.name === 'student-evidence') return 'evidence'
  const value = route.query.view
  return value === 'evidence' || value === 'behavior' ? value : 'behavior'
})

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
    <nav class="records-tabs" aria-label="学习记录视图">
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

    <!-- 学习行为：沿用现有页面，业务逻辑未改 -->
    <StudentRecords v-if="view === 'behavior'" />
    <StudentEvidencePage v-else />
  </div>
</template>

<style scoped>
.records-hub {
  display: block;
}

.records-tabs {
  display: flex;
  gap: 4px;
  max-width: 880px;
  margin: 0 auto;
  padding: 20px 24px 0;
  border-bottom: 1px solid var(--line);
}

.records-tabs button {
  padding: 8px 14px;
  font-family: var(--font-sans);
  font-size: 13px;
  color: var(--muted);
  background: transparent;
  border: none;
  border-bottom: 2px solid transparent;
  cursor: pointer;
}

.records-tabs button[aria-pressed='true'] {
  color: var(--ink);
  border-bottom-color: var(--accent);
}

.records-tabs button:hover {
  color: var(--ink);
}

.records-tabs button:focus-visible {
  outline: 2px solid var(--focus-ring);
  outline-offset: -2px;
}

@media (max-width: 640px) {
  .records-tabs {
    padding: 14px 16px 0;
  }
}
</style>
