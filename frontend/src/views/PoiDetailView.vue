<script setup>
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import {
  addFavorite,
  fetchNearby,
  fetchPoiDetail,
  fetchPoiState,
  ratePoi,
  removeFavorite,
  revokePoiRating,
} from '@/api/poi'
import { useAuthStore } from '@/stores/auth'
import { trackDetail, trackPlanAdd } from '@/utils/track'
import { fetchPoiPosts } from '@/api/community'
import { fetchProducts } from '@/api/product'
import { yuan } from '@/utils/money'
import PostCard from '@/components/PostCard.vue'
import CommentSection from '@/components/CommentSection.vue'

const WEEKDAYS = ['周一', '周二', '周三', '周四', '周五', '周六', '周日']

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()

const detail = ref(null)
const nearby = ref([])
const relatedPosts = ref([])
const relatedLoading = ref(false)
const poiProducts = ref([])
const loading = ref(true)
const errorText = ref('')
const photoIndex = ref(0)
const actionLoading = ref(false)
const state = reactive({ loaded: false, favorited: false, myScore: null })

const poiId = computed(() => Number(route.params.id))
const poi = computed(() => detail.value?.poi || null)
const photos = computed(() => detail.value?.photos || [])
const activePhoto = computed(() => photos.value[photoIndex.value]?.url || '')
/** 住宿类 POI 走「指定酒店」，其余作为必去点带入规划 */
const isLodging = computed(() => poi.value?.categoryL1 === '住宿服务')
/** 有本景点门票时，商品列表带上 POI 过滤；否则退回全量列表 */
const productsLink = computed(() => (
  poiProducts.value.length
    ? { path: '/products', query: { poiId: String(poiId.value), poiName: poi.value?.name } }
    : '/products'
))

const metaLine = computed(() => {
  if (!poi.value) return ''
  const parts = []
  if (poi.value.rating != null) parts.push(`★ ${Number(poi.value.rating).toFixed(1)}`)
  if (poi.value.avgCost != null && Number(poi.value.avgCost) > 0) {
    parts.push(`人均 ¥${Math.round(Number(poi.value.avgCost))}`)
  }
  if (poi.value.ticketPrice != null && Number(poi.value.ticketPrice) > 0) {
    parts.push(`门票 ¥${Math.round(Number(poi.value.ticketPrice))}`)
  }
  const category = poi.value.categoryL2 || poi.value.categoryL1
  if (category) parts.push(category)
  return parts.join(' · ')
})

const categoryPath = computed(() => {
  const list = [poi.value?.categoryL1, poi.value?.categoryL2, poi.value?.categoryL3].filter(Boolean)
  return [...new Set(list)].join(' / ')
})

const hoursRows = computed(() => {
  const rows = detail.value?.hours || []
  if (!rows.length) return []
  return rows.map((row) => ({
    label: WEEKDAYS[(row.weekday || 1) - 1],
    text:
      row.isClosed === 1 || !row.openTime || !row.closeTime
        ? '休息'
        : `${String(row.openTime).slice(0, 5)} - ${String(row.closeTime).slice(0, 5)}`,
  }))
})

async function loadDetail() {
  loading.value = true
  errorText.value = ''
  photoIndex.value = 0
  try {
    const res = await fetchPoiDetail(poiId.value)
    detail.value = res.data
    // 详情页 PV；来源推荐请求号从 query 透传（列表卡片未携带时为空）
    trackDetail(poiId.value, {
      requestId: typeof route.query.rid === 'string' ? route.query.rid : undefined,
      from: typeof route.query.from === 'string' ? route.query.from : undefined,
    })
    loadNearby()
    loadRelatedPosts()
    loadPoiProducts()
    loadState()
  } catch (error) {
    detail.value = null
    errorText.value =
      error.status === 404 ? '该地点不存在或已下架' : error.message || '加载失败，请稍后重试'
  } finally {
    loading.value = false
  }
}

async function loadNearby() {
  try {
    const res = await fetchNearby(poiId.value, { radius: 2000, limit: 4 })
    nearby.value = res.data || []
  } catch {
    nearby.value = []
  }
}

