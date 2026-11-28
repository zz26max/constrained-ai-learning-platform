<script setup lang="ts">
import { computed, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { RouterLink } from 'vue-router'
import { assignmentsApi, coursesApi } from '../../api'
import ApiState from '../../components/ApiState.vue'
import UiNotice from '../../components/ui/UiNotice.vue'
import { isUuid } from '../assignments/format'
import { usePageQuery } from '../courses/use-page-query'
import { useAiScope } from '../ai/use-ai-scope'
import AiAssistantPanel from '../ai/AiAssistantPanel.vue'

const route = useRoute()
const router = useRouter()
const assignmentId = computed(() => {
  const value = route.params.id
  return typeof value === 'string' && isUuid(value) ? value : null
})
const query = usePageQuery(async signal => {
  if (assignmentId.value === null) throw new Error('作业地址不正确')
  return (await assignmentsApi().getAssignment(assignmentId.value, { signal })).data
})
watch(() => route.params.id, () => { void query.load() }, { immediate: true })
const offeringId = computed(() => query.data.value?.id === assignmentId.value ? query.data.value?.offeringId : undefined)
const offeringQuery = usePageQuery(async signal => {
  const id = offeringId.value
  if (!id) throw new Error('尚未读取作业所在的课程。')
  return (await coursesApi().getOffering(id, { signal })).data
})
watch(offeringId, id => { offeringQuery.clear(); if (id) void offeringQuery.load() }, { immediate: true })
useAiScope(() => {
  const assignment = query.data.value
  if (assignmentId.value === null || assignment?.id !== assignmentId.value) return null
  return {
    scopeRef: { scopeType: 'assignmentWork', objectId: assignment.id },
    title: assignment.title,
    description: '基于作业要求和你的实际尝试给出引导，不直接生成可提交答案。',
    citationOfferingId: assignment.offeringId,
    helpAssignmentId: assignment.id,
    hasTeacher: offeringQuery.status.value === 'success' && offeringQuery.data.value?.id === assignment.offeringId
      ? offeringQuery.data.value.teachers.length > 0 : undefined,
    inline: true,
  }
})
function closeAssistant(): void {
  if (assignmentId.value) void router.push({ name: 'student-assignment', params: { id: assignmentId.value } })
}
</script>

<template>
  <div class="workspace-page sr-tutoring">
    <header class="page-head">
      <div>
        <p v-if="assignmentId !== null" class="page-eyebrow"><RouterLink :to="{ name: 'student-assignment', params: { id: assignmentId } }">← 作业详情</RouterLink></p>
        <h1 class="page-title" tabindex="-1">AI 辅导</h1>
      </div>
      <p v-if="assignmentId !== null" class="page-actions">
        <RouterLink class="quiet-link" :to="{ name: 'student-workspace', params: { id: assignmentId } }">回到工作区</RouterLink>
      </p>
    </header>

    <UiNotice v-if="assignmentId === null" tone="warn" role="alert">作业地址不正确，请从作业列表重新进入。</UiNotice>
    <ApiState v-else :status="query.status.value" :error="query.error.value" @retry="query.load" />
    <AiAssistantPanel v-if="query.status.value === 'success' && query.data.value" embedded @close="closeAssistant" />
  </div>
</template>
