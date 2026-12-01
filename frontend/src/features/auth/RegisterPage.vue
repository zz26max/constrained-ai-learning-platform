<script setup lang="ts">
import { computed, nextTick, ref } from 'vue'
import AuthLayout from './AuthLayout.vue'
import { useRoute, useRouter } from 'vue-router'
import { isInternalPath } from '../../app/router'
import { useAuthStore, type RegisterFailure } from '../../stores/auth'

const auth = useAuthStore()
const route = useRoute()
const router = useRouter()
const returnQuery = computed(() => {
  const path = route.query.return
  return typeof path === 'string' && isInternalPath(path) ? { return: path } : {}
})

type RegisterStep = 'basic' | 'mode' | 'personal-confirm' | 'school-role' | 'school-student' | 'school-teacher'

const step = ref<RegisterStep>('basic')
const mode = ref<'personal' | 'school'>('personal')
const role = ref<'student' | 'teacher'>('student')

const username = ref('')
const displayName = ref('')
const password = ref('')
const confirmPassword = ref('')
const inviteCode = ref('')
const createClass = ref(true)
const className = ref('')
const showPassword = ref(false)
const basicErrors = ref<string[]>([])

const submitting = computed(() => auth.registerStatus === 'loading')
const failure = computed<RegisterFailure | null>(() => auth.registerFailure)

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
  if (failure.value.kind === 'username-taken' || failure.value.kind === 'invalid-invite' || failure.value.kind === 'unavailable') {
    return 'notice-error'
  }
  return 'notice-warn'
})

const stepNumber = computed(() => step.value === 'basic' ? 1 : step.value === 'mode' ? 2 : step.value === 'personal-confirm' || step.value === 'school-role' ? 3 : 4)
const totalSteps = computed(() => mode.value === 'personal' ? 3 : 4)

const stepTitle = computed(() => {
  switch (step.value) {
    case 'basic': return '创建账号'
    case 'mode': return '选择学习模式'
    case 'personal-confirm': return '个人自学模式'
    case 'school-role': return '学校模式 - 选择角色'
    case 'school-student': return '学校模式 - 学生注册'
    case 'school-teacher': return '学校模式 - 教师注册'
  }
})

function validateBasic(): boolean {
  const errors: string[] = []
  if (username.value.length < 3 || username.value.length > 32) {
    errors.push('用户名须为 3-32 字符')
  }
  if (!/^[a-z0-9._-]+$/.test(username.value)) {
    errors.push('用户名只能包含小写字母、数字、点、下划线和连字符')
  }
  if (!displayName.value.trim() || displayName.value.length > 50) {
    errors.push('显示名称须为 1-50 字符')
  }
  if (password.value.length < 8 || password.value.length > 64) {
    errors.push('密码须为 8-64 字符')
  }
  if (!/[A-Z]/.test(password.value) || !/[a-z]/.test(password.value) || !/[0-9]/.test(password.value)) {
    errors.push('密码须包含大写、小写字母和数字')
  }
  if (password.value !== confirmPassword.value) {
    errors.push('两次输入的密码不一致')
  }
  basicErrors.value = errors
  return errors.length === 0
}

function nextStep(): void {
  if (step.value === 'basic') {
    if (!validateBasic()) return
    step.value = 'mode'
  } else if (step.value === 'mode') {
    if (mode.value === 'personal') {
      step.value = 'personal-confirm'
    } else {
      step.value = 'school-role'
    }
  } else if (step.value === 'school-role') {
    if (role.value === 'student') {
      step.value = 'school-student'
    } else {
      step.value = 'school-teacher'
    }
  }
}

function prevStep(): void {
  if (step.value === 'mode') {
    step.value = 'basic'
  } else if (step.value === 'personal-confirm' || step.value === 'school-role') {
    step.value = 'mode'
  } else if (step.value === 'school-student' || step.value === 'school-teacher') {
    step.value = 'school-role'
  }
}