/** 该景点下在售门票；无票时不展示区块，也不影响详情主内容 */
async function loadPoiProducts() {
  try {
    const res = await fetchProducts({ page: 1, size: 20, poiId: poiId.value, type: 'TICKET' })
    poiProducts.value = res.data.list || []
  } catch {
    poiProducts.value = []
  }
}

/** 相关游记：按关联关系取最新 3 篇，失败不影响详情主内容 */
async function loadRelatedPosts() {
  relatedLoading.value = true
  try {
    const res = await fetchPoiPosts(poiId.value, { page: 1, size: 3 })
    relatedPosts.value = res.data.list || []
  } catch {
    relatedPosts.value = []
  } finally {
    relatedLoading.value = false
  }
}

async function loadState() {
  if (!auth.isLoggedIn) return
  try {
    const res = await fetchPoiState(poiId.value)
    state.favorited = Boolean(res.data?.favorited)
    state.myScore = res.data?.myScore ?? null
    state.loaded = true
  } catch {
    // 用户态失败不影响主内容展示
  }
}

function requireLogin() {
  router.push({ path: '/login', query: { redirect: route.fullPath } })
}

async function toggleFavorite() {
  if (!auth.isLoggedIn) {
    requireLogin()
    return
  }
  if (actionLoading.value) return
  actionLoading.value = true
  try {
    if (state.favorited) {
      await removeFavorite(poiId.value)
      state.favorited = false
      ElMessage.success('已取消收藏')
    } else {
      await addFavorite(poiId.value)
      state.favorited = true
      ElMessage.success('已加入收藏')
    }
  } catch {
    // 拦截器已给出错误提示
  } finally {
    actionLoading.value = false
  }
}

/** 加入行程：带上地点跳到规划页，必去点/酒店由规划页回填 */
function addToItinerary() {
  if (!auth.isLoggedIn) {
    requireLogin()
    return
  }
  trackPlanAdd(poiId.value, {
    from: typeof route.query.from === 'string' ? route.query.from : undefined,
    requestId: typeof route.query.rid === 'string' ? route.query.rid : undefined,
    extra: isLodging.value ? { role: 'lodging' } : { role: 'must_visit' },
  })
  router.push({
    path: '/itinerary/plan',
    query: isLodging.value
      ? { lodging: String(poiId.value) }
      : { mustVisit: String(poiId.value) },
  })
}

async function submitRating(score) {
  if (!auth.isLoggedIn) {
    requireLogin()
    return
  }
  if (actionLoading.value) return
  actionLoading.value = true
  try {
    await ratePoi(poiId.value, score)
    state.myScore = score
    ElMessage.success(`已评分 ${score} 星`)
  } catch {
    // 拦截器已给出错误提示
  } finally {
    actionLoading.value = false
  }
}

/** 撤销自己的评分，回到未评分状态 */
async function revokeMyRating() {
  if (actionLoading.value) return
  actionLoading.value = true
  try {
    await revokePoiRating(poiId.value)
    state.myScore = null
    ElMessage.success('已撤销评分')
  } catch (error) {
    ElMessage.error(error.message || '撤销失败，请稍后重试')
  } finally {
    actionLoading.value = false
  }
}

watch(() => route.params.id, loadDetail)

onMounted(loadDetail)
</script>

