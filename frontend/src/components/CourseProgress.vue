<script setup lang="ts">
import type { components } from '../api/generated/schema'
defineProps<{ progress: components['schemas']['ProgressDTO']; title?: string; compact?: boolean }>()
</script>
<template>
  <div v-if="compact" class="compact-course-progress">
    <span v-if="progress.notConfigured || !progress.total">
      {{ progress.notConfigured ? '进度未配置' : '暂无学习进度' }}
    </span>
    <template v-else>
      <div
        class="compact-progress-track"
        role="progressbar"
        :aria-label="(title ?? '课程') + '进度'"
        :aria-valuenow="progress.percent"
        :aria-valuetext="progress.completed + ' / ' + progress.total + (progress.unit === 'assignment' ? ' 项作业' : ' 章')"
        aria-valuemin="0"
        aria-valuemax="100"
      ><span :style="{ width: progress.percent + '%' }" /></div>
      <span class="compact-progress-percent">{{ progress.percent }}%</span>
    </template>
  </div>
  <div v-else class="course-progress">
    <span>{{ progress.unit === 'chapter' ? '章节进度' : progress.unit === 'assignment' ? '作业进度' : '不兼容的进度单位' }}</span>
    <div class="progress-track" role="progressbar" :aria-label="(title ?? '课程') + '进度'" :aria-valuenow="progress.percent" aria-valuemin="0" aria-valuemax="100"><span :style="{ width: progress.percent + '%' }" /></div>
    <span>{{ progress.completed }} / {{ progress.total }} <strong>{{ progress.percent }}%</strong></span>
    <span v-if="progress.notConfigured">进度未配置</span>
  </div>
</template>

<style scoped>
.compact-course-progress {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  min-width: 0;
  color: var(--muted);
  font-size: var(--fs-micro);
}
.compact-progress-track {
  flex: 1;
  height: 4px;
  overflow: hidden;
  border-radius: var(--radius-control);
  background: var(--line);
}
.compact-progress-track span {
  display: block;
  height: 100%;
  border-radius: inherit;
  background: var(--accent);
}
.compact-progress-percent {
  color: var(--ink);
  font-variant-numeric: tabular-nums;
}
</style>
