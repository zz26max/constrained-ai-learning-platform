<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import type { EChartsCoreOption } from 'echarts/core'
import { statsApi } from '../../../api'
import type { OfferingActivityDTO, OfferingKnowledgeMasteryDTO } from '../../../api/stats'
import ApiState from '../../../components/ApiState.vue'
import { usePageQuery } from '../../courses/use-page-query'
import { useAuthStore } from '../../../stores/auth'
import { formatTime } from '../../courses/format'
import UiChart from '../../analytics/UiChart.vue'
import KnowledgePracticeStudents from './KnowledgePracticeStudents.vue'
import {
  ACTIVITY_FIELDS, DISTRIBUTION_FIELDS, MASTERY_LABELS, MASTERY_ORDER,
  activityEventTotal, analyticsColors, escapeHtml, formatPercent, prefersReducedMotion,
} from './presentation'

type ActivityDay = OfferingActivityDTO['days'][number]
type MasteryItem = OfferingKnowledgeMasteryDTO['items'][number]

// 学习分析主体，供两个入口复用：/teacher/analytics 入口页与本班详情路由。
// 调用方负责校验 offeringId（入口页校验授课范围，详情路由校验 UUID）后再传入。
const props = defineProps<{ offeringId: string }>()

const auth = useAuthStore()
const api = statsApi()

const id = computed(() => props.offeringId)
const selectedPoint = ref<string | null>(null)

function togglePracticeStudents(pointId: string): void {
  selectedPoint.value = selectedPoint.value === pointId ? null : pointId
}

