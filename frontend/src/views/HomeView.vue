<script setup>
import { computed, onMounted, ref, watch } from 'vue'
import { fetchHome } from '@/api/rec'
import { fetchCategories } from '@/api/poi'
import PoiCard from '@/components/PoiCard.vue'
import PoiCardSkeleton from '@/components/PoiCardSkeleton.vue'
import LocationPicker from '@/components/LocationPicker.vue'
import { useLocationStore } from '@/stores/location'
import { trackClick, trackImpressions } from '@/utils/track'

const location = useLocationStore()
const PAGE_SIZE = 9
const MAX_EXCLUDE = 200

const categories = ref([])
const activeCategory = ref('')
const openNow = ref(false)

const items = ref([])
const loading = ref(false)
const errorText = ref('')
const degraded = ref(false)
const fallback = ref(false)

const excludeIds = ref([])
/** 本次推荐请求号，点击/详情归因到 rec_log；分类模式同样由推荐链路返回 */
const requestId = ref('')

let requestSeq = 0

const isCategoryMode = computed(() => Boolean(activeCategory.value))

const subtitle = computed(() =>
  isCategoryMode.value
    ? `「${activeCategory.value}」个性化推荐`
    : '杭州 · 按你的兴趣与距离推荐',
)

const noticeText = computed(() => {
  if (degraded.value) return '推荐服务暂时不可用，当前展示附近高分地点'
  if (fallback.value) return '你所在位置超出覆盖范围，已按城市热度推荐'
  return ''
})

async function loadCategories() {
  try {
    const res = await fetchCategories()
    categories.value = res.data || []
  } catch {
    categories.value = []
  }
}

async function load(keepItems = false, allowReset = true) {
  const seq = ++requestSeq
  loading.value = true
  errorText.value = ''
  if (!keepItems) {
    items.value = []
  }
  try {
    // 分类模式与首页共用推荐链路：保留个性化排序，同时拿到 requestId 与归因
    const res = await fetchHome({
      lng: location.start.lng,
      lat: location.start.lat,
      limit: PAGE_SIZE,
      openNow: !isCategoryMode.value && openNow.value,
      exclude: excludeIds.value,
      category: activeCategory.value || undefined,
    })
    if (seq !== requestSeq) return
    const data = res.data
    items.value = data.items || []
    requestId.value = data.requestId || ''
    degraded.value = Boolean(data.degraded)
    fallback.value = Boolean(data.fallback)
    // 换一批换到候选池耗尽时，清空排除列表再取一轮，避免页面直接空掉
    if (!items.value.length && allowReset && excludeIds.value.length) {
      excludeIds.value = []
      return load(keepItems, false)
    }
    trackImpressions(items.value, {
      scene: isCategoryMode.value ? 'home-category' : 'home',
      requestId: requestId.value,
      extra: isCategoryMode.value
        ? { category: activeCategory.value }
        : { openNow: openNow.value },
    })
  } catch (error) {
    if (seq !== requestSeq) return
    // 排除集超限等参数类错误：清空排除再重试一次，避免页面直接卡成错误态
    if (allowReset && error.status === 400 && excludeIds.value.length) {
      excludeIds.value = []
      return load(keepItems, false)
    }
    items.value = []
    errorText.value = error.message || '加载失败，请稍后重试'
  } finally {
    if (seq === requestSeq) {
      loading.value = false
    }
  }
}

function switchCategory(name) {
  if (activeCategory.value === name) return
  activeCategory.value = name
  excludeIds.value = []
  load()
}

function toggleOpenNow() {
  openNow.value = !openNow.value
  excludeIds.value = []
  load()
}

/** 换一批：把已展示的 POI 回传后端排除，分类模式与首页一致 */
function refresh() {
  if (loading.value) return
  const merged = [...excludeIds.value, ...items.value.map((item) => item.id)]
  excludeIds.value = [...new Set(merged)].slice(-MAX_EXCLUDE)
  load(true)
}

function onPoiClick(poi, index) {
  trackClick(poi.id, {
    scene: isCategoryMode.value ? 'home-category' : 'home',
    requestId: requestId.value,
    position: index + 1,
    extra: isCategoryMode.value ? { category: activeCategory.value } : { openNow: openNow.value },
  })
}

// 切换出发地后按新坐标重新推荐，排除列表随之清空
watch(
  () => location.key,
  () => {
    excludeIds.value = []
    load()
  },
)

onMounted(() => {
  loadCategories()
  load()
})
</script>

<template>
  <section class="page feed">
    <header class="feed-head">
      <div>
        <h1 class="display">为你推荐</h1>
        <p class="meta sub">{{ subtitle }}</p>
      </div>
      <button class="btn btn--ghost" type="button" :disabled="loading" @click="refresh">
        {{ loading && items.length ? '更新中…' : '换一批' }}
      </button>
    </header>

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
      <button
        v-if="!isCategoryMode"
        class="pill"
        :class="{ 'pill--soft': openNow }"
        type="button"
        @click="toggleOpenNow"
      >
        现在出发
      </button>
      <LocationPicker class="start-slot" />
    </div>

    <p v-if="noticeText" class="notice">{{ noticeText }}</p>

    <!-- 首屏骨架屏 -->
    <div v-if="loading && !items.length" class="poi-grid">
      <PoiCardSkeleton v-for="n in 6" :key="n" />
    </div>

    <div v-else-if="items.length" class="poi-grid" :class="{ dim: loading }">
      <PoiCard
        v-for="(poi, index) in items"
        :key="poi.id"
        :poi="poi"
        :rid="requestId"
        :from="isCategoryMode ? 'home-category' : 'home'"
        @click="onPoiClick(poi, index)"
      />
    </div>

    <!-- 空态 / 错误态 -->
    <div v-else class="empty">
      <p class="h3">{{ errorText ? '加载失败' : '没有找到合适的地点' }}</p>
      <p class="meta empty-hint">
        {{ errorText || '试试切换类别，或稍后再刷新' }}
      </p>
      <button class="btn btn--ghost" type="button" @click="load()">重试</button>
    </div>
  </section>
</template>

<style scoped>
.feed {
  padding-top: var(--sp-6);
}

.feed-head {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: var(--sp-4);
}

.sub {
  margin-top: var(--sp-2);
}

.filters {
  display: flex;
  flex-wrap: wrap;
  gap: var(--sp-2);
  margin: var(--sp-5) 0 var(--sp-4);
}

.start-slot {
  margin-left: auto;
}

.notice {
  margin-bottom: var(--sp-4);
  padding: 10px 14px;
  border-radius: var(--r-md);
  background: var(--surface);
  box-shadow: var(--shadow-1);
  color: var(--ink-2);
  font-size: 12.5px;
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

@media (max-width: 900px) {
  .feed-head {
    align-items: flex-start;
  }
}
</style>
