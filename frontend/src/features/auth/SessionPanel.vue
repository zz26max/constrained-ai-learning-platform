<script setup lang="ts">
import { computed, ref } from 'vue'
import { useRouter } from 'vue-router'
import type { components } from '../../api/generated/schema'
import { useAuthStore } from '../../stores/auth'

type Role = components['schemas']['Role']

const ROLE_LABELS: Record<Role, string> = {
  student: '学生',
  teacher: '教师',
  admin: '管理员',
}

const auth = useAuthStore()
const router = useRouter()
const loggingOut = ref(false)
const logoutFailed = ref(false)

const identity = computed(() => auth.identity)
const config = computed(() => auth.config)
const unknownRoles = computed(
  () => identity.value?.roles.filter((role) => !(role in ROLE_LABELS)) ?? [],
)
const roleLabels = computed(
  () =>
    identity.value?.roles.map((role) => {
      const label = ROLE_LABELS[role as Role]
      return label === undefined ? `未知角色（${role}）` : label
    }) ?? [],
)

function formatBeijingTime(iso: string): string {
  const date = new Date(iso)
  if (Number.isNaN(date.getTime())) return '—'
  return new Intl.DateTimeFormat('zh-CN', {
    timeZone: 'Asia/Shanghai',
    dateStyle: 'medium',
    timeStyle: 'medium',
  }).format(date)
}

const serverTimeLabel = computed(() =>
  config.value === null ? '—' : formatBeijingTime(config.value.serverTime),
)

const currentTermLabel = computed(() => {
  const cfg = config.value
  if (cfg === null) return '—'
  if (cfg.currentTermId === null) return '未设置'
  const term = cfg.terms.find((item) => item.id === cfg.currentTermId)
  return term === undefined ? '已设置' : term.label
})

const features = computed(() => {
  if (config.value === null) return []
  return [
    { label: 'AI 辅导', enabled: config.value.features.aiTutoring },
    { label: '学习分析', enabled: config.value.features.learningAnalytics },
    { label: '运行检查', enabled: config.value.features.serverChecks },
  ]
})
const enabledFeatureCount = computed(() => features.value.filter(feature => feature.enabled).length)

async function logout(): Promise<void> {
  if (loggingOut.value) return
  loggingOut.value = true
  logoutFailed.value = false
  const ok = await auth.logout()
  loggingOut.value = false
  if (ok) {
    await router.push({ name: 'login' })
  } else {
    logoutFailed.value = true
  }
}
</script>

