<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import type { EChartsCoreOption } from 'echarts/core'
import { statsApi } from '../../../api'
import type { OfferingKnowledgeMasteryDTO } from '../../../api/stats'
import ApiState from '../../../components/ApiState.vue'
import { usePageQuery } from '../../courses/use-page-query'
import { useAuthStore } from '../../../stores/auth'
import { formatTime } from '../../courses/format'
import UiChart from '../../analytics/UiChart.vue'
import ActivityDailyDetails from '../../analytics/ActivityDailyDetails.vue'
import { activityDays, activityTooltip, paramIndex } from '../../analytics/activity-days'
import PracticeStudentToggle from './PracticeStudentToggle.vue'
import {
  ACTIVITY_FIELDS, DISTRIBUTION_FIELDS, MASTERY_LABELS, MASTERY_ORDER,
  activityEventTotal, analyticsColors, escapeHtml, formatPercent, prefersReducedMotion,
} from './presentation'

type MasteryItem = OfferingKnowledgeMasteryDTO['items'][number]

// 学习分析主体，供两个入口复用：/teacher/analytics 入口页与本班详情路由。
// 调用方负责校验 offeringId（入口页校验授课范围，详情路由校验 UUID）后再传入。
const props = defineProps<{ offeringId: string }>()

const auth = useAuthStore()
const api = statsApi()

const id = computed(() => props.offeringId)
const selectedPoint = ref<string | null>(null)

function closePracticeStudents(event: Event): void {
  if (event.currentTarget instanceof HTMLDetailsElement && !event.currentTarget.open
    && selectedPoint.value?.startsWith('details:')) selectedPoint.value = null
}

const { data: activityData, status: activityStatus, error: activityError, load: loadActivity } = usePageQuery(async signal => {
  return (await api.getOfferingActivity(id.value, { signal })).data
})
const { data: masteryData, status: masteryStatus, error: masteryError, load: loadMastery } = usePageQuery(async signal => {
  return (await api.getOfferingKnowledgeMastery(id.value, { signal })).data
})

watch(id, () => {
  selectedPoint.value = null
  void loadActivity()
  void loadMastery()
}, { immediate: true })
watch(() => auth.identity?.id, () => {
  selectedPoint.value = null
  void loadActivity()
  void loadMastery()
})

const totalEvents = computed(() => activityData.value === null ? 0 : activityEventTotal(activityData.value.totals))
const activityEmpty = computed(() => totalEvents.value === 0 && activityData.value?.totals.activeStudentCount === 0)
const activitySummary = computed(() => {
  const data = activityData.value
  if (data === null) return ''
  return `14 天共 ${data.totals.activeStudentCount} 名学生活跃，产生 ${totalEvents.value} 次学习事件。`
})
const activityLabel = computed(() => `最近 14 天学习活跃度图表。${activitySummary.value}`)
const activityRows = computed(() => activityDays(activityData.value?.days ?? [], ACTIVITY_FIELDS))

const activityOption = computed<EChartsCoreOption>(() => {
  const colors = analyticsColors()
  const days = activityRows.value
  return {
    animation: !prefersReducedMotion(),
    color: [colors.blue, colors.ink],
    grid: { left: 8, right: 12, top: 36, bottom: 4, containLabel: true },
    legend: {
      top: 0, left: 0, itemWidth: 10, itemHeight: 10,
      textStyle: { color: colors.muted, fontSize: 12 },
      data: ['学习事件（次）', '活跃学生（人）'],
    },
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
    yAxis: [
      {
        type: 'value', minInterval: 1,
        axisLabel: { color: colors.muted, fontSize: 12 },
        splitLine: { lineStyle: { color: colors.line } },
      },
      {
        type: 'value', minInterval: 1,
        axisLabel: { color: colors.muted, fontSize: 12 },
        splitLine: { show: false },
      },
    ],
    series: [
      {
        name: '学习事件（次）', type: 'bar', barMaxWidth: 18,
        data: days.map(day => day.total),
        itemStyle: { color: colors.blue, borderRadius: [3, 3, 0, 0] },
      },
      {
        name: '活跃学生（人）', type: 'line', yAxisIndex: 1, symbolSize: 6,
        data: days.map(day => day.students),
        lineStyle: { color: colors.ink, width: 2 },
        itemStyle: { color: colors.ink },
      },
    ],
  }
})

