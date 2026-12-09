<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import {
  chatStream,
  deleteConversation,
  fetchConversationMessages,
  fetchConversations,
} from '@/api/assistant'
import { useAuthStore } from '@/stores/auth'
import { useLocationStore } from '@/stores/location'
import { fetchItineraryDetail } from '@/api/itinerary'
import ItineraryCard from '@/components/ItineraryCard.vue'
import botUrl from '@/assets/assistant-bot.png'

const ACTIVE_KEY = 'assistant_active_conversation'
const POS_KEY = 'assistant_fab_position'

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()
const location = useLocationStore()

const open = ref(false)
const view = ref('chat')
const conversations = ref([])
const conversationId = ref(null)
const messages = ref([])
const input = ref('')
const sending = ref(false)
const stage = ref('')
const errorText = ref('')
const listRef = ref(null)
const fabRef = ref(null)
const viewport = ref({ w: window.innerWidth, h: window.innerHeight })
const side = ref('left')
const top = ref(null)
const dragPos = ref(null)
const dragging = ref(false)
let dragState = null
let suppressClick = false

const isMobile = computed(() => viewport.value.w <= 640)
const fabSize = computed(() => (isMobile.value ? 54 : 60))
const margin = computed(() => (isMobile.value ? 16 : 24))
const fabTop = computed(() => {
  const max = Math.max(12, viewport.value.h - fabSize.value - 12)
  if (top.value == null) return Math.max(12, viewport.value.h - fabSize.value - margin.value)
  return Math.min(Math.max(12, top.value), max)
})
const panelHeight = computed(() => Math.max(360, Math.min(620, viewport.value.h - 40)))
const panelTop = computed(() => {
  const max = Math.max(12, viewport.value.h - panelHeight.value - 12)
  return Math.min(Math.max(12, fabTop.value + fabSize.value / 2 - panelHeight.value / 2), max)
})
const fabStyle = computed(() => {
  if (dragPos.value) {
    return {
      left: `${dragPos.value.x}px`,
      top: `${dragPos.value.y}px`,
      right: 'auto',
      bottom: 'auto',
    }
  }
  return {
    left: side.value === 'left' ? `${margin.value}px` : 'auto',
    right: side.value === 'right' ? `${margin.value}px` : 'auto',
    top: `${fabTop.value}px`,
    bottom: 'auto',
  }
})
const panelStyle = computed(() => {
  if (isMobile.value) return {}
  return {
    top: `${panelTop.value}px`,
    left: side.value === 'left' ? `${margin.value}px` : 'auto',
    right: side.value === 'right' ? `${margin.value}px` : 'auto',
    bottom: 'auto',
    height: `${panelHeight.value}px`,
  }
})

function clamp(value, min, max) {
  return Math.min(Math.max(value, min), max)
}

function loadPosition() {
  try {
    const saved = JSON.parse(localStorage.getItem(POS_KEY) || 'null')
    if (!saved) return
    side.value = saved.side === 'right' ? 'right' : 'left'
    top.value = Number.isFinite(saved.top) ? saved.top : null
  } catch {
    // 位置损坏时回到默认
  }
}

function savePosition() {
  localStorage.setItem(POS_KEY, JSON.stringify({ side: side.value, top: top.value }))
}

function onResize() {
  viewport.value = { w: window.innerWidth, h: window.innerHeight }
  if (top.value != null) {
    top.value = clamp(top.value, 12, Math.max(12, viewport.value.h - fabSize.value - 12))
  }
}

function onPointerDown(event) {
  if (open.value || !fabRef.value) return
  suppressClick = false
  const rect = fabRef.value.getBoundingClientRect()
  dragState = {
    startX: event.clientX,
    startY: event.clientY,
    offsetX: event.clientX - rect.left,
    offsetY: event.clientY - rect.top,
    moved: false,
  }
  fabRef.value.setPointerCapture?.(event.pointerId)
}

function onPointerMove(event) {
  if (!dragState || open.value) return
  if (Math.hypot(event.clientX - dragState.startX, event.clientY - dragState.startY) > 4) {
    dragState.moved = true
    dragging.value = true
  }
  if (!dragState.moved) return
  dragPos.value = {
    x: clamp(event.clientX - dragState.offsetX, 8, viewport.value.w - fabSize.value - 8),
    y: clamp(event.clientY - dragState.offsetY, 8, viewport.value.h - fabSize.value - 8),
  }
}