<template>
  <section class="page detail">
    <button class="back" type="button" @click="router.back()">← 返回</button>

    <!-- 加载态 -->
    <div v-if="loading" class="layout">
      <div class="main">
        <div class="skeleton-hero" />
        <div class="skeleton-line w-50" />
        <div class="skeleton-line w-30" />
      </div>
      <div class="side">
        <div class="skeleton-box" />
      </div>
    </div>

    <!-- 错误 / 404 -->
    <div v-else-if="errorText" class="empty">
      <p class="h3">{{ errorText }}</p>
      <p class="meta empty-hint">可以返回上一页继续浏览其他地点</p>
      <router-link to="/search" class="btn btn--ghost">去搜索</router-link>
    </div>

    <div v-else-if="poi" class="layout">
      <div class="main">
        <div class="hero">
          <img v-if="activePhoto" :src="activePhoto" :alt="poi.name" />
          <div v-else class="hero-fallback">
            <span class="meta">{{ poi.categoryL1 || '暂无图片' }}</span>
          </div>
        </div>

        <div v-if="photos.length > 1" class="thumbs">
          <button
            v-for="(photo, index) in photos"
            :key="photo.id"
            class="thumb"
            :class="{ active: index === photoIndex }"
            type="button"
            @click="photoIndex = index"
          >
            <img :src="photo.url" :alt="`${poi.name} 图片 ${index + 1}`" loading="lazy" />
          </button>
        </div>

        <h1 class="title name">{{ poi.name }}</h1>
        <p class="meta meta-line num">{{ metaLine }}</p>

        <div v-if="detail.tags.length" class="tags">
          <span v-for="tag in detail.tags" :key="tag" class="pill pill--soft tag">{{ tag }}</span>
        </div>

        <section v-if="poiProducts.length" class="card tickets">
          <div class="tickets-head">
            <p class="info-title">可预订门票</p>
            <router-link :to="productsLink" class="text-btn">查看全部</router-link>
          </div>
          <router-link
            v-for="item in poiProducts"
            :key="item.id"
            :to="`/products/${item.id}`"
            class="ticket-row"
          >
            <span class="ticket-text">
              <span class="ticket-name">{{ item.title }}</span>
              <span class="meta">{{ item.subtitle || `${item.skuCount} 个规格` }}</span>
            </span>
            <span class="ticket-price num">
              ¥{{ yuan(item.minPriceCent) }}<span class="meta"> 起</span>
            </span>
          </router-link>
        </section>

        <div class="card info">
          <p class="info-title">地点信息</p>
          <div class="info-row">
            <span class="info-label">地址</span>
            <span class="info-value">{{ poi.address || poi.adname || '暂无' }}</span>
          </div>
          <div v-if="poi.tel" class="info-row">
            <span class="info-label">电话</span>
            <span class="info-value num">{{ poi.tel }}</span>
          </div>
          <div class="info-row">
            <span class="info-label">所属类别</span>
            <span class="info-value">{{ categoryPath }}</span>
          </div>
        </div>

        <div class="card info">
          <p class="info-title">营业时间</p>
          <template v-if="hoursRows.length">
            <div v-for="row in hoursRows" :key="row.label" class="info-row">
              <span class="info-label">{{ row.label }}</span>
              <span class="info-value num">{{ row.text }}</span>
            </div>
          </template>
          <p v-else-if="poi.openTimeRaw" class="info-raw">{{ poi.openTimeRaw }}</p>
          <p v-else class="meta">暂无营业时间信息</p>
        </div>

        <section class="related">
          <h2 class="h3">相关游记</h2>
          <p v-if="relatedLoading" class="meta related-hint">加载中…</p>
          <div v-else-if="relatedPosts.length" class="related-grid">
            <PostCard v-for="post in relatedPosts" :key="post.id" :post="post" />
          </div>
          <p v-else class="meta related-hint">
            还没有人写过这里的游记，
            <router-link to="/community" class="link">去社区看看</router-link>
          </p>
        </section>

        <CommentSection target="poi" :target-id="poiId" />
      </div>

      <aside class="side">
        <div class="card action-card">
          <button class="btn btn--primary action" type="button" :disabled="actionLoading" @click="toggleFavorite">
            {{ state.favorited ? '已收藏' : '收藏地点' }}
          </button>
          <button class="btn btn--ghost action action--sub" type="button" @click="addToItinerary">
            {{ isLodging ? '用该酒店规划行程' : '加入行程' }}
          </button>
          <router-link :to="productsLink" class="btn btn--ghost action action--sub">
            预订门票与套餐
          </router-link>
          <p class="meta action-hint">
            {{ isLodging ? '生成行程时会指定这家住宿' : '生成行程时会设为必去点' }}
          </p>

          <div class="rating">
            <p class="rating-label meta">我的评分</p>
            <div class="stars" role="group" aria-label="评分">
              <button
                v-for="score in 5"
                :key="score"
                class="star"
                :class="{ filled: (state.myScore || 0) >= score }"
                type="button"
                :aria-label="`${score} 星`"
                @click="submitRating(score)"
              >
                ★
              </button>
            </div>
            <p class="meta rating-hint">
              {{ state.myScore ? `你已评 ${state.myScore} 星` : auth.isLoggedIn ? '点击星星评分' : '登录后可收藏与评分' }}
            </p>
            <button
              v-if="state.myScore"
              class="text-btn revoke"
              type="button"
              :disabled="actionLoading"
              @click="revokeMyRating"
            >
              撤销评分
            </button>
          </div>

          <p class="meta location">{{ poi.adname }} · {{ poi.businessArea || poi.categoryL1 }}</p>
        </div>

        <div v-if="nearby.length" class="card nearby">
          <p class="info-title">附近地点</p>
          <router-link v-for="item in nearby" :key="item.id" :to="`/poi/${item.id}`" class="nearby-row">
            <img v-if="item.coverUrl" :src="item.coverUrl" :alt="item.name" class="nearby-thumb" loading="lazy" />
            <span v-else class="nearby-thumb nearby-thumb--empty" />
            <span class="nearby-text">
              <span class="nearby-name">{{ item.name }}</span>
              <span class="meta num">{{ item.distance == null ? item.categoryL2 : `${item.distance} m · ${item.categoryL2 || ''}` }}</span>
            </span>
          </router-link>
        </div>
      </aside>
    </div>
  </section>