const masteryItems = computed<MasteryItem[]>(() => masteryData.value?.items ?? [])
const masteryDistribution = computed(() => masteryData.value?.summary.distribution ?? null)
const masterySegments = computed(() => MASTERY_ORDER.map(state => ({
  state,
  label: MASTERY_LABELS[state],
  count: masteryDistribution.value?.[DISTRIBUTION_FIELDS[state]] ?? 0,
})))
const masteryRate = computed(() => {
  const d = masteryData.value
  // 无知识点评价证据时不可判断，显示占位而不是 0%
  if (d === null || d.assessedStudentCount === 0) return '—'
  return formatPercent(d.summary.masteryRate)
})
// 评价覆盖率：分母明确为班级学生数
const coverage = computed(() => {
  const d = masteryData.value
  if (!d || d.studentCount <= 0) return null
  return `${d.assessedStudentCount} / ${d.studentCount}`
})
// 优先巩固：按需练习人数降序；分母为已评价学生数，并单独列出证据不足人数
const priorityPoints = computed(() => [...masteryItems.value]
  .filter(item => item.distribution.needsPractice > 0)
  .sort((a, b) => b.distribution.needsPractice - a.distribution.needsPractice)
  .slice(0, 5)
  .map(item => ({
    item,
    insufficient: item.distribution.insufficientEvidence,
    ratio: item.assessedStudentCount > 0
      ? `${item.distribution.needsPractice} / ${item.assessedStudentCount} 名已评价学生`
      : `${item.distribution.needsPractice} 人（该知识点无已评价学生）`,
  })))
// 无教师评价：明确“无法判断”，不等同未掌握
const noAssessment = computed(() => {
  const d = masteryData.value
  return d !== null && d.studentCount > 0 && d.assessedStudentCount === 0
})
const masteryHeight = computed(() => Math.max(88, masteryItems.value.length * 40 + 32))
const masteryEmpty = computed<{ title: string; description: string } | null>(() => {
  const data = masteryData.value
  if (data === null) return null
  if (data.studentCount === 0) return { title: '班级暂无学生', description: '学生加入教学班后，这里会按知识点汇总掌握分布。' }
  if (data.knowledgePointCount === 0) return { title: '还没有配置知识点', description: '在章节中关联知识点并发布后，这里会显示全班掌握分布。' }
  if (data.assessedStudentCount === 0) return { title: '还没有知识点证据', description: '批阅作业并留下知识点评价后，这里会显示掌握分布。' }
  return null
})
const masterySummary = computed(() => {
  const data = masteryData.value
  if (data === null) return ''
  const counts = masterySegments.value.map(segment => `${segment.label} ${segment.count}`).join('，')
  return `共 ${data.summary.assessmentCount} 个学生与知识点组合，${counts}。基本掌握率 ${masteryRate.value}。`
})
const masteryLabel = computed(() => `知识点掌握分布图表。${masterySummary.value}`)

function masteryTooltip(params: unknown): string {
  const index = paramIndex(params)
  const item: MasteryItem | undefined = index === null ? undefined : masteryItems.value[index]
  if (item === undefined) return ''
  const rows = MASTERY_ORDER.map(state => `${MASTERY_LABELS[state]} ${item.distribution[DISTRIBUTION_FIELDS[state]]}`)
  return `${escapeHtml(item.title)}<br/>${rows.join('<br/>')}<br/>已有教师证据 ${item.assessedStudentCount} 人`
}

const masteryOption = computed<EChartsCoreOption>(() => {
  const colors = analyticsColors()
  return {
    animation: !prefersReducedMotion(),
    grid: { left: 8, right: 12, top: 4, bottom: 4, containLabel: true },
    tooltip: {
      trigger: 'axis',
      axisPointer: { type: 'shadow' },
      borderColor: colors.line,
      textStyle: { color: colors.ink, fontSize: 12 },
      confine: true,
      formatter: masteryTooltip,
    },
    xAxis: {
      type: 'value', minInterval: 1, max: masteryData.value?.studentCount,
      axisLabel: { color: colors.muted, fontSize: 12 },
      splitLine: { lineStyle: { color: colors.line } },
    },
    yAxis: {
      type: 'category', inverse: true,
      data: masteryItems.value.map(item => item.title),
      axisTick: { show: false },
      axisLine: { lineStyle: { color: colors.line } },
      axisLabel: { color: colors.ink, fontSize: 12, width: 100, overflow: 'truncate' },
    },
    series: MASTERY_ORDER.map(state => ({
      name: MASTERY_LABELS[state],
      type: 'bar',
      stack: 'mastery',
      barMaxWidth: 18,
      itemStyle: { color: colors.mastery[state] },
      emphasis: { focus: 'series' },
      data: masteryItems.value.map(item => item.distribution[DISTRIBUTION_FIELDS[state]]),
    })),
  }
})
</script>

