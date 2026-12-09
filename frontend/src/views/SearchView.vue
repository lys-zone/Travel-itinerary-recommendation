<script setup>
import { computed, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { fetchCategories, searchPois } from '@/api/poi'
import PoiCard from '@/components/PoiCard.vue'
import PoiCardSkeleton from '@/components/PoiCardSkeleton.vue'
import LocationPicker from '@/components/LocationPicker.vue'
import { useLocationStore } from '@/stores/location'
import { trackClick, trackImpressions } from '@/utils/track'

const location = useLocationStore()
const PAGE_SIZE = 12
/** 与后端 PoiSearchQuery.page 的最大值保持一致，超出会被 400 拒绝 */
const MAX_PAGE = 1000

const route = useRoute()
const router = useRouter()

const categories = ref([])
const keyword = ref(typeof route.query.q === 'string' ? route.query.q : '')
const activeCategory = ref(typeof route.query.category === 'string' ? route.query.category : '')
const sort = ref(route.query.sort === 'distance' ? 'distance' : 'rating')
const onlyPlannable = ref(route.query.plannable === '1')
const page = ref(Math.min(MAX_PAGE, Math.max(1, Number(route.query.page) || 1)))

const items = ref([])
const total = ref(0)
const loading = ref(false)
const errorText = ref('')

let requestSeq = 0

const totalPages = computed(() =>
  Math.min(MAX_PAGE, Math.max(1, Math.ceil(total.value / PAGE_SIZE))),
)
const emptyHint = computed(() => {
  if (errorText.value) return errorText.value
  if (keyword.value.trim()) return `没有找到与「${keyword.value.trim()}」相关的地点，换个词试试`
  return '换个类别，或扩大搜索范围试试'
})

async function loadCategories() {
  try {
    const res = await fetchCategories()
    categories.value = res.data || []
  } catch {
    categories.value = []
  }
}

function syncQuery() {
  const query = {}
  if (keyword.value.trim()) query.q = keyword.value.trim()
  if (activeCategory.value) query.category = activeCategory.value
  if (sort.value === 'distance') query.sort = 'distance'
  if (onlyPlannable.value) query.plannable = '1'
  if (page.value > 1) query.page = String(page.value)
  router.replace({ name: 'search', query })
}

async function load() {
  const seq = ++requestSeq
  loading.value = true
  errorText.value = ''
  try {
    const params = {
      keyword: keyword.value.trim() || undefined,
      category: activeCategory.value || undefined,
      sort: sort.value,
      page: page.value,
      size: PAGE_SIZE,
    }
    // 仅旅游点：过滤掉微设施与非旅游类目（plannable=1）
    if (onlyPlannable.value) params.plannable = 1
    // 只有按距离排序时才传坐标，避免把非地理搜索限制在半径内
    if (sort.value === 'distance') {
      params.lng = location.start.lng
      params.lat = location.start.lat
      params.radius = 50000
    }
    const res = await searchPois(params)
    if (seq !== requestSeq) return
    items.value = res.data.list || []
    total.value = res.data.total || 0
    trackImpressions(items.value, {
      scene: 'search',
      page: page.value,
      extra: {
        keyword: keyword.value.trim() || undefined,
        category: activeCategory.value || undefined,
        sort: sort.value,
      },
    })
  } catch (error) {
    if (seq !== requestSeq) return
    items.value = []
    total.value = 0
    errorText.value = error.message || '加载失败，请稍后重试'
  } finally {
    if (seq === requestSeq) loading.value = false
  }
}

function onPoiClick(poi, index) {
  trackClick(poi.id, {
    scene: 'search',
    position: index + 1,
    extra: {
      keyword: keyword.value.trim() || undefined,
      category: activeCategory.value || undefined,
      sort: sort.value,
    },
  })
}

function submitSearch() {
  page.value = 1
  syncQuery()
  load()
}

function switchCategory(name) {
  if (activeCategory.value === name) return
  activeCategory.value = name
  page.value = 1
  syncQuery()
  load()
}

function switchSort(next) {
  if (sort.value === next) return
  sort.value = next
  page.value = 1
  syncQuery()
  load()
}

function togglePlannable() {
  onlyPlannable.value = !onlyPlannable.value
  page.value = 1
  syncQuery()
  load()
}

function goPage(next) {
  const target = Math.min(Math.max(1, next), totalPages.value)
  if (target === page.value) return
  page.value = target
  syncQuery()
  load()
  window.scrollTo({ top: 0, behavior: 'smooth' })
}

// 出发地只影响距离排序，切换后仅在距离排序下重新查询
watch(
  () => location.key,
  () => {
    if (sort.value !== 'distance') return
    page.value = 1
    syncQuery()
    load()
  },
)

onMounted(() => {
  loadCategories()
  load()
})
</script>

<template>
  <section class="page search">
    <header class="search-head">
      <h1 class="display">搜索地点</h1>
      <p class="meta sub">按名称或地址查找，支持类别与距离排序</p>
    </header>

    <form class="search-bar" @submit.prevent="submitSearch">
      <el-input
        v-model="keyword"
        size="large"
        clearable
        placeholder="搜索景点、餐厅、地址…"
        @keyup.enter="submitSearch"
        @clear="submitSearch"
      />
      <button class="btn btn--primary" type="submit">搜索</button>
    </form>

    <div class="filters">
      <button
        class="pill"
        :class="{ 'pill--active': activeCategory === '' }"
        type="button"
        @click="switchCategory('')"
      >
        全部
      </button>
      <button
        v-for="category in categories"
        :key="category.name"
        class="pill"
        :class="{ 'pill--active': activeCategory === category.name }"
        type="button"
        @click="switchCategory(category.name)"
      >
        {{ category.name }}
      </button>

      <span class="divider" />

      <button
        class="pill"
        :class="{ 'pill--soft': sort === 'rating' }"
        type="button"
        @click="switchSort('rating')"
      >
        综合评分
      </button>
      <button
        class="pill"
        :class="{ 'pill--soft': sort === 'distance' }"
        type="button"
        @click="switchSort('distance')"
      >
        距离最近
      </button>

      <span class="divider" />

      <button
        class="pill"
        :class="{ 'pill--soft': onlyPlannable }"
        type="button"
        :aria-pressed="onlyPlannable"
        @click="togglePlannable"
      >
        仅旅游点
      </button>
      <LocationPicker class="start-slot" />
    </div>

    <p v-if="!loading && !errorText && total" class="meta result-line num">
      找到 {{ total }} 个地点
    </p>

    <div v-if="loading && !items.length" class="poi-grid">
      <PoiCardSkeleton v-for="n in 6" :key="n" />
    </div>

    <div v-else-if="items.length" class="poi-grid" :class="{ dim: loading }">
      <PoiCard
        v-for="(poi, index) in items"
        :key="poi.id"
        :poi="poi"
        from="search"
        @click="onPoiClick(poi, index)"
      />
    </div>

    <div v-else class="empty">
      <p class="h3">{{ errorText ? '加载失败' : '没有找到地点' }}</p>
      <p class="meta empty-hint">{{ emptyHint }}</p>
      <button class="btn btn--ghost" type="button" @click="load">重试</button>
    </div>

    <nav v-if="items.length && totalPages > 1" class="pager" aria-label="分页">
      <button class="btn btn--ghost" type="button" :disabled="page <= 1" @click="goPage(page - 1)">
        上一页
      </button>
      <span class="meta num pager-info">第 {{ page }} / {{ totalPages }} 页</span>
      <button
        class="btn btn--ghost"
        type="button"
        :disabled="page >= totalPages"
        @click="goPage(page + 1)"
      >
        下一页
      </button>
    </nav>
  </section>
</template>

<style scoped>
.search {
  padding-top: var(--sp-6);
}

.sub {
  margin-top: var(--sp-2);
}

.search-bar {
  display: flex;
  gap: var(--sp-3);
  margin-top: var(--sp-5);
  max-width: 640px;
}

.search-bar :deep(.el-input__wrapper) {
  height: 46px;
}

.search-bar .btn {
  height: 46px;
  padding: 0 var(--sp-6);
}

.filters {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--sp-2);
  margin: var(--sp-5) 0 var(--sp-3);
}

.divider {
  width: 1px;
  height: 18px;
  background: var(--line);
  margin: 0 var(--sp-2);
}

.start-slot {
  margin-left: auto;
}

.result-line {
  margin-bottom: var(--sp-3);
}

.poi-grid {
  transition: opacity var(--dur-fast) var(--ease);
}

.poi-grid.dim {
  opacity: 0.45;
  pointer-events: none;
}

.empty {
  padding: 64px 24px;
  text-align: center;
  background: var(--surface);
  border-radius: var(--r-card);
  box-shadow: var(--shadow-1);
}

.empty-hint {
  margin: var(--sp-2) 0 var(--sp-5);
}

.pager {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: var(--sp-4);
  margin-top: var(--sp-6);
}

.pager .btn {
  height: 34px;
  padding: 0 var(--sp-4);
}

.pager .btn:disabled {
  opacity: 0.4;
  cursor: default;
}

.pager-info {
  min-width: 110px;
  text-align: center;
}

@media (max-width: 900px) {
  .search-bar {
    max-width: none;
  }
}
</style>