function onEnter(event: KeyboardEvent): void {
  if (event.isComposing || !(event.target instanceof HTMLInputElement)) return
  event.preventDefault()
  void submit()
}

async function submit(): Promise<void> {
  if (submitting.value) return
  // Enter advances the current step; it must not bypass mode/role confirmation.
  if (step.value === 'basic' || step.value === 'mode' || step.value === 'school-role') {
    nextStep()
    return
  }
  if (!validateBasic()) {
    step.value = 'basic'
    await nextTick()
    document.getElementById('register-username')?.focus()
    return
  }

  const ok = await auth.register({
    username: username.value,
    password: password.value,
    displayName: displayName.value,
    mode: mode.value,
    role: mode.value === 'school' ? role.value : undefined,
    inviteCode: mode.value === 'school' && role.value === 'student' ? inviteCode.value : undefined,
    createClass: mode.value === 'school' && role.value === 'teacher' ? createClass.value : undefined,
    className: mode.value === 'school' && role.value === 'teacher' && createClass.value
      ? className.value.trim() || undefined
      : undefined,
  })

  if (!ok) {
    let focusId: string | undefined
    if (failure.value?.kind === 'username-taken') {
      step.value = 'basic'
      focusId = 'register-username'
    } else if (failure.value?.kind === 'invalid-invite') {
      step.value = 'school-student'
      focusId = 'register-invite-code'
    } else if (failure.value?.kind === 'validation') {
      const fields = fieldErrors.value.map(item => item.field)
      if (fields.some(field => ['username', 'password', 'displayName'].includes(field))) {
        step.value = 'basic'
        focusId = fields.includes('username') ? 'register-username' : fields.includes('password') ? 'register-password' : 'register-display-name'
      } else if (fields.includes('inviteCode')) {
        step.value = 'school-student'
        focusId = 'register-invite-code'
      }
    }
    if (focusId) {
      await nextTick()
      document.getElementById(focusId)?.focus()
    }
    return
  }

  const ret = route.query.return
  const target = typeof ret === 'string' && isInternalPath(ret) ? ret : '/'
  await router.replace(target)
}
</script>

