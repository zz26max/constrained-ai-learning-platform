<script setup lang="ts">
import { computed, nextTick, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { isInternalPath } from '../../app/router'
import { useAuthStore, type LoginFailure } from '../../stores/auth'

const auth = useAuthStore()
const route = useRoute()
const router = useRouter()

const username = ref('')
const password = ref('')
const showPassword = ref(false)
const year = new Date().getFullYear()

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
      document.getElementById('login-username')?.focus()
    }
    return
  }
  // 成功后恢复站内返回路径（FRONTEND.md 4）
  const ret = route.query.return
  const target = typeof ret === 'string' && isInternalPath(ret) ? ret : '/'
  await router.push(target)
}
</script>

<template>
  <div class="auth-login">
    <header class="login-head">
      <span class="brand-mark" aria-hidden="true">知</span>
      <span class="brand-name"><b>知学</b><small>学习平台</small></span>
    </header>

    <main class="login-pane">
      <p class="lp-lead">每一次尝试，<br /><span>都值得记录。</span></p>
      <p class="lp-sub">提问、修改和卡住的地方都会留下记录，帮你看清自己是怎么一步步学会的。</p>
      <figure class="lp-path">
        <svg viewBox="0 0 640 150" aria-hidden="true" focusable="false">
          <path class="lp-line" d="M40 132H120L180 112H280L340 86H440L500 58H560" pathLength="100" />
          <circle class="lp-ring" cx="560" cy="58" r="14" />
          <circle class="lp-dot" style="--d: 0.55s" cx="80" cy="132" r="4.5" />
          <circle class="lp-dot" style="--d: 1s" cx="240" cy="112" r="4.5" />
          <circle class="lp-dot" style="--d: 1.4s" cx="400" cy="86" r="4.5" />
          <circle class="lp-dot lp-dot-end" style="--d: 1.8s" cx="560" cy="58" r="6.5" />
        </svg>
        <figcaption class="lp-steps">
          <span>读要求</span><span>问 AI</span><span>自己写</span><span>看反馈</span>
        </figcaption>
      </figure>

      <section class="login-card" aria-labelledby="login-title">
        <p class="login-eyebrow">课程教学平台</p>
        <h1 id="login-title" tabindex="-1">登录</h1>
        <p class="login-sub">使用学校统一账号（学号 / 工号）登录。</p>

        <div v-if="auth.bootStatus === 'error'" class="notice notice-warn login-boot" role="alert">
          <p>无法连接服务，请确认后端是否已启动。</p>
          <button type="button" class="button secondary" @click="auth.retryBoot()">重试连接</button>
        </div>

        <form class="auth-form login-form" novalidate @submit.prevent="submit">
          <div class="form-field">
            <label for="login-username">学号 / 工号</label>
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

        <p class="login-note">请使用本人账号登录；遇到问题请联系任课教师或管理员。</p>
        <p class="login-register-link">
          还没有账号？<router-link :to="{ name: 'register' }">自助注册</router-link>
        </p>
      </section>
    </main>

    <footer class="login-legal">© {{ year }} 知学学习平台 · 仅限本校师生使用</footer>
  </div>
</template>

<style scoped>
/* 整幅墨域单栏：品牌印 → 衬线标语 → 琥珀学习路径 → 纸面表单卡，一条中轴读完 */
.auth-login {
  display: grid;
  grid-template-rows: auto 1fr auto;
  justify-items: center;
  gap: var(--space-4);
  min-height: 100vh;
  padding: 20px 20px 14px;
  background:
    radial-gradient(92% 58% at 50% -12%, var(--ink-field-raise), transparent 72%),
    repeating-linear-gradient(0deg, transparent 0 31px, rgb(242 244 236 / 4%) 31px 32px),
    var(--ink-field);
  color: var(--on-ink);
  font-family: var(--font-sans);
  scrollbar-color: var(--ink-field-line) var(--ink-field);
}
.auth-login::-webkit-scrollbar-track { background: var(--ink-field); }
.auth-login::-webkit-scrollbar-thumb { background: var(--ink-field-line); border-color: var(--ink-field); }

