<script setup lang="ts">
import { computed } from 'vue'
import { RouterLink, useRoute, useRouter } from 'vue-router'
import { evidenceApi } from '../../api/evidence'
import ApiState from '../../components/ApiState.vue'
import { useAiScope } from '../ai/use-ai-scope'
import { recordsViewOf } from '../student/records-navigation'
import { useRecordsTabQuery } from '../student/use-records-tab-query'
import {
  MATRIX_NOTES,
  SCOPE_NOTICE,
  detailRows,
  headline,
  matrixView,
  occurredText,
  resolutionOf,
} from './presentation'

const route = useRoute()
const router = useRouter()
const props = defineProps<{ page: number; knowledgePointId: string | null }>()
const active = computed(() => recordsViewOf(route) === 'evidence')
useAiScope(() => active.value ? ({ scopeRef: { scopeType: 'studentRecordsSummary' }, title: '学习记录总览', description: '仅解释本人可见课程的平台知识点状态与复习建议，不读取本页原始判题或行为证据。状态以平台为准。' }) : null)
const PAGE_SIZE = 20

const page = computed(() => props.page)
const knowledgePointId = computed(() => props.knowledgePointId)

const query = useRecordsTabQuery(() => active.value, () => JSON.stringify([page.value, knowledgePointId.value]), async signal => {
  const requestedPage = page.value, requestedKnowledgePoint = knowledgePointId.value
  const api = await evidenceApi()
  return (await api.listMyKnowledgeEvidence(
    {
      page: requestedPage,
      pageSize: PAGE_SIZE,
      ...(requestedKnowledgePoint === null ? {} : { knowledgePointId: requestedKnowledgePoint }),
    },
    { signal }
  )).data
})

const items = computed(() => query.data.value?.items ?? [])
const total = computed(() => query.data.value?.total ?? 0)
const view = computed(() => (query.data.value ? matrixView(query.data.value.summary) : null))

/** 筛选只列本页出现过的知识点；不做全量推断。 */
const knowledgePoints = computed(() => {
  const seen = new Map<string, string>()
  for (const item of items.value) {
    if (!seen.has(item.knowledgePointId)) {
      seen.set(item.knowledgePointId, item.knowledgePointTitle ?? '未命名知识点')
    }
  }
  return [...seen.entries()].map(([id, title]) => ({ id, title }))
})

const lastPage = computed(() => Math.max(1, Math.ceil(total.value / PAGE_SIZE)))
const empty = computed(() => query.status.value === 'success' && items.value.length === 0)
const filtered = computed(() => knowledgePointId.value !== null)

function goPage(next: number): void {
  void router.push({ query: { ...route.query, page: String(next) } })
}
function filterBy(id: string | null): void {
  const next = { ...route.query, page: '1' }
  if (id === null) delete (next as Record<string, unknown>)['knowledgePointId']
  else (next as Record<string, unknown>)['knowledgePointId'] = id
  void router.push({ query: next })
}
</script>