function onPointerUp(event) {
  if (!dragState) return
  fabRef.value?.releasePointerCapture?.(event.pointerId)
  if (dragState.moved && dragPos.value) {
    side.value = dragPos.value.x + fabSize.value / 2 < viewport.value.w / 2 ? 'left' : 'right'
    top.value = dragPos.value.y
    savePosition()
    suppressClick = true
  }
  dragState = null
  dragPos.value = null
  dragging.value = false
}

function onFabClick() {
  if (suppressClick) {
    suppressClick = false
    return
  }
  toggle()
}

function onPointerCancel() {
  dragState = null
  dragPos.value = null
  dragging.value = false
}

onMounted(() => {
  loadPosition()
  window.addEventListener('resize', onResize)
  window.addEventListener('travel:assistant-open', onExternalOpen)
})

onBeforeUnmount(() => {
  window.removeEventListener('resize', onResize)
  window.removeEventListener('travel:assistant-open', onExternalOpen)
})

/** 详情页弹窗里的「打开助手」入口 */
function onExternalOpen() {
  open.value = true
  syncItineraryContext()
  ensureInit()
  scrollToBottom()
}

watch(
  () => route.path,
  () => {
    if (open.value) syncItineraryContext()
  },
)

let initialized = false
let localKey = 0

const suggestions = [
  '带爸妈玩两天，别爬山，住得安静点',
  '预算人均500，想清净一点',
  '从上海过来，周六到，不想换酒店',
  '灵隐寺要预约吗？',
]

/** 详情页打开的助手会带入当前行程，指令直接作用在这份行程上 */
const contextItinerary = ref(null)
const adjustSuggestions = ['第二天太赶', '酒店换便宜点', '把第 1 天最后一个点换成灵隐寺']

function routeItineraryId() {
  const matched = route.path.match(/^\/itinerary\/(\d+)/)
  return matched ? Number(matched[1]) : null
}

function syncItineraryContext() {
  const id = routeItineraryId()
  if (!id) {
    if (contextItinerary.value) {
      contextItinerary.value = null
      // 离开行程页后开新对话，避免继续改到上一份行程
      newChat()
    }
    return
  }
  if (contextItinerary.value?.id === id) return
  contextItinerary.value = { id, title: '' }
  // 换了一份行程就开新对话，避免把上一份的上下文混进来
  newChat()
  fetchItineraryDetail(id)
    .then((res) => {
      if (contextItinerary.value?.id === id) {
        contextItinerary.value.title = res.data?.title || ''
      }
    })
    .catch(() => {})
}

function toggle() {
  open.value = !open.value
  if (open.value) {
    syncItineraryContext()
    ensureInit()
    scrollToBottom()
  }
}

watch(
  () => auth.isLoggedIn,
  (loggedIn) => {
    if (loggedIn) {
      initialized = false
      ensureInit()
    } else {
      initialized = false
      conversationId.value = null
      messages.value = []
      conversations.value = []
      localStorage.removeItem(ACTIVE_KEY)
    }
  },
)

async function ensureInit() {
  if (!auth.isLoggedIn || initialized) return
  initialized = true
  await loadConversations()
  // 详情页已带入行程时开新对话，不再恢复上次的普通会话
  if (contextItinerary.value) return
  const saved = Number(localStorage.getItem(ACTIVE_KEY))
  if (saved) {
    try {
      await loadConversation(saved)
    } catch {
      localStorage.removeItem(ACTIVE_KEY)
    }
  }
}

async function loadConversations() {
  if (!auth.isLoggedIn) return
  try {
    const res = await fetchConversations()
    conversations.value = res.data || []
  } catch {
    // 历史列表失败不阻塞对话
  }
}

async function loadConversation(id) {
  const res = await fetchConversationMessages(id)
  messages.value = (res.data || []).map((item) => ({
    key: `db-${item.id}`,
    role: item.role,
    type: item.type,
    content: item.content || '',
    payload: item.payload,
    streaming: false,
  }))
  conversationId.value = id
  localStorage.setItem(ACTIVE_KEY, String(id))
  view.value = 'chat'
  errorText.value = ''
  scrollToBottom()
}

