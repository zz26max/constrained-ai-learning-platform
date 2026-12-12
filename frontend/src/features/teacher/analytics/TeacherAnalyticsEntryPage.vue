<script setup lang="ts">
import { computed, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { coursesApi } from '../../../api'
import { allPages } from '../../../api/pagination'
import { useAuthStore } from '../../../stores/auth'
import { usePageQuery } from '../../courses/use-page-query'
import { isUuid } from '../../assignments/format'
import ApiState from '../../../components/ApiState.vue'
import TeacherAnalyticsCore from './TeacherAnalyticsCore.vue'
import { useAiScope } from '../../ai/use-ai-scope'

// 学习分析一级入口：先选教学班再展示分析主体，选择保存在 ?offering=（与教学日历同款约定）。
const route = useRoute()
const router = useRouter()
const auth = useAuthStore()
const api = coursesApi()

const offeringId = computed(() => typeof route.query.offering === 'string' ? route.query.offering : '')

const options = usePageQuery(async signal =>
  (await allPages(async (page, pageSize, signal) => (await api.listTeacherOfferings({ page, pageSize }, { signal })).data, signal))
    .map(offering => ({ id: offering.id, title: offering.title, groupName: offering.groupName })))

// 与教学日历一致：选中项必须在本班授课范围内，避免把任意 UUID 当作可分析对象。
const selection = computed(() => {
  const selected = offeringId.value
  if (!selected) return { state: 'empty' as const }
  if (!isUuid(selected) || !options.data.value?.some(offering => offering.id === selected)) return { state: 'invalid' as const }
  return { state: 'selected' as const, id: selected }
})

watch(() => auth.identity?.id, () => { void options.load() }, { immediate: true })
useAiScope(() => selection.value.state === 'selected'
  ? { scopeRef: { scopeType: 'teacherOfferingAnalytics', objectId: selection.value.id }, title: '学习分析', description: '仅使用通过小样本抑制的班级摘要，提供教学建议；问题转为受控分析意图，不发送原文或逐人记录。' }
  : null)

function update(patch: Record<string, string>): void {
  void router.push({ query: { ...route.query, ...patch } })
}
</script>

<template>
  <div class="workspace-page teacher-page teacher-analytics-entry">
    <header class="workspace-heading analysis-header">
      <h1 tabindex="-1">学习分析</h1>
      <label>教学班
        <select :value="offeringId" :disabled="options.status.value !== 'success'" @change="update({ offering: ($event.target as HTMLSelectElement).value })">
          <option value="">请选择教学班</option>
          <option v-for="offering in options.data.value" :key="offering.id" :value="offering.id">{{ offering.title }} · {{ offering.groupName }}</option>
        </select>
      </label>
    </header>
    <ApiState :status="options.status.value" :error="options.error.value" @retry="options.load" />
    <template v-if="options.status.value === 'success'">
      <p v-if="!options.data.value?.length" class="surface state-block">还没有可查看的教学班。</p>
      <p v-else-if="selection.state === 'empty'" class="surface state-block">选择一个教学班，查看学习行为与知识点掌握分析。</p>
      <p v-else-if="selection.state === 'invalid'" class="notice notice-warn" role="alert">该教学班不在当前可访问范围，请重新选择。</p>
      <TeacherAnalyticsCore v-else :key="selection.id" :offering-id="selection.id" />
    </template>
  </div>
</template>

<style scoped>
.teacher-analytics-entry .analysis-header {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  justify-content: space-between;
  gap: var(--space-3);
  margin-bottom: var(--space-4);
}
.analysis-header h1 { margin: 0; }
.analysis-header label {
  display: grid;
  grid-template-columns: auto minmax(0, 1fr);
  gap: var(--space-2);
  align-items: center;
  color: var(--muted);
  font-size: var(--fs-meta);
  width: min(100%, 25rem);
}
.analysis-header select {
  min-width: 0;
  width: 100%;
  min-height: var(--min-touch);
  border: 1px solid var(--line-control);
  border-radius: var(--radius-control);
  padding: 0 var(--space-2);
  color: var(--ink);
  background: var(--surface);
  font-size: var(--fs-control);
  text-overflow: ellipsis;
}
.analysis-header select:hover { border-color: var(--accent); }
.analysis-header select:focus-visible { outline: 2px solid var(--focus-ring); outline-offset: 2px; }
</style>
