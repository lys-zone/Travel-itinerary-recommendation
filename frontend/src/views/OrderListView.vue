<script setup>
import { onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { cancelOrder, fetchOrders } from '@/api/order'
import { yuan } from '@/utils/money'

const TABS = [
  { key: '', label: '全部' },
  { key: 'PENDING_PAY', label: '待支付' },
  { key: 'PAID', label: '已支付' },
  { key: 'COMPLETED', label: '已完成' },
  { key: 'REFUNDING', label: '退款中' },
  { key: 'REFUNDED', label: '已退款' },
  { key: 'CANCELLED', label: '已取消' },
]
const STATUS_TEXT = {
  PENDING_PAY: '待支付', PAID: '已支付', FULFILLING: '履约中', COMPLETED: '已完成',
  CANCELLED: '已取消', CLOSED: '已关闭', REFUNDING: '退款中', REFUNDED: '已退款',
}

const router = useRouter()
const status = ref('')
const page = ref(1)
const size = 10
const total = ref(0)
const orders = ref([])
const loading = ref(true)

async function load() {
  loading.value = true
  try {
    const res = await fetchOrders({ page: page.value, size, status: status.value || undefined })
    orders.value = res.data.list
    total.value = res.data.total
  } catch (e) {
    ElMessage.error(e.message || '订单加载失败')
  } finally {
    loading.value = false
  }
}

function switchTab(key) {
  status.value = key
  page.value = 1
  load()
}

function onPage(value) {
  page.value = value
  load()
}

function formatTime(value) {
  return value ? value.replace('T', ' ').slice(0, 16) : '—'
}

async function cancel(orderNo) {
  try {
    await ElMessageBox.confirm('取消后库存将释放，确定取消该订单吗？', '取消订单', {
      confirmButtonText: '取消订单', cancelButtonText: '再想想', type: 'warning',
    })
  } catch {
    return
  }
  try {
    await cancelOrder(orderNo)
    ElMessage.success('订单已取消')
    load()
  } catch (e) {
    ElMessage.error(e.message || '取消失败')
  }
}

onMounted(load)
</script>

<template>
  <section class="page">
    <header class="head">
      <h1 class="display">我的订单</h1>
      <p class="meta">支付、退款与履约状态都在这里。</p>
    </header>

    <nav class="tabs">
      <button
        v-for="tab in TABS"
        :key="tab.key"
        type="button"
        class="pill"
        :class="{ 'pill--active': status === tab.key }"
        @click="switchTab(tab.key)"
      >
        {{ tab.label }}
      </button>
    </nav>

    <div v-if="loading" class="card pad">加载中…</div>
    <div v-else-if="!orders.length" class="card pad center">
      <p class="h3">暂无订单</p>
      <router-link to="/products" class="btn btn--primary">去逛逛门票</router-link>
    </div>
    <div v-else class="list">
      <article v-for="order in orders" :key="order.orderNo" class="card order">
        <div class="order-main">
          <div class="order-top">
            <span class="num meta">{{ order.orderNo }}</span>
            <span class="status" :class="`status--${order.status}`">{{ STATUS_TEXT[order.status] || order.status }}</span>
          </div>
          <p class="h3 title">{{ order.itemTitle }}</p>
          <p class="meta">共 {{ order.itemCount }} 件 · 下单时间 {{ formatTime(order.createdAt) }}</p>
        </div>
        <div class="order-side">
          <p class="price num">¥{{ yuan(order.payAmountCent) }}</p>
          <div class="ops">
            <router-link :to="`/orders/${order.orderNo}`" class="btn btn--ghost">查看详情</router-link>
            <button v-if="order.status === 'PENDING_PAY'" class="btn btn--ghost" type="button" @click="cancel(order.orderNo)">
              取消
            </button>
            <button v-if="order.status === 'PENDING_PAY'" class="btn btn--primary" type="button"
                    @click="router.push(`/pay/${order.orderNo}`)">
              去支付
            </button>
          </div>
        </div>
      </article>
    </div>

    <div v-if="total > size" class="pager">
      <el-pagination
        layout="prev, pager, next"
        :total="total"
        :page-size="size"
        :current-page="page"
        background
        @current-change="onPage"
      />
    </div>
  </section>
</template>

<style scoped>
.head { padding: var(--sp-4) 0 var(--sp-4); }
.head .meta { margin-top: var(--sp-2); }

.tabs { display: flex; gap: var(--sp-2); margin-bottom: var(--sp-4); overflow-x: auto; }

.list { display: flex; flex-direction: column; gap: var(--sp-3); }

.order {
  padding: var(--sp-4);
  display: flex;
  justify-content: space-between;
  gap: var(--sp-4);
}

.order-main { min-width: 0; }

.order-top {
  display: flex;
  align-items: center;
  gap: var(--sp-3);
  margin-bottom: var(--sp-2);
}

.status {
  padding: 2px 9px;
  border-radius: var(--r-pill);
  background: var(--surface-muted);
  color: var(--ink-2);
  font-size: var(--fs-micro);
}

.status--PENDING_PAY { background: #fdf3e3; color: #a86a12; }
.status--COMPLETED, .status--PAID { background: #e8f7ee; color: #1d8f4e; }
.status--REFUNDED, .status--CLOSED, .status--CANCELLED { background: var(--surface-muted); color: var(--ink-3); }

.title { margin-bottom: 4px; }

.order-side {
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  justify-content: space-between;
  gap: var(--sp-3);
  flex-shrink: 0;
}

.price { font-size: 20px; font-weight: 600; }
.ops { display: flex; gap: var(--sp-2); flex-wrap: wrap; justify-content: flex-end; }

.pad { padding: var(--sp-6); }
.center { display: flex; flex-direction: column; align-items: center; gap: var(--sp-4); }

.pager { margin-top: var(--sp-5); display: flex; justify-content: center; }

@media (max-width: 700px) {
  .order { flex-direction: column; }
  .order-side { flex-direction: row; align-items: center; width: 100%; }
}
</style>