function newChat() {
  conversationId.value = null
  messages.value = []
  input.value = ''
  errorText.value = ''
  view.value = 'chat'
  localStorage.removeItem(ACTIVE_KEY)
}

async function removeConversation(id) {
  try {
    await deleteConversation(id)
  } finally {
    if (conversationId.value === id) newChat()
    loadConversations()
  }
}

function quick(text) {
  input.value = text
  send()
}

async function send() {
  const text = input.value.trim()
  if (!text || sending.value) return
  if (!auth.isLoggedIn) {
    router.push({ path: '/login', query: { redirect: route.fullPath } })
    return
  }
  input.value = ''
  errorText.value = ''
  messages.value.push({ key: `local-${++localKey}`, role: 'user', type: 'text', content: text })
  sending.value = true
  stage.value = '正在思考…'
  let assistant = null
  const ensureAssistant = () => {
    if (!assistant) {
      assistant = {
        key: `local-${++localKey}`,
        role: 'assistant',
        type: 'text',
        content: '',
        streaming: true,
      }
      messages.value.push(assistant)
    }
    return assistant
  }
  try {
    await chatStream(
      {
        conversationId: conversationId.value,
        text,
        lng: location.start.lng,
        lat: location.start.lat,
        itineraryId: contextItinerary.value?.id || null,
      },
      {
        meta: (payload) => {
          conversationId.value = payload.conversationId
          localStorage.setItem(ACTIVE_KEY, String(payload.conversationId))
        },
        stage: (payload) => {
          stage.value = payload?.text || ''
        },
        delta: (payload) => {
          const message = ensureAssistant()
          message.content += payload?.text || ''
          scrollToBottom()
        },
        card: (payload) => {
          if (assistant && !assistant.content.trim()) {
            messages.value = messages.value.filter((item) => item !== assistant)
            assistant = null
          }
          messages.value.push({
            key: `local-${++localKey}`,
            role: 'assistant',
            type: 'card',
            content: '',
            payload,
            streaming: false,
          })
          // 调整了当前详情页的行程：通知页面就地刷新
          if (payload?.itineraryId && payload.itineraryId === contextItinerary.value?.id) {
            window.dispatchEvent(
              new CustomEvent('travel:itinerary-updated', { detail: { id: payload.itineraryId } }),
            )
          }
          scrollToBottom()
        },
        error: (payload) => {
          errorText.value = payload?.message || '处理失败，请稍后重试'
        },
      },
    )
  } catch (error) {
    errorText.value = error.message || '网络异常，请稍后重试'
  } finally {
    if (assistant) {
      assistant.streaming = false
      if (!assistant.content.trim()) {
        messages.value = messages.value.filter((item) => item !== assistant)
      }
    }
    sending.value = false
    stage.value = ''
    loadConversations()
    scrollToBottom()
  }
}

async function scrollToBottom() {
  await nextTick()
  const element = listRef.value
  if (element) element.scrollTop = element.scrollHeight
}

function openItinerary(id) {
  if (!id) return
  open.value = false
  router.push(`/itinerary/${id}`)
}

function formatTime(value) {
  if (!value) return ''
  return String(value).slice(5, 16).replace('T', ' ')
}
</script>

