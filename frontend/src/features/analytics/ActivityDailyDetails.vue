<script setup lang="ts">
import type { ActivityRow } from './activity-days'

defineProps<{ rows: ActivityRow[] }>()
</script>

<template>
  <details class="activity-days">
    <summary>逐日明细<span>按北京时间统计</span></summary>
    <ol aria-label="每日学习行为，最近日期在前">
      <li v-for="row in rows.toReversed()" :key="row.date">
        <time :datetime="row.date">{{ row.date }}</time>
        <b>{{ row.total }} 次</b>
        <span v-if="row.students !== undefined">活跃 {{ row.students }} 人</span>
        <span v-if="row.entries.length" class="day-items">{{ row.entries.join('、') }}</span>
      </li>
    </ol>
  </details>
</template>

<style scoped>
.activity-days {
  margin-top: var(--space-3);
  border-top: 1px solid var(--line);
  font-size: var(--fs-meta);
  font-variant-numeric: tabular-nums;
}
summary {
  min-height: var(--min-touch);
  line-height: var(--min-touch);
  color: var(--blue-text);
  cursor: pointer;
}
summary span { margin-left: var(--space-3); font-size: var(--fs-micro); color: var(--muted); }
summary:focus-visible { outline: 2px solid var(--focus-ring); outline-offset: 2px; }
summary:hover { text-decoration: underline; text-underline-offset: 3px; }
ol { list-style: none; margin: 0; padding: 0; }
li {
  display: flex;
  align-items: baseline;
  flex-wrap: wrap;
  gap: var(--space-1) var(--space-4);
  padding: var(--space-2) 0;
  border-top: 1px solid var(--line);
  color: var(--muted);
}
b { min-width: 4em; color: var(--ink); font-weight: 600; }
.day-items { flex: 1 1 18rem; line-height: var(--lh-body); }
</style>
