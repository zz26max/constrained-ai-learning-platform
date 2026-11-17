<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, reactive, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { coursesApi } from '../../api'
import type { components } from '../../api/generated/schema'
import ApiState from '../../components/ApiState.vue'
import AppIcon from '../../components/AppIcon.vue'
import { useAuthStore } from '../../stores/auth'
import { usePageQuery } from '../courses/use-page-query'
import { useCourseActions } from '../courses/use-course-actions'
import CourseCover from '../student/visual/CourseCover.vue'
import TeacherPagination from './TeacherPagination.vue'
import TeacherWorkbenchSummary from './TeacherWorkbenchSummary.vue'

type OfferingPage = components['schemas']['OfferingPage']
type BaseCoursePage = components['schemas']['BaseCoursePage']
type BaseCourseDTO = components['schemas']['BaseCourseDTO']
type OfferingWrite = components['schemas']['OfferingWrite']

const api = coursesApi()
const auth = useAuthStore()
const router = useRouter()
const termId = ref('')
const page = ref(1)
const selectedOfferingId = ref('')
const basePage = ref(1)
const dialog = ref<HTMLDialogElement | null>(null)
const showCreate = ref(false)
const selectedCourse = ref<BaseCourseDTO | null>(null)
const form = reactive<Pick<OfferingWrite, 'title' | 'groupName' | 'termId' | 'progressUnit'>>({ title: '', groupName: '', termId: '', progressUnit: 'chapter' })
const { pending, error: actionError, message, clearNotice, run } = useCourseActions()
const { data, status, error, load } = usePageQuery<OfferingPage>(async signal => (await api.listTeacherOfferings({ page: page.value, pageSize: 20, ...(termId.value ? { termId: termId.value } : {}) }, { signal })).data)
const bases = usePageQuery<BaseCoursePage>(async signal => (await api.listBaseCourses({ page: basePage.value, pageSize: 20 }, { signal })).data)
const basesData = bases.data
const basesStatus = bases.status
const basesError = bases.error
const terms = computed(() => auth.config?.terms ?? [])
const currentTerm = computed(() => terms.value.find(term => term.id === auth.config?.currentTermId)?.label)
const canCreate = computed(() => auth.config !== null && terms.value.length > 0)
const formValid = computed(() => selectedCourse.value !== null && form.title.trim().length > 0 && form.groupName.trim().length > 0 && terms.value.some(term => term.id === form.termId))
const shownOfferings = computed(() => status.value === 'success' ? data.value?.items ?? [] : [])
const workloadOffering = computed(() => shownOfferings.value.find(offering => offering.id === selectedOfferingId.value)
  ?? shownOfferings.value.find(offering => offering.status === 'active')
  ?? shownOfferings.value[0])

watch([termId, page], ([nextTerm, nextPage], [previousTerm]) => {
  if (nextTerm !== previousTerm && nextPage !== 1) {
    page.value = 1
    return
  }
  void load()
}, { immediate: true })
watch(basePage, () => { if (showCreate.value) void bases.load() })

async function openCreate(): Promise<void> {
  if (!canCreate.value || pending.value) return
  clearNotice()
  selectedCourse.value = null
  form.title = ''
  form.groupName = ''
  form.termId = auth.config?.currentTermId ?? ''
  form.progressUnit = 'chapter'
  basePage.value = 1
  showCreate.value = true
  await nextTick()
  dialog.value?.showModal()
  void bases.load()
}

function chooseCourse(course: BaseCourseDTO): void {
  selectedCourse.value = course
  if (!form.title.trim()) form.title = course.title
}

function closeCreate(): void {
  if (pending.value) return
  dialog.value?.close()
  showCreate.value = false
  selectedCourse.value = null
}

function cancelCreate(event: Event): void {
  if (pending.value) event.preventDefault()
}

async function create(): Promise<void> {
  if (pending.value || !formValid.value || !canCreate.value || selectedCourse.value === null) return
  const body: OfferingWrite = { courseId: selectedCourse.value.id, title: form.title.trim(), groupName: form.groupName.trim(), termId: form.termId, progressUnit: form.progressUnit }
  const result = await run(token => api.createOffering(body, { csrfToken: token }), '教学班已创建。')
  if (result === null) return
  closeCreate()
  await router.push(`/teacher/offerings/${result.id}`)
}

onBeforeUnmount(() => { selectedCourse.value = null; dialog.value?.close() })
</script>

