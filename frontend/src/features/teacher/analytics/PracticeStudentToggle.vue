<script setup lang="ts">
import { computed } from 'vue'
import KnowledgePracticeStudents from './KnowledgePracticeStudents.vue'

const props = defineProps<{ offeringId: string; pointId: string; title: string; placement: 'priority' | 'details' }>()
// 两处可展开同一个知识点，只为当前展开的位置读取一次成员页。
const active = defineModel<string | null>({ required: true })
const key = computed(() => props.placement + ':' + props.pointId)
const expanded = computed(() => active.value === key.value)
</script>

<template>
  <button type="button" class="button secondary" :aria-expanded="expanded"
    :aria-label="title + (expanded ? '，收起学生列表' : '，查看需要练习的学生')"
    @click="active = expanded ? null : key">
    {{ expanded ? '收起学生' : '查看学生' }}
  </button>
  <KnowledgePracticeStudents v-if="expanded" :key="offeringId + pointId"
    :offering-id="offeringId" :knowledge-point-id="pointId" :title="title" />
</template>

<style scoped>
.button { margin-inline-start: auto; min-height: var(--min-touch); font-size: var(--fs-meta); }
.button[aria-expanded="true"] { color: var(--blue-text); background: var(--accent-subtle); }
</style>