.login-head { display: flex; align-items: center; gap: 11px; animation: login-rise .5s cubic-bezier(.2, .7, .2, 1) both; }
.brand-mark { display: grid; place-items: center; width: 34px; height: 34px; border-radius: var(--radius-control); background: var(--amber); color: var(--ink-field); font-family: var(--font-display); font-size: 17px; font-weight: 700; }
.brand-name { display: grid; line-height: 1.25; }
.brand-name b { font-family: var(--font-display); font-size: 17px; font-weight: 700; letter-spacing: .08em; }
.brand-name small { font-size: 11.5px; color: var(--on-ink-muted); letter-spacing: .3px; }

.login-pane { display: grid; align-content: center; justify-items: center; gap: 10px; width: min(560px, 100%); min-width: 0; }
.lp-lead { margin: 0; font-family: var(--font-display); font-size: clamp(28px, 3.8vw, 40px); font-weight: 700; line-height: 1.32; letter-spacing: .02em; text-align: center; animation: login-rise .5s cubic-bezier(.2, .7, .2, 1) .04s both; }
.lp-lead span { color: var(--amber); }
.lp-sub { max-width: 30em; margin: 0; font-size: 13.5px; line-height: 1.8; text-align: center; color: var(--on-ink-muted); animation: login-rise .5s cubic-bezier(.2, .7, .2, 1) .12s both; }
.lp-path { width: min(420px, 100%); margin: 0; }
.lp-path svg { display: block; width: 100%; height: auto; overflow: visible; }
.lp-line { fill: none; stroke: var(--amber); stroke-width: 1.6; stroke-linecap: round; stroke-linejoin: round; stroke-dasharray: 100; vector-effect: non-scaling-stroke; opacity: .85; animation: login-draw 1.5s cubic-bezier(.5, .1, .2, 1) .3s both; }
.lp-dot { fill: var(--on-ink); }
.lp-dot-end { fill: var(--amber); }
.lp-dot, .lp-ring { transform-box: fill-box; transform-origin: center; }
.lp-dot { animation: login-pop .45s cubic-bezier(.2, .7, .2, 1) var(--d, .5s) both; }
.lp-ring { fill: none; stroke: var(--amber); stroke-width: 1.4; animation: login-ring .55s ease 1.95s both; }
.lp-steps { display: grid; grid-template-columns: repeat(4, 1fr); margin-top: 10px; font-size: 12.5px; color: var(--on-ink-muted); }
.lp-steps span { text-align: center; animation: login-rise .45s ease both; }
.lp-steps span:nth-child(1) { animation-delay: .6s; }
.lp-steps span:nth-child(2) { animation-delay: 1.05s; }
.lp-steps span:nth-child(3) { animation-delay: 1.45s; }
.lp-steps span:nth-child(4) { animation-delay: 1.85s; }
@keyframes login-draw { from { stroke-dashoffset: 100; } to { stroke-dashoffset: 0; } }
@keyframes login-pop { from { opacity: 0; transform: scale(.3); } to { opacity: 1; transform: none; } }
@keyframes login-ring { from { opacity: 0; transform: scale(.7); } to { opacity: 1; transform: none; } }
@keyframes login-rise { from { opacity: 0; transform: translateY(12px); } to { opacity: 1; transform: none; } }
@media (prefers-reduced-motion: reduce) {
  .login-head, .lp-lead, .lp-sub, .lp-line, .lp-dot, .lp-ring, .lp-steps span, .login-card { animation: none; }
}

