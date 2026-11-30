<script setup lang="ts">
import { computed } from 'vue'
import { RouterLink, useRoute } from 'vue-router'
import { isUuid } from '../assignments/format'
import TeacherAnalyticsCore from './analytics/TeacherAnalyticsCore.vue'
import { useAiScope } from '../ai/use-ai-scope'

const route = useRoute()
const id = computed(() => {
  const value = route.params.id
  return typeof value === 'string' && isUuid(value) ? value : ''
})
const valid = computed(() => id.value !== '')
useAiScope(() => valid.value ? { scopeRef: { scopeType: 'teacherOfferingAnalytics', objectId: id.value }, title: '学习分析', description: '仅使用通过小样本抑制的班级摘要，提供教学建议；问题转为受控分析意图，不发送原文或逐人记录。' } : null)
</script>

<template>
  <div class="workspace-page teacher-page teacher-analytics">
    <RouterLink v-if="valid" class="teacher-back" :to="{ name: 'teacher-offering', params: { id } }">返回教学班工作台</RouterLink>
    <RouterLink v-else class="teacher-back" to="/teacher">返回授课教学班</RouterLink>
    <header class="workspace-heading">
      <div>
        <h1 tabindex="-1">学习分析</h1>
        <p>最近 14 天的学习行为与全班知识点掌握分布。结论只依据平台内已发生的行为和已批阅评价。</p>
      </div>
      <RouterLink v-if="valid" class="button secondary" :to="{ name: 'teacher-assignments', params: { offeringId: id } }">作业管理</RouterLink>
    </header>

    <p v-if="!valid" class="notice notice-warn" role="alert">链接无效，请从教学班工作台重新进入。</p>
    <TeacherAnalyticsCore v-else :offering-id="id" />
  </div>
</template>