<template>
  <section class="evidence-page" aria-labelledby="evidence-title" :aria-busy="query.refreshing.value">
    <header class="evidence-head">
      <h1 id="evidence-title" tabindex="-1">学习证据</h1>
      <p class="evidence-lede">
        作业判题后，平台会把这次的结果记录下来。记录可能出现在正式提交之前，也可能先于提交完成。
        这里只陈述已经发生的事实，不给掌握度评分，也不做能力判断。
      </p>
      <p class="evidence-scope">{{ SCOPE_NOTICE }}</p>
    </header>

    <ApiState :status="query.status.value" :error="query.error.value" @retry="query.load()" />

    <template v-if="query.status.value === 'success' && view">
      <section class="evidence-matrix" aria-labelledby="matrix-title">
        <h2 id="matrix-title" class="matrix-title">判题结果 × 辅导介入</h2>

        <table class="matrix-table">
          <caption class="visually-hidden">判题结果与辅导介入两个维度的交叉计数</caption>
          <thead>
            <tr>
              <th scope="col" class="matrix-corner">判题结果</th>
              <th v-for="column in view.columns" :key="column.key" scope="col">{{ column.label }}</th>
              <th scope="col" class="matrix-total-col">小计</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="row in view.rows" :key="row.key">
              <th scope="row">{{ row.label }}</th>
              <td v-for="cell in row.cells" :key="cell.key">{{ cell.value }}</td>
              <td class="matrix-total-col">{{ row.total }}</td>
            </tr>
          </tbody>
          <tfoot>
            <tr>
              <th scope="row">小计</th>
              <td v-for="(sum, index) in view.columnTotals" :key="index">{{ sum }}</td>
              <td class="matrix-total-col">{{ view.grandTotal }}</td>
            </tr>
          </tfoot>
        </table>

        <p class="matrix-summary">
          共 <strong>{{ view.grandTotal }}</strong> 条证据，其中等待核对
          <strong>{{ view.unresolved }}</strong> 条（已包含在上面「情况不明」这一列中，不额外计入）。
        </p>

        <ul class="matrix-notes">
          <li v-for="note in MATRIX_NOTES" :key="note">{{ note }}</li>
        </ul>
      </section>

      <nav v-if="knowledgePoints.length || filtered" class="evidence-filter" aria-label="按知识点筛选">
        <button type="button" :aria-pressed="!filtered" @click="filterBy(null)">全部知识点</button>
        <button
          v-for="point in knowledgePoints"
          :key="point.id"
          type="button"
          :aria-pressed="knowledgePointId === point.id"
          @click="filterBy(point.id)"
        >
          {{ point.title }}
        </button>
      </nav>

      <section v-if="empty" class="evidence-empty">
        <h2>{{ filtered ? '这个知识点还没有判题证据' : '还没有判题证据' }}</h2>
        <p v-if="filtered">
          当前筛选下没有记录，上面的汇总也随筛选一起变为 0。可以切回全部知识点，或去做一份启用自动判题的作业。
        </p>
        <p v-else>
          当你完成并提交一份启用自动判题的作业，这里就会出现对应记录。
          如果判题先于提交发生，记录会标为「等待核对」，提交后自动补齐。
        </p>
        <div class="evidence-actions">
          <RouterLink class="evidence-link primary" :to="{ name: 'student-assignments' }">去看我的作业</RouterLink>
          <button v-if="filtered" type="button" class="evidence-link" @click="filterBy(null)">查看全部知识点</button>
        </div>
      </section>

      <ol v-else class="evidence-list">
        <li
          v-for="item in items"
          :key="`${item.assignmentId}-${item.workspaceRevision}-${item.knowledgePointId}`"
          class="evidence-row"
        >
          <details class="row-details">
            <summary class="row-summary">
              <span class="row-headline">{{ headline(item) }}</span>
              <span class="row-meta">
                <span class="row-point">{{ item.knowledgePointTitle ?? '未命名知识点' }}</span>
                <time class="row-time" :datetime="item.occurredAt">{{ occurredText(item.occurredAt) }}</time>
                <span
                  v-if="item.independenceResolved !== 1"
                  class="row-badge"
                  :data-tone="resolutionOf(item.independenceResolved).tone"
                >{{ resolutionOf(item.independenceResolved).label }}</span>
              </span>
            </summary>

            <div class="row-body">
              <dl class="row-facts">
                <div v-for="row in detailRows(item)" :key="row.label">
                  <dt>{{ row.label }}</dt>
                  <dd :data-tone="row.tone ?? 'neutral'">{{ row.value }}</dd>
                </div>
              </dl>

              <p class="row-note">全部规则通过只说明这一次任务达到了要求，不代表这个知识点已经掌握。</p>
              <p v-if="item.independenceResolved !== 1" class="row-note">
                {{ resolutionOf(item.independenceResolved).note }}
              </p>

              <p class="row-actions">
                <RouterLink
                  class="evidence-link"
                  :to="{ name: 'student-assignment', params: { id: item.assignmentId } }"
                >
                  回到这份作业
                </RouterLink>
              </p>
            </div>
          </details>
        </li>
      </ol>

      <nav v-if="lastPage > 1" class="evidence-pager" aria-label="分页">
        <button type="button" :disabled="page <= 1" @click="goPage(page - 1)">上一页</button>
        <span>第 {{ page }} / {{ lastPage }} 页，共 {{ total }} 条</span>
        <button type="button" :disabled="page >= lastPage" @click="goPage(page + 1)">下一页</button>
      </nav>
    </template>
  </section>
</template>

<style scoped>
@import './evidence.css';
</style>