<template>
  <div class="workspace-page teacher-page teacher-workbench">
    <header class="workspace-heading">
      <div><h1 tabindex="-1">教学工作台</h1></div>
      <button class="button primary" type="button" :disabled="!canCreate || pending" @click="openCreate">创建教学班</button>
    </header>
    <p v-if="auth.config === null" class="notice notice-warn">学期配置暂不可用，当前不能创建教学班。</p>
    <p v-else-if="!terms.length" class="notice notice-info">尚未配置学期，不能创建教学班。请联系管理员配置学期。</p>
    <section v-if="workloadOffering" class="workbench-section" aria-labelledby="teacher-workload-title">
      <header class="workbench-section-head">
        <h2 id="teacher-workload-title">待处理任务</h2>
        <label class="workbench-select" for="teacher-workload-offering">
          教学班
          <select id="teacher-workload-offering" :value="workloadOffering.id" @change="selectedOfferingId = ($event.target as HTMLSelectElement).value">
            <option v-for="offering in shownOfferings" :key="offering.id" :value="offering.id">{{ offering.title }} · {{ offering.groupName }}</option>
          </select>
        </label>
      </header>
      <TeacherWorkbenchSummary :offering-id="workloadOffering.id" />
    </section>
    <section class="workbench-section workbench-courses" aria-labelledby="teacher-offerings-title">
      <header class="workbench-section-head">
        <div class="workbench-section-title">
          <h2 id="teacher-offerings-title">授课教学班</h2>
          <span v-if="status === 'success' && data" class="muted">{{ data.total }} 个</span>
        </div>
        <label class="workbench-select" for="teacher-term">
          学期
          <select id="teacher-term" v-model="termId">
            <option value="">{{ currentTerm ? `当前学期 · ${currentTerm}` : '当前学期（未设置）' }}</option>
            <option v-for="term in terms" :key="term.id" :value="term.id">{{ term.label }}</option>
          </select>
        </label>
      </header>
      <ApiState :status="status" :error="error" @retry="load" />
      <template v-if="status === 'success' && data">
        <div v-if="!data.items.length" class="surface teacher-empty"><h3>该学期暂无授课教学班</h3><p>可切换学期或创建教学班。</p></div>
        <div v-else class="surface workbench-course-table">
          <div class="workbench-course-labels workbench-course-grid" aria-hidden="true">
            <span>教学班</span><span>学期</span><span>状态</span><span>操作</span>
          </div>
          <ul class="teacher-offering-list">
            <li v-for="offering in data.items" :key="offering.id" class="workbench-course-grid">
              <div class="workbench-course-name">
                <CourseCover :mark="offering.mark" thumbnail />
                <div>
                  <h3><RouterLink :to="{ name: 'teacher-offering', params: { id: offering.id } }">{{ offering.title }}</RouterLink></h3>
                  <p>{{ offering.groupName }}<template v-if="offering.teachers.length"> · {{ offering.teachers.map(teacher => teacher.displayName).join('、') }}</template></p>
                </div>
              </div>
              <span class="workbench-course-term">{{ offering.termLabel }}</span>
              <span class="tag" :class="offering.status === 'active' ? 'tag-on' : 'tag-off'">{{ offering.status === 'active' ? '开课中' : offering.status === 'archived' ? '已归档' : '状态不兼容' }}</span>
              <RouterLink class="workbench-row-action" :to="{ name: 'teacher-offering', params: { id: offering.id } }" :aria-label="`管理教学班：${offering.title}`">管理 <AppIcon name="arrowRight" :size="15" /></RouterLink>
            </li>
          </ul>
        </div>
        <TeacherPagination :page="data.page" :page-size="data.pageSize" :total="data.total" label="教学班" @change="page = $event" />
      </template>
    </section>
    <p v-if="message && !showCreate" class="notice notice-info" role="status">{{ message }}</p>
    <dialog v-if="showCreate" ref="dialog" class="teacher-dialog" aria-labelledby="offering-create-title" @cancel="cancelCreate" @close="showCreate = false; selectedCourse = null">
      <div class="teacher-dialog-heading"><h2 id="offering-create-title">创建教学班</h2><button type="button" class="button secondary" :disabled="pending" @click="closeCreate">关闭</button></div>
      <form class="teacher-form" @submit.prevent="create">
        <fieldset :disabled="pending">
          <legend>课程与教学班信息</legend>
          <ApiState :status="basesStatus" :error="basesError" @retry="bases.load" />
          <div v-if="basesStatus === 'success' && basesData" class="teacher-base-select">
            <p v-if="!basesData.items.length" class="teacher-muted">当前没有允许开班的基础课程。</p>
            <label v-for="course in basesData.items" :key="course.id" class="teacher-radio"><input type="radio" name="base-course" :checked="selectedCourse?.id === course.id" @change="chooseCourse(course)" /><span>{{ course.title }} <small>{{ course.mark }}</small></span></label>
            <TeacherPagination :page="basesData.page" :page-size="basesData.pageSize" :total="basesData.total" label="基础课程" @change="basePage = $event" />
          </div>
          <p v-if="selectedCourse" class="teacher-muted">已选择：{{ selectedCourse.title }}</p>
          <label for="offering-title">教学班标题</label><input id="offering-title" v-model="form.title" required maxlength="200" />
          <label for="offering-group">班级名称</label><input id="offering-group" v-model="form.groupName" required maxlength="200" />
          <label for="offering-term">学期</label><select id="offering-term" v-model="form.termId" required><option disabled value="">请选择已配置的学期</option><option v-for="term in terms" :key="term.id" :value="term.id">{{ term.label }}</option></select>
          <label for="offering-progress">进度口径</label><select id="offering-progress" v-model="form.progressUnit"><option value="chapter">必修章节</option><option value="assignment">必修作业</option></select>
          <button class="button primary" type="submit" :disabled="pending || !formValid || !canCreate">{{ pending ? '正在创建…' : '创建教学班' }}</button>
        </fieldset>
        <ApiState v-if="actionError" status="error" :error="actionError" />
      </form>
    </dialog>
  </div>
