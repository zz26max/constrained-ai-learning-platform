<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, ref, watch } from 'vue'
import { RouterLink, RouterView, useRoute, useRouter } from 'vue-router'
import { API_MODE } from './api-mode'
import { useAuthStore } from '../stores/auth'
import { useNotificationsStore } from '../stores/notifications'
import { defaultEntry, isInternalPath } from './router'
import AppIcon from '../components/AppIcon.vue'
import AiAssistantHost from '../features/ai/AiAssistantHost.vue'
import { useAiStore } from '../features/ai/use-ai-store'

const props = defineProps<{studentVisual?:boolean}>()
const auth = useAuthStore(), router = useRouter(), route = useRoute()
const notifications = useNotificationsStore()
const ai = useAiStore()
const loggingOut = ref(false), menuOpen = ref(false), menuTrigger = ref<HTMLButtonElement | null>(null)
const sidebarCollapsed = ref(localStorage.getItem('zhixue.sidebar.collapsed') === 'true')
watch(sidebarCollapsed, collapsed => localStorage.setItem('zhixue.sidebar.collapsed', String(collapsed)))
function toggleSidebar() { sidebarCollapsed.value = !sidebarCollapsed.value }
const dualRole = computed(() => auth.identity?.roles.includes('student') && auth.identity.roles.includes('teacher'))
const role = computed(() => route.path.startsWith('/teacher') ? 'teacher' : auth.identity?.roles.includes('student') ? 'student' : auth.identity?.roles.includes('teacher') ? 'teacher' : 'account')
const adminAccount = computed(() => role.value === 'account' && auth.identity?.roles.includes('admin'))
const roleLabel = computed(() => role.value === 'teacher' ? '教师' : role.value === 'student' ? '学生' : adminAccount.value ? '管理员' : '账号')
const aiAvailable = computed(() => auth.phase === 'authenticated' && (role.value === 'student' || role.value === 'teacher') && ai.context !== null && !ai.context.inline)
const analyticsPage = computed(() => ['student-progress-select', 'student-progress', 'student-evidence',
  'teacher-analytics-entry', 'teacher-analytics'].includes(String(route.name)))
const aiFullscreenOpen = computed(() => aiAvailable.value && ai.open && ai.expanded)
const aiDockedOpen = computed(() => aiAvailable.value && ai.open && !ai.expanded)
let previousAiRole: string | null = null
watch(role, next => {
  if (previousAiRole !== null && previousAiRole !== next) ai.resetSession()
  previousAiRole = next
}, { immediate: true })
const generalChatRoute = computed(() => auth.phase === 'authenticated' && role.value === 'student'
  && route.meta.requiresRole === 'student'
  && !['student-assignment', 'student-tutoring', 'student-workspace', 'student-help-new'].includes(String(route.name)))