<template>
  <div class="workspace-page account-page">
    <header class="workspace-heading">
      <div><h1 tabindex="-1">账号与服务</h1></div>
    </header>

    <div v-if="auth.bootStatus === 'error'" class="notice notice-error" role="alert">
      <p>无法连接服务，请确认后端是否已启动。</p>
      <button type="button" class="button secondary" @click="auth.retryBoot()">重试连接</button>
    </div>

    <ul v-if="config !== null" class="stat-card-list account-overview" aria-label="服务概览">
      <li class="stat-card"><span class="muted">当前学期</span><strong>{{ currentTermLabel }}</strong></li>
      <li class="stat-card"><span class="muted">已开放功能</span><strong>{{ enabledFeatureCount }} / {{ features.length }}</strong></li>
      <li class="stat-card"><span class="muted">接口版本</span><strong>{{ config.apiVersion }}</strong></li>
    </ul>

    <div class="account-grid">
      <section class="surface account-panel" aria-labelledby="config-title">
        <header class="account-panel-heading"><h2 id="config-title">服务配置</h2></header>
        <template v-if="config !== null">
          <ul class="account-features" aria-label="功能开关">
            <li v-for="feature in features" :key="feature.label">
              <span>{{ feature.label }}</span>
              <span class="tag" :class="feature.enabled ? 'tag-on' : 'tag-off'">
                {{ feature.enabled ? '已开放' : '未开放' }}
              </span>
            </li>
          </ul>
          <dl class="account-details">
            <div>
              <dt>服务器时间</dt>
              <dd><time :datetime="config.serverTime">{{ serverTimeLabel }}</time> <small>北京时间</small></dd>
            </div>
            <div><dt>时区</dt><dd>{{ config.timezone }}</dd></div>
          </dl>
        </template>
        <p v-else class="account-empty">暂未取得服务配置。</p>
      </section>

      <section class="surface account-panel" aria-labelledby="identity-title">
        <header class="account-panel-heading"><h2 id="identity-title">当前身份</h2></header>
        <template v-if="identity !== null">
          <dl class="account-details">
            <div><dt>姓名</dt><dd>{{ identity.displayName }}</dd></div>
            <div><dt>用户名</dt><dd>{{ identity.username }}</dd></div>
            <div><dt>角色</dt><dd>{{ roleLabels.join('、') }}</dd></div>
          </dl>
          <p
            v-if="unknownRoles.length > 0"
            class="notice notice-error"
            role="alert"
          >
            接口返回了未知的角色值（{{ unknownRoles.join('、') }}），页面无法安全显示；
            requestId: {{ auth.identityRequestId ?? '（未记录）' }}
          </p>
        </template>
        <p v-else class="account-empty">尚未取得身份信息。</p>
        <div class="account-actions">
          <button type="button" class="button secondary" :disabled="loggingOut" @click="logout">
            {{ loggingOut ? '退出中…' : '退出登录' }}
          </button>
          <p v-if="logoutFailed && auth.logoutFailure !== null" class="field-error" role="alert">
            {{ auth.logoutFailure }}
          </p>
          <p v-if="logoutFailed && auth.lastRequestId !== null" class="request-id">
            requestId: {{ auth.lastRequestId }}
          </p>
          <button
            v-if="logoutFailed && auth.phase === 'anonymous'"
            type="button"
            class="button secondary"
            @click="router.push({ name: 'login' })"
          >重新登录</button>
        </div>
      </section>

    </div>
  </div>
</template>

<style scoped>
.account-page { container-type: inline-size; max-width: 1160px; }
.account-overview {
  grid-template-columns: minmax(0, 1fr);
  gap: var(--space-3);
  margin-bottom: var(--space-5);
}
.account-overview strong { font-size: var(--fs-h2); line-height: var(--lh-tight); overflow-wrap: anywhere; }
.account-grid { display: grid; gap: var(--space-4); align-items: start; }
.account-panel { min-width: 0; }
.account-panel-heading {
  padding: var(--space-3) var(--space-4);
  border-bottom: 1px solid var(--line);
}
.account-panel-heading h2 { margin: 0; font-size: var(--fs-h3); }
.account-details, .account-features { margin: 0; padding: 0; }
.account-features { list-style: none; }
.account-features li, .account-details div {
  display: flex;
  justify-content: space-between;
  align-items: baseline;
  gap: var(--space-3);
  padding: var(--space-3) var(--space-4);
  font-size: var(--fs-control);
  overflow-wrap: anywhere;
}
.account-features li { border-bottom: 1px solid var(--line); }
.account-details div { justify-content: start; }
.account-details div + div { border-top: 1px solid var(--line); }
.account-details dt { flex: 0 0 72px; color: var(--muted); }
.account-details dd { margin: 0; min-width: 0; }
.account-details small { display: inline-block; color: var(--muted); font-size: var(--fs-micro); }
.account-features .tag { flex-shrink: 0; }
.account-features .tag-on { color: var(--accent); background: var(--accent-subtle); }
.account-features .tag-off { color: var(--muted); background: var(--sunken); }
.account-panel > .notice { margin-inline: var(--space-4); }
.account-empty { margin: 0; padding: var(--space-4); color: var(--muted); font-size: var(--fs-control); }
.account-actions {
  display: grid;
  justify-items: start;
  gap: var(--space-2);
  padding: var(--space-3) var(--space-4);
  border-top: 1px solid var(--line);
}
@container (min-width: 500px) {
  .account-overview { grid-template-columns: minmax(0, 1.4fr) repeat(2, minmax(0, 1fr)); }
}
@container (min-width: 680px) {
  .account-grid { grid-template-columns: minmax(0, 1.55fr) minmax(0, 1fr); }
}
@container (max-width: 499px) {
  .account-overview { grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .account-overview .stat-card:first-child { grid-column: 1/-1; }
}
</style>
