<script setup lang="ts">
import { computed } from 'vue'
import type { EChartsCoreOption } from 'echarts/core'
import { dashboardApi } from '../../../api'
import type { MyActivityDTO } from '../../../api/dashboard'
import ApiState from '../../../components/ApiState.vue'
import UiChart from '../../analytics/UiChart.vue'
import { analyticsColors, escapeHtml, prefersReducedMotion } from '../../teacher/analytics/presentation'
import { useRecordsTabQuery } from '../use-records-tab-query'
import StudentActivityRecent from './StudentActivityRecent.vue'

type ActivityDay = MyActivityDTO['days'][number]

const props = defineProps<{ offeringId: string }>()

/** 与契约的九类计数一一对应；顺序即展示顺序。 */
const ACTIVITY_FIELDS = [
  ['chapterOpenedCount', '打开章节'],
  ['resourceOpenedCount', '打开资料'],
  ['editorOpenedCount', '打开编辑器'],
  ['previewOpenedCount', '预览页面'],
  ['workspaceSavedCount', '保存工作区'],
  ['assignmentSubmittedCount', '提交作业'],
  ['helpRequestCreatedCount', '发起求助'],
  ['tutoringCompletedCount', '完成 AI 辅导'],
  ['checkCompletedCount', '完成判题'],
] as const satisfies ReadonlyArray<readonly [Exclude<keyof ActivityDay, 'date'>, string]>

const api = dashboardApi()
const { data, status, error, load } = useRecordsTabQuery(
  () => true,
  () => (props.offeringId === '' ? null : props.offeringId),
  async signal => (await api.getMyActivity(props.offeringId, { limit: 20 }, { signal })).data,
)

function dayTotal(day: ActivityDay): number {
  return ACTIVITY_FIELDS.reduce((sum, [field]) => sum + day[field], 0)
}

const total = computed(() => {
  const totals = data.value?.totals
  return totals === undefined ? 0 : ACTIVITY_FIELDS.reduce((sum, [field]) => sum + totals[field], 0)
})
// 只列出实际发生过的类别，不为没有的行为占位。
const breakdown = computed(() => {
  const totals = data.value?.totals
  if (totals === undefined) return []
  return ACTIVITY_FIELDS
    .map(([field, label]) => ({ field, label, count: totals[field] }))
    .filter(item => item.count > 0)
})
const summary = computed(() => {
  const top = [...breakdown.value].sort((left, right) => right.count - left.count)[0]
  return top === undefined ? '' : `14 天共 ${total.value} 次学习行为；${top.label}最多（${top.count} 次）。`
})
const chartLabel = computed(() => `最近 14 天学习行为图表。${summary.value}`)

function paramIndex(params: unknown): number | null {
  const first = Array.isArray(params) ? params[0] : params
  const index = first !== null && typeof first === 'object' && 'dataIndex' in first
    ? (first as { dataIndex?: unknown }).dataIndex
    : undefined
  return typeof index === 'number' && Number.isInteger(index) ? index : null
}

function tooltip(params: unknown): string {
  const index = paramIndex(params)
  const day = index === null ? undefined : data.value?.days[index]
  if (day === undefined) return ''
  const rows = ACTIVITY_FIELDS
    .filter(([field]) => day[field] > 0)
    .map(([field, label]) => `${escapeHtml(label)} ${day[field]}`)
  return `${day.date} · 共 ${dayTotal(day)} 次<br/>${rows.length === 0 ? '无学习行为' : rows.join('<br/>')}`
}

const option = computed<EChartsCoreOption>(() => {
  const colors = analyticsColors()
  const days = data.value?.days ?? []
  return {
    animation: !prefersReducedMotion(),
    color: [colors.blue],
    grid: { left: 8, right: 12, top: 16, bottom: 4, containLabel: true },
    tooltip: {
      trigger: 'axis',
      borderColor: colors.line,
      textStyle: { color: colors.ink, fontSize: 12 },
      formatter: tooltip,
    },
    xAxis: {
      type: 'category',
      data: days.map(day => day.date.slice(5)),
      axisTick: { show: false },
      axisLine: { lineStyle: { color: colors.line } },
      axisLabel: { color: colors.muted, fontSize: 12 },
    },
    yAxis: {
      type: 'value',
      minInterval: 1,
      axisLabel: { color: colors.muted, fontSize: 12 },
      splitLine: { lineStyle: { color: colors.line } },
    },
    series: [{
      name: '学习行为',
      type: 'bar',
      barMaxWidth: 18,
      data: days.map(dayTotal),
      itemStyle: { color: colors.blue },
    }],
  }
})
</script>

<template>
  <section class="col sa-activity" aria-labelledby="sa-activity-title">
    <div class="col-head">
      <h2 id="sa-activity-title">我的学习行为</h2>
      <span v-if="data" class="meta">{{ data.from }} 至 {{ data.to }}</span>
    </div>
    <ApiState :status="status" :error="error" @retry="load" />
    <template v-if="status === 'success' && data">
      <p v-if="total === 0" class="col-empty">最近 14 天还没有学习行为。打开章节、编辑或提交作业后，这里会显示每日趋势。</p>
      <template v-else>
        <dl class="sa-stats" aria-label="学习行为汇总">
          <div v-for="item in breakdown" :key="item.field">
            <dt>{{ item.label }}</dt>
            <dd><b>{{ item.count }}</b><small>次</small></dd>
          </div>
        </dl>
        <p class="sa-summary">{{ summary }}</p>
        <UiChart :option="option" :label="chartLabel" :height="220" />
      </template>
      <p class="sa-note">按平台接收时间统计；同一标签页重复打开同一对象只计一次。行为记录不代表掌握程度。</p>
      <StudentActivityRecent :offering-id="offeringId" :events="data.recentEvents" />
    </template>
  </section>
</template>

<style scoped>
.sa-stats {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(132px, 1fr));
  gap: 10px 18px;
  margin: 0 0 12px;
  padding: 12px 0;
  border-top: 1px solid var(--line);
  border-bottom: 1px solid var(--line);
}
.sa-stats dt {
  font-size: 12px;
  color: var(--muted);
}
.sa-stats dd {
  margin: 2px 0 0;
  font-size: 20px;
  font-weight: 600;
  line-height: 1.2;
  font-variant-numeric: tabular-nums;
}
.sa-stats dd small {
  margin-left: 3px;
  font-size: 12px;
  font-weight: 400;
  color: var(--muted);
}
.sa-summary {
  margin: 0 0 6px;
  font-size: 14px;
  line-height: 1.7;
}
.sa-note {
  margin: 10px 0 0;
  font-size: 12px;
  line-height: 1.7;
  color: var(--muted);
}
</style>