/* 纸面表单卡：墨域上唯一亮面，落点靠投影而非边框 */
.login-card { width: min(432px, 100%); padding: 24px 32px 22px; background: var(--surface); color: var(--ink); border-radius: 12px; box-shadow: var(--shadow-dialog); animation: login-rise .55s cubic-bezier(.2, .7, .2, 1) .08s both; }
.login-eyebrow { margin: 0; font-size: 12px; font-weight: 600; letter-spacing: .1em; color: var(--accent); }
.login-card h1 { margin: 10px 0 0; font-family: var(--font-display); font-size: 28px; font-weight: 700; line-height: var(--lh-tight); letter-spacing: .04em; }
.login-sub { margin: 8px 0 0; font-size: 13.5px; line-height: 1.6; color: var(--muted); }
.login-form { display: grid; gap: 14px; margin-top: 18px; }
.form-field { display: grid; gap: 7px; }
.form-field label { font-size: 13px; font-weight: 600; line-height: 1.4; }
.form-field input { width: 100%; height: 46px; padding: 0 14px; border: 1px solid var(--line-control); border-radius: 8px; background: var(--surface); color: var(--ink); font: inherit; font-size: 15px; }
.form-field input:focus-visible { outline: 2px solid var(--focus-ring); outline-offset: 1px; }
.form-field input[readonly] { background: var(--sunken); color: var(--muted); }
.form-field input[aria-invalid="true"] { border-color: var(--red); background: var(--red-soft); }
.form-field input[aria-invalid="true"]:focus-visible { outline-color: var(--red); }
.password-control { position: relative; }
.password-control input { padding-right: 64px; }
.password-toggle { position: absolute; top: 50%; right: 3px; min-height: 40px; padding: 0 10px; border: 0; border-radius: 5px; background: none; color: var(--muted); font-size: 12px; cursor: pointer; transform: translateY(-50%); }
.password-toggle:hover { background: var(--sunken); color: var(--ink); }
.password-toggle:focus-visible { outline: 2px solid var(--focus-ring); outline-offset: 1px; }
.field-error { margin: 0; color: var(--red); font-size: 13px; }
.notice[role="alert"] { margin: 0; padding: 8px 10px; border: 0; border-radius: 4px; font-size: 13px; line-height: 1.55; }
.notice-error[role="alert"] { background: var(--red-soft); color: var(--red); }
.notice-warn[role="alert"] { background: var(--orange-soft); color: var(--orange); }
.login-boot { display: grid; gap: 8px; justify-items: start; margin-top: 20px !important; }
.login-boot p { margin: 0; }
.login-boot .button { min-height: 36px; padding: 0 12px; font-size: 13px; }
.login-submit { width: 100%; min-height: 46px; border-radius: 8px; font-size: 15px; font-weight: 600; letter-spacing: .02em; }
.login-submit[aria-busy="true"] { opacity: .75; cursor: progress; }
.request-id { text-align: left; }
.login-note { margin: 16px 0 0; padding-top: 12px; border-top: 1px solid var(--line); font-size: 12px; line-height: 1.7; color: var(--muted); }
.login-register-link { margin: 12px 0 0; font-size: 13px; color: var(--muted); }
.login-register-link a { color: var(--blue-text); text-decoration: none; font-weight: 500; }
.login-register-link a:hover { text-decoration: underline; }
.login-legal { font-size: 12px; color: var(--on-ink-muted); }

@media (max-height: 820px) and (min-width: 641px) {
  .auth-login { gap: var(--space-4); padding-top: 20px; }
  .login-pane { gap: var(--space-3); }
  .lp-lead { font-size: clamp(26px, 3.4vw, 36px); }
  .lp-path { width: min(400px, 100%); }
  .login-card { padding: 24px 30px 22px; }
  .login-form { gap: 14px; margin-top: 18px; }
}
@media (max-width: 640px) {
  .auth-login { gap: var(--space-4); padding: 20px 16px 14px; }
  .brand-mark { width: 30px; height: 30px; font-size: 15px; }
  .brand-name b { font-size: 16px; }
  .login-pane { gap: var(--space-3); }
  .lp-lead { font-size: 25px; line-height: 1.4; }
  .lp-lead br { display: none; }
  .lp-sub { font-size: 12.5px; line-height: 1.7; }
  .lp-path { width: 100%; }
  .lp-steps { margin-top: 6px; font-size: 11.5px; }
  .login-card { padding: 22px 18px 20px; border-radius: 10px; }
  .login-card h1 { font-size: 24px; }
}
</style>