function closePracticeStudents(event: Event): void {
  if (event.currentTarget instanceof HTMLDetailsElement && !event.currentTarget.open) selectedPoint.value = null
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
const activityEmpty = computed(() => activityStatus.value === 'success' && totalEvents.value === 0)
const activitySummary = computed(() => {
  const data = activityData.value
  if (data === null) return ''
  const top = ACTIVITY_FIELDS
    .map(([field, label]) => ({ label, count: data.totals[field] }))
    .sort((left, right) => right.count - left.count)[0]
  const suffix = top !== undefined && top.count > 0 ? `；${top.label}最多（${top.count} 次）` : ''
  return `14 天共 ${data.totals.activeStudentCount} 名学生活跃，产生 ${totalEvents.value} 次学习事件${suffix}。`
})
const activityLabel = computed(() => `最近 14 天学习活跃度图表。${activitySummary.value}`)

function paramIndex(params: unknown): number | null {
  const first = Array.isArray(params) ? params[0] : params
  const index = first !== null && typeof first === 'object' && 'dataIndex' in first
    ? (first as { dataIndex?: unknown }).dataIndex
    : undefined
  return typeof index === 'number' && Number.isInteger(index) ? index : null
}

function activityTooltip(params: unknown): string {
  const index = paramIndex(params)
  const day: ActivityDay | undefined = index === null ? undefined : activityData.value?.days[index]
  if (day === undefined) return ''
  const rows = ACTIVITY_FIELDS
    .filter(([field]) => day[field] > 0)
    .map(([field, label]) => `${escapeHtml(label)} ${day[field]}`)
  return `${day.date} · 活跃 ${day.activeStudentCount} 人<br/>${rows.length === 0 ? '无学习事件' : rows.join('<br/>')}`
}

const activityOption = computed<EChartsCoreOption>(() => {
  const colors = analyticsColors()
  const days = activityData.value?.days ?? []
  return {
    animation: !prefersReducedMotion(),
    color: [colors.blue, colors.ink],
    grid: { left: 8, right: 12, top: 36, bottom: 4, containLabel: true },
    legend: {
      top: 0, left: 0, itemWidth: 10, itemHeight: 10,
      textStyle: { color: colors.muted, fontSize: 12 },
      data: ['学习事件', '活跃学生'],
    },
    tooltip: {
      trigger: 'axis',
      borderColor: colors.line,
      textStyle: { color: colors.ink, fontSize: 12 },
      formatter: activityTooltip,
    },
    xAxis: {
      type: 'category',
      data: days.map(day => day.date.slice(5)),
      axisTick: { show: false },
      axisLine: { lineStyle: { color: colors.line } },
      axisLabel: { color: colors.muted, fontSize: 12 },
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
        name: '学习事件', type: 'bar', barMaxWidth: 18,
        data: days.map(day => activityEventTotal(day)),
        itemStyle: { color: colors.blue },
      },
      {
        name: '活跃学生', type: 'line', yAxisIndex: 1, symbolSize: 6,
        data: days.map(day => day.activeStudentCount),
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
const masteryHeight = computed(() => Math.min(440, Math.max(170, masteryItems.value.length * 48 + 24)))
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
  return `共 ${data.summary.assessmentCount} 个学生与知识点组合：${counts}；基本掌握率 ${masteryRate.value}。`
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
      formatter: masteryTooltip,
    },
    xAxis: {
      type: 'value', minInterval: 1, max: masteryData.value?.studentCount,
      axisLabel: { color: colors.muted, fontSize: 12 },
      splitLine: { lineStyle: { color: colors.line } },
    },
    yAxis: {
      type: 'category',
      data: masteryItems.value.map(item => item.title),
      axisTick: { show: false },
      axisLine: { lineStyle: { color: colors.line } },
      axisLabel: { color: colors.ink, fontSize: 12, width: 150, overflow: 'truncate' },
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
      <div>
        <h2 id="analytics-activity-title">学习活跃度</h2>
        <p v-if="activityData">{{ activityData.from }} 至 {{ activityData.to }}</p>
      </div>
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
        <p class="analytics-summary">{{ activitySummary }}</p>
        <UiChart :option="activityOption" :label="activityLabel" :height="260" />
      </template>
    </template>
  </section>

  <section class="surface analytics-section" aria-labelledby="analytics-mastery-title">
    <header class="analytics-heading">
      <div>
        <h2 id="analytics-mastery-title">知识点掌握</h2>
        <p v-if="masteryData">{{ masteryData.studentCount }} 名学生 · {{ masteryData.knowledgePointCount }} 个知识点 · 规则 {{ masteryData.ruleVersion }}</p>
      </div>
      <span v-if="masteryData" class="analytics-meta">计算于 {{ formatTime(masteryData.asOf) }}</span>
    </header>
    <ApiState :status="masteryStatus" :error="masteryError" @retry="loadMastery" />
    <template v-if="masteryStatus === 'success' && masteryData">
      <dl class="analytics-stats" aria-label="知识点掌握汇总">
        <div><dt>学生</dt><dd>{{ masteryData.studentCount }}<small>人</small></dd></div>
        <div><dt>知识点</dt><dd>{{ masteryData.knowledgePointCount }}<small>个</small></dd></div>
        <div><dt>已有教师证据</dt><dd>{{ masteryData.assessedStudentCount }}<small>人</small></dd></div>
          <div><dt>评价覆盖</dt><dd>{{ coverage ?? '—' }}<small>人</small></dd></div>
        <div><dt>基本掌握率</dt><dd>{{ masteryRate }}<small>展示用</small></dd></div>
      </dl>
      <p v-if="noAssessment" class="analytics-note" role="status">
          本班尚无教师知识点评价证据，<b>无法判断掌握情况</b>；证据不足不等于未掌握。
        </p>
        <section v-if="priorityPoints.length" class="analytics-priority" aria-label="优先需要巩固的知识点">
          <h3>优先需要巩固</h3>
          <ul>
            <li v-for="entry in priorityPoints" :key="entry.item.knowledgePointId">
              <b>{{ entry.item.title }}</b>
              <span class="meta">需练习 {{ entry.ratio }}<template v-if="entry.insufficient > 0"> · 证据不足 {{ entry.insufficient }} / {{ entry.item.studentCount }} 人（全班）</template></span>
            </li>
          </ul>
          <p class="analytics-note">
            需练习 = 该知识点需要练习人数 / 该知识点已有教师评价证据人数；需练习人数是学生人数，不是错误发生次数。
            证据不足 = 该知识点证据不足人数 / 全班学生数。已有评价的学生也可能处于证据不足状态。
          </p>
        </section>
        <p class="analytics-note">
          基本掌握率 = 基本掌握的学生与知识点组合数 / 全部学生与知识点组合数；评价覆盖 = 有知识点评价证据的学生数 / 全班学生数。
          不同分母的统计值分别计算，不合并。
        </p>
        <p class="analytics-note">班级级共性错误统计当前接口未提供，本页不做推断。</p>
        <div v-if="masteryEmpty" class="analytics-empty">
        <h3>{{ masteryEmpty.title }}</h3>
        <p>{{ masteryEmpty.description }}</p>
      </div>
      <template v-else>
        <ul class="mastery-legend" aria-label="掌握状态分布">
          <li v-for="segment in masterySegments" :key="segment.state">
            <i :data-state="segment.state" aria-hidden="true"></i>{{ segment.label }}<b>{{ segment.count }}</b>
          </li>
        </ul>
        <p class="analytics-summary">{{ masterySummary }}</p>
        <UiChart :option="masteryOption" :label="masteryLabel" :height="masteryHeight" />
        <details class="mastery-details" @toggle="closePracticeStudents">
          <summary>各知识点明细（{{ masteryItems.length }} 个）</summary>
          <ul>
            <li v-for="item in masteryItems" :key="item.knowledgePointId">
              <strong>{{ item.title }}</strong>
              <span v-for="segment in MASTERY_ORDER" :key="segment">
                {{ MASTERY_LABELS[segment] }} {{ item.distribution[DISTRIBUTION_FIELDS[segment]] }}
              </span>
              <template v-if="item.distribution.needsPractice > 0">
                <button type="button" class="button secondary" :aria-expanded="selectedPoint === item.knowledgePointId"
                  :aria-label="`${item.title}：${selectedPoint === item.knowledgePointId ? '收起学生列表' : '查看需要练习的学生'}`"
                  @click="togglePracticeStudents(item.knowledgePointId)">
                  {{ selectedPoint === item.knowledgePointId ? '收起学生列表' : '查看需要练习的学生' }}
                </button>
                <KnowledgePracticeStudents v-if="selectedPoint === item.knowledgePointId" :key="id + item.knowledgePointId"
                  :offering-id="id" :knowledge-point-id="item.knowledgePointId" :title="item.title" />
              </template>
            </li>
          </ul>
        </details>
        <p class="analytics-note">掌握判断只依据已批阅作业里的知识点评价，不代表考试成绩；基本掌握率仅用于展示，不是成绩。</p>
      </template>
    </template>
  </section>
</template>

<style scoped>
.analytics-section {
  padding: 22px 26px;
  margin-bottom: 20px;
}
.analytics-heading {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 16px;
  margin-bottom: 14px;
}
.analytics-heading h2 {
  font-size: 18px;
  margin: 0;
}
.analytics-heading p {
  margin: 4px 0 0;
  font-size: 12px;
  color: var(--muted);
}
.analytics-note {
    margin: 8px 0;
    font-size: 12px;
    color: var(--muted);
  }
  .analytics-priority ul { margin: 8px 0; padding-left: 18px; }
  .analytics-priority li { margin: 6px 0; }
  .analytics-priority .meta { margin-left: 8px; font-size: 12px; color: var(--muted); }
  .analytics-meta {
  font-size: 12px;
  color: var(--muted);
  white-space: nowrap;
}
.analytics-stats {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 12px 20px;
  margin: 0 0 16px;
  padding: 14px 0;
  border-top: 1px solid var(--line);
  border-bottom: 1px solid var(--line);
}
.analytics-stats div {
  min-width: 0;
}
.analytics-stats dt {
  font-size: 12px;
  color: var(--muted);
}
.analytics-stats dd {
  margin: 4px 0 0;
  font-size: 24px;
  font-weight: 600;
  line-height: 1.2;
  font-variant-numeric: tabular-nums;
}
.analytics-stats dd small {
  margin-left: 3px;
  font-size: 12px;
  font-weight: 400;
  color: var(--muted);
}
.analytics-summary {
  margin: 0 0 6px;
  font-size: 14px;
  line-height: 1.7;
}
.analytics-note {
  margin: 14px 0 0;
  font-size: 12px;
  line-height: 1.7;
  color: var(--muted);
}
.analytics-empty {
  padding: 26px 0 10px;
}.analytics-empty h3 {
  margin: 0 0 4px;
  font-size: 15px;
}
.analytics-empty p {
  margin: 0;
  font-size: 14px;
  line-height: 1.7;
  color: var(--muted);
}
.mastery-legend {
  display: flex;
  flex-wrap: wrap;
  gap: 6px 18px;
  margin: 0 0 10px;
  padding: 0;
  list-style: none;
  font-size: 12px;
  color: var(--muted);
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
.mastery-details {
  margin-top: 10px;
  border-top: 1px solid var(--line);
}
.mastery-details summary {
  min-height: 44px;
  display: flex;
  align-items: center;
  font-size: 13px;
  color: var(--blue-text);
  cursor: pointer;
}
.mastery-details ul {
  list-style: none;
  margin: 0;
  padding: 0 0 6px;
}
.mastery-details li {
  display: flex;
  flex-wrap: wrap;
  gap: 4px 14px;
  padding: 8px 0;
  border-top: 1px solid var(--line);
  font-size: 12px;
  color: var(--muted);
  font-variant-numeric: tabular-nums;
}
.mastery-details strong {
  flex: 1 1 160px;
  min-width: 0;
  font-size: 13px;
  font-weight: 600;
  color: var(--ink);
  overflow-wrap: anywhere;
}
@media (max-width: 650px) {
  .analytics-section { padding: 18px; }
  .analytics-heading { flex-wrap: wrap; gap: 4px; }
  .analytics-stats { grid-template-columns: repeat(2, minmax(0, 1fr)); }
}
</style>
