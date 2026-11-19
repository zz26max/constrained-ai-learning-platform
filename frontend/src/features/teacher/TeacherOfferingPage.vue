<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { coursesApi, statsApi } from '../../api'
import type { components } from '../../api/generated/schema'
import ApiState from '../../components/ApiState.vue'
import AppIcon from '../../components/AppIcon.vue'
import { usePageQuery } from '../courses/use-page-query'
import { useCourseActions } from '../courses/use-course-actions'
import TeacherChaptersPanel from './TeacherChaptersPanel.vue'
import TeacherKnowledgePanel from './TeacherKnowledgePanel.vue'
import TeacherMembersPanel from './TeacherMembersPanel.vue'
import TeacherInvitesPanel from './TeacherInvitesPanel.vue'
import TeacherNoticesPanel from './TeacherNoticesPanel.vue'
import TeacherHelpPanel from './TeacherHelpPanel.vue'

const route = useRoute()
const router = useRouter()
const api = coursesApi()
const id = computed(() => typeof route.params.id === 'string' ? route.params.id : '')
const TABS = ['chapters', 'knowledge', 'members', 'invites', 'notices', 'help'] as const
type Tab = (typeof TABS)[number]
/** 页签状态保存在 URL（?tab=），默认 chapters；非法值回退默认，刷新、深链与浏览器后退都能恢复页签。 */
const tab = computed<Tab>(() => {
  const value = route.query.tab
  return typeof value === 'string' && (TABS as readonly string[]).includes(value) ? (value as Tab) : 'chapters'
})
function selectTab(next: Tab): void {
  if (tab.value === next) return
  // 切页签用 replace：不产生历史记录；仅查询参数变化不移动焦点（路由 afterEach 约定）。
  const query: Record<string, string> = {}
  for (const [key, value] of Object.entries(route.query)) {
    if (key !== 'tab' && typeof value === 'string' && value !== '') query[key] = value
  }
  if (next !== 'chapters') query['tab'] = next
  void router.replace({ query })
}
const archiveDialog = ref<HTMLDialogElement | null>(null)
const confirmArchive = ref(false)
const { pending, error: actionError, message, clearNotice, run } = useCourseActions()
const { data, status, error, load, clear } = usePageQuery<components['schemas']['OfferingDTO']>(async signal => (await api.getOffering(id.value, { signal })).data)
const readOnly = computed(() => data.value?.status !== 'active' || pending.value || status.value !== 'success')

// 统计卡片独立请求：失败只影响卡片区，不影响工作台其余部分。
const stats = usePageQuery(async signal => (await statsApi().getOfferingStats(id.value, { signal })).data)

watch(id, () => {
  closeArchive()
  clear()
  stats.clear()
  void load()
  void stats.load()
}, { immediate: true })

async function openArchive(): Promise<void> {
  if (readOnly.value) return
  clearNotice()
  confirmArchive.value = false
  await nextTick()
  archiveDialog.value?.showModal()
}
function closeArchive(): void { archiveDialog.value?.close(); confirmArchive.value = false }
function cancelArchive(event: Event): void { if (pending.value) event.preventDefault() }
async function archive(): Promise<void> {
  if (readOnly.value || !confirmArchive.value) return
  const owner = id.value
  const result = await run(token => api.archiveOffering(owner, { csrfToken: token }), '教学班已归档，历史内容仍可读取。')
  if (result === null || id.value !== owner) return
  closeArchive()
  await load()
}
onBeforeUnmount(closeArchive)
</script>

