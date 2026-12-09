<script setup>
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { cancelOrder, createPayment, fetchOrder, mockPaySuccess } from '@/api/order'
import { yuan } from '@/utils/money'

const route = useRoute()
const router = useRouter()
const order = ref(null)
const payment = ref(null)
const loading = ref(true)
const paying = ref(false)
const error = ref('')
const now = ref(Date.now())
let timer = null

const orderNo = computed(() => route.params.orderNo)
const pending = computed(() => order.value?.status === 'PENDING_PAY')
const remainingSec = computed(() => {
  if (!order.value?.payExpireAt) return 0
  return Math.max(0, Math.floor((new Date(order.value.payExpireAt).getTime() - now.value) / 1000))
})
const countdown = computed(() => {
  const sec = remainingSec.value
  const m = String(Math.floor(sec / 60)).padStart(2, '0')
  const s = String(sec % 60).padStart(2, '0')
  return `${m}:${s}`
})

async function loadOrder() {
  const res = await fetchOrder(orderNo.value)
  order.value = res.data
}

async function ensurePayment() {
  if (payment.value) return
  try {
    const res = await createPayment(orderNo.value)
    payment.value = res.data
  } catch (e) {
    error.value = e.message || '发起支付失败'
    await loadOrder().catch(() => {})
  }
}

async function pay() {
  if (paying.value || !pending.value) return
  paying.value = true
  try {
    if (!payment.value) await ensurePayment()
    if (!payment.value) return
    await mockPaySuccess(payment.value.paymentNo)
    ElMessage.success('支付成功')
    // 以服务端订单状态为准，轮询等待回调/履约完成
    for (let i = 0; i < 15; i += 1) {
      await new Promise((resolve) => setTimeout(resolve, 700))
      await loadOrder()
      if (order.value.status !== 'PENDING_PAY') break
    }
    router.replace(`/pay/${orderNo.value}/result`)
  } catch (e) {
    ElMessage.error(e.message || '支付失败')
  } finally {
    paying.value = false
  }
}

async function cancel() {
  try {
    await ElMessageBox.confirm('取消后库存将释放，确定取消该订单吗？', '取消订单', {
      confirmButtonText: '取消订单',
      cancelButtonText: '再想想',
      type: 'warning',
    })
  } catch {
    return
  }
  try {
    await cancelOrder(orderNo.value)
    ElMessage.success('订单已取消')
    router.replace('/orders')
  } catch (e) {
    ElMessage.error(e.message || '取消失败')
  }
}

onMounted(async () => {
  timer = setInterval(() => { now.value = Date.now() }, 1000)
  try {
    await loadOrder()
    if (order.value.status === 'PENDING_PAY') {
      await ensurePayment()
    } else {
      router.replace(`/pay/${orderNo.value}/result`)
    }
  } catch (e) {
    error.value = e.message || '订单加载失败'
  } finally {
    loading.value = false
  }
})

onBeforeUnmount(() => clearInterval(timer))
</script>

<template>
  <section class="page narrow">
    <h1 class="display">收银台</h1>

    <div v-if="loading" class="card pad">加载中…</div>
    <div v-else-if="error && !order" class="card pad center">
      <p class="h3">{{ error }}</p>
      <router-link to="/orders" class="btn btn--ghost">返回订单列表</router-link>
    </div>
    <div v-else-if="order" class="card pad pay-card">
      <div class="amount">
        <p class="meta">应付金额</p>
        <p class="price num">¥{{ yuan(order.payAmountCent) }}</p>
        <p class="meta">订单号 {{ order.orderNo }}</p>
      </div>

      <div v-if="pending" class="channel">
        <div class="channel-head">
          <span class="dot" />
          <span>Mock 支付（演示环境）</span>
        </div>
        <p class="meta">点击下方按钮模拟支付成功，支付结果以服务端订单状态为准。</p>
        <p class="meta" :class="{ danger: remainingSec <= 0 }">
          支付剩余时间 <span class="num">{{ remainingSec > 0 ? countdown : '已超时' }}</span>
        </p>
      </div>

      <div v-else class="channel">
        <p class="h3">当前订单状态：{{ order.status }}</p>
      </div>

      <p v-if="error" class="meta danger">{{ error }}</p>

      <div class="actions">
        <button v-if="pending" class="btn btn--ghost" type="button" @click="cancel">取消订单</button>
        <button
          class="btn btn--primary"
          type="button"
          :disabled="!pending || paying || remainingSec <= 0"
          @click="pay"
        >
          {{ paying ? '支付中…' : '模拟支付成功' }}
        </button>
      </div>
    </div>
  </section>
</template>

<style scoped>
.narrow { max-width: 560px; }
.pad { padding: var(--sp-6); margin-top: var(--sp-4); }
.center { display: flex; flex-direction: column; align-items: center; gap: var(--sp-4); }

.amount { text-align: center; padding: var(--sp-4) 0 var(--sp-5); }
.price { font-size: 38px; font-weight: 600; margin: var(--sp-2) 0; }

.channel {
  border-top: 1px solid var(--line);
  padding-top: var(--sp-4);
  display: flex;
  flex-direction: column;
  gap: var(--sp-2);
}

.channel-head {
  display: flex;
  align-items: center;
  gap: var(--sp-2);
  font-weight: 600;
  font-size: var(--fs-body);
}

.dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background: var(--accent);
}

.danger { color: #c0392b; }

.actions {
  margin-top: var(--sp-5);
  display: flex;
  justify-content: center;
  gap: var(--sp-3);
}
</style>
