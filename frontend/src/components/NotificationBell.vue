<script setup>
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { useAuthStore } from '@/stores/auth'
import {
  fetchNotifications,
  fetchUnreadCount,
  markAllNotificationsRead,
  markNotificationRead,
} from '@/api/notification'

const auth = useAuthStore()
const router = useRouter()
const root = ref(null)
const open = ref(false)
const loading = ref(false)
const items = ref([])
const total = ref(0)
const unread = ref(0)
let timer = null

const hasUnread = computed(() => unread.value > 0)
const badge = computed(() => (unread.value > 99 ? '99+' : String(unread.value)))

const TYPE_TEXT = { COMMENT: '评论', PAYMENT: '支付', REFUND: '退款' }

function typeText(type) {
  return TYPE_TEXT[type] || '通知'
}

function titleOf(item) {
  return item.actorNickname
    ? `${item.actorNickname} · ${typeText(item.type)}`
    : `${typeText(item.type)}通知`
}

function formatTime(value) {
  if (!value) return ''
  const time = new Date(value).getTime()
  if (Number.isNaN(time)) return ''
  const diff = Date.now() - time
  if (diff < 60 * 1000) return '刚刚'
  if (diff < 60 * 60 * 1000) return `${Math.floor(diff / 60000)} 分钟前`
  if (diff < 24 * 60 * 60 * 1000) return `${Math.floor(diff / 3600000)} 小时前`
  const date = new Date(time)
  const pad = (n) => String(n).padStart(2, '0')
  return `${pad(date.getMonth() + 1)}-${pad(date.getDate())} ${pad(date.getHours())}:${pad(date.getMinutes())}`
}

async function refreshUnread() {
  if (!auth.isLoggedIn) return
  try {
    const res = await fetchUnreadCount()
    unread.value = res.data || 0
  } catch {
    // 未读数失败不打扰用户，保留上次值
  }
}

async function loadList() {
  if (!auth.isLoggedIn) return
  loading.value = true
  try {
    const res = await fetchNotifications({ page: 1, size: 20 })
    items.value = res.data.list || []
    total.value = res.data.total || 0
    await refreshUnread()
  } catch {
    items.value = []
    total.value = 0
  } finally {
    loading.value = false
  }
}

async function toggle() {
  open.value = !open.value
  if (open.value) {
    await Promise.all([loadList(), refreshUnread()])
  }
}

async function readAll() {
  if (!hasUnread.value) return
  try {
    await markAllNotificationsRead()
    unread.value = 0
    items.value = items.value.map((item) => ({ ...item, readFlag: 1 }))
  } catch {
    // 失败时保持原状态，用户可重试
  }
}

async function openItem(item) {
  if (item.readFlag === 0) {
    try {
      await markNotificationRead(item.id)
      item.readFlag = 1
      unread.value = Math.max(0, unread.value - 1)
    } catch {
      // 已读失败不阻止跳转
    }
  }
  open.value = false
  if (item.type === 'COMMENT') {
    router.push('/community')
  } else if (item.type === 'PAYMENT' || item.type === 'REFUND') {
    router.push('/orders')
  }
}

function onDocumentClick(event) {
  if (open.value && root.value && !root.value.contains(event.target)) {
    open.value = false
  }
}

function startPolling() {
  if (!timer) timer = setInterval(refreshUnread, 60000)
}

function stopPolling() {
  if (timer) {
    clearInterval(timer)
    timer = null
  }
}

watch(
  () => auth.isLoggedIn,
  (loggedIn) => {
    if (loggedIn) {
      refreshUnread()
      startPolling()
    } else {
      unread.value = 0
      items.value = []
      total.value = 0
      open.value = false
      stopPolling()
    }
  },
)

onMounted(() => {
  document.addEventListener('click', onDocumentClick)
  if (auth.isLoggedIn) {
    refreshUnread()
    startPolling()
  }
})

onBeforeUnmount(() => {
  document.removeEventListener('click', onDocumentClick)
  stopPolling()
})
</script>

