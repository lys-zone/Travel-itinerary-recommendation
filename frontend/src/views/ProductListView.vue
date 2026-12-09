<script setup>
import { computed, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { fetchProducts } from '@/api/product'
import { yuan } from '@/utils/money'

const TYPE_TABS = [
  { key: '', label: '全部' },
  { key: 'TICKET', label: '门票' },
  { key: 'PACKAGE', label: '行程套餐' },
  { key: 'UNLOCK', label: '虚拟权益' },
]
const TYPE_TEXT = { TICKET: '门票', PACKAGE: '套餐', UNLOCK: '权益' }

const route = useRoute()
const router = useRouter()
const type = ref(TYPE_TABS.some((t) => t.key === route.query.type) ? route.query.type : '')
const products = ref([])
const loading = ref(true)
const error = ref('')
/** 从景点详情进入时带 poiId，只展示该景点可订商品 */
const poiId = computed(() => (route.query.poiId ? Number(route.query.poiId) || null : null))
const poiName = computed(() => (typeof route.query.poiName === 'string' ? route.query.poiName : ''))

async function load() {
  loading.value = true
  error.value = ''
  try {
    const res = await fetchProducts({
      page: 1,
      size: 50,
      type: type.value || undefined,
      poiId: poiId.value || undefined,
    })
    products.value = res.data.list
  } catch (e) {
    error.value = e.message || '商品加载失败'
  } finally {
    loading.value = false
  }
}

function switchType(key) {
  type.value = key
  const query = {}
  if (key) query.type = key
  if (poiId.value) {
    query.poiId = String(poiId.value)
    if (poiName.value) query.poiName = poiName.value
  }
  router.replace({ query })
}

/** 清除景点筛选，保留当前类型 */
function clearPoi() {
  router.replace({ query: type.value ? { type: type.value } : {} })
}

watch(() => route.query.type, (value) => {
  const next = TYPE_TABS.some((t) => t.key === value) ? (value || '') : ''
  if (next !== type.value) {
    type.value = next
    load()
  } else {
    load()
  }
})

watch(() => route.query.poiId, () => load())

onMounted(load)
</script>

<template>
  <section class="page">
    <header class="head">
      <h1 class="display">门票与行程套餐</h1>
      <p class="meta">支持灵隐寺、雷峰塔等景区门票与杭州一日游套餐，支付成功后生成核销码。</p>
    </header>

    <div v-if="poiId" class="filter-bar">
      <span>当前筛选：{{ poiName || '指定景点' }}</span>
      <button class="filter-clear" type="button" @click="clearPoi">清除</button>
    </div>

    <nav class="tabs" aria-label="商品类型">
      <button
        v-for="item in TYPE_TABS"
        :key="item.key"
        class="pill"
        :class="{ 'pill--active': type === item.key }"
        type="button"
        @click="switchType(item.key)"
      >
        {{ item.label }}
      </button>
    </nav>

    <div v-if="loading" class="grid">
      <div v-for="i in 3" :key="i" class="card skeleton" />
    </div>
    <div v-else-if="error" class="empty card">
      <p class="h3">加载失败</p>
      <p class="meta">{{ error }}</p>
      <button class="btn btn--ghost" type="button" @click="load">重试</button>
    </div>
    <div v-else-if="!products.length" class="empty card">
      <p class="h3">暂无在售商品</p>
      <p class="meta">换个类型看看，或稍后再来。</p>
    </div>
    <div v-else class="grid">
      <router-link v-for="item in products" :key="item.id" :to="`/products/${item.id}`" class="card product">
        <div class="cover">
          <img v-if="item.coverUrl" :src="item.coverUrl" :alt="item.title" loading="lazy" />
          <span v-else class="cover-fallback">{{ item.title.slice(0, 1) }}</span>
          <span class="badge">{{ TYPE_TEXT[item.type] || item.type }}</span>
        </div>
        <div class="info">
          <p class="h3 title">{{ item.title }}</p>
          <p class="meta sub">{{ item.subtitle }}</p>
          <div class="price-row">
            <span class="price num">¥{{ yuan(item.minPriceCent) }}</span>
            <span class="meta">起 · {{ item.skuCount }} 个规格</span>
          </div>
        </div>
      </router-link>
    </div>
  </section>
</template>

<style scoped>
.head {
  padding: var(--sp-4) 0 var(--sp-5);
}

.head .meta {
  margin-top: var(--sp-2);
}

.filter-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--sp-3);
  margin-bottom: var(--sp-4);
  padding: 8px var(--sp-4);
  border-radius: var(--r-pill);
  background: var(--surface-muted);
  font-size: 12.5px;
  color: var(--ink-2);
}

.filter-clear {
  font-size: 12px;
  color: var(--accent);
  flex: none;
}

.tabs {
  display: flex;
  gap: var(--sp-2);
  margin-bottom: var(--sp-5);
  overflow-x: auto;
}

.grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: var(--sp-4);
}

.product {
  overflow: hidden;
  transition: transform var(--dur-base) var(--ease), box-shadow var(--dur-base) var(--ease);
}

.product:hover {
  transform: translateY(-3px);
  box-shadow: var(--shadow-hover);
}

.cover {
  position: relative;
  aspect-ratio: 16 / 10;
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
  width: 100%;
  height: 100%;
  align-items: center;
  justify-content: center;
  font-size: 34px;
  color: var(--ink-3);
  background: linear-gradient(135deg, #eef3fa, #f6f1ea);
}

.badge {
  position: absolute;
  left: var(--sp-3);
  top: var(--sp-3);
  padding: 3px 10px;
  border-radius: var(--r-pill);
  background: rgba(29, 29, 31, 0.72);
  color: var(--ink-inverse);
  font-size: var(--fs-micro);
}

.info {
  padding: var(--sp-4);
}

.title {
  margin-bottom: 4px;
}

.sub {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.price-row {
  margin-top: var(--sp-3);
  display: flex;
  align-items: baseline;
  gap: var(--sp-2);
}

.price {
  font-size: 18px;
  font-weight: 600;
  color: var(--ink-1);
}

.skeleton {
  height: 260px;
  animation: pulse 1.4s ease-in-out infinite;
}

.empty {
  padding: var(--sp-7);
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: var(--sp-3);
}

@keyframes pulse {
  0%, 100% { opacity: 0.55; }
  50% { opacity: 0.9; }
}

@media (max-width: 900px) {
  .grid { grid-template-columns: repeat(2, minmax(0, 1fr)); }
}

@media (max-width: 620px) {
  .grid { grid-template-columns: minmax(0, 1fr); }
}
</style>
