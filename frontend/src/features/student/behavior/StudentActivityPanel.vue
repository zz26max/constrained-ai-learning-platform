<script setup lang="ts">
import { computed } from 'vue'
import type { EChartsCoreOption } from 'echarts/core'
import { dashboardApi } from '../../../api'
import type { MyActivityDTO } from '../../../api/dashboard'
import ApiState from '../../../components/ApiState.vue'
import UiChart from '../../analytics/UiChart.vue'
import ActivityDailyDetails from '../../analytics/ActivityDailyDetails.vue'
import { activityDays, activityTooltip } from '../../analytics/activity-days'
import { analyticsColors, prefersReducedMotion } from '../../teacher/analytics/presentation'
import { useRecordsTabQuery } from '../use-records-tab-query'
import StudentActivityRecent from './StudentActivityRecent.vue'

type ActivityDay = MyActivityDTO['days'][number]

const props = defineProps<{ offeringId: string; active: boolean }>()

/** 与契约的九类计数一一对应；同次数时按此顺序展示。 */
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
const { data, status, error, refreshing, load } = useRecordsTabQuery(
  () => props.active,
  () => (props.offeringId === '' ? null : props.offeringId),
  async signal => (await api.getMyActivity(props.offeringId, { limit: 20 }, { signal })).data,
)

const rows = computed(() => activityDays(data.value?.days ?? [], ACTIVITY_FIELDS))
const activeDays = computed(() => rows.value.filter(day => day.total > 0).length)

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
    .sort((left, right) => right.count - left.count)
})
const summary = computed(() => {
  const top = breakdown.value[0]
  if (!top) return ''
  const leaders = breakdown.value.filter(item => item.count === top.count)
  const trend = leaders.length === 1 ? `${top.label}最多（${top.count} 次）` : `${leaders.length} 类行为并列最多（各 ${top.count} 次）`
  return `14 天共 ${total.value} 次学习行为，${trend}。`
})
const chartLabel = computed(() => `最近 14 天学习行为图表。有记录的天数为 ${activeDays.value} 天。${summary.value}`)

const option = computed<EChartsCoreOption>(() => {
  const colors = analyticsColors()
  const days = rows.value
  return {
    animation: !prefersReducedMotion(),
    color: [colors.blue],
    grid: { left: 8, right: 16, top: 18, bottom: 4, containLabel: true },
    tooltip: {
      trigger: 'axis',
      borderColor: colors.line,
      textStyle: { color: colors.ink, fontSize: 12 },
      confine: true,
      formatter: (params: unknown) => activityTooltip(days, params),
    },
    xAxis: {
      type: 'category',
      data: days.map(day => day.date.slice(5)),
      axisTick: { show: false },
      axisLine: { lineStyle: { color: colors.line } },
      axisLabel: { color: colors.muted, fontSize: 12, showMaxLabel: true, hideOverlap: true },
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
      data: days.map(day => day.total),
      itemStyle: { color: colors.blue, borderRadius: [3, 3, 0, 0] },
    }],
  }
})
</script>

<template>
  <section class="sa-activity" aria-labelledby="sa-activity-title" :aria-busy="refreshing || status === 'loading'">
    <header class="sa-heading">
      <h2 id="sa-activity-title">我的学习行为</h2>
      <span v-if="data">近 14 天 · {{ data.from }} 至 {{ data.to }}</span>
    </header>
    <ApiState :status="status" :error="error" @retry="load" />
    <template v-if="status === 'success' && data">
      <p v-if="total === 0" class="col-empty">最近 14 天还没有学习行为。打开章节、编辑或提交作业后，这里会显示每日趋势。</p>
      <template v-else>
        <div class="sa-overview">
          <div class="sa-trend">
            <div class="sa-totals">
              <span><strong>{{ total }}</strong> 次行为</span>
              <span><strong>{{ activeDays }}</strong> 天有记录</span>
            </div>
            <UiChart :option="option" :label="chartLabel" :height="200" />
          </div>
          <div class="sa-breakdown">
            <h3>行为分布</h3>
            <dl class="sa-stats" aria-label="学习行为汇总">
              <div v-for="item in breakdown" :key="item.field">
                <dt>{{ item.label }}</dt>
                <dd>
                  <span class="sa-track" aria-hidden="true"><span :style="{ width: item.count / total * 100 + '%' }" /></span>
                  <b>{{ item.count }}</b> 次
                </dd>
              </div>
            </dl>
          </div>
        </div>
        <ActivityDailyDetails :rows="rows" />
      </template>
      <p class="sa-note">按平台接收时间统计。同一标签页内重复打开相同内容只计一次。行为记录不代表掌握程度。</p>
      <StudentActivityRecent :key="offeringId" :offering-id="offeringId" :events="data.recentEvents" />
    </template>
  </section>
</template>

<style scoped>
.sa-activity {
  container-type: inline-size;
  min-width: 0;
  padding: clamp(var(--space-4), 2vw, var(--space-5));
  margin-bottom: var(--space-5);
  border: 1px solid var(--line);
  border-radius: var(--radius-panel);
  background: var(--surface);
  font-variant-numeric: tabular-nums;
}
.sa-heading, .sa-totals {
  display: flex;
  align-items: baseline;
  flex-wrap: wrap;
}
.sa-heading {
  justify-content: space-between;
  gap: var(--space-1) var(--space-3);
  color: var(--muted);
  font-size: var(--fs-meta);
}
.sa-heading h2 { margin: 0; color: var(--ink); }
.sa-overview {
  display: grid;
  grid-template-columns: minmax(0, 2fr) minmax(280px, 1fr);
  gap: var(--space-5);
  margin-top: var(--space-4);
}
.sa-trend { min-width: 0; }
.sa-totals { gap: var(--space-2) var(--space-5); font-size: var(--fs-meta); color: var(--muted); }
.sa-totals strong { color: var(--ink); font-size: var(--fs-h2); font-weight: 650; }
.sa-breakdown {
  border-left: 1px solid var(--line);
  padding-left: var(--space-5);
}
.sa-breakdown h3 { margin: 0 0 var(--space-2); font-size: var(--fs-control); }
.sa-stats { margin: 0; display: grid; gap: var(--space-2); font-size: var(--fs-meta); color: var(--muted); }
.sa-stats div { display: grid; grid-template-columns: 6.5em minmax(0, 1fr); align-items: center; }
.sa-stats dd { display: flex; align-items: center; gap: var(--space-1); margin: 0; }
.sa-track {
  flex: 1;
  height: 6px;
  margin-right: var(--space-2);
  background: var(--sunken);
  border-radius: var(--radius-control);
}
.sa-track span { display: block; height: 100%; background: var(--accent); border-radius: inherit; }
.sa-stats b { min-width: 2ch; text-align: right; color: var(--ink); font-weight: 600; }
.sa-note { margin: var(--space-1) 0 0; font-size: var(--fs-micro); line-height: var(--lh-body); color: var(--muted); }
@container (max-width: 740px) {
  .sa-overview { grid-template-columns: minmax(0, 1fr); gap: var(--space-4); }
  .sa-breakdown { border-left: 0; padding-left: 0; }
}
</style>