<template>
  <section class="surface analytics-section" aria-labelledby="analytics-activity-title">
    <header class="analytics-heading">
      <h2 id="analytics-activity-title">学习活跃度</h2>
      <span v-if="activityData" class="analytics-meta">近 14 天 · {{ activityData.from }} 至 {{ activityData.to }}</span>
    </header>
    <ApiState :status="activityStatus" :error="activityError" @retry="loadActivity" />
    <template v-if="activityStatus === 'success' && activityData">
      <dl class="analytics-stats" aria-label="学习活跃度汇总">
        <div><dt>活跃学生</dt><dd>{{ activityData.totals.activeStudentCount }}<small>人</small></dd></div>
        <div><dt>学习事件</dt><dd>{{ totalEvents }}<small>次</small></dd></div>
        <div><dt>作业提交</dt><dd>{{ activityData.totals.assignmentSubmittedCount }}<small>次</small></dd></div>
        <div><dt>AI 辅导完成</dt><dd>{{ activityData.totals.tutoringCompletedCount }}<small>次</small></dd></div>
      </dl>
      <div v-if="activityEmpty" class="analytics-empty">
        <h3>最近 14 天还没有学习行为</h3>
        <p>学生打开章节、保存工作区或提交作业后，这里会显示每日趋势。</p>
      </div>
      <template v-else>
        <p v-if="totalEvents === 0" class="analytics-note" role="status">平台记录了活跃学生，但这段时间内没有计入图表的学习事件。</p>
        <UiChart :option="activityOption" :label="activityLabel" :height="218" />
        <ActivityDailyDetails :rows="activityRows" />
        <p class="analytics-note">同一学生在 14 天内只计 1 名活跃学生。学习事件按次数统计，不能据此判断掌握程度。</p>
      </template>
    </template>
  </section>

  <section class="surface analytics-section" aria-labelledby="analytics-mastery-title">
    <header class="analytics-heading">
      <h2 id="analytics-mastery-title">知识点掌握</h2>
      <span v-if="masteryData" class="analytics-meta">计算于 {{ formatTime(masteryData.asOf) }}</span>
    </header>
    <ApiState :status="masteryStatus" :error="masteryError" @retry="loadMastery" />
    <template v-if="masteryStatus === 'success' && masteryData">
      <dl class="analytics-stats" aria-label="知识点掌握汇总">
        <div><dt>学生</dt><dd>{{ masteryData.studentCount }}<small>人</small></dd></div>
        <div><dt>知识点</dt><dd>{{ masteryData.knowledgePointCount }}<small>个</small></dd></div>
        <div><dt>评价覆盖</dt><dd>{{ coverage ?? '—' }}<small v-if="coverage">人</small></dd></div>
        <div><dt>基本掌握率</dt><dd>{{ masteryRate }}</dd></div>
      </dl>
      <div v-if="masteryEmpty" class="analytics-empty" role="status">
        <h3>{{ masteryEmpty.title }}</h3>
        <p v-if="noAssessment">本班尚无教师知识点评价证据，无法判断掌握情况。证据不足不等于未掌握。</p>
        <p>{{ masteryEmpty.description }}</p>
      </div>
      <template v-else>
        <section v-if="priorityPoints.length" class="analytics-priority" aria-label="优先需要巩固的知识点">
          <h3>优先需要巩固</h3>
          <p class="analytics-note">按需要练习的人数从多到少排列，最多显示 5 个知识点。</p>
          <ul>
            <li v-for="entry in priorityPoints" :key="entry.item.knowledgePointId">
              <div>
                <strong>{{ entry.item.title }}</strong>
                <span>需练习 {{ entry.ratio }}</span>
                <span v-if="entry.insufficient">证据不足 {{ entry.insufficient }} / {{ entry.item.studentCount }} 人（全班）</span>
              </div>
              <PracticeStudentToggle v-model="selectedPoint" placement="priority" :offering-id="id"
                :point-id="entry.item.knowledgePointId" :title="entry.item.title" />
            </li>
          </ul>
        </section>
        <h3>掌握分布</h3>
        <p class="analytics-note">每位学生在每个知识点上各计一次，共 {{ masteryData.summary.assessmentCount }} 项。掌握情况仅依据教师评价，不代表考试成绩。</p>
        <ul class="mastery-legend" aria-label="掌握状态分布">
          <li v-for="segment in masterySegments" :key="segment.state">
            <i :data-state="segment.state" aria-hidden="true"></i>{{ segment.label }}<b>{{ segment.count }}</b>
          </li>
        </ul>
        <div class="mastery-chart">
          <UiChart :option="masteryOption" :label="masteryLabel" :height="masteryHeight" />
        </div>
        <details class="mastery-details" @toggle="closePracticeStudents">
          <summary>各知识点明细（{{ masteryItems.length }} 个）</summary>
          <ul>
            <li v-for="item in masteryItems" :key="item.knowledgePointId">
              <div>
                <strong>{{ item.title }}</strong>
                <span v-for="segment in MASTERY_ORDER" :key="segment">
                  {{ MASTERY_LABELS[segment] }} {{ item.distribution[DISTRIBUTION_FIELDS[segment]] }} 人
                </span>
              </div>
              <PracticeStudentToggle v-if="item.distribution.needsPractice > 0" v-model="selectedPoint"
                placement="details" :offering-id="id" :point-id="item.knowledgePointId" :title="item.title" />
            </li>
          </ul>
        </details>
      </template>
      <details class="analytics-guide">
        <summary>这些数字怎么算？</summary>
        <p>评价覆盖指已有知识点评价的学生数占全班人数的比例。基本掌握率按全部学生与知识点组合计算，包含证据不足的组合。</p>
        <p>需练习人数按学生计数，不能推断错误次数或班级共性错误。需练习占比以该知识点已评价学生为分母，证据不足占比以全班学生为分母。已有评价也可能证据不足。</p>
        <p>评价规则 {{ masteryData.ruleVersion }}</p>
      </details>
    </template>
  </section>
