<script setup>
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { fetchProduct } from '@/api/product'
import { useAuthStore } from '@/stores/auth'
import { yuan } from '@/utils/money'

const TYPE_TEXT = { TICKET: '景区门票', PACKAGE: '行程套餐', UNLOCK: '虚拟权益' }

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()
const product = ref(null)
const loading = ref(true)
const error = ref('')
const selectedSkuId = ref(null)
const quantity = ref(1)

const availableSkus = computed(() =>
  (product.value?.skus || []).filter((sku) => sku.status === 1))
const selectedSku = computed(() =>
  availableSkus.value.find((sku) => sku.id === selectedSkuId.value) || null)
const maxQuantity = computed(() => {
  if (!selectedSku.value) return 1
  const limit = selectedSku.value.limitPerUser || 99
  return Math.max(1, Math.min(limit, selectedSku.value.stock || 1))
})
const totalCent = computed(() => (selectedSku.value?.priceCent || 0) * quantity.value)
const soldOut = computed(() => !availableSkus.value.length)

async function load() {
  loading.value = true
  error.value = ''
  try {
    const res = await fetchProduct(route.params.id)
    product.value = res.data
    const first = availableSkus.value.find((sku) => sku.stock > 0) || availableSkus.value[0]
    selectedSkuId.value = first ? first.id : null
    quantity.value = 1
  } catch (e) {
    error.value = e.message || '商品加载失败'
  } finally {
    loading.value = false
  }
}

function chooseSku(sku) {
  if (sku.status !== 1 || sku.stock <= 0) return
  selectedSkuId.value = sku.id
  quantity.value = 1
}

function book() {
  if (!selectedSku.value) return
  const target = `/orders/confirm?productId=${product.value.id}&skuId=${selectedSku.value.id}&quantity=${quantity.value}`
  if (!auth.isLoggedIn) {
    router.push({ path: '/login', query: { redirect: target } })
    return
  }
  router.push(target)
}

onMounted(load)
</script>

<template>
  <section class="page">
    <div v-if="loading" class="card loading">加载中…</div>
    <div v-else-if="error" class="card empty">
      <p class="h3">加载失败</p>
      <p class="meta">{{ error }}</p>
      <button class="btn btn--ghost" type="button" @click="load">重试</button>
    </div>
    <template v-else>
      <router-link to="/products" class="back">← 返回商品列表</router-link>

      <div class="detail card">
        <div class="cover">
          <img v-if="product.coverUrl" :src="product.coverUrl" :alt="product.title" />
          <span v-else class="cover-fallback">{{ product.title.slice(0, 1) }}</span>
        </div>
        <div class="body">
          <span class="tag">{{ TYPE_TEXT[product.type] || product.type }}</span>
          <h1 class="display title">{{ product.title }}</h1>
          <p class="meta">{{ product.subtitle }}</p>
          <p class="desc">{{ product.description || '支付成功后可在「我的权益与核销码」中查看凭证。' }}</p>

          <div class="block">
            <p class="label">选择规格</p>
            <div class="skus">
              <button
                v-for="sku in product.skus"
                :key="sku.id"
                type="button"
                class="sku"
                :class="{ 'sku--active': sku.id === selectedSkuId, 'sku--off': sku.status !== 1 || sku.stock <= 0 }"
                :disabled="sku.status !== 1 || sku.stock <= 0"
                @click="chooseSku(sku)"
              >
                <span class="sku-name">{{ sku.name }}</span>
                <span class="sku-price num">¥{{ yuan(sku.priceCent) }}</span>
                <span class="meta">{{ sku.stock > 0 ? `余 ${sku.stock}` : '已售罄' }}</span>
              </button>
            </div>
          </div>

          <div class="block row">
            <p class="label">购买数量</p>
            <div class="stepper">
              <button type="button" :disabled="quantity <= 1" @click="quantity -= 1">−</button>
              <span class="num">{{ quantity }}</span>
              <button type="button" :disabled="quantity >= maxQuantity" @click="quantity += 1">+</button>
            </div>
            <span class="meta">单笔限购 {{ maxQuantity }} 份</span>
          </div>

          <div class="footer">
            <div>
              <p class="meta">合计</p>
              <p class="total num">¥{{ yuan(totalCent) }}</p>
            </div>
            <button class="btn btn--primary" type="button" :disabled="soldOut" @click="book">
              {{ soldOut ? '暂时售罄' : product.type === 'UNLOCK' ? '立即解锁' : '立即预订' }}
            </button>
          </div>
        </div>
      </div>
    </template>
  </section>
</template>

<style scoped>
.back {
  display: inline-block;
  margin: var(--sp-4) 0;
  color: var(--ink-3);
  font-size: var(--fs-body);
}

.back:hover { color: var(--ink-1); }

.detail {
  display: grid;
  grid-template-columns: minmax(0, 1.1fr) minmax(0, 1fr);
  overflow: hidden;
}

.cover {
  min-height: 320px;
  background: var(--surface-muted);
}

.cover img {
  width: 100%;
  height: 100%;
  object-fit: cover;
  display: block;
}

.cover-fallback {
  display: flex;
  height: 100%;
  min-height: 320px;
  align-items: center;
  justify-content: center;
  font-size: 52px;
  color: var(--ink-3);
  background: linear-gradient(135deg, #eef3fa, #f6f1ea);
}

.body { padding: var(--sp-5); }

.tag {
  display: inline-block;
  padding: 3px 10px;
  border-radius: var(--r-pill);
  background: var(--surface-muted);
  color: var(--ink-3);
  font-size: var(--fs-micro);
}

.title { margin: var(--sp-3) 0 var(--sp-2); }

.desc {
  margin-top: var(--sp-3);
  color: var(--ink-2);
  line-height: 1.75;
  font-size: var(--fs-body);
}

.block { margin-top: var(--sp-5); }

.block.row {
  display: flex;
  align-items: center;
  gap: var(--sp-3);
  flex-wrap: wrap;
}

.label {
  margin-bottom: var(--sp-2);
  font-weight: 600;
  font-size: var(--fs-body);
}

.skus { display: flex; gap: var(--sp-2); flex-wrap: wrap; }

.sku {
  min-width: 132px;
  padding: var(--sp-3);
  border: 1px solid var(--line);
  border-radius: var(--r-md);
  background: var(--surface);
  display: flex;
  flex-direction: column;
  gap: 3px;
  text-align: left;
  cursor: pointer;
  transition: border-color var(--dur-fast) var(--ease);
}

.sku--active { border-color: var(--ink-1); box-shadow: var(--shadow-1); }
.sku--off { opacity: 0.45; cursor: not-allowed; }
.sku-name { font-size: var(--fs-body); }
.sku-price { font-weight: 600; }

.stepper {
  display: inline-flex;
  align-items: center;
  border: 1px solid var(--line);
  border-radius: var(--r-sm);
  overflow: hidden;
}

.stepper button {
  width: 34px;
  height: 34px;
  border: 0;
  background: transparent;
  cursor: pointer;
  font-size: 16px;
}

.stepper button:disabled { opacity: 0.35; cursor: not-allowed; }

.stepper span {
  width: 42px;
  text-align: center;
  border-inline: 1px solid var(--line);
  line-height: 34px;
}

.footer {
  margin-top: var(--sp-6);
  padding-top: var(--sp-4);
  border-top: 1px solid var(--line);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--sp-3);
}

.total { font-size: 24px; font-weight: 600; }

.loading, .empty { padding: var(--sp-7); text-align: center; }

@media (max-width: 860px) {
  .detail { grid-template-columns: minmax(0, 1fr); }
  .cover { min-height: 220px; }
}
</style>
