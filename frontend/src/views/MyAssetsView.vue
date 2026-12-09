<script setup>
import { onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { fetchEntitlements, fetchTickets } from '@/api/order'

const TICKET_TABS = [
  { key: '', label: '全部' },
  { key: 'UNUSED', label: '未使用' },
  { key: 'USED', label: '已核销' },
  { key: 'REFUNDED', label: '已退款' },
]
const TICKET_TEXT = { UNUSED: '未使用', USED: '已核销', REFUNDED: '已退款' }

const tab = ref('entitlements')
const ticketStatus = ref('')
const tickets = ref([])
const entitlements = ref([])
const loading = ref(true)

async function load() {
  loading.value = true
  try {
    const [entRes, ticketRes] = await Promise.all([
      fetchEntitlements(),
      fetchTickets({ status: ticketStatus.value || undefined }),
    ])
    entitlements.value = entRes.data
    tickets.value = ticketRes.data
  } catch (e) {
    ElMessage.error(e.message || '加载失败')
  } finally {
    loading.value = false
  }
}

function switchTicketStatus(key) {
  ticketStatus.value = key
  load()
}

function formatTime(value) {
  return value ? value.replace('T', ' ').slice(0, 16) : '长期有效'
}

onMounted(load)
</script>

<template>
  <section class="page">
    <header class="head">
      <h1 class="display">我的权益与核销码</h1>
      <p class="meta">支付成功后自动发放，退款成功后自动失效。</p>
    </header>

    <nav class="tabs">
      <button type="button" class="pill" :class="{ 'pill--active': tab === 'entitlements' }"
              @click="tab = 'entitlements'">虚拟权益</button>
      <button type="button" class="pill" :class="{ 'pill--active': tab === 'tickets' }"
              @click="tab = 'tickets'">核销码</button>
    </nav>

    <div v-if="loading" class="card pad">加载中…</div>

    <template v-else-if="tab === 'entitlements'">
      <div v-if="!entitlements.length" class="card pad center">
        <p class="h3">暂无有效权益</p>
        <router-link to="/products?type=UNLOCK" class="btn btn--primary">去看看虚拟权益</router-link>
      </div>
      <div v-else class="grid">
        <article v-for="item in entitlements" :key="item.entitlementCode" class="card tile">
          <p class="h3">{{ item.entitlementCode }}</p>
          <p class="meta">来源订单 #{{ item.sourceOrderId }}</p>
          <p class="meta">有效期至 {{ formatTime(item.expireAt) }}</p>
          <span class="badge">有效</span>
        </article>
      </div>
    </template>

    <template v-else>
      <nav class="sub-tabs">
        <button v-for="item in TICKET_TABS" :key="item.key" type="button" class="pill pill--soft"
                :class="{ 'pill--active': ticketStatus === item.key }" @click="switchTicketStatus(item.key)">
          {{ item.label }}
        </button>
      </nav>
      <div v-if="!tickets.length" class="card pad center">
        <p class="h3">暂无核销码</p>
        <router-link to="/products?type=TICKET" class="btn btn--primary">去买门票</router-link>
      </div>
      <div v-else class="grid">
        <article v-for="ticket in tickets" :key="ticket.code" class="card tile">
          <div class="tile-top">
            <p class="h3">{{ ticket.productTitle }}</p>
            <span class="badge" :class="`badge--${ticket.status}`">{{ TICKET_TEXT[ticket.status] || ticket.status }}</span>
          </div>
          <p class="meta">{{ ticket.skuName }}</p>
          <p class="code num">{{ ticket.code }}</p>
          <p class="meta">订单 {{ ticket.orderNo }}</p>
        </article>
      </div>
    </template>
  </section>
</template>

<style scoped>
.head { padding: var(--sp-4) 0 var(--sp-4); }
.head .meta { margin-top: var(--sp-2); }
.tabs, .sub-tabs { display: flex; gap: var(--sp-2); margin-bottom: var(--sp-4); flex-wrap: wrap; }
.card.pad { padding: var(--sp-6); }
.center { display: flex; flex-direction: column; align-items: center; gap: var(--sp-4); }

.grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: var(--sp-3); }

.tile { padding: var(--sp-4); display: flex; flex-direction: column; gap: 4px; position: relative; }
.tile-top { display: flex; justify-content: space-between; align-items: center; gap: var(--sp-2); }

.badge {
  align-self: flex-start;
  margin-top: var(--sp-2);
  padding: 2px 9px;
  border-radius: var(--r-pill);
  background: #e8f7ee;
  color: #1d8f4e;
  font-size: var(--fs-micro);
}

.badge--USED { background: var(--surface-muted); color: var(--ink-3); }
.badge--REFUNDED { background: #fbeceb; color: #b3392e; }

.code { margin-top: var(--sp-2); font-size: 18px; font-weight: 600; letter-spacing: 0.05em; }

@media (max-width: 680px) {
  .grid { grid-template-columns: minmax(0, 1fr); }
}
</style>
