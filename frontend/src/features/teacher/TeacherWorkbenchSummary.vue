<script setup lang="ts">
import { computed, watch } from 'vue'
import { assignmentsApi, statsApi } from '../../api'
import ApiState from '../../components/ApiState.vue'
import AppIcon from '../../components/AppIcon.vue'
import { usePageQuery } from '../courses/use-page-query'

const props = defineProps<{ offeringId: string }>()
const statsClient = statsApi()
const assignmentsClient = assignmentsApi()
const stats = usePageQuery(async signal => (await statsClient.getOfferingStats(props.offeringId, { signal })).data)
const drafts = usePageQuery(async signal => (await assignmentsClient.listTeacherAssignments(
  props.offeringId, { page: 1, pageSize: 3, publicationState: 'draft' }, { signal },
)).data)

const counts = computed(() => stats.status.value === 'success' ? stats.data.value : null)
const draftPage = computed(() => drafts.status.value === 'success' ? drafts.data.value : null)
const pendingReview = computed(() => counts.value?.pendingReviewCount ?? 0)
const assignmentsRoute = computed(() => ({ name: 'teacher-assignments', params: { offeringId: props.offeringId } }))

watch(() => props.offeringId, () => {
  stats.clear()
  drafts.clear()
  void stats.load()
  void drafts.load()
}, { immediate: true })
</script>

<template>
  <div class="workbench-summary">
    <ul v-if="counts || draftPage" class="stat-card-list" aria-label="所选教学班统计">
      <li v-if="counts" class="stat-card" :class="{ 'stat-card-active': pendingReview > 0 }">
        <span class="muted">待批阅提交</span>
        <strong>{{ pendingReview }}</strong>
      </li>
      <li v-if="draftPage" class="stat-card" :class="{ 'stat-card-active': draftPage.total > 0 }">
        <span class="muted">作业草稿</span>
        <strong>{{ draftPage.total }}</strong>
      </li>
      <li v-if="counts" class="stat-card">
        <span class="muted">进行中作业</span>
        <strong>{{ counts.activeAssignmentCount }}</strong>
      </li>
      <li v-if="counts" class="stat-card">
        <span class="muted">学生</span>
        <strong>{{ counts.studentCount }}</strong>
      </li>
    </ul>

    <ApiState :status="stats.status.value" :error="stats.error.value" @retry="stats.load" />
    <ApiState :status="drafts.status.value" :error="drafts.error.value" @retry="drafts.load" />

    <div v-if="counts || draftPage" class="surface workbench-queue">
      <ul v-if="pendingReview || draftPage?.items.length">
        <li v-if="pendingReview">
          <RouterLink :to="assignmentsRoute">
            <AppIcon name="clipboard" :size="17" />
            <strong>批阅已提交作业</strong>
            <span>{{ pendingReview }} 份</span>
            <AppIcon name="arrowRight" :size="16" />
          </RouterLink>
        </li>
        <li v-for="assignment in draftPage?.items" :key="assignment.id">
          <RouterLink :to="{ name: 'teacher-assignment', params: { id: assignment.id } }">
            <AppIcon name="book" :size="17" />
            <strong>{{ assignment.title }}</strong>
            <span>草稿</span>
            <AppIcon name="arrowRight" :size="16" />
          </RouterLink>
        </li>
      </ul>
      <p v-else-if="counts && draftPage" class="workbench-queue-empty">本班暂无待批阅提交和作业草稿。</p>
      <div class="workbench-queue-footer">
        <RouterLink :to="assignmentsRoute">作业管理与批阅 <AppIcon name="arrowRight" :size="15" /></RouterLink>
      </div>
    </div>
  </div>
</template>

<style scoped>
.workbench-summary { display: grid; gap: var(--space-3); }
.stat-card-list { grid-template-columns: repeat(auto-fit, minmax(min(100%, 144px), 1fr)); }
.stat-card-active strong { color: var(--accent); }
.workbench-queue ul { list-style: none; padding: 0; margin: 0; }
.workbench-queue li + li, .workbench-queue-footer { border-top: 1px solid var(--line); }
.workbench-queue a {
  display: grid;
  grid-template-columns: 20px minmax(0, 1fr) auto 16px;
  align-items: center;
  gap: var(--space-2);
  min-height: var(--min-touch);
  padding: var(--space-2) var(--space-4);
  color: var(--ink);
  border-radius: var(--radius-control);
  font-size: var(--fs-control);
  text-decoration: none;
}
.workbench-queue a:hover { background: var(--sunken); }
.workbench-queue a:hover strong, .workbench-queue-footer a:hover { text-decoration: underline; }
.workbench-queue a:focus-visible { outline-offset: -3px; }
.workbench-queue a strong { font-weight: 600; overflow-wrap: anywhere; }
.workbench-queue a span, .workbench-queue a svg { color: var(--muted); }
.workbench-queue a span { font-size: var(--fs-meta); }
.workbench-queue-footer a {
  display: inline-flex;
  color: var(--accent);
  font-size: var(--fs-meta);
}
.workbench-queue-empty {
  margin: 0;
  padding: var(--space-3) var(--space-4);
  font-size: var(--fs-control);
  color: var(--muted);
}
</style>