<template>
  <div class="workspace-page teacher-page">
    <RouterLink class="teacher-back" to="/teacher">返回教学工作台</RouterLink>
    <header class="workspace-heading">
      <div><h1 tabindex="-1">{{ data?.title ?? '教学班工作台' }}</h1><p v-if="data">{{ data.groupName }} · {{ data.termLabel }} · {{ data.teachers.map(teacher => teacher.displayName).join('、') }}</p><p v-else>管理当前教学班的课程内容与成员。</p></div>
      <div class="workspace-heading-actions">
        <RouterLink class="button secondary" :to="{ name: 'teacher-analytics', params: { id } }">学习分析</RouterLink>
        <button type="button" class="button secondary" :disabled="readOnly" @click="openArchive">归档教学班</button>
      </div>
    </header>
    <section class="stat-cards class-stats" aria-labelledby="class-stats-title">
      <header class="class-stats-heading">
        <h2 id="class-stats-title">班级统计</h2>
        <RouterLink class="button primary" :to="{ name: 'teacher-assignments', params: { offeringId: id } }">作业管理与批阅 <AppIcon name="arrowRight" :size="15" /></RouterLink>
      </header>
      <ApiState :status="stats.status.value" :error="stats.error.value" @retry="stats.load" />
      <ul v-if="stats.status.value === 'success' && stats.data.value" class="stat-card-list">
        <li class="stat-card" :class="{ 'stat-card-active': stats.data.value.pendingReviewCount > 0 }">
          <span class="muted">待批阅</span><strong>{{ stats.data.value.pendingReviewCount }}</strong>
        </li>
        <li class="stat-card"><span class="muted">进行中作业</span><strong>{{ stats.data.value.activeAssignmentCount }}</strong></li>
        <li class="stat-card"><span class="muted">学生</span><strong>{{ stats.data.value.studentCount }}</strong></li>
      </ul>
    </section>
    <ApiState :status="status" :error="error" @retry="load" />
    <p v-if="data?.status === 'archived'" class="notice notice-info" role="status">教学班已归档。章节、资料、知识点与邀请均为只读，历史成员和内容仍可查看。</p>
    <p v-if="message" class="notice notice-info" role="status">{{ message }}</p>
    <ApiState v-if="actionError" status="error" :error="actionError" />
    <template v-if="data">
      <nav class="teacher-tabs" aria-label="教学班管理区域">
        <button type="button" :aria-current="tab === 'chapters' ? 'page' : undefined" @click="selectTab('chapters')">章节与资料</button>
        <button type="button" :aria-current="tab === 'knowledge' ? 'page' : undefined" @click="selectTab('knowledge')">知识点</button>
        <button type="button" :aria-current="tab === 'members' ? 'page' : undefined" @click="selectTab('members')">班级成员</button>
        <button type="button" :aria-current="tab === 'invites' ? 'page' : undefined" @click="selectTab('invites')">邀请码</button>
        <button type="button" :aria-current="tab === 'notices' ? 'page' : undefined" @click="selectTab('notices')">公告</button>
        <button type="button" :aria-current="tab === 'help' ? 'page' : undefined" @click="selectTab('help')">学生求助</button>
      </nav>
      <TeacherChaptersPanel v-if="tab === 'chapters'" :offering-id="data.id" :read-only="readOnly" />
      <TeacherKnowledgePanel v-else-if="tab === 'knowledge'" :offering-id="data.id" :read-only="readOnly" />
      <TeacherMembersPanel v-else-if="tab === 'members'" :offering-id="data.id" />
      <TeacherNoticesPanel v-else-if="tab === 'notices'" :offering-id="data.id" :read-only="readOnly" />
      <TeacherHelpPanel v-else-if="tab === 'help'" :offering-id="data.id" />
      <TeacherInvitesPanel v-else :offering-id="data.id" :read-only="readOnly" />
    </template>
    <dialog ref="archiveDialog" class="teacher-dialog teacher-confirm" aria-labelledby="offering-archive-title" @cancel="cancelArchive" @close="confirmArchive = false">
      <h2 id="offering-archive-title">归档教学班</h2>
      <p>归档“{{ data?.title }}”后，将停止本班全部教学写入和学生新提交。该操作没有恢复入口，历史内容仍可查看。</p>
      <p class="teacher-muted">存在待批阅的当前提交时，服务端会拒绝归档。</p>
      <label class="teacher-checkbox"><input v-model="confirmArchive" type="checkbox" :disabled="pending" />我确认归档这个教学班</label>
      <ApiState v-if="actionError" status="error" :error="actionError" />
      <div class="teacher-dialog-actions"><button type="button" class="button secondary" :disabled="pending" @click="closeArchive">取消</button><button type="button" class="button primary" :disabled="pending || readOnly || !confirmArchive" @click="archive">{{ pending ? '正在归档…' : '确认归档' }}</button></div>
    </dialog>
  </div>
</template>

<style scoped>
.class-stats-heading {
  display: flex;
  flex-wrap: wrap;
  justify-content: space-between;
  align-items: center;
  gap: var(--space-2);
  margin-bottom: var(--space-3);
}
.class-stats-heading h2 { margin: 0; font-size: var(--fs-h3); }
.class-stats .stat-card-list { grid-template-columns: repeat(auto-fit, minmax(min(100%, 144px), 1fr)); }
.stat-card-active strong { color: var(--accent); }
</style>
