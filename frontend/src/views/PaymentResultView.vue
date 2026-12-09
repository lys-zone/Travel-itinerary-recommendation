<script setup>
import { computed, onMounted, ref } from 'vue'
import { useRoute } from 'vue-router'
import { fetchOrder } from '@/api/order'
import { yuan } from '@/utils/money'

const route = useRoute()
const order = ref(null)
const loading = ref(true)
const error = ref('')

const statusView = computed(() => {
  const status = order.value?.status
  if (['PAID', 'FULFILLING', 'COMPLETED'].includes(status)) {
    return { title: '支付成功', desc: '订单已支付，权益与核销码已发放。', tone: 'ok' }
  }
  if (status === 'REFUNDED') return { title: '退款完成', desc: '款项已按原路退回。', tone: 'muted' }
  if (status === 'REFUNDING') return { title: '退款处理中', desc: '退款结果请稍后在订单详情查看。', tone: 'muted' }
  if (status === 'CLOSED') return { title: '订单已关闭', desc: '订单超时未支付，库存已释放。', tone: 'muted' }
  if (status === 'CANCELLED') return { title: '订单已取消', desc: '可重新选择商品下单。', tone: 'muted' }
  return { title: '等待支付', desc: '订单尚未支付，可返回收银台继续。', tone: 'warn' }
})

async function load() {
  try {
    const res = await fetchOrder(route.params.orderNo)
    order.value = res.data
  } catch (e) {
    error.value = e.message || '订单加载失败'
  } finally {
    loading.value = false
  }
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
    <div v-else class="card pad center result" :class="`result--${statusView.tone}`">
      <div class="icon">{{ statusView.tone === 'ok' ? '✓' : '·' }}</div>
      <h1 class="display">{{ statusView.title }}</h1>
      <p class="meta">{{ statusView.desc }}</p>

      <div class="info">
        <div class="row">
          <span class="meta">订单号</span>
          <span class="num">{{ order.orderNo }}</span>
        </div>
        <div class="row">
          <span class="meta">金额</span>
          <span class="num">¥{{ yuan(order.payAmountCent) }}</span>
        </div>
        <div class="row">
          <span class="meta">状态</span>
          <span>{{ order.status }}</span>
        </div>
      </div>

      <div class="actions">
        <router-link v-if="order.status === 'PENDING_PAY'" :to="`/pay/${order.orderNo}`" class="btn btn--primary">
          继续支付
        </router-link>
        <router-link :to="`/orders/${order.orderNo}`" class="btn btn--ghost">查看订单</router-link>
        <router-link to="/my/assets" class="btn btn--ghost">我的权益与核销码</router-link>
        <router-link to="/products" class="btn btn--ghost">继续逛逛</router-link>
      </div>
    </div>
  </section>
</template>

<style scoped>
.narrow { max-width: 620px; }
.pad { padding: var(--sp-6); margin-top: var(--sp-5); }
.center { display: flex; flex-direction: column; align-items: center; gap: var(--sp-2); text-align: center; }

.icon {
  width: 54px;
  height: 54px;
  border-radius: 50%;
  display: grid;
  place-items: center;
  font-size: 26px;
  background: var(--surface-muted);
  color: var(--ink-2);
  margin-bottom: var(--sp-2);
}

.result--ok .icon { background: #e8f7ee; color: #1d8f4e; }
.result--warn .icon { background: #fdf3e3; color: #b7791f; }

.info {
  width: 100%;
  margin-top: var(--sp-4);
  padding: var(--sp-4);
  border-radius: var(--r-md);
  background: var(--surface-muted);
  display: flex;
  flex-direction: column;
  gap: var(--sp-2);
}

.row { display: flex; justify-content: space-between; gap: var(--sp-3); font-size: var(--fs-body); }

.actions {
  margin-top: var(--sp-5);
  display: flex;
  flex-wrap: wrap;
  justify-content: center;
  gap: var(--sp-2);
}
</style>