<template>
  <AuthLayout>
    <section class="register-card" aria-labelledby="register-title">
        <p class="register-eyebrow">步骤 {{ stepNumber }} / {{ totalSteps }}</p>
        <h1 id="register-title" tabindex="-1">{{ stepTitle }}</h1>
        <p v-if="step === 'personal-confirm' || step === 'school-student' || step === 'school-teacher'" class="field-hint">注册用户名：{{ username }}</p>

        <form class="auth-form register-form" novalidate @submit.prevent="submit" @keydown.enter="onEnter">
          <p
            v-if="failure !== null && failure.kind !== 'validation'"
            class="notice notice-top"
            :class="failureNoticeClass"
            role="alert"
          >
            {{ failure.message }}
          </p>

          <p v-if="failure !== null && auth.lastRequestId !== null" class="request-id request-id-top">
            requestId: {{ auth.lastRequestId }}
          </p>

          <!-- Step 1: Basic Info -->
          <template v-if="step === 'basic'">
            <div v-if="basicErrors.length > 0" class="validation-errors" role="alert">
              <p v-for="(error, index) in basicErrors" :key="index" class="validation-error-item">
                {{ error }}
              </p>
            </div>

            <div class="form-field">
              <label for="register-username">用户名</label>
              <input
                id="register-username"
                v-model="username"
                name="username"
                type="text"
                autocomplete="username"
                placeholder="3-32 位字母、数字、点、下划线或连字符"
                :readonly="submitting"
                :aria-invalid="fieldMessages('username').length > 0 ? 'true' : undefined"
              />
              <p v-for="message in fieldMessages('username')" :key="message" class="field-error">
                {{ message }}
              </p>
            </div>

            <div class="form-field">
              <label for="register-display-name">显示名称</label>
              <input
                id="register-display-name"
                v-model="displayName"
                name="displayName"
                type="text"
                autocomplete="name"
                placeholder="1-50 字符"
                :readonly="submitting"
                :aria-invalid="fieldMessages('displayName').length > 0 ? 'true' : undefined"
              />
              <p v-for="message in fieldMessages('displayName')" :key="message" class="field-error">
                {{ message }}
              </p>
            </div>

            <div class="form-field">
              <label for="register-password">密码</label>
              <div class="password-control">
                <input
                  id="register-password"
                  v-model="password"
                  name="password"
                  :type="showPassword ? 'text' : 'password'"
                  autocomplete="new-password"
                  placeholder="8-64 位，含大小写字母和数字"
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

            <div class="form-field">
              <label for="register-confirm-password">确认密码</label>
              <input
                id="register-confirm-password"
                v-model="confirmPassword"
                name="confirmPassword"
                :type="showPassword ? 'text' : 'password'"
                autocomplete="new-password"
                placeholder="再次输入密码"
                :readonly="submitting"
              />
            </div>

            <button type="button" class="button primary register-submit" @click="nextStep">
              下一步
            </button>
          </template>

          <!-- Step 2: Mode Selection -->
          <template v-else-if="step === 'mode'">
            <div class="mode-selection">
              <button
                type="button"
                class="mode-option"
                :class="{ active: mode === 'personal' }"
                @click="mode = 'personal'"
              >
                <div class="mode-icon">📚</div>
                <h3>个人自学</h3>
                <p>注册后即可开始学习个人自学课程（含示例作业与 AI 辅导）</p>
              </button>
              <button
                type="button"
                class="mode-option"
                :class="{ active: mode === 'school' }"
                @click="mode = 'school'"
              >
                <div class="mode-icon">🏫</div>
                <h3>学校课程</h3>
                <p>使用邀请码加入班级或创建班级</p>
              </button>
            </div>

            <div class="button-group">
              <button type="button" class="button secondary" @click="prevStep">上一步</button>
              <button type="button" class="button primary" @click="nextStep">下一步</button>
            </div>
          </template>

          <!-- Step 3a: Personal Confirm -->
          <template v-else-if="step === 'personal-confirm'">
            <div class="confirm-box">
              <p class="confirm-text">你选择了<strong>个人自学模式</strong>。注册后即可打开默认 Web 课程，阅读讲义、完成练习自测，并在卡住时向 AI 求助。</p>
            </div>

            <div class="button-group">
              <button type="button" class="button secondary" @click="prevStep">上一步</button>
              <button type="submit" class="button primary" :disabled="submitting" :aria-busy="submitting ? 'true' : undefined">
                {{ submitting ? '注册中…' : '完成注册' }}
              </button>
            </div>
          </template>

          <!-- Step 3b: School Role Selection -->
          <template v-else-if="step === 'school-role'">
            <div class="mode-selection">
              <button
                type="button"
                class="mode-option"
                :class="{ active: role === 'student' }"
                @click="role = 'student'"
              >
                <div class="mode-icon">🎓</div>
                <h3>我是学生</h3>
                <p>使用邀请码加入教师的课程班</p>
              </button>
              <button
                type="button"
                class="mode-option"
                :class="{ active: role === 'teacher' }"
                @click="role = 'teacher'"
              >
                <div class="mode-icon">👨‍🏫</div>
                <h3>我是教师</h3>
                <p>创建班级并生成邀请码给学生</p>
              </button>
            </div>

            <div class="button-group">
              <button type="button" class="button secondary" @click="prevStep">上一步</button>
              <button type="button" class="button primary" @click="nextStep">下一步</button>
            </div>
          </template>

          <!-- Step 4a: School Student -->
          <template v-else-if="step === 'school-student'">
            <div class="form-field">
              <label for="register-invite-code">邀请码</label>
              <input
                id="register-invite-code"
                v-model="inviteCode"
                name="inviteCode"
                type="text"
                placeholder="请输入教师提供的邀请码"
                :readonly="submitting"
                :aria-invalid="fieldMessages('inviteCode').length > 0 ? 'true' : undefined"
              />
              <p v-for="message in fieldMessages('inviteCode')" :key="message" class="field-error">
                {{ message }}
              </p>
              <p class="field-hint">邀请码由教师创建，用于加入课程班。</p>
            </div>

            <div class="button-group">
              <button type="button" class="button secondary" @click="prevStep">上一步</button>
              <button type="submit" class="button primary" :disabled="submitting" :aria-busy="submitting ? 'true' : undefined">
                {{ submitting ? '注册中…' : '完成注册' }}
              </button>
            </div>
          </template>

          <!-- Step 4b: School Teacher -->
          <template v-else-if="step === 'school-teacher'">
            <div class="form-field checkbox-field">
              <label class="checkbox-label">
                <input
                  v-model="createClass"
                  type="checkbox"
                  name="createClass"
                  :disabled="submitting"
                />
                <span>创建我的第一个班级</span>
              </label>
              <p class="field-hint">注册后可以立即创建一个班级，并生成邀请码给学生加入。</p>
            </div>

            <div v-if="createClass" class="form-field">
              <label for="register-class-name">班级名称（可选）</label>
              <input
                id="register-class-name"
                v-model="className"
                type="text"
                name="className"
                maxlength="60"
                placeholder="我的班级"
                autocomplete="off"
                :readonly="submitting"
              />
              <p class="field-hint">留空时默认叫「我的班级」，注册后也能在班级设置里改。</p>
            </div>

            <div class="button-group">
              <button type="button" class="button secondary" @click="prevStep">上一步</button>
              <button type="submit" class="button primary" :disabled="submitting" :aria-busy="submitting ? 'true' : undefined">
                {{ submitting ? '注册中…' : '完成注册' }}
              </button>
            </div>
          </template>
        </form>

        <p class="register-note">
          已有账号？<router-link :to="{ name: 'login', query: returnQuery }">返回登录</router-link>
        </p>
    </section>
  </AuthLayout>
