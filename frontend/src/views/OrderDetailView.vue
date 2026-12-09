<script setup>
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { cancelOrder, fetchOrder, fetchTickets } from '@/api/order'
import RefundDialog from '@/components/RefundDialog.vue'
import { yuan } from '@/utils/money'

const STATUS_TEXT = {
  PENDING_PAY: '待支付', PAID: '已支付', FULFILLING: '履约中', COMPLETED: '已完成',
  CANCELLED: '已取消', CLOSED: '已关闭', REFUNDING: '退款中', REFUNDED: '已退款',
}

const route = useRoute()
const router = useRouter()
const order = ref(null)
const tickets = ref([])
const loading = ref(true)
const error = ref('')
const refundVisible = ref(false)

const canPay = computed(() => order.value?.status === 'PENDING_PAY')
const canRefund = computed(() => ['PAID', 'FULFILLING', 'COMPLETED'].includes(order.value?.status))
/** 已完成的门票/套餐订单可晒单，纯虚拟权益没有景点则不展示入口 */
const canSharePost = computed(() => order.value?.status === 'COMPLETED'
  && (order.value?.items || []).some((item) => item.poiId))
const remainingSec = computed(() => {
  if (!order.value?.payExpireAt) return 0
  return Math.max(0, Math.floor((new Date(order.value.payExpireAt).getTime() - Date.now()) / 1000))
})

function goSharePost() {
  router.push({ name: 'post-editor', query: { orderNo: order.value.orderNo } })
}

async function load() {
  try {
    const res = await fetchOrder(route.params.orderNo)
    order.value = res.data
    const allTickets = await fetchTickets()
    tickets.value = allTickets.data.filter((item) => item.orderNo === route.params.orderNo)
  } catch (e) {
    error.value = e.message || '订单加载失败'
  } finally {
    loading.value = false
  }
}

function formatTime(value) {
  return value ? value.replace('T', ' ').slice(0, 19) : '—'
}

async function cancel() {
  try {
    await ElMessageBox.confirm('取消后库存将释放，确定取消该订单吗？', '取消订单', {
      confirmButtonText: '取消订单', cancelButtonText: '再想想', type: 'warning',
    })
  } catch {
    return
  }
  try {
    await cancelOrder(order.value.orderNo)
    ElMessage.success('订单已取消')
    await load()
  } catch (e) {
    ElMessage.error(e.message || '取消失败')
  }
}

async function onRefunded() {
  await load()
}

onMounted(load)
</script>

<template>
  <section class="page narrow">
    <div v-if="loading" class="card pad">加载中…</div>
    <div v-else-if="error" class="card pad center">
      <p class="h3">{{ error }}</p>
      <router-link to="/orders" class="btn btn--ghost">返回订单列表</router-link>
    </div>
    <template v-else>
      <router-link to="/orders" class="back">← 返回订单列表</router-link>

      <div class="card pad head">
        <div>
          <p class="meta">订单号 {{ order.orderNo }}</p>
          <h1 class="display">{{ STATUS_TEXT[order.status] || order.status }}</h1>
          <p class="meta">下单时间 {{ formatTime(order.createdAt) }}</p>
        </div>
        <div class="amount">
          <p class="meta">实付金额</p>
          <p class="price num">¥{{ yuan(order.payAmountCent) }}</p>
        </div>
      </div>

      <div class="card pad section">
        <p class="h3">商品明细</p>
        <div v-for="(item, index) in order.items" :key="index" class="item">
          <div>
            <p>{{ item.productTitle }}</p>
            <p class="meta">{{ item.skuName }} · ¥{{ yuan(item.unitPriceCent) }} × {{ item.quantity }}</p>
          </div>
          <p class="num">¥{{ yuan(item.totalCent) }}</p>
        </div>
      </div>

      <div v-if="tickets.length" class="card pad section">
        <p class="h3">核销码</p>
        <div v-for="ticket in tickets" :key="ticket.code" class="ticket">
          <span class="code num">{{ ticket.code }}</span>
          <span class="status">{{ ticket.status === 'UNUSED' ? '未使用' : ticket.status === 'USED' ? '已核销' : '已退款' }}</span>
        </div>
        <router-link to="/my/assets" class="meta link">查看我的权益与核销码 →</router-link>
      </div>

      <div class="card pad section">
        <p class="h3">订单进度</p>
        <ul class="timeline">
          <li v-for="(log, index) in order.logs" :key="index">
            <span class="dot" />
            <div>
              <p>{{ STATUS_TEXT[log.toStatus] || log.toStatus }}<span v-if="log.remark" class="meta"> · {{ log.remark }}</span></p>
              <p class="meta">{{ formatTime(log.createdAt) }}</p>
            </div>
          </li>
        </ul>
      </div>

      <div class="actions">
        <template v-if="canPay">
          <button class="btn btn--ghost" type="button" @click="cancel">取消订单</button>
          <router-link :to="`/pay/${order.orderNo}`" class="btn btn--primary">
            {{ remainingSec > 0 ? '去支付' : '重新下单' }}
          </router-link>
        </template>
        <button v-if="canSharePost" class="btn btn--ghost" type="button" @click="goSharePost">
          晒单
        </button>
        <button v-if="canRefund" class="btn btn--danger" type="button" @click="refundVisible = true">
          申请退款
        </button>
      </div>

      <RefundDialog
        v-model="refundVisible"
        :order-no="order.orderNo"
        :pay-amount-cent="order.payAmountCent"
        @submitted="onRefunded"
      />
    </template>
  </section>
</template>

<style scoped>
.narrow { max-width: 720px; }
.back { display: inline-block; margin: var(--sp-4) 0; color: var(--ink-3); font-size: var(--fs-body); }
.back:hover { color: var(--ink-1); }
.pad { padding: var(--sp-5); margin-bottom: var(--sp-3); }
.center { display: flex; flex-direction: column; align-items: center; gap: var(--sp-4); }

.head { display: flex; justify-content: space-between; align-items: center; gap: var(--sp-4); }
.head h1 { margin: var(--sp-2) 0; }
.amount { text-align: right; }
.price { font-size: 26px; font-weight: 600; }

.section { display: flex; flex-direction: column; gap: var(--sp-3); }

.item {
  display: flex;
  justify-content: space-between;
  gap: var(--sp-3);
  padding: var(--sp-3) 0;
  border-bottom: 1px solid var(--line);
  font-size: var(--fs-body);
}

.item:last-of-type { border-bottom: 0; }

.ticket {
  display: flex;
  justify-content: space-between;
  padding: var(--sp-3);
  border-radius: var(--r-sm);
  background: var(--surface-muted);
}

.code { font-weight: 600; letter-spacing: 0.04em; }
.status { color: var(--ink-3); font-size: var(--fs-meta); }
.link { color: var(--accent); }

.timeline { list-style: none; margin: 0; padding: 0; display: flex; flex-direction: column; gap: var(--sp-3); }
.timeline li { display: flex; gap: var(--sp-3); font-size: var(--fs-body); }
.timeline .dot { width: 8px; height: 8px; border-radius: 50%; background: var(--accent); margin-top: 7px; flex-shrink: 0; }

.actions { display: flex; justify-content: flex-end; gap: var(--sp-3); margin-top: var(--sp-4); }
</style>