</template>

<style scoped>
.detail {
  padding-top: var(--sp-5);
}

.back {
  font-size: 13px;
  color: var(--ink-2);
  margin-bottom: var(--sp-4);
}

.back:hover {
  color: var(--ink-1);
}

.layout {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 366px;
  gap: var(--sp-5);
  align-items: start;
}

.hero {
  aspect-ratio: 16 / 10;
  border-radius: var(--r-panel);
  overflow: hidden;
  background: var(--surface-muted);
}

.hero img {
  width: 100%;
  height: 100%;
  object-fit: cover;
  display: block;
}

.hero-fallback {
  width: 100%;
  height: 100%;
  display: grid;
  place-items: center;
}

.thumbs {
  display: flex;
  gap: var(--sp-2);
  margin-top: var(--sp-3);
}

.thumb {
  width: 88px;
  aspect-ratio: 16 / 10;
  border-radius: var(--r-sm);
  overflow: hidden;
  padding: 0;
  background: var(--surface-muted);
  opacity: 0.6;
  transition: opacity var(--dur-fast) var(--ease);
}

.thumb img {
  width: 100%;
  height: 100%;
  object-fit: cover;
  display: block;
}

.thumb.active,
.thumb:hover {
  opacity: 1;
}

.name {
  margin-top: var(--sp-5);
}

.meta-line {
  margin-top: var(--sp-2);
}

.tags {
  display: flex;
  flex-wrap: wrap;
  gap: var(--sp-2);
  margin-top: var(--sp-3);
}

.tag {
  height: 26px;
  font-size: 11.5px;
  padding: 0 10px;
}

.info {
  margin-top: var(--sp-4);
  padding: var(--sp-4) var(--sp-5);
}

.tickets {
  margin-top: var(--sp-4);
  padding: var(--sp-4) var(--sp-5);
}

.tickets-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: var(--sp-2);
}

.tickets-head .info-title {
  margin-bottom: 0;
}

.text-btn {
  font-size: 12px;
  color: var(--ink-3);
}

.text-btn:hover {
  color: var(--ink-1);
}

.ticket-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--sp-4);
  padding: 10px 0;
  border-top: 1px solid var(--line);
}

.ticket-row:hover .ticket-name {
  color: var(--accent);
}

.ticket-text {
  display: grid;
  gap: 2px;
  min-width: 0;
}