</template>

<style scoped>
.register-eyebrow {
  margin: 0;
  font-size: 12px;
  font-weight: 600;
  letter-spacing: .1em;
  color: var(--blue);
}

.register-card h1 {
  margin: 12px 0 0;
  font-size: 28px;
  font-weight: 700;
  line-height: var(--lh-tight);
  letter-spacing: .5px;
}

.register-form {
  display: grid;
  gap: 16px;
  margin-top: 26px;
}

.form-field {
  display: grid;
  gap: 7px;
}

.form-field label {
  font-size: 13px;
  font-weight: 600;
  line-height: 1.4;
}

.form-field input[type="text"],
.form-field input[type="password"] {
  width: 100%;
  height: 48px;
  padding: 0 14px;
  border: 1px solid var(--line-control);
  border-radius: 8px;
  background: var(--surface);
  color: var(--ink);
  font: inherit;
  font-size: 15px;
}

.form-field input:focus-visible {
  outline: 2px solid var(--focus-ring);
  outline-offset: 1px;
}

.form-field input[readonly] {
  background: var(--sunken);
  color: var(--muted);
}

.form-field input[aria-invalid="true"] {
  border-color: var(--red);
  background: var(--red-soft);
}

.form-field input[aria-invalid="true"]:focus-visible {
  outline-color: var(--red);
}

.password-control {
  position: relative;
}

.password-control input {
  padding-right: 64px;
}

.password-toggle {
  position: absolute;
  top: 50%;
  right: 3px;
  min-height: 40px;
  padding: 0 10px;
  border: 0;
  border-radius: 5px;
  background: none;
  color: var(--muted);
  font-size: 12px;
  cursor: pointer;
  transform: translateY(-50%);
}

.password-toggle:hover {
  background: var(--sunken);
  color: var(--ink);
}

.password-toggle:focus-visible {
  outline: 2px solid var(--focus-ring);
  outline-offset: 1px;
}

.field-error {
  margin: 0;
  color: var(--red);
  font-size: 13px;
}