watch(generalChatRoute, enabled => ai.configureStudentChat(enabled), { immediate: true })
const studentNavGroups = [
  {label:'学习中心', items:[
    {to:'/student/home', label:'学习首页', icon:'home', active: () => route.path === '/student/home'},
    {to:'/course', label:'我的课程', icon:'book', active: () => route.path.startsWith('/course') || route.path.startsWith('/resource') || route.path.startsWith('/student/notices') || route.path.includes('/notices')},
    {to:'/student/assignments', label:'我的作业', icon:'clipboard', active: () => route.path.startsWith('/student/assignments') || route.path.startsWith('/student/workspaces')},
  ]},
  {label:'进度与计划', items:[
    {to:'/student/progress', label:'学习记录', icon:'chart', active: () => route.path.startsWith('/student/progress')},
    {to:'/student/calendar', label:'学习日历', icon:'calendar', active: () => route.path === '/student/calendar'},
  ]},
  {label:'沟通与支持', items:[
    {to:'/student/messages', label:'消息通知', icon:'bell', active: () => route.path === '/student/messages'},
    {to:'/student/help-requests', label:'我的求助', icon:'help', active: () => route.path.startsWith('/student/help-requests')},
  ]},
]
const studentNav = studentNavGroups.flatMap(group => group.items)
const teacherNav = [
  {to:'/teacher', label:'教学工作台', icon:'home', active: () => route.path.startsWith('/teacher') && route.path !== '/teacher/calendar' && route.path !== '/teacher/analytics'},
  {to:'/teacher/analytics', label:'学习分析', icon:'chart', active: () => route.path === '/teacher/analytics' || route.path.endsWith('/analytics')},
  {to:'/teacher/calendar', label:'教学日历', icon:'calendar', active: () => route.path === '/teacher/calendar'},
]
const accountNav = [
  { to: '/debug/session', label: '账号与服务', icon: 'home', active: () => route.name === 'session' },
]
const nav = computed(() => role.value === 'teacher' ? teacherNav : role.value === 'student' ? studentNav : adminAccount.value ? accountNav : [])
const navGroups = computed(() => role.value === 'student' ? studentNavGroups : [{label:null, items:nav.value}])
const location = computed(() => route.path.includes('/teacher/assignments') || route.path.includes('/teacher/submissions') ? '作业与批阅' : nav.value.find(item => item.active())?.label ?? '账号信息')
/** 学生页面的展示样式和消息入口。 */
const studentShell = computed(() => Boolean(props.studentVisual) && auth.phase === 'authenticated' && role.value === 'student')
const immersiveChapter = computed(() => studentShell.value && route.name === 'chapter' && !dualRole.value)
const navigation = ref<HTMLElement | null>(null)
const termLabel = computed(() => auth.config?.terms.find(t => t.id === auth.config?.currentTermId)?.label)
const unreadMessages = computed(() => notifications.unread)
const messageEntryLabel = computed(() => unreadMessages.value === null || unreadMessages.value === 0 ? '消息通知' : `消息通知，${unreadMessages.value} 条未读`)
watch(() => auth.phase, phase => {
  if (phase === 'anonymous') notifications.reset()
  if (phase === 'anonymous' && route.meta.requiresAuth) void router.replace({ name: 'login', query: isInternalPath(route.fullPath) ? { return: route.fullPath } : {} })
})
// 记录打开菜单的按钮：顶栏汉堡按钮与手机端底部"更多"共用，关闭后焦点回到触发处。
let menuOpener: HTMLElement | null = null
function toggleMenu(e: Event) { menuOpener = e.currentTarget as HTMLElement; menuOpen.value = !menuOpen.value }
function closeMenu() { if (menuOpen.value) { menuOpen.value = false; void nextTick(() => (menuOpener ?? menuTrigger.value)?.focus()) } }
watch(() => route.fullPath, closeMenu)
function keydown(e: KeyboardEvent) { if(e.key === 'Escape') closeMenu() }
watch(menuOpen, async open => {
  if (!open) return
  await nextTick()
  if (!menuOpen.value) return
  const firstLink = navigation.value?.querySelector<HTMLElement>('nav a')
  const focusTarget = firstLink ?? navigation.value
  focusTarget?.focus()
})
window.addEventListener('keydown', keydown)
onBeforeUnmount(() => window.removeEventListener('keydown', keydown))
async function logout() {
  if(loggingOut.value) return
  loggingOut.value = true
  const ok = await auth.logout()
  loggingOut.value = false
  if(ok) await router.replace({name:'login'})
}
function skipToMain() { document.getElementById('main-content')?.focus() }
</script>
<template>
  <div class="app-shell" :class="{'student-space':auth.phase==='authenticated' && role==='student','student-release':studentShell,'immersive-chapter':immersiveChapter,'chapter-reading':route.name === 'chapter','ai-available':aiAvailable,'ai-fullscreen-open':aiFullscreenOpen,'ai-desktop-open':aiDockedOpen}">
    <a class="skip-link" href="#" :inert="aiFullscreenOpen" @click.prevent="skipToMain">跳到主要内容</a>
    <header v-if="API_MODE === 'mock'" class="mock-banner" role="status">模拟模式 · 全部数据为虚构，不访问真实接口</header>
    <div :class="{'authenticated-layout':auth.phase === 'authenticated','sidebar-collapsed':auth.phase === 'authenticated' && sidebarCollapsed}" :inert="aiFullscreenOpen">
      <button v-if="menuOpen" class="sidebar-backdrop" aria-label="关闭导航" @click="closeMenu" />
      <aside v-if="auth.phase === 'authenticated'" id="workspace-navigation" ref="navigation" class="workspace-sidebar" :class="{'is-open':menuOpen,'has-grouped-navigation':role === 'student'}" aria-label="知学导航" tabindex="-1">
        <div class="sidebar-heading">
          <RouterLink class="workspace-brand" data-kubai-trigger :to="defaultEntry(auth.identity)">
            <span class="workspace-brand-mark"><AppIcon name="book" :size="24" trigger="parent" /></span>
            <strong>知学</strong>
          </RouterLink>
          <button v-if="!immersiveChapter" class="sidebar-toggle" aria-controls="workspace-navigation" :aria-expanded="!sidebarCollapsed" :aria-label="sidebarCollapsed ? '展开侧边栏' : '收起侧边栏'" :title="sidebarCollapsed ? '展开侧边栏' : '收起侧边栏'" @click="toggleSidebar"><span class="sidebar-toggle-icons" aria-hidden="true"><AppIcon class="sidebar-toggle-close" name="panelLeftClose" /><AppIcon class="sidebar-toggle-open" name="panelLeftOpen" /></span></button>
        </div>
        <label v-if="dualRole" class="role-select"><span class="role-select-caption">工作空间</span><span class="role-select-compact" aria-hidden="true">{{roleLabel}}</span><select :value="role" aria-label="切换工作空间" @change="router.push(($event.target as HTMLSelectElement).value === 'teacher' ? '/teacher' : '/student/home')"><option value="student">学生工作空间</option><option value="teacher">教师工作空间</option></select></label>
        <p v-else class="sidebar-role">{{roleLabel}}工作空间</p>
        <nav aria-label="主导航" :class="{'nav-groups':role === 'student'}">
          <div v-for="group in navGroups" :key="group.label ?? role" class="nav-group" :role="group.label ? 'group' : undefined" :aria-label="group.label ?? undefined">
            <RouterLink v-for="item in group.items" :key="item.label" :to="item.to" custom v-slot="{href,navigate}">
              <a :href="href" class="nav-item" data-kubai-trigger :class="{'is-active':item.active()}" :aria-current="item.active() ? 'page' : undefined" :title="sidebarCollapsed || immersiveChapter ? item.label : undefined" @click="navigate">
                <AppIcon :name="item.icon" trigger="parent" /><span class="nav-label">{{ item.label }}</span>
              </a>
            </RouterLink>
          </div>
        </nav>
        <div class="workspace-user"><span class="user-avatar">{{ auth.identity?.displayName.slice(0,1) }}</span><div><strong>{{ auth.identity?.displayName }}</strong><small>{{roleLabel}}</small></div><button class="button secondary" data-kubai-trigger :disabled="loggingOut" @click="logout"><AppIcon class="logout-icon" name="logout" trigger="parent" /><span class="logout-label">退出</span></button><p v-if="auth.logoutFailure" role="alert">{{ auth.logoutFailure }}</p></div>
      </aside>
      <div class="workspace-body">
        <header v-if="auth.phase === 'authenticated'" class="workspace-topbar">
          <button ref="menuTrigger" class="menu-toggle" data-kubai-trigger aria-controls="workspace-navigation" :aria-expanded="menuOpen" aria-label="打开导航" @click="toggleMenu"><AppIcon name="menu" trigger="parent" /></button>
          <span v-if="!studentShell">{{roleLabel}}工作空间 <span class="crumb-divider">/</span> {{ location }}</span>
          <div class="topbar-account">
            <span class="muted">{{ termLabel }}</span>
            <div v-if="aiAvailable" id="ai-header-slot" :hidden="!analyticsPage || ai.open"></div>
            <RouterLink v-if="studentShell" class="topbar-messages" data-kubai-trigger to="/student/messages" :aria-label="messageEntryLabel">
              <AppIcon name="bell" trigger="parent" />
              <span v-if="unreadMessages" class="topbar-unread" aria-hidden="true">{{ unreadMessages > 99 ? '99+' : unreadMessages }}</span>
            </RouterLink>
            <span class="user-avatar">{{ auth.identity?.displayName.slice(0,1) }}</span>
          </div>
        </header>
        <main id="main-content" class="app-main" :class="{'business-main':auth.phase === 'authenticated'}" tabindex="-1"><RouterView /></main>
      </div>
    </div>
    <nav v-if="auth.phase==='authenticated' && role==='student'" class="mobile-primary-nav" :inert="aiFullscreenOpen" aria-label="手机主导航">
      <RouterLink v-for="item in [studentNav[0]!,studentNav[2]!,studentNav[1]!,studentNav[5]!]" :key="item.to" :to="item.to" :aria-current="item.active()?'page':undefined"><AppIcon :name="item.icon" />{{ item.label.replace('学习首页','首页').replace('我的','').replace('消息通知','消息') }}</RouterLink>
      <button data-kubai-trigger aria-controls="workspace-navigation" :aria-expanded="menuOpen" aria-label="更多导航" @click="toggleMenu"><AppIcon name="menu" trigger="parent" />更多</button>
    </nav>
    <AiAssistantHost v-if="aiAvailable" :in-header="analyticsPage" />
  </div>
</template>