.ticket-name {
  font-size: 13px;
  font-weight: 600;
  transition: color var(--dur-fast) var(--ease);
}

.ticket-price {
  font-size: 15px;
  font-weight: 600;
  color: var(--ink-1);
  flex: none;
}

.info-title {
  font-size: 12px;
  font-weight: 600;
  color: var(--ink-3);
  margin-bottom: var(--sp-3);
}

.info-row {
  display: flex;
  justify-content: space-between;
  gap: var(--sp-4);
  padding: 6px 0;
  font-size: 12.5px;
  line-height: 1.6;
}

.info-label {
  color: var(--ink-3);
  flex: none;
}

.info-value {
  color: var(--ink-1);
  text-align: right;
}

.info-raw {
  font-size: 12.5px;
  line-height: 1.7;
  color: var(--ink-2);
}

.related {
  margin-top: var(--sp-7);
}

.related-hint {
  margin-top: var(--sp-3);
}

.related-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: var(--sp-4);
  margin-top: var(--sp-4);
}

.link {
  color: var(--accent);
}

@media (max-width: 620px) {
  .related-grid {
    grid-template-columns: minmax(0, 1fr);
  }
}

.action-card {
  padding: var(--sp-5);
}

.action {
  width: 100%;
  height: 46px;
}

.action--sub {
  margin-top: var(--sp-2);
}

.action-hint {
  margin-top: var(--sp-2);
  text-align: center;
}

.rating {
  margin-top: var(--sp-5);
}

.stars {
  display: flex;
  gap: 2px;
  margin-top: var(--sp-2);
}

.star {
  font-size: 22px;
  line-height: 1;
  color: #d2d2d7;
  padding: 2px;
  transition: color var(--dur-fast) var(--ease), transform 180ms var(--ease);
}

.star:hover {
  transform: scale(1.08);
}

.star.filled {
  color: var(--accent);
}

.rating-hint {
  margin-top: var(--sp-2);
}

.revoke {
  margin-top: 4px;
  font-size: 12px;
  color: var(--ink-3);
}

.revoke:hover {
  color: var(--ink-1);
}

.location {
  margin-top: var(--sp-4);
  padding-top: var(--sp-3);
  border-top: 1px solid var(--line);
}

.nearby {
  margin-top: var(--sp-4);
  padding: var(--sp-4) var(--sp-5);
}

.nearby-row {
  display: flex;
  align-items: center;
  gap: var(--sp-3);
  padding: 8px 0;
  border-top: 1px solid var(--line);
}

.nearby-row:first-of-type {
  border-top: none;
}

.nearby-thumb {
  width: 40px;
  height: 40px;
  border-radius: 9px;
  object-fit: cover;
  flex: none;
  background: var(--surface-muted);
}

.nearby-thumb--empty {
  display: inline-block;
}

.nearby-text {
  display: grid;
  gap: 2px;
  min-width: 0;
}

.nearby-name {
  font-size: 12.5px;
  font-weight: 600;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.empty {
  padding: 80px 24px;
  text-align: center;
  background: var(--surface);
  border-radius: var(--r-card);
  box-shadow: var(--shadow-1);
}

.empty-hint {
  margin: var(--sp-2) 0 var(--sp-5);
}

/* 骨架 */
.skeleton-hero {
  aspect-ratio: 16 / 10;
  border-radius: var(--r-panel);
  background: var(--surface-muted);
  animation: pulse 1.4s ease-in-out infinite;
}

.skeleton-line {
  height: 14px;
  border-radius: var(--r-pill);
  background: var(--surface-muted);
  margin-top: var(--sp-4);
  animation: pulse 1.4s ease-in-out infinite;
}

.skeleton-box {
  height: 180px;
  border-radius: var(--r-card);
  background: var(--surface-muted);
  animation: pulse 1.4s ease-in-out infinite;
}

.w-50 {
  width: 50%;
}

.w-30 {
  width: 30%;
}

@keyframes pulse {
  0%,
  100% {
    opacity: 1;
  }
  50% {
    opacity: 0.55;
  }
}

@media (max-width: 900px) {
  .layout {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
