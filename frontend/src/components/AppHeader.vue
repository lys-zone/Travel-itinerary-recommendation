<script setup>
import { computed, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useAuthStore } from '@/stores/auth'
import NotificationBell from '@/components/NotificationBell.vue'

const auth = useAuthStore()
const router = useRouter()
const route = useRoute()
const displayName = computed(() => (auth.isLoggedIn ? auth.displayName : ''))
const isAdmin = computed(() => auth.user?.role === 'ADMIN')
// 登录页本身已有登录入口，顶栏不再重复出现
const showLoginBtn = computed(() => !auth.isLoggedIn && route.name !== 'login')
/** 窄屏折叠菜单开关 */
const menuOpen = ref(false)

// 路由变化后收起菜单，避免跳转后遮挡内容
watch(
  () => route.fullPath,
  () => {
    menuOpen.value = false
  },
)

async function handleLogout() {
  await auth.logout()
  router.push('/')
}
</script>

<template>
  <header class="nav">
    <div class="nav-inner">
      <router-link to="/" class="brand">
        <span class="brand-mark">旅</span>
        <span class="brand-name">旅荐</span>
      </router-link>

      <nav class="links" :class="{ 'links--open': menuOpen }">
        <router-link to="/">发现</router-link>
        <router-link to="/search">搜索</router-link>
        <router-link to="/community">社区</router-link>
        <router-link to="/products">门票</router-link>
        <router-link to="/itinerary">行程</router-link>
        <router-link to="/itinerary/plan">规划</router-link>
      </nav>

      <div class="right">
        <span class="meta city">杭州</span>
        <template v-if="auth.isLoggedIn">
          <NotificationBell />
          <router-link to="/orders" class="user">订单</router-link>
          <router-link v-if="isAdmin" to="/admin/trade" class="user">管理</router-link>
          <router-link to="/profile" class="user">{{ displayName }}</router-link>
          <button class="text-btn" type="button" @click="handleLogout">退出</button>
        </template>
        <router-link v-if="showLoginBtn" to="/login" class="btn btn--primary nav-login">登录</router-link>
        <button
          class="menu-toggle"
          type="button"
          :aria-expanded="menuOpen"
          aria-label="切换导航菜单"
          @click="menuOpen = !menuOpen"
        >
          <span class="menu-bar" />
          <span class="menu-bar" />
          <span class="menu-bar" />
        </button>
      </div>
    </div>
  </header>
</template>

<style scoped>
/* 全站唯一毛玻璃 */
.nav {
  position: sticky;
  top: 0;
  z-index: 20;
  height: var(--nav-h);
  background: rgba(255, 255, 255, 0.72);
  backdrop-filter: saturate(180%) blur(20px);
  border-bottom: 1px solid rgba(0, 0, 0, 0.06);
}

.nav-inner {
  max-width: var(--page-max);
  height: 100%;
  margin: 0 auto;
  padding: 0 var(--sp-7);
  display: flex;
  align-items: center;
  gap: var(--sp-7);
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

.links {
  display: flex;
  align-items: center;
  gap: var(--sp-5);
}

.links a {
  font-size: 13px;
  color: var(--ink-2);
  transition: color var(--dur-fast) var(--ease);
}

.links a:hover,
.links a.router-link-active {
  color: var(--ink-1);
  font-weight: 500;
}

.right {
  margin-left: auto;
  display: flex;
  align-items: center;
  gap: var(--sp-3);
}

.city {
  margin-right: var(--sp-1);
}

.user {
  font-size: 13px;
  color: var(--ink-1);
}

.text-btn {
  font-size: 13px;
  color: var(--ink-2);
  transition: color var(--dur-fast) var(--ease);
}

.text-btn:hover {
  color: var(--ink-1);
}

.nav-login {
  height: 32px;
  padding: 0 var(--sp-4);
  font-size: 13px;
}

/* 折叠菜单按钮仅窄屏显示 */
.menu-toggle {
  display: none;
}

@media (max-width: 1000px) {
  .nav-inner {
    padding: 0 var(--sp-5);
    gap: var(--sp-4);
  }

  .city {
    display: none;
  }

  .menu-toggle {
    display: inline-flex;
    flex-direction: column;
    justify-content: center;
    gap: 4px;
    width: 32px;
    height: 32px;
    padding: 0 7px;
    border-radius: var(--r-md);
    transition: background var(--dur-fast) var(--ease);
  }

  .menu-toggle:hover {
    background: rgba(0, 0, 0, 0.04);
  }

  .menu-bar {
    display: block;
    height: 1.5px;
    border-radius: 1px;
    background: var(--ink-2);
  }

  /* 窄屏下导航收进下拉面板，从顶栏下方展开 */
  .links {
    position: absolute;
    top: var(--nav-h);
    left: 0;
    right: 0;
    display: none;
    flex-direction: column;
    align-items: stretch;
    gap: 0;
    padding: var(--sp-2) var(--sp-5);
    background: rgba(255, 255, 255, 0.94);
    backdrop-filter: saturate(180%) blur(20px);
    border-bottom: 1px solid rgba(0, 0, 0, 0.06);
    box-shadow: 0 10px 24px rgba(0, 0, 0, 0.06);
  }

  .links--open {
    display: flex;
  }

  .links a {
    padding: 11px 0;
    border-bottom: 1px solid var(--line);
  }

  .links a:last-child {
    border-bottom: none;
  }
}
</style>