<template>
  <div v-if="auth.isLoggedIn" ref="root" class="notify">
    <button
      class="bell"
      type="button"
      :aria-expanded="open"
      aria-label="站内通知"
      @click="toggle"
    >
      <svg
        viewBox="0 0 24 24"
        width="18"
        height="18"
        fill="none"
        stroke="currentColor"
        stroke-width="1.8"
        stroke-linecap="round"
        stroke-linejoin="round"
        aria-hidden="true"
      >
        <path d="M18 8a6 6 0 0 0-12 0c0 7-3 9-3 9h18s-3-2-3-9" />
        <path d="M13.7 21a2 2 0 0 1-3.4 0" />
      </svg>
      <span v-if="hasUnread" class="badge num">{{ badge }}</span>
    </button>

    <div v-if="open" class="panel" role="dialog" aria-label="通知列表">
      <div class="panel-head">
        <span class="h3">通知</span>
        <button class="read-all" type="button" :disabled="!hasUnread" @click="readAll">
          全部已读
        </button>
      </div>

      <div class="panel-body">
        <p v-if="loading" class="hint meta">加载中…</p>
        <p v-else-if="!items.length" class="hint meta">暂无通知</p>
        <button
          v-for="item in items"
          :key="item.id"
          class="item"
          :class="{ 'item--unread': item.readFlag === 0 }"
          type="button"
          @click="openItem(item)"
        >
          <span class="dot" aria-hidden="true" />
          <span class="item-main">
            <span class="item-title">{{ titleOf(item) }}</span>
            <span class="item-content">{{ item.content }}</span>
            <span class="item-time meta">{{ formatTime(item.createdAt) }}</span>
          </span>
        </button>
      </div>

      <div v-if="total > items.length" class="panel-foot meta">
        仅显示最近 {{ items.length }} 条
      </div>
    </div>
  </div>
</template>

<style scoped>
.notify {
  position: relative;
}

.bell {
  position: relative;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 32px;
  height: 32px;
  border-radius: var(--r-md);
  color: var(--ink-2);
  transition: background var(--dur-fast) var(--ease), color var(--dur-fast) var(--ease);
}

.bell:hover {
  background: rgba(0, 0, 0, 0.04);
  color: var(--ink-1);
}

.badge {
  position: absolute;
  top: 1px;
  right: 0;
  min-width: 16px;
  height: 16px;
  padding: 0 4px;
  border-radius: var(--r-pill);
  background: #d64545;
  color: #fff;
  font-size: 10px;
  line-height: 16px;
  text-align: center;
}

.panel {
  position: absolute;
  top: calc(100% + 8px);
  right: -8px;
  width: min(92vw, 360px);
  max-height: 420px;
  display: flex;
  flex-direction: column;
  background: var(--surface);
  border-radius: var(--r-card);
  box-shadow: var(--shadow-2);
  overflow: hidden;
  text-align: left;
}

.panel-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: var(--sp-3) var(--sp-4);
  border-bottom: 1px solid var(--line);
}

.panel-head .h3 {
  font-size: var(--fs-body);
}

.read-all {
  font-size: var(--fs-meta);
  color: var(--ink-2);
}

.read-all:hover:not(:disabled) {
  color: var(--ink-1);
}

.read-all:disabled {
  color: var(--ink-3);
  cursor: default;
}

.panel-body {
  overflow-y: auto;
  padding: var(--sp-1) 0;
}

.hint {
  padding: var(--sp-6) var(--sp-4);
  text-align: center;
}

.item {
  width: 100%;
  display: flex;
  gap: var(--sp-3);
  padding: var(--sp-3) var(--sp-4);
  text-align: left;
  transition: background var(--dur-fast) var(--ease);
}

.item:hover {
  background: var(--surface-muted);
}

.dot {
  width: 6px;
  height: 6px;
  margin-top: 7px;
  border-radius: 50%;
  background: transparent;
  flex: none;
}

.item--unread .dot {
  background: #d64545;
}

.item-main {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
}

.item-title {
  font-size: var(--fs-meta);
  font-weight: 600;
  color: var(--ink-1);
}

.item-content {
  font-size: var(--fs-meta);
  color: var(--ink-2);
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
}

.item-time {
  margin-top: 2px;
}

.panel-foot {
  padding: var(--sp-2) var(--sp-4);
  border-top: 1px solid var(--line);
  text-align: center;
}
</style>