</template>

<style scoped>
.analytics-section {
  container-type: inline-size;
  min-width: 0;
  padding: clamp(var(--space-4), 2vw, var(--space-5));
  margin-bottom: var(--space-5);
  font-variant-numeric: tabular-nums;
}
.analytics-heading {
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  justify-content: space-between;
  gap: var(--space-1) var(--space-3);
  margin-bottom: var(--space-4);
}
.analytics-heading h2 { margin: 0; font-size: var(--fs-h3); }
h3 { margin: 0; font-size: var(--fs-body); }
.analytics-meta, .analytics-empty p, .analytics-guide p, .analytics-note {
  margin: 0;
  font-size: var(--fs-meta);
  line-height: var(--lh-body);
  color: var(--muted);
}
.analytics-note, .analytics-empty p { margin-top: var(--space-1); }
.analytics-stats {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: var(--space-3) var(--space-4);
  margin: 0 0 var(--space-4);
  padding: var(--space-3) 0;
  border-block: 1px solid var(--line);
}
.analytics-stats dt { font-size: var(--fs-meta); color: var(--muted); }
.analytics-stats dd {
  margin: var(--space-1) 0 0;
  font-size: var(--fs-h2);
  font-weight: 600;
  line-height: var(--lh-tight);
  overflow-wrap: anywhere;
}
.analytics-stats small { margin-left: var(--space-1); font-size: var(--fs-meta); font-weight: 400; color: var(--muted); }
.analytics-empty, .analytics-priority { margin-bottom: var(--space-4); }
.analytics-priority ul, .mastery-details ul, .mastery-legend {
  list-style: none;
  margin: var(--space-2) 0 0;
  padding: 0;
  color: var(--muted);
  font-size: var(--fs-meta);
}
.analytics-priority li, .mastery-details li {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--space-2) var(--space-4);
  padding: var(--space-3) 0;
  border-top: 1px solid var(--line);
}
.analytics-priority li:last-child { border-bottom: 1px solid var(--line); }
li > div {
  display: flex;
  flex: 1 1 16rem;
  min-width: 0;
  align-items: baseline;
  flex-wrap: wrap;
  gap: var(--space-1) var(--space-4);
  overflow-wrap: anywhere;
}
li strong { flex: 1 1 12rem; color: var(--ink); font-size: var(--fs-control); }
.analytics-priority strong + span { font-weight: 600; color: var(--blue-text); }
.mastery-legend {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-2) var(--space-4);
  margin: var(--space-4) 0 var(--space-2);
}
.mastery-legend li {
  display: flex;
  align-items: center;
  gap: 6px;
}
.mastery-legend i {
  width: 10px;
  height: 10px;
  border-radius: 2px;
}
.mastery-legend b {
  font-weight: 600;
  color: var(--ink);
  font-variant-numeric: tabular-nums;
}
.mastery-legend i[data-state='basically_mastered'] { background: var(--mastery-4); }
.mastery-legend i[data-state='learning'] { background: var(--mastery-3); }
.mastery-legend i[data-state='needs_practice'] { background: var(--mastery-2); }
.mastery-legend i[data-state='insufficient_evidence'] { background: var(--mastery-1); }
.mastery-chart { max-height: 440px; overflow: auto; }
.mastery-details, .analytics-guide { border-top: 1px solid var(--line); }
.mastery-details { margin-top: var(--space-3); }
summary { min-height: var(--min-touch); line-height: var(--min-touch); font-size: var(--fs-meta); color: var(--blue-text); cursor: pointer; }
summary:hover { text-decoration: underline; text-underline-offset: 3px; }
summary:focus-visible { outline: 2px solid var(--focus-ring); outline-offset: 2px; }
.analytics-guide p + p { margin-top: var(--space-2); }
@container (max-width: 560px) {
  .analytics-stats, .mastery-legend { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); }
  li strong { flex-basis: 100%; }
  .analytics-priority li > div { flex-basis: 100%; }
  .analytics-priority span { flex-basis: 100%; }
}
</style>
