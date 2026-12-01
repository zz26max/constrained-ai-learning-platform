<script setup lang="ts">
import { computed, nextTick, ref } from 'vue'
import AuthLayout from './AuthLayout.vue'
import { useRoute, useRouter } from 'vue-router'
import { isInternalPath } from '../../app/router'
import { useAuthStore, type LoginFailure } from '../../stores/auth'

const auth = useAuthStore()
const route = useRoute()
const router = useRouter()
const returnQuery = computed(() => {
  const path = route.query.return
  return typeof path === 'string' && isInternalPath(path) ? { return: path } : {}
})

const username = ref('')
const password = ref('')
const showPassword = ref(false)

const submitting = computed(() => auth.loginStatus === 'loading')
const failure = computed<LoginFailure | null>(() => auth.loginFailure)
const fieldErrors = computed(() =>
  failure.value !== null && failure.value.kind === 'validation' ? failure.value.fields : [],
)

function fieldMessages(name: string): string[] {
  return fieldErrors.value
    .filter((item) => item.field === name)
    .map((item) => item.message)
}

const failureNoticeClass = computed(() => {
  if (failure.value === null) return 'notice-info'
  if (failure.value.kind === 'credentials' || failure.value.kind === 'unavailable') {
    return 'notice-error'
  }
  return 'notice-warn'
})

async function submit(): Promise<void> {
  if (submitting.value) return
  const ok = await auth.login(username.value, password.value)
  if (!ok) {
    if (failure.value?.kind === 'credentials') {
      await nextTick()
      const input = document.getElementById('login-password') as HTMLInputElement | null
      input?.focus()
      input?.select()
    }
    return
  }
  // 成功后恢复站内返回路径（FRONTEND.md 4）
  const ret = route.query.return
  const target = typeof ret === 'string' && isInternalPath(ret) ? ret : '/'
  await router.replace(target)
}
</script>

<template>
  <AuthLayout>
    <section class="login-card" aria-labelledby="login-title">
        <h1 id="login-title" tabindex="-1">登录知学</h1>
        <p class="login-sub">使用学校账号或注册时的用户名登录。</p>

        <div v-if="auth.bootStatus === 'error'" class="notice notice-warn login-boot" role="alert">
          <p>无法连接服务，请确认后端是否已启动。</p>
          <button type="button" class="button secondary" @click="auth.retryBoot()">重试连接</button>
        </div>

        <form class="auth-form login-form" novalidate @submit.prevent="submit">
          <div class="form-field">
            <label for="login-username">学号 / 工号 / 用户名</label>
            <input
              id="login-username"
              v-model="username"
              name="username"
              type="text"
              autocomplete="username"
              :readonly="submitting"
              :aria-invalid="fieldMessages('username').length > 0 ? 'true' : undefined"
            />
            <p v-for="message in fieldMessages('username')" :key="message" class="field-error">
              {{ message }}
            </p>
          </div>

          <div class="form-field">
            <label for="login-password">密码</label>
            <div class="password-control">
              <input
                id="login-password"
                v-model="password"
                name="password"
                :type="showPassword ? 'text' : 'password'"
                autocomplete="current-password"
                :readonly="submitting"
                :aria-invalid="fieldMessages('password').length > 0 ? 'true' : undefined"
              />
              <button
                type="button"
                class="password-toggle"
                :aria-label="showPassword ? '隐藏密码' : '显示密码'"
                :aria-pressed="showPassword"
                @click="showPassword = !showPassword"
              >
                {{ showPassword ? '隐藏' : '显示' }}
              </button>
            </div>
            <p v-for="message in fieldMessages('password')" :key="message" class="field-error">
              {{ message }}
            </p>
          </div>

          <p
            v-if="failure !== null && failure.kind !== 'validation'"
            class="notice"
            :class="failureNoticeClass"
            role="alert"
          >
            {{ failure.message }}
          </p>

          <button
            type="submit"
            class="button primary login-submit"
            :disabled="submitting"
            :aria-busy="submitting ? 'true' : undefined"
          >
            {{ submitting ? '正在登录…' : '登录' }}
          </button>

          <p v-if="failure !== null && auth.lastRequestId !== null" class="request-id">
            requestId: {{ auth.lastRequestId }}
          </p>
        </form>

        <details class="login-note"><summary>账号遇到问题？</summary><p>请核对用户名和密码。学校账号可联系任课教师或管理员协助。</p></details>
        <p class="login-register-link">
          个人自学或加入学校课程？<router-link :to="{ name: 'register', query: returnQuery }">自助注册</router-link>
        </p>
    </section>
  </AuthLayout>
</template>

<style scoped>
.login-card h1 {margin: 12px 0 0; font-size: 30px; font-weight: 700; line-height: var(--lh-tight); letter-spacing: .5px}
.login-sub {margin: 8px 0 0; font-size: 13.5px; line-height: 1.6; color: var(--muted)}
.login-form {display: grid; gap: 16px; margin-top: 26px}
.form-field {display: grid; gap: 7px}
.form-field label {font-size: 13px; font-weight: 600; line-height: 1.4}
.form-field input {width: 100%; height: 48px; padding: 0 14px; border: 1px solid var(--line-control); border-radius: 8px; background: var(--surface); color: var(--ink); font: inherit; font-size: 15px}
.form-field input:focus-visible {outline: 2px solid var(--focus-ring); outline-offset: 1px}
.form-field input[readonly] {background: var(--sunken); color: var(--muted)}
.form-field input[aria-invalid="true"] {border-color: var(--red); background: var(--red-soft)}
.form-field input[aria-invalid="true"]:focus-visible {outline-color: var(--red)}
.password-control {position: relative}
.password-control input {padding-right: 64px}
.password-toggle {position: absolute; top: 50%; right: 3px; min-height: 40px; padding: 0 10px; border: 0; border-radius: 5px; background: none; color: var(--muted); font-size: 12px; cursor: pointer; transform: translateY(-50%)}
.password-toggle:hover {background: var(--sunken); color: var(--ink)}
.password-toggle:focus-visible {outline: 2px solid var(--focus-ring); outline-offset: 1px}
.field-error {margin: 0; color: var(--red); font-size: 13px}
.notice[role="alert"] {margin: 0; padding: 8px 10px; border: 0; border-radius: 4px; font-size: 13px; line-height: 1.55}
.notice-error[role="alert"] {background: var(--red-soft); color: var(--red)}
.notice-warn[role="alert"] {background: var(--orange-soft); color: var(--orange)}
.login-boot {display: grid; gap: 8px; justify-items: start; margin-top: 20px !important}
.login-boot p {margin: 0}
.login-boot .button {min-height: 36px; padding: 0 12px; font-size: 13px}
.login-submit {width: 100%; min-height: 48px; border-radius: 8px; font-size: 15px; font-weight: 600; letter-spacing: .02em}
.login-submit[aria-busy="true"] {opacity: .75; cursor: progress}
.request-id {text-align: left}
.login-note {margin: 20px 0 0; padding-top: 16px; border-top: 1px solid var(--line); font-size: 12px; line-height: 1.7; color: var(--muted)}
.login-register-link {margin: 12px 0 0; font-size: 13px; color: var(--muted)}
.login-register-link a {color: var(--blue); text-decoration: none; font-weight: 500}
.login-register-link a:hover {text-decoration: underline}
.login-legal {margin-top: 20px; font-size: 12px; color: var(--muted)}

</style>