.field-hint {
  margin: 0;
  color: var(--muted);
  font-size: 12px;
  line-height: 1.6;
}

.mode-selection {
  display: grid;
  gap: 12px;
  margin: 8px 0;
}

.mode-option {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 20px;
  border: 2px solid var(--line);
  border-radius: 10px;
  background: var(--surface);
  cursor: pointer;
  transition: all 0.2s ease;
  text-align: left;
  font: inherit;
  color: var(--ink);
}

.mode-option:hover {
  border-color: var(--blue);
  background: var(--sunken);
}

.mode-option.active {
  border-color: var(--blue);
  background: var(--accent-subtle);
}

.mode-icon {
  font-size: 32px;
}

.mode-option h3 {
  margin: 0;
  font-size: 16px;
  font-weight: 600;
}

.mode-option p {
  margin: 0;
  font-size: 13px;
  color: var(--muted);
  line-height: 1.6;
}

.confirm-box {
  padding: 16px;
  background: var(--sunken);
  border-radius: 8px;
  margin: 8px 0;
}

.confirm-text {
  margin: 0;
  font-size: 14px;
  line-height: 1.7;
  color: var(--ink);
}

.confirm-text strong {
  color: var(--blue);
}

.checkbox-field {
  margin: 8px 0;
}

.checkbox-label {
  display: flex;
  align-items: center;
  gap: 10px;
  cursor: pointer;
  font-size: 14px;
}

.checkbox-label input[type="checkbox"] {
  width: 18px;
  height: 18px;
  cursor: pointer;
}

.button-group {
  display: flex;
  gap: 12px;
  margin-top: 8px;
}

.button {
  flex: 1;
  min-height: 48px;
  padding: 0 20px;
  border: 0;
  border-radius: 8px;
  font-size: 15px;
  font-weight: 600;
  cursor: pointer;
  transition: all 0.2s ease;
}

.button.primary {
  background: var(--blue);
  color: #fff;
}

.button.primary:hover:not(:disabled) {
  background: var(--blue-hover);
}

.button.primary:disabled {
  opacity: 0.6;
  cursor: not-allowed;
}

.button.secondary {
  background: var(--surface);
  color: var(--ink);
  border: 1px solid var(--line);
}

.button.secondary:hover:not(:disabled) {
  background: var(--sunken);
}

.register-submit {
  width: 100%;
}

.register-submit[aria-busy="true"] {
  opacity: 0.75;
  cursor: progress;
}

.notice[role="alert"] {
  margin: 0;
  padding: 8px 10px;
  border: 0;
  border-radius: 4px;
  font-size: 13px;
  line-height: 1.55;
}

.notice-error[role="alert"] {
  background: var(--red-soft);
  color: var(--red);
}

.notice-warn[role="alert"] {
  background: var(--orange-soft);
  color: var(--orange);
}

.notice-top {
  margin-bottom: 20px;
  padding: 12px 16px;
  border-radius: 6px;
  font-size: 14px;
  font-weight: 500;
  text-align: center;
}

.request-id-top {
  margin-top: -12px;
  margin-bottom: 16px;
  text-align: center;
}

.validation-errors {
  margin-bottom: 20px;
  padding: 12px 16px;
  background: var(--red-soft);
  border-radius: 6px;
}

.validation-error-item {
  margin: 0;
  font-size: 14px;
  color: var(--red);
  line-height: 1.6;
}

.validation-error-item + .validation-error-item {
  margin-top: 4px;
}

.request-id {
  text-align: left;
  font-size: 12px;
  color: var(--muted);
}

.register-note {
  margin: 20px 0 0;
  padding-top: 16px;
  border-top: 1px solid var(--line);
  font-size: 13px;
  line-height: 1.7;
  color: var(--muted);
  text-align: center;
}

.register-note a {
  color: var(--blue);
  text-decoration: none;
  font-weight: 600;
}

.register-note a:hover {
  text-decoration: underline;
}

.register-legal {
  margin-top: 20px;
  font-size: 12px;
  color: var(--muted);
}

</style>
