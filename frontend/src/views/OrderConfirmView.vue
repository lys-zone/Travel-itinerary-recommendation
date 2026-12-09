<script setup>
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { fetchProduct } from '@/api/product'
import { createOrder, createOrderBatch } from '@/api/order'
import { yuan } from '@/utils/money'

const route = useRoute()
const router = useRouter()
const loading = ref(true)
const submitting = ref(false)
const error = ref('')
const mode = ref('single')
const product = ref(null)
const sku = ref(null)
const quantity = ref(1)
const items = ref([])
const clientToken = ref('')

const totalCent = computed(() => (
  mode.value === 'batch'
    ? items.value.reduce((sum, item) => sum + item.unitPriceCent * item.quantity, 0)
    : (sku.value?.priceCent || 0) * quantity.value
))

function newToken() {
  if (window.crypto?.randomUUID) return window.crypto.randomUUID().replace(/-/g, '')
  return 'c' + Date.now() + Math.random().toString(16).slice(2, 10)
}

/** 多明细参数：items=productId:skuId:quantity,productId:skuId:quantity */
function parseBatchItems(raw) {
  if (typeof raw !== 'string' || !raw) return null
  const parts = raw.split(',').map((part) => part.trim()).filter(Boolean)
  if (!parts.length || parts.length > 10) return null
  const parsed = parts.map((part) => {
    const [productId, skuId, qty] = part.split(':').map(Number)
    if (!productId || !skuId || !qty || qty < 1) return null
    return { productId, skuId, quantity: Math.min(qty, 99) }
  })
  return parsed.every(Boolean) ? parsed : null
}

async function loadBatch(rawItems) {
  try {
    const productIds = [...new Set(rawItems.map((item) => item.productId))]
    const results = await Promise.all(productIds.map((id) => fetchProduct(id)))
    const productMap = new Map(results.map((res) => [res.data.id, res.data]))
    const rows = []
    for (const raw of rawItems) {
      const detail = productMap.get(raw.productId)
      const target = detail?.skus?.find((item) => item.id === raw.skuId)
      if (!detail || !target) {
        error.value = '部分规格不存在或已下架，请重新选择'
        return
      }
      rows.push({
        productId: detail.id,
        skuId: target.id,
        title: detail.title,
        skuName: target.name,
        unitPriceCent: target.priceCent,
        stock: target.stock,
        quantity: raw.quantity,
      })
    }
    items.value = rows
  } catch (e) {
    error.value = e.message || '预订信息加载失败'
  } finally {
    loading.value = false
  }
}

async function load() {
  const batch = parseBatchItems(route.query.items)
  if (batch) {
    mode.value = 'batch'
    await loadBatch(batch)
    return
  }

  const productId = route.query.productId
  const skuId = Number(route.query.skuId)
  quantity.value = Math.max(1, Number(route.query.quantity) || 1)
  if (!productId || !skuId) {
    error.value = '预订信息不完整，请重新选择商品'
    loading.value = false
    return
  }
  try {
    const res = await fetchProduct(productId)
    product.value = res.data
    sku.value = res.data.skus.find((item) => item.id === skuId) || null
    if (!sku.value) error.value = '规格不存在或已下架'
  } catch (e) {
    error.value = e.message || '预订信息加载失败'
  } finally {
    loading.value = false
  }
}

async function submit() {
  if (submitting.value) return
  if (mode.value === 'single' && !sku.value) return
  submitting.value = true
  try {
    if (!clientToken.value) clientToken.value = newToken()
    const res = mode.value === 'batch'
      ? await createOrderBatch({
        items: items.value.map((item) => ({ skuId: item.skuId, quantity: item.quantity })),
        clientToken: clientToken.value,
      })
      : await createOrder({
        skuId: sku.value.id,
        quantity: quantity.value,
        clientToken: clientToken.value,
      })
    ElMessage.success('订单已创建，请完成支付')
    router.replace(`/pay/${res.data.orderNo}`)
  } catch (e) {
    // 失败后复用同一 clientToken 重试，避免重复下单
    ElMessage.error(e.message || '创建订单失败')
  } finally {
    submitting.value = false
  }
}

function goBack() {
  router.back()
}

onMounted(load)
</script>

<template>
  <section class="page narrow">
    <h1 class="display">确认订单</h1>

    <div v-if="loading" class="card pad">加载中…</div>
    <div v-else-if="error" class="card pad center">
      <p class="h3">{{ error }}</p>
      <router-link to="/products" class="btn btn--ghost">返回商品列表</router-link>
    </div>
    <template v-else>
      <div v-if="mode === 'batch'" class="card pad summary">
        <div v-for="(item, index) in items" :key="index" class="item-row">
          <div class="item-main">
            <p class="item-title">{{ item.title }}</p>
            <p class="meta">{{ item.skuName }} · ¥{{ yuan(item.unitPriceCent) }} × {{ item.quantity }}</p>
          </div>
          <span class="item-total num">¥{{ yuan(item.unitPriceCent * item.quantity) }}</span>
        </div>
        <div class="divider" />
        <div class="row total-row">
          <span>应付金额（{{ items.length }} 个明细）</span>
          <span class="total num">¥{{ yuan(totalCent) }}</span>
        </div>
      </div>

      <div v-else class="card pad summary">
        <div class="row">
          <span class="meta">商品</span>
          <span>{{ product.title }}</span>
        </div>
        <div class="row">
          <span class="meta">规格</span>
          <span>{{ sku.name }}</span>
        </div>
        <div class="row">
          <span class="meta">单价 × 数量</span>
          <span class="num">¥{{ yuan(sku.priceCent) }} × {{ quantity }}</span>
        </div>
        <div class="row">
          <span class="meta">可用库存</span>
          <span>{{ sku.stock }}</span>
        </div>
        <div class="divider" />
        <div class="row total-row">
          <span>应付金额</span>
          <span class="total num">¥{{ yuan(totalCent) }}</span>
        </div>
      </div>

      <div class="actions">
        <button v-if="mode === 'batch'" class="btn btn--ghost" type="button" @click="goBack">
          返回修改
        </button>
        <router-link v-else :to="`/products/${product.id}`" class="btn btn--ghost">
          返回修改
        </router-link>
        <button class="btn btn--primary" type="button" :disabled="submitting" @click="submit">
          {{ submitting ? '提交中…' : '提交订单' }}
        </button>
      </div>
      <p class="meta tip">提交后请在 15 分钟内完成支付，超时订单将自动关闭。</p>
    </template>
  </section>
</template>

<style scoped>
.narrow { max-width: 640px; }

.pad { padding: var(--sp-5); margin-top: var(--sp-4); }
.center { display: flex; flex-direction: column; align-items: center; gap: var(--sp-4); }

.summary { display: flex; flex-direction: column; gap: var(--sp-3); }

.row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--sp-3);
  font-size: var(--fs-body);
}

.item-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--sp-3);
}

.item-main {
  min-width: 0;
}

.item-title {
  font-size: var(--fs-body);
  font-weight: 600;
}

.item-total {
  font-size: var(--fs-body);
  flex: none;
}

.divider { height: 1px; background: var(--line); margin: var(--sp-2) 0; }

.total-row { font-weight: 600; }
.total { font-size: 22px; }

.actions {
  margin-top: var(--sp-5);
  display: flex;
  justify-content: flex-end;
  gap: var(--sp-3);
}

.tip { margin-top: var(--sp-3); text-align: right; }
</style>
