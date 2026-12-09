<script setup>
import { computed, reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useAuthStore } from '@/stores/auth'

const auth = useAuthStore()
const route = useRoute()
const router = useRouter()

const mode = ref('login')
const loading = ref(false)
const errorText = ref('')
const formRef = ref(null)

const form = reactive({
  username: '',
  password: '',
  nickname: '',
})

const isRegister = computed(() => mode.value === 'register')
const submitLabel = computed(() => {
  if (loading.value) return '请稍候…'
  return isRegister.value ? '创建账号' : '登录'
})

const rules = computed(() => ({
  username: [
    { required: true, message: '请输入用户名', trigger: 'blur' },
    {
      pattern: /^[a-zA-Z0-9_]{4,20}$/,
      message: '需为 4-20 位字母、数字或下划线',
      trigger: 'blur',
    },
  ],
  password: isRegister.value
    ? [
        { required: true, message: '请输入密码', trigger: 'blur' },
        { min: 6, max: 32, message: '密码长度需为 6-32 位', trigger: 'blur' },
      ]
    : [{ required: true, message: '请输入密码', trigger: 'blur' }],
  nickname: [{ max: 32, message: '昵称不能超过 32 位', trigger: 'blur' }],
}))

function switchMode(next) {
  if (mode.value === next) return
  mode.value = next
  errorText.value = ''
  formRef.value?.clearValidate()
}

/** 只接受站内相对路径，避免 redirect 参数被拿来做开放跳转 */
function safeRedirect(value) {
  if (typeof value === 'string' && value.startsWith('/') && !value.startsWith('//')) {
    return value
  }
  return '/'
}

async function submit() {
  if (loading.value || !formRef.value) return
  const valid = await formRef.value.validate().catch(() => false)
  if (!valid) return

  loading.value = true
  errorText.value = ''
  try {
    if (isRegister.value) {
      await auth.register({
        username: form.username,
        password: form.password,
        nickname: form.nickname || undefined,
      })
    } else {
      await auth.login({ username: form.username, password: form.password })
    }
    await router.replace(safeRedirect(route.query.redirect))
  } catch (error) {
    errorText.value = error.message || '操作失败，请稍后重试'
  } finally {
    loading.value = false
  }
}
</script>

<template>
  <section class="auth-page">
    <div class="auth-card">
      <div class="brand">
        <span class="brand-mark">旅</span>
        <span class="brand-name">旅荐</span>
      </div>

      <h1 class="title headline">{{ isRegister ? '创建账号' : '欢迎回来' }}</h1>
      <p class="meta subtitle">
        {{ isRegister ? '注册后即可收藏地点、生成个人行程。' : '登录以同步你的收藏、评分与行程。' }}
      </p>

      <el-form
        ref="formRef"
        :model="form"
        :rules="rules"
        label-position="top"
        hide-required-asterisk
        class="form"
        @submit.prevent="submit"
      >
        <el-form-item prop="username">
          <template #label><span class="field-label">用户名</span></template>
          <el-input
            v-model.trim="form.username"
            size="large"
            placeholder="4-20 位字母、数字或下划线"
            autocomplete="username"
            autofocus
          />
        </el-form-item>

        <el-form-item v-if="isRegister" prop="nickname">
          <template #label><span class="field-label">昵称<span class="optional">（可选）</span></span></template>
          <el-input
            v-model.trim="form.nickname"
            size="large"
            placeholder="不填则使用用户名"
            autocomplete="nickname"
          />
        </el-form-item>

        <el-form-item prop="password">
          <template #label><span class="field-label">密码</span></template>
          <el-input
            v-model="form.password"
            type="password"
            size="large"
            show-password
            :placeholder="isRegister ? '6-32 位' : '输入密码'"
            :autocomplete="isRegister ? 'new-password' : 'current-password'"
            @keyup.enter="submit"
          />
        </el-form-item>

        <p v-if="errorText" class="error-banner" role="alert">{{ errorText }}</p>

        <button class="btn btn--primary submit" type="button" :disabled="loading" @click="submit">
          {{ submitLabel }}
        </button>
      </el-form>

      <p class="switch">
        {{ isRegister ? '已有账号？' : '还没有账号？' }}
        <button
          class="link"
          type="button"
          @click="switchMode(isRegister ? 'login' : 'register')"
        >
          {{ isRegister ? '去登录' : '立即注册' }}
        </button>
      </p>
    </div>
  </section>
</template>

<style scoped>
.auth-page {
  min-height: calc(100vh - var(--nav-h));
  display: grid;
  place-items: center;
  padding: var(--sp-7) var(--sp-5);
}

.auth-card {
  width: 100%;
  max-width: 400px;
  background: var(--surface);
  border-radius: var(--r-panel);
  box-shadow: var(--shadow-1);
  padding: var(--sp-7);
}

.brand {
  display: inline-flex;
  align-items: center;
  gap: var(--sp-2);
}

.brand-mark {
  width: 22px;
  height: 22px;
  border-radius: 7px;
  background: var(--fill-dark);
  color: var(--ink-inverse);
  font-size: 12px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

.brand-name {
  font-size: 13.5px;
  font-weight: 600;
  letter-spacing: -0.01em;
}

.headline {
  margin-top: var(--sp-6);
}

.subtitle {
  margin-top: var(--sp-2);
}

.form {
  margin-top: var(--sp-6);
}

.field-label {
  font-size: 12px;
  color: var(--ink-2);
}

.optional {
  color: var(--ink-3);
}

.submit {
  width: 100%;
  height: 46px;
  margin-top: var(--sp-2);
  font-size: 14px;
}

.submit:disabled {
  opacity: 0.6;
  cursor: default;
}

.error-banner {
  margin: 0 0 var(--sp-3);
  padding: 10px 12px;
  border-radius: var(--r-md);
  background: rgba(192, 57, 43, 0.08);
  color: #b42318;
  font-size: 12.5px;
  line-height: 1.5;
}

.switch {
  margin-top: var(--sp-5);
  font-size: 12.5px;
  color: var(--ink-3);
  text-align: center;
}

.link {
  color: var(--accent);
  font-size: 12.5px;
}

.link:hover {
  color: var(--accent-hover);
}

/* Element Plus 表单：标签与输入框尺寸对齐设计规范 */
:deep(.el-form-item) {
  margin-bottom: var(--sp-4);
}

:deep(.el-form-item__label) {
  padding-bottom: 6px;
  line-height: 1.4;
}

:deep(.el-input__wrapper) {
  height: 46px;
}

:deep(.el-form-item__error) {
  padding-top: 4px;
  font-size: 11.5px;
}

@media (max-width: 900px) {
  .auth-page {
    padding: var(--sp-5) var(--sp-4);
    align-items: start;
  }

  .auth-card {
    padding: var(--sp-6);
    margin-top: var(--sp-5);
  }
}
</style>
