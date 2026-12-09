import { defineStore } from 'pinia'
import http, { TOKEN_KEY } from '@/api/http'
import { useLocationStore } from '@/stores/location'

export const useAuthStore = defineStore('auth', {
  state: () => ({
    token: localStorage.getItem(TOKEN_KEY) || '',
    user: null,
    restoring: false,
  }),

  getters: {
    isLoggedIn: (state) => Boolean(state.token),
    displayName: (state) => state.user?.nickname || state.user?.username || '用户',
  },

  actions: {
    setSession(token, user) {
      this.token = token
      this.user = user
      localStorage.setItem(TOKEN_KEY, token)
    },

    /** 画像保存等场景下同步最新用户信息，不触碰 token */
    applyProfile(user) {
      this.user = user
      useLocationStore().hydrateFromProfile(user)
    },

    /** 登录/注册返回的是精简用户，再拉一次完整画像以恢复常用出发点 */
    async loadFullProfile() {
      try {
        const res = await http.get('/user/profile', { silent: true })
        this.applyProfile(res.data)
      } catch {
        // 资料拉取失败不影响登录本身
      }
    },

    /** 登录：失败交由调用方就地提示，因此走 silent 请求 */
    async login(payload) {
      const res = await http.post('/auth/login', payload, { silent: true })
      this.setSession(res.data.token, res.data.user)
      await this.loadFullProfile()
      return res.data
    },

    async register(payload) {
      const res = await http.post('/auth/register', payload, { silent: true })
      this.setSession(res.data.token, res.data.user)
      await this.loadFullProfile()
      return res.data
    },

    clear() {
      this.token = ''
      this.user = null
      localStorage.removeItem(TOKEN_KEY)
    },

    /** 应用启动时用已有 token 恢复会话；失败静默清空，不打断游客浏览 */
    async restore() {
      if (!this.token || this.user) {
        return
      }
      this.restoring = true
      try {
        const res = await http.get('/auth/me', { skipAuthRedirect: true })
        this.applyProfile(res.data)
      } catch {
        this.clear()
      } finally {
        this.restoring = false
      }
    },

    async logout() {
      try {
        await http.post('/auth/logout')
      } catch {
        // 退出失败也要清本地状态，避免卡在「已登录」
      }
      this.clear()
      useLocationStore().reset()
    },
  },
})