<template>
  <div class="assistant-widget">
    <transition name="panel">
      <section v-if="open" class="assistant-panel" :style="panelStyle" aria-label="AI 旅行助手">
        <header class="assistant-panel__head">
          <div class="assistant-who">
            <img :src="botUrl" alt="" />
            <div>
              <strong>旅行助手</strong>
              <span>杭州 · 在线</span>
            </div>
          </div>
          <div class="assistant-head-actions">
            <button type="button" class="link-btn" @click="view = view === 'history' ? 'chat' : 'history'">
              {{ view === 'history' ? '返回' : '历史' }}
            </button>
            <button type="button" class="link-btn" @click="newChat">新对话</button>
            <button type="button" class="close-btn" aria-label="关闭" @click="open = false">×</button>
          </div>
        </header>

        <div v-if="contextItinerary && auth.isLoggedIn" class="assistant-context">
          <span class="assistant-context__dot" aria-hidden="true"></span>
          <span>正在调整：{{ contextItinerary.title || `行程 #${contextItinerary.id}` }}</span>
        </div>

        <template v-if="!auth.isLoggedIn">
          <div class="assistant-login">
            <img :src="botUrl" alt="" />
            <p>登录后我才能记住我们的对话，也能把行程存下来。</p>
            <button
              type="button"
              class="btn btn--primary"
              @click="router.push({ path: '/login', query: { redirect: route.fullPath } })"
            >
              去登录
            </button>
          </div>
        </template>

        <template v-else-if="view === 'history'">
          <div class="assistant-history">
            <p v-if="!conversations.length" class="meta assistant-empty">还没有对话记录。</p>
            <div v-for="item in conversations" :key="item.id" class="conversation-row">
              <button type="button" class="conversation-main" @click="loadConversation(item.id)">
                <span class="conversation-title">{{ item.title }}</span>
                <span class="conversation-preview">{{ item.preview || '（空对话）' }}</span>
                <span class="meta">{{ formatTime(item.lastMessageAt) }}</span>
              </button>
              <button type="button" class="conversation-del" @click.stop="removeConversation(item.id)">删除</button>
            </div>
          </div>
        </template>

        <template v-else>
          <div ref="listRef" class="assistant-messages">
            <div v-if="!messages.length" class="assistant-welcome">
              <img :src="botUrl" alt="" />
              <h3>{{ contextItinerary ? '想怎么改这份行程？' : '想去杭州怎么玩？' }}</h3>
              <p class="meta">
                {{ contextItinerary ? '直接说要改哪里，我会在这份行程上调整。' : '直接说需求，我一边聊一边帮你排；也可以先问我问题。' }}
              </p>
              <div class="assistant-suggests">
                <button
                  v-for="item in (contextItinerary ? adjustSuggestions : suggestions)"
                  :key="item"
                  type="button"
                  @click="quick(item)"
                >
                  {{ item }}
                </button>
              </div>
            </div>

            <div v-for="message in messages" :key="message.key" class="chat-row" :class="`chat-row--${message.role}`">
              <img v-if="message.role === 'assistant'" :src="botUrl" class="chat-avatar" alt="" />
              <div class="chat-body">
                <div v-if="message.type === 'card'" class="chat-card">
                  <ItineraryCard :card="message.payload || {}" @open="openItinerary" />
                </div>
                <p v-else class="chat-bubble" :class="{ 'chat-bubble--typing': message.streaming }">
                  {{ message.content }}<span v-if="message.streaming" class="caret"></span>
                </p>
              </div>
            </div>

            <div v-if="sending" class="chat-row chat-row--assistant">
              <img :src="botUrl" class="chat-avatar" alt="" />
              <p class="chat-stage">{{ stage || '正在思考…' }}</p>
            </div>

            <p v-if="errorText" class="chat-error">{{ errorText }}</p>
          </div>

          <footer class="assistant-composer">
            <textarea
              v-model="input"
              rows="1"
              maxlength="500"
              :placeholder="contextItinerary ? '说想怎么改，如「第二天太赶」…' : '说需求，或继续追问…'"
              :disabled="sending"
              @keydown.enter.exact.prevent="send"
            ></textarea>
            <button type="button" class="send-btn" :disabled="sending || !input.trim()" @click="send">
              {{ sending ? '…' : '发送' }}
            </button>
          </footer>
        </template>
      </section>
    </transition>

    <button
      v-show="!open"
      ref="fabRef"
      type="button"
      class="assistant-fab"
      :class="{ 'assistant-fab--dragging': dragging }"
      :style="fabStyle"
      aria-label="AI 旅行助手"
      title="点开对话，拖动可换位置"
      @pointerdown="onPointerDown"
      @pointermove="onPointerMove"
      @pointerup="onPointerUp"
      @pointercancel="onPointerCancel"
      @click="onFabClick"
      @dragstart.prevent
    >
      <img :src="botUrl" alt="" draggable="false" />
      <span class="assistant-fab__dot"></span>
    </button>
  </div>
</template>

