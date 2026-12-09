import axios from 'axios'
import { ElMessage } from 'element-plus'
import router from '@/router'
import { fallbackMessageOf, messageOf } from '@/constants/errorCodes'

export const TOKEN_KEY = 'travel_token'

/**
 * 统一请求层。
 * 约定：成功时直接返回 { code, message, data }，业务数据在 data 里。
 * 失败时统一 reject 成 { status, code, message }，页面可 catch 后做局部处理。
 */
const http = axios.create({
  baseURL: '/api',
  timeout: 20000,
})

http.interceptors.request.use((config) => {
  const token = localStorage.getItem(TOKEN_KEY)
  if (token) {
    config.headers.Authorization = `Bearer ${token}`
  }
  return config
})

let redirectingToLogin = false

http.interceptors.response.use(
  (response) => response.data,
  (error) => {
    const hasResponse = Boolean(error.response)
    const status = error.response?.status ?? 0
    const body = error.response?.data ?? {}
    const code = body.code ?? 0
    const message = body.message || messageOf(code) || fallbackMessageOf(status, hasResponse)

    // 401：清登录态并跳登录。skipAuthRedirect 用于「静默恢复会话」，避免游客被踢走
    if (status === 401) {
      const hadToken = Boolean(localStorage.getItem(TOKEN_KEY))
      localStorage.removeItem(TOKEN_KEY)
      if (hadToken && !redirectingToLogin && !error.config?.skipAuthRedirect) {
        redirectingToLogin = true
        ElMessage.warning('登录已过期，请重新登录')
        router
          .replace({ path: '/login', query: { redirect: router.currentRoute.value.fullPath } })
          .finally(() => {
            redirectingToLogin = false
          })
      }
    } else if (status !== 404 && !error.config?.silent) {
      // 404 交给页面做空态；silent 由需要就地展示错误的表单/页面自行处理
      ElMessage.error(message)
    }

    return Promise.reject({ status, code, message })
  },
)

export default http