</template>

<style scoped>
.workbench-section + .workbench-section { margin-top: var(--space-5); }
.workbench-section-head, .workbench-section-title {
  display: flex;
  align-items: center;
  gap: var(--space-3);
}
.workbench-section-head {
  flex-wrap: wrap;
  justify-content: space-between;
  margin-bottom: var(--space-3);
}
.workbench-section-head h2 { margin: 0; font-size: var(--fs-h3); }
.workbench-section-title > span { font-size: var(--fs-meta); }
.workbench-select {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  min-width: 0;
  color: var(--muted);
  font-size: var(--fs-meta);
}
.workbench-select select {
  min-width: 0;
  max-width: min(68vw, 360px);
  min-height: var(--min-touch);
  padding: var(--space-2);
  border: 1px solid var(--line-control);
  border-radius: var(--radius-control);
  background: var(--surface);
  color: var(--ink);
  font: inherit;
}
.workbench-courses { container-type: inline-size; }
.workbench-course-grid {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(124px, .34fr) 92px 68px;
  align-items: center;
  gap: var(--space-2) var(--space-4);
  padding: var(--space-2) var(--space-4);
}
.workbench-course-labels {
  border-bottom: 1px solid var(--line);
  border-radius: var(--radius-panel) var(--radius-panel) 0 0;
  background: var(--canvas);
  color: var(--muted);
  font-size: var(--fs-meta);
}
.workbench-course-name {
  display: grid;
  grid-template-columns: auto minmax(0, 1fr);
  align-items: center;
  gap: var(--space-3);
  min-width: 0;
  overflow-wrap: anywhere;
}
.workbench-course-name h3 { margin: 0; font-size: var(--fs-control); line-height: var(--lh-tight); }
.workbench-course-name a { color: var(--ink); text-decoration: none; }
.workbench-course-name p, .workbench-course-term { margin: var(--space-1) 0 0; color: var(--muted); font-size: var(--fs-meta); overflow-wrap: anywhere; }
.workbench-course-grid .tag { justify-self: start; }
.workbench-row-action {
  display: inline-flex;
  align-items: center;
  gap: var(--space-1);
  justify-self: start;
  min-height: var(--min-touch);
  color: var(--accent);
  font-size: var(--fs-meta);
  text-decoration: none;
}
.workbench-course-name a:hover, .workbench-row-action:hover { text-decoration: underline; }
@container (max-width: 650px) {
  .workbench-course-labels { display: none; }
  .workbench-course-grid { grid-template-columns: minmax(0, 1fr) auto auto; }
  .workbench-course-name { grid-column: 1/-1; }
  .workbench-course-term { margin: 0; }
}
</style>