<style scoped>
.assistant-widget {
  position: fixed;
  inset: 0;
  z-index: 3000;
  pointer-events: none;
}
.assistant-fab {
  position: fixed;
  left: 24px;
  bottom: 24px;
  width: 60px;
  height: 60px;
  border: none;
  border-radius: 50%;
  padding: 0;
  overflow: visible;
  background: #fff;
  cursor: grab;
  touch-action: none;
  user-select: none;
  pointer-events: auto;
  z-index: 2;
  box-shadow: 0 10px 28px rgba(15, 23, 42, 0.22);
  transition: transform 0.18s ease, box-shadow 0.18s ease;
}
.assistant-fab:hover {
  transform: translateY(-2px);
  box-shadow: 0 14px 32px rgba(15, 23, 42, 0.28);
}
.assistant-fab--dragging {
  cursor: grabbing;
  transition: none;
  transform: scale(1.04);
  box-shadow: 0 16px 36px rgba(15, 23, 42, 0.3);
}
.assistant-fab img {
  width: 100%;
  height: 100%;
  border-radius: 50%;
  object-fit: cover;
  display: block;
}
.assistant-fab__dot {
  position: absolute;
  right: 4px;
  bottom: 4px;
  width: 12px;
  height: 12px;
  border-radius: 50%;
  background: #22c55e;
  border: 2px solid #fff;
}
.assistant-panel {
  position: fixed;
  right: 24px;
  bottom: 92px;
  width: 400px;
  height: min(620px, calc(100vh - 120px));
  display: flex;
  flex-direction: column;
  border-radius: var(--r-card);
  background: var(--bg);
  box-shadow: 0 24px 60px rgba(15, 23, 42, 0.24);
  overflow: hidden;
  border: 1px solid var(--line);
  pointer-events: auto;
  z-index: 1;
}
.assistant-panel__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--sp-2);
  padding: 10px 12px;
  border-bottom: 1px solid var(--line);
  background: var(--surface);
}
.assistant-context {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 7px 12px;
  border-bottom: 1px solid var(--line);
  background: var(--surface-muted);
  color: var(--ink-2);
  font-size: 11.5px;
  line-height: 1.4;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.assistant-context__dot {
  flex: none;
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: var(--accent);
}
.assistant-who {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}
.assistant-who img {
  width: 30px;
  height: 30px;
  border-radius: 50%;
  object-fit: cover;
  background: #fff;
}
.assistant-who strong {
  display: block;
  font-size: 14px;
  line-height: 1.2;
}
.assistant-who span {
  display: block;
  font-size: 11px;
  color: var(--accent);
}
.assistant-head-actions {
  display: flex;
  align-items: center;
  gap: 8px;
}
.link-btn {
  border: none;
  background: none;
  padding: 2px 4px;
  font: inherit;
  font-size: 12px;
  color: var(--accent);
  cursor: pointer;
}
.close-btn {
  width: 26px;
  height: 26px;
  border: none;
  border-radius: 50%;
  background: var(--bg);
  color: var(--ink);
  font-size: 18px;
  line-height: 1;
  cursor: pointer;
}
.assistant-messages {
  flex: 1;
  overflow-y: auto;
  padding: var(--sp-3);
  display: flex;
  flex-direction: column;
  gap: var(--sp-3);
}
.assistant-welcome {
  margin: auto 0;
  text-align: center;
  padding: var(--sp-3);
}
.assistant-welcome img {
  width: 64px;
  height: 64px;
  border-radius: 50%;
  background: #fff;
  box-shadow: var(--shadow-1);
}
.assistant-welcome h3 {
  margin: var(--sp-3) 0 var(--sp-1);
  font-size: 17px;
}
.assistant-suggests {
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin-top: var(--sp-4);
}
.assistant-suggests button {
  padding: 9px 12px;
  border: 1px solid var(--line);
  border-radius: var(--r-md);
  background: var(--surface);
  color: var(--ink);
  font: inherit;
  font-size: 13px;
  text-align: left;
  cursor: pointer;
}
.assistant-suggests button:hover {
  border-color: var(--accent);
}
.chat-row {
  display: flex;
  gap: 8px;
  align-items: flex-start;
}
.chat-row--user {
  justify-content: flex-end;
}
.chat-avatar {
  width: 26px;
  height: 26px;
  border-radius: 50%;
  object-fit: cover;
  background: #fff;
  flex: none;
  margin-top: 2px;
}
.chat-body {
  max-width: 84%;
  min-width: 0;
}
.chat-bubble {
  margin: 0;
  padding: 9px 12px;
  border-radius: 12px;
  background: var(--surface);
  border: 1px solid var(--line);
  font-size: 13px;
  line-height: 1.65;
  white-space: pre-wrap;
  word-break: break-word;
}
.chat-row--user .chat-bubble {
  background: var(--accent);
  border-color: var(--accent);
  color: #fff;
}
.chat-card {
  width: 100%;
}
.caret {
  display: inline-block;
  width: 5px;
  height: 13px;
  margin-left: 2px;
  background: currentColor;
  opacity: 0.5;
  vertical-align: -2px;
  animation: blink 0.9s steps(2, start) infinite;
}
@keyframes blink {
  to {
    visibility: hidden;
  }
}
.chat-stage {
  margin: 0;
  font-size: 12px;
  color: var(--muted, #6b7280);
  padding: 6px 0;
}
.chat-error {
  margin: 0;
  padding: 8px 10px;
  border-radius: var(--r-md);
  background: rgba(220, 38, 38, 0.08);
  color: var(--danger);
  font-size: 12px;
}
.assistant-composer {
  display: flex;
  align-items: flex-end;
  gap: 8px;
  padding: 10px 12px;
  border-top: 1px solid var(--line);
  background: var(--surface);
}
.assistant-composer textarea {
  flex: 1;
  min-width: 0;
  max-height: 96px;
  resize: none;
  padding: 9px 11px;
  border: 1px solid var(--line);
  border-radius: var(--r-md);
  background: var(--bg);
  color: var(--ink);
  font: inherit;
  font-size: 13px;
  line-height: 1.5;
}
.assistant-composer textarea:focus {
  outline: 2px solid var(--accent-soft);
  border-color: var(--accent);
}
.send-btn {
  flex: none;
  height: 36px;
  padding: 0 14px;
  border: none;
  border-radius: var(--r-md);
  background: var(--accent);
  color: #fff;
  font: inherit;
  font-size: 13px;
  cursor: pointer;
}
.send-btn:disabled {
  opacity: 0.5;
  cursor: not-allowed;
}
.assistant-history {
  flex: 1;
  overflow-y: auto;
  padding: var(--sp-3);
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.assistant-empty {
  text-align: center;
  margin-top: var(--sp-5);
}
.conversation-row {
  display: flex;
  align-items: stretch;
  gap: 6px;
  border: 1px solid var(--line);
  border-radius: var(--r-md);
  background: var(--surface);
  overflow: hidden;
}
.conversation-main {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 3px;
  padding: 9px 10px;
  border: none;
  background: none;
  color: var(--ink);
  font: inherit;
  text-align: left;
  cursor: pointer;
}
.conversation-title {
  font-size: 13px;
  font-weight: 600;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.conversation-preview {
  font-size: 12px;
  color: var(--muted, #6b7280);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.conversation-del {
  flex: none;
  padding: 0 10px;
  border: none;
  background: none;
  color: var(--danger);
  font: inherit;
  font-size: 12px;
  cursor: pointer;
}
.assistant-login {
  flex: 1;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: var(--sp-3);
  padding: var(--sp-5);
  text-align: center;
}
.assistant-login img {
  width: 56px;
  height: 56px;
  border-radius: 50%;
  background: #fff;
  box-shadow: var(--shadow-1);
}
.panel-enter-active,
.panel-leave-active {
  transition: opacity 0.16s ease, transform 0.16s ease;
}
.panel-enter-from,
.panel-leave-to {
  opacity: 0;
  transform: translateY(8px) scale(0.98);
}
@media (max-width: 640px) {
  .assistant-fab {
    left: 16px;
    right: auto;
    top: auto;
    bottom: 16px;
    width: 54px;
    height: 54px;
  }
  .assistant-panel {
    position: fixed;
    inset: 0;
    width: 100%;
    height: 100%;
    border-radius: 0;
    border: none;
  }
}
</style>
