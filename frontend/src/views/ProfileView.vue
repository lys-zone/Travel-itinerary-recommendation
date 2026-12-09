<script setup>
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter, RouterLink, onBeforeRouteLeave } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  fetchFavorites,
  fetchProfile,
  fetchRatings,
  removeFavoritesBatch,
  saveInterest,
  updateProfile,
} from '@/api/user'
import { fetchCategories, removeFavorite, revokePoiRating } from '@/api/poi'
import PoiCard from '@/components/PoiCard.vue'
import PoiCardSkeleton from '@/components/PoiCardSkeleton.vue'
import PagerBar from '@/components/PagerBar.vue'
import { useAuthStore } from '@/stores/auth'

const TABS = [
  { key: 'survey', label: '兴趣画像' },
  { key: 'favorites', label: '我的收藏' },
  { key: 'ratings', label: '我的评分' },
]

const PACE_OPTIONS = [
  { value: 'relaxed', label: '轻松', desc: '一天 2-3 个点' },
  { value: 'moderate', label: '适中', desc: '一天 4-5 个点' },
  { value: 'packed', label: '紧凑', desc: '一天 6 个点以上' },
]

const BUDGET_OPTIONS = [
  { value: 'low', label: '经济' },
  { value: 'medium', label: '舒适' },
  { value: 'high', label: '品质' },
]

const COMPANION_OPTIONS = [
  { value: 'solo', label: '独自出行' },
  { value: 'couple', label: '情侣同行' },
  { value: 'family', label: '家庭出游' },
  { value: 'friends', label: '朋友结伴' },
]

/** 与后端 UserService.CATEGORY_WHITELIST 保持一致 */
const CATEGORY_OPTIONS = ['风景名胜', '科教文化服务', '餐饮服务', '购物服务', '住宿服务']
const MAX_CATEGORIES = 5
const DAY_MIN = 1
const DAY_MAX = 15
const FAVORITE_PAGE_SIZE = 12
const RATING_PAGE_SIZE = 10
/** 取消收藏后的淡出时长，避免卡片瞬间塌陷让双击的第二下落到了下一张卡 */
const REMOVE_FADE_MS = 280
/** 预设头像：无需上传，直接存标识；空串表示用昵称首字母 */
const AVATAR_PRESETS = ['🐼', '🦊', '🐧', '🐳', '🌿', '🍊', '🏔️', '🚀']

const wait = (ms) => new Promise((resolve) => setTimeout(resolve, ms))

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()

const profile = ref(null)
const loading = ref(true)
const loadError = ref('')
const tab = ref(TABS.some((item) => item.key === route.query.tab) ? route.query.tab : 'survey')

const form = reactive({
  pace: 'moderate',
  budgetLevel: 'medium',
  companion: 'solo',
  preferredDays: 2,
  categories: [],
})
const saving = ref(false)
const saveError = ref('')
/** 资料编辑弹窗 */
const editing = ref(false)
const editSaving = ref(false)
const editForm = reactive({ nickname: '', avatar: '' })
/** 最近一次保存/加载时的表单快照，用于判断是否有未保存的修改 */
const savedSnapshot = ref('')
/** 分区切换后回到列表顶部，避免停在上一区的滚动位置 */
const tabsEl = ref(null)

const formSnapshot = () =>
  JSON.stringify({
    pace: form.pace,
    budgetLevel: form.budgetLevel,
    companion: form.companion,
    preferredDays: form.preferredDays,
    categories: [...form.categories].sort(),
  })

const isDirty = computed(
  () => savedSnapshot.value !== '' && formSnapshot() !== savedSnapshot.value,
)

const fav = reactive({
  loaded: false,
  loading: false,
  error: '',
  items: [],
  total: 0,
  page: 1,
  keyword: '',
  category: '',
})
const rating = reactive({ loaded: false, loading: false, error: '', items: [], total: 0, page: 1 })
/** 正在取消收藏的 POI id，保证同一时间只有一个删除请求 */
const removingId = ref(null)
/** 正在撤销评分的 POI id，保证同一时间只有一个撤销请求 */
const revokingId = ref(null)
/** 批量管理：选择态与进行中标记 */
const manageMode = ref(false)
const selectedIds = ref(new Set())
const batchRemoving = ref(false)

const allSelected = computed(
  () => fav.items.length > 0 && fav.items.every((item) => selectedIds.value.has(item.id)),
)

/** 收藏筛选：类别选项来自 POI 类别统计，关键词防抖 350ms */
const categoryOptions = ref([])
let keywordTimer = null
const hasFilter = computed(() => Boolean(fav.keyword.trim() || fav.category))

const favPageCount = computed(() => Math.max(1, Math.ceil(fav.total / FAVORITE_PAGE_SIZE)))
const ratingPageCount = computed(() => Math.max(1, Math.ceil(rating.total / RATING_PAGE_SIZE)))

const displayName = computed(() => profile.value?.nickname || profile.value?.username || '用户')
const avatarText = computed(() => displayName.value.slice(0, 1).toUpperCase())
/** 未设置头像时回退到昵称首字母 */
const avatarDisplay = computed(() => profile.value?.avatar || avatarText.value)

const optionLabel = (options, value, fallback = '未填写') =>
  options.find((item) => item.value === value)?.label || fallback

const summaryText = computed(() => {
  const p = profile.value
  if (!p) return ''
  if (!p.surveyDone) return '还没有完成兴趣问卷，当前使用默认画像'
  const parts = [
    optionLabel(PACE_OPTIONS, p.pace),
    `${optionLabel(BUDGET_OPTIONS, p.budgetLevel)}预算`,
    optionLabel(COMPANION_OPTIONS, p.companion),
    `${p.preferredDays} 天`,
  ]
  if (p.categories?.length) parts.push(p.categories.join('、'))
  return parts.join(' · ')
})

function tabCount(key) {
  if (key === 'favorites' && fav.loaded) return fav.total
  if (key === 'ratings' && rating.loaded) return rating.total
  return null
}

function formatDate(value) {
  if (!value) return ''
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) return ''
  const pad = (n) => String(n).padStart(2, '0')
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}`
}

function applyProfileToForm(data) {
  form.pace = data.pace || 'moderate'
  form.budgetLevel = data.budgetLevel || 'medium'
  form.companion = data.companion || 'solo'
  form.preferredDays = data.preferredDays || 2
  form.categories = [...(data.categories || [])]
  savedSnapshot.value = formSnapshot()
}

async function loadProfile() {
  loading.value = true
  loadError.value = ''
  try {
    const res = await fetchProfile()
    profile.value = res.data
    applyProfileToForm(res.data)
    maybeLoadTab()
  } catch (error) {
    loadError.value = error.message || '加载失败，请稍后重试'
  } finally {
    loading.value = false
  }
}

function maybeLoadTab() {
  if (tab.value === 'favorites' && !fav.loaded && !fav.loading) loadFavorites(1)
  if (tab.value === 'ratings' && !rating.loaded && !rating.loading) loadRatings(1)
}

async function switchTab(key) {
  if (tab.value === key) return
  // 问卷有改动却直接切分区时提示一次，避免以为已经保存
  if (tab.value === 'survey' && isDirty.value) {
    try {
      await ElMessageBox.confirm(
        '兴趣画像有未保存的修改，切换分区不会自动保存。',
        '未保存的修改',
        {
          type: 'warning',
          confirmButtonText: '仍然切换',
          cancelButtonText: '留下保存',
        },
      )
    } catch {
      return
    }
  }
  tab.value = key
  manageMode.value = false
  selectedIds.value = new Set()
  const query = { ...route.query }
  if (key === 'survey') delete query.tab
  else query.tab = key
  router.replace({ query })
  maybeLoadTab()
  scrollToContent()
}

/** 翻页/切分区后回到本页内容顶部；减去的偏移给吸顶头部留出空间 */
function scrollToContent() {
  const top = tabsEl.value?.getBoundingClientRect().top ?? 0
  window.scrollTo({ top: Math.max(0, top + window.scrollY - 84), behavior: 'smooth' })
}

function changeFavPage(page) {
  loadFavorites(page)
  scrollToContent()
}

function changeRatingPage(page) {
  loadRatings(page)
  scrollToContent()
}

watch(
  () => route.query.tab,
  (value) => {
    const next = TABS.some((item) => item.key === value) ? value : 'survey'
    if (next === tab.value) return
    tab.value = next
    if (!loading.value) maybeLoadTab()
  },
)

function toggleCategory(name) {
  const index = form.categories.indexOf(name)
  if (index >= 0) {
    form.categories.splice(index, 1)
    return
  }
  if (form.categories.length >= MAX_CATEGORIES) {
    ElMessage.warning(`最多选择 ${MAX_CATEGORIES} 个类别`)
    return
  }
  form.categories.push(name)
}

function bumpDays(delta) {
  const next = form.preferredDays + delta
  form.preferredDays = Math.min(DAY_MAX, Math.max(DAY_MIN, next))
}

async function saveSurvey() {
  if (saving.value) return
  saveError.value = ''
  if (!form.categories.length) {
    saveError.value = '请至少选择一个喜欢的类别'
    return
  }
  saving.value = true
  try {
    const res = await saveInterest({
      pace: form.pace,
      budgetLevel: form.budgetLevel,
      companion: form.companion,
      preferredDays: form.preferredDays,
      categories: form.categories,
    })
    profile.value = res.data
    applyProfileToForm(res.data)
    auth.applyProfile(res.data)
    ElMessage.success('画像已保存，发现页会按新的偏好推荐')
  } catch (error) {
    saveError.value = error.message || '保存失败，请稍后重试'
  } finally {
    saving.value = false
  }
}

function openEditProfile() {
  editForm.nickname = profile.value?.nickname || profile.value?.username || ''
  editForm.avatar = profile.value?.avatar || ''
  editing.value = true
}

function pickAvatar(value) {
  editForm.avatar = editForm.avatar === value ? '' : value
}

async function saveProfileEdit() {
  if (editSaving.value) return
  const nickname = editForm.nickname.trim()
  if (!nickname) {
    ElMessage.warning('昵称不能为空')
    return
  }
  editSaving.value = true
  try {
    const res = await updateProfile({ nickname, avatar: editForm.avatar })
    profile.value = res.data
    auth.applyProfile(res.data)
    editing.value = false
    ElMessage.success('资料已更新')
  } catch (error) {
    ElMessage.error(error.message || '保存失败，请稍后重试')
  } finally {
    editSaving.value = false
  }
}

/** 撤销评分：成功后同步总数与当前页，页被清空时回退一页 */
async function revokeRatingItem(item) {
  if (revokingId.value !== null) return
  try {
    await ElMessageBox.confirm(`撤销对「${item.name}」的评分？`, '撤销评分', {
      type: 'warning',
      confirmButtonText: '撤销',
      cancelButtonText: '保留',
    })
  } catch {
    return
  }
  revokingId.value = item.poiId
  try {
    const res = await revokePoiRating(item.poiId)
    if (!res.data) {
      ElMessage.info('该评分已不存在，列表已刷新')
      await loadRatings(rating.page)
      if (!rating.items.length && rating.page > 1) loadRatings(rating.page - 1)
      return
    }
    rating.total = Math.max(0, rating.total - 1)
    rating.items = rating.items.filter((row) => row.poiId !== item.poiId)
    ElMessage.success('已撤销评分')
    if (!rating.items.length && rating.page > 1) loadRatings(rating.page - 1)
  } catch (error) {
    ElMessage.error(error.message || '撤销失败，请稍后重试')
  } finally {
    revokingId.value = null
  }
}

function mapFavorite(item) {
  return {
    id: item.poiId,
    name: item.name,
    categoryL1: item.categoryL1,
    rating: item.rating,
    coverUrl: item.coverUrl,
    address: item.address,
    adname: item.adname,
    // 由列表状态显式推导，PoiCard 不再隐式读取 poi.status
    unavailable: item.status !== 1,
    reason: item.favoriteTime ? `收藏于 ${formatDate(item.favoriteTime)}` : '',
  }
}

/** 评分列表里的 POI 是否已下架（下架后不跳详情，避免 404） */
const isPoiGone = (item) => item.status != null && Number(item.status) !== 1

async function loadCategories() {
  try {
    const res = await fetchCategories()
    categoryOptions.value = (res.data || []).map((item) => item.name)
  } catch {
    // 类别只是筛选辅助，失败时保留「全部」
    categoryOptions.value = []
  }
}

/** 筛选条件变化后回到第 1 页重新查询 */
function applyFilters() {
  loadFavorites(1)
}

function onKeywordInput() {
  clearTimeout(keywordTimer)
  keywordTimer = setTimeout(applyFilters, 350)
}

function setCategory(name) {
  if (fav.category === name) return
  fav.category = name
  clearTimeout(keywordTimer)
  applyFilters()
}

function clearFilters() {
  clearTimeout(keywordTimer)
  fav.keyword = ''
  fav.category = ''
  applyFilters()
}

async function loadFavorites(page = fav.page) {
  fav.loading = true
  // 翻页或重新加载后旧的选择不再对应可见卡片，清空避免误删
  selectedIds.value = new Set()
  fav.error = ''
  try {
    const res = await fetchFavorites({
      page,
      size: FAVORITE_PAGE_SIZE,
      keyword: fav.keyword.trim() || undefined,
      category: fav.category || undefined,
    })
    fav.items = (res.data.list || []).map(mapFavorite)
    fav.total = res.data.total || 0
    fav.page = page
    fav.loaded = true
  } catch (error) {
    fav.error = error.message || '收藏加载失败，请稍后重试'
    fav.items = []
    fav.total = 0
  } finally {
    fav.loading = false
  }
}

async function removeFavoriteItem(item) {
  // 单项互斥：双击同一张卡时，第二次点击在第一次返回前被拦下，避免计数重复扣减
  if (fav.loading || removingId.value !== null) return
  removingId.value = item.id
  try {
    const res = await removeFavorite(item.id)
    if (!res.data) {
      // 收藏已在别处被取消，本地状态过期：重新拉取，不凭本地状态扣减
      ElMessage.info('该收藏已不存在，列表已刷新')
      await loadFavorites(fav.page)
      if (!fav.items.length && fav.page > 1) {
        await loadFavorites(fav.page - 1)
        scrollToContent()
      }
      return
    }
    fav.total = Math.max(0, fav.total - 1)
    ElMessage.success('已取消收藏')
    // 先淡出再移除：如果立即从列表删除，双击的第二下会落到补位上来的下一张卡
    await wait(REMOVE_FADE_MS)
    fav.items = fav.items.filter((row) => row.id !== item.id)
    // 当前页被清空时回退一页，避免停在空白页
    if (!fav.items.length && fav.page > 1) {
      await loadFavorites(fav.page - 1)
      scrollToContent()
    }
  } catch {
    // 拦截器已给出错误提示
  } finally {
    removingId.value = null
  }
}

function toggleManage() {
  manageMode.value = !manageMode.value
  selectedIds.value = new Set()
}

function toggleSelect(id) {
  const next = new Set(selectedIds.value)
  if (next.has(id)) next.delete(id)
  else next.add(id)
  selectedIds.value = next
}

function toggleSelectAll() {
  selectedIds.value = allSelected.value ? new Set() : new Set(fav.items.map((item) => item.id))
}

async function removeSelected() {
  if (batchRemoving.value || !selectedIds.value.size) return
  const ids = [...selectedIds.value]
  try {
    await ElMessageBox.confirm(
      `取消收藏选中的 ${ids.length} 个地点？之后可在详情页重新收藏。`,
      '批量取消收藏',
      {
        type: 'warning',
        confirmButtonText: '取消收藏',
        cancelButtonText: '保留',
      },
    )
  } catch {
    return
  }
  batchRemoving.value = true
  try {
    const res = await removeFavoritesBatch(ids)
    const removed = Number(res.data) || 0
    fav.total = Math.max(0, fav.total - removed)
    ElMessage.success(removed ? `已取消 ${removed} 个收藏` : '所选收藏已不存在，列表已刷新')
    selectedIds.value = new Set()
    manageMode.value = false
    await loadFavorites(fav.page)
    if (!fav.items.length && fav.page > 1) {
      await loadFavorites(fav.page - 1)
    }
    scrollToContent()
  } catch {
    // 拦截器已给出错误提示
  } finally {
    batchRemoving.value = false
  }
}

async function loadRatings(page = rating.page) {  rating.loading = true
  rating.error = ''
  try {
    const res = await fetchRatings({ page, size: RATING_PAGE_SIZE })
    rating.items = res.data.list || []
    rating.total = res.data.total || 0
    rating.page = page
    rating.loaded = true
  } catch (error) {
    rating.error = error.message || '评分加载失败，请稍后重试'
    rating.items = []
    rating.total = 0
  } finally {
    rating.loading = false
  }
}

/** 从顶栏或浏览器后退离开个人中心时，同样拦截未保存的问卷修改 */
onBeforeRouteLeave(async () => {
  if (!isDirty.value) return true
  try {
    await ElMessageBox.confirm(
      '兴趣画像有未保存的修改，离开后将丢失。',
      '未保存的修改',
      {
        type: 'warning',
        confirmButtonText: '仍然离开',
        cancelButtonText: '留下保存',
      },
    )
    return true
  } catch {
    return false
  }
})

/** 刷新或关闭标签页时无法自定义文案，交给浏览器原生离开提示 */
function handleBeforeUnload(event) {
  if (!isDirty.value) return
  event.preventDefault()
  event.returnValue = ''
}

onMounted(() => {
  loadProfile()
  loadCategories()
  window.addEventListener('beforeunload', handleBeforeUnload)
})

onBeforeUnmount(() => window.removeEventListener('beforeunload', handleBeforeUnload))
</script>

<template>
  <section class="page profile-page">
    <header class="page-head">
      <h1 class="display">个人中心</h1>
      <p class="meta sub">管理兴趣画像，查看收藏与评分</p>
    </header>

    <div v-if="loading" class="loading">
      <div class="skeleton-head" />
      <div class="skeleton-panel" />
    </div>

    <div v-else-if="loadError" class="empty card">
      <p class="h3">加载失败</p>
      <p class="meta empty-hint">{{ loadError }}</p>
      <button class="btn btn--ghost" type="button" @click="loadProfile">重试</button>
    </div>

    <template v-else-if="profile">
      <header class="head card">
        <div class="avatar" :class="{ 'avatar--preset': profile.avatar }">{{ avatarDisplay }}</div>
        <div class="who">
          <p class="title name">{{ displayName }}</p>
          <p class="meta">
            @{{ profile.username }}
            <span v-if="profile.createdAt"> · 加入于 {{ formatDate(profile.createdAt) }}</span>
          </p>
          <p class="summary">{{ summaryText }}</p>
        </div>
        <button class="btn btn--ghost edit-btn" type="button" @click="openEditProfile">编辑资料</button>
      </header>

      <nav class="shortcuts">
        <router-link to="/orders" class="shortcut card">
          <span class="h3">我的订单</span>
          <span class="meta">查看支付、退款与履约状态</span>
        </router-link>
        <router-link to="/my/assets" class="shortcut card">
          <span class="h3">权益与核销码</span>
          <span class="meta">查看已解锁权益与门票凭证</span>
        </router-link>
        <router-link to="/products" class="shortcut card">
          <span class="h3">门票与套餐</span>
          <span class="meta">灵隐寺、雷峰塔与一日游</span>
        </router-link>
      </nav>

      <nav ref="tabsEl" class="tabs" aria-label="个人中心分区">
        <button
          v-for="item in TABS"
          :key="item.key"
          class="pill"
          :class="{ 'pill--active': tab === item.key }"
          type="button"
          :aria-pressed="tab === item.key"
          @click="switchTab(item.key)"
        >
          {{ item.label }}
          <span v-if="tabCount(item.key) !== null" class="tab-count num">
            {{ tabCount(item.key) }}
          </span>
        </button>
      </nav>

      <!-- 兴趣画像 -->
      <div v-if="tab === 'survey'" class="card panel">
        <p v-if="!profile.surveyDone" class="notice">
          填写问卷后，发现页会按你的节奏、预算与偏好类别推荐；不填则一直使用默认画像。
        </p>

        <div class="field">
          <span class="field-label">旅行节奏</span>
          <div class="options">
            <button
              v-for="option in PACE_OPTIONS"
              :key="option.value"
              class="option"
              :class="{ active: form.pace === option.value }"
              type="button"
              :aria-pressed="form.pace === option.value"
              @click="form.pace = option.value"
            >
              {{ option.label }}
              <span class="option-desc">{{ option.desc }}</span>
            </button>
          </div>
        </div>

        <div class="field">
          <span class="field-label">预算水平</span>
          <div class="options">
            <button
              v-for="option in BUDGET_OPTIONS"
              :key="option.value"
              class="option"
              :class="{ active: form.budgetLevel === option.value }"
              type="button"
              :aria-pressed="form.budgetLevel === option.value"
              @click="form.budgetLevel = option.value"
            >
              {{ option.label }}
            </button>
          </div>
        </div>

        <div class="field">
          <span class="field-label">同行人</span>
          <div class="options">
            <button
              v-for="option in COMPANION_OPTIONS"
              :key="option.value"
              class="option"
              :class="{ active: form.companion === option.value }"
              type="button"
              :aria-pressed="form.companion === option.value"
              @click="form.companion = option.value"
            >
              {{ option.label }}
            </button>
          </div>
        </div>

        <div class="field">
          <span class="field-label">常用天数</span>
          <div class="options">
            <div class="stepper">
              <button
                class="step-btn"
                type="button"
                aria-label="减少一天"
                :disabled="form.preferredDays <= DAY_MIN"
                @click="bumpDays(-1)"
              >
                −
              </button>
              <span class="step-value num">{{ form.preferredDays }} 天</span>
              <button
                class="step-btn"
                type="button"
                aria-label="增加一天"
                :disabled="form.preferredDays >= DAY_MAX"
                @click="bumpDays(1)"
              >
                +
              </button>
            </div>
          </div>
        </div>

        <div class="field">
          <span class="field-label">兴趣类别</span>
          <div class="options">
            <button
              v-for="name in CATEGORY_OPTIONS"
              :key="name"
              class="option"
              :class="{ active: form.categories.includes(name) }"
              type="button"
              :aria-pressed="form.categories.includes(name)"
              @click="toggleCategory(name)"
            >
              {{ name }}
            </button>
            <span class="meta counter num">已选 {{ form.categories.length }} / {{ MAX_CATEGORIES }}</span>
          </div>
        </div>

        <div class="survey-foot">
          <p v-if="saveError" class="error-banner" role="alert">{{ saveError }}</p>
          <div class="foot-row">
            <p class="meta foot-hint">
              {{ isDirty ? '有未保存的修改' : '保存后，发现页的推荐会按新画像调整' }}
            </p>
            <button class="btn btn--primary" type="button" :disabled="saving" @click="saveSurvey">
              {{ saving ? '保存中…' : '保存画像' }}
            </button>
          </div>
        </div>
      </div>

      <!-- 我的收藏 -->
      <div v-else-if="tab === 'favorites'" class="panel-plain">
        <div
          v-if="fav.loaded && (fav.total > 0 || hasFilter || fav.items.length)"
          class="fav-filters"
        >
          <el-input
            v-model="fav.keyword"
            class="fav-search"
            placeholder="搜索收藏的名称"
            clearable
            @input="onKeywordInput"
            @keyup.enter="applyFilters"
            @clear="applyFilters"
          />
          <div class="fav-cats">
            <button
              class="pill"
              :class="{ 'pill--active': !fav.category }"
              type="button"
              @click="setCategory('')"
            >
              全部
            </button>
            <button
              v-for="name in categoryOptions"
              :key="name"
              class="pill"
              :class="{ 'pill--active': fav.category === name }"
              type="button"
              @click="setCategory(name)"
            >
              {{ name }}
            </button>
            <button
              v-if="hasFilter"
              class="btn btn--ghost fav-clear"
              type="button"
              @click="clearFilters"
            >
              清除筛选
            </button>
          </div>
        </div>

        <div v-if="fav.loading && !fav.items.length" class="poi-grid">
          <PoiCardSkeleton v-for="n in 6" :key="n" />
        </div>

        <div v-else-if="fav.error" class="empty card">
          <p class="h3">加载失败</p>
          <p class="meta empty-hint">{{ fav.error }}</p>
          <button class="btn btn--ghost" type="button" @click="loadFavorites(fav.page)">重试</button>
        </div>

        <div v-else-if="fav.items.length">
          <div class="fav-toolbar">
            <button class="btn btn--ghost" type="button" @click="toggleManage">
              {{ manageMode ? '完成' : '批量管理' }}
            </button>
            <template v-if="manageMode">
              <button class="btn btn--ghost" type="button" @click="toggleSelectAll">
                {{ allSelected ? '取消全选' : '全选本页' }}
              </button>
              <span class="meta selected-count num">已选 {{ selectedIds.size }} 项</span>
              <button
                class="btn btn--danger"
                type="button"
                :disabled="!selectedIds.size || batchRemoving"
                @click="removeSelected"
              >
                {{ batchRemoving ? '处理中…' : '取消收藏所选' }}
              </button>
            </template>
          </div>

          <div class="poi-grid" :class="{ dim: fav.loading }">
            <div
              v-for="item in fav.items"
              :key="item.id"
              class="fav-cell"
              :class="{ 'is-removing': removingId === item.id }"
            >
              <PoiCard
                :poi="item"
                from="favorites"
                :unavailable="item.unavailable"
                :selectable="manageMode"
                :selected="selectedIds.has(item.id)"
                @select="toggleSelect(item.id)"
              />
              <button
                v-if="!manageMode"
                class="fav-remove"
                type="button"
                :disabled="removingId !== null"
                :aria-busy="removingId === item.id"
                :aria-label="`取消收藏 ${item.name}`"
                title="取消收藏"
                @click="removeFavoriteItem(item)"
              >
                {{ removingId === item.id ? '…' : '✕' }}
              </button>
            </div>
          </div>
        </div>

        <div v-else class="empty card">
          <template v-if="hasFilter">
            <p class="h3">没有匹配的收藏</p>
            <p class="meta empty-hint">换个关键词或类别试试</p>
            <button class="btn btn--ghost" type="button" @click="clearFilters">清除筛选</button>
          </template>
          <template v-else>
            <p class="h3">还没有收藏的地点</p>
            <p class="meta empty-hint">在详情页点「收藏地点」，之后可以在这里快速找回</p>
            <router-link to="/" class="btn btn--ghost">去发现</router-link>
          </template>
        </div>

        <PagerBar
          :page="fav.page"
          :page-count="favPageCount"
          :total="fav.total"
          :disabled="fav.loading"
          @change="changeFavPage"
        />
      </div>

      <!-- 我的评分 -->
      <div v-else class="card panel ratings">
        <div v-if="rating.loading && !rating.items.length" class="rating-skeletons">
          <div v-for="n in 4" :key="n" class="skeleton-row" />
        </div>

        <div v-else-if="rating.error" class="empty empty--inline">
          <p class="h3">加载失败</p>
          <p class="meta empty-hint">{{ rating.error }}</p>
          <button class="btn btn--ghost" type="button" @click="loadRatings(rating.page)">重试</button>
        </div>

        <template v-else-if="rating.items.length">
          <component
            :is="isPoiGone(item) ? 'div' : RouterLink"
            v-bind="isPoiGone(item) ? {} : { to: `/poi/${item.poiId}` }"
            v-for="item in rating.items"
            :key="item.poiId"
            class="rating-row"
            :class="{ 'rating-row--gone': isPoiGone(item) }"
          >
            <div class="rating-main">
              <p class="h3 name">
                {{ item.name }}
                <span v-if="isPoiGone(item)" class="gone-tag micro">已下架</span>
              </p>
              <p class="meta">
                {{ item.categoryL1 || '未分类' }} · {{ formatDate(item.updatedAt) }}
              </p>
            </div>
            <div class="rating-score">
              <span class="stars" aria-hidden="true">
                <span v-for="n in 5" :key="n" :class="{ on: n <= item.score }">★</span>
              </span>
              <span class="meta num">{{ item.score }} 星</span>
              <button
                class="rating-revoke"
                type="button"
                :disabled="revokingId !== null"
                @click.prevent.stop="revokeRatingItem(item)"
              >
                {{ revokingId === item.poiId ? '撤销中…' : '撤销' }}
              </button>
            </div>
          </component>
        </template>

        <div v-else class="empty empty--inline">
          <p class="h3">还没有评分记录</p>
          <p class="meta empty-hint">在详情页点击星星评分，记录会出现在这里</p>
          <router-link to="/search" class="btn btn--ghost">去搜索</router-link>
        </div>

        <PagerBar
          :page="rating.page"
          :page-count="ratingPageCount"
          :total="rating.total"
          :disabled="rating.loading"
          @change="changeRatingPage"
        />
      </div>
    </template>

    <el-dialog v-model="editing" title="编辑资料" width="420px" align-center>
      <div class="edit-form">
        <span class="edit-label">昵称</span>
        <el-input
          v-model="editForm.nickname"
          maxlength="32"
          show-word-limit
          placeholder="输入昵称"
        />

        <span class="edit-label">头像</span>
        <div class="avatar-picks">
          <button
            v-for="preset in AVATAR_PRESETS"
            :key="preset"
            class="avatar-pick"
            :class="{ active: editForm.avatar === preset }"
            type="button"
            :aria-pressed="editForm.avatar === preset"
            @click="pickAvatar(preset)"
          >
            {{ preset }}
          </button>
          <button
            class="avatar-pick avatar-pick--letter"
            :class="{ active: !editForm.avatar }"
            type="button"
            :aria-pressed="!editForm.avatar"
            @click="editForm.avatar = ''"
          >
            {{ avatarText }}
          </button>
        </div>
        <p class="meta edit-hint">不选头像时使用昵称首字母</p>
      </div>
      <template #footer>
        <button class="btn btn--ghost" type="button" @click="editing = false">取消</button>
        <button class="btn btn--primary" type="button" :disabled="editSaving" @click="saveProfileEdit">
          {{ editSaving ? '保存中…' : '保存' }}
        </button>
      </template>
    </el-dialog>
  </section>
</template>

<style scoped>
.profile-page {
  padding-top: var(--sp-6);
}

.sub {
  margin-top: var(--sp-2);
}

/* 顶部用户卡 */
.head {
  display: flex;
  align-items: center;
  gap: var(--sp-4);
  padding: var(--sp-5) var(--sp-6);
  margin-top: var(--sp-5);
}

.avatar {
  width: 52px;
  height: 52px;
  border-radius: 50%;
  background: var(--fill-dark);
  color: var(--ink-inverse);
  display: grid;
  place-items: center;
  font-size: 20px;
  font-weight: 600;
  flex: none;
}

.avatar--preset {
  font-size: 26px;
  font-weight: 400;
}

.edit-btn {
  margin-left: auto;
  height: 34px;
  padding: 0 var(--sp-4);
  font-size: 12.5px;
  flex: none;
}

/* 资料编辑弹窗 */
.edit-form {
  display: grid;
  gap: var(--sp-2);
}

.edit-label {
  margin-top: var(--sp-2);
  font-size: 12.5px;
  color: var(--ink-3);
}

.edit-label:first-child {
  margin-top: 0;
}

.avatar-picks {
  display: flex;
  flex-wrap: wrap;
  gap: var(--sp-2);
}

.avatar-pick {
  width: 42px;
  height: 42px;
  border-radius: 50%;
  background: var(--surface-muted);
  border: 2px solid transparent;
  font-size: 20px;
  line-height: 1;
  display: grid;
  place-items: center;
  transition: border-color var(--dur-fast) var(--ease);
}

.avatar-pick:hover {
  border-color: var(--line);
}

.avatar-pick.active {
  border-color: var(--fill-dark);
}

.avatar-pick--letter {
  font-size: 15px;
  font-weight: 600;
  color: var(--ink-1);
}

.edit-hint {
  margin-top: 2px;
}

.who {
  min-width: 0;
}

.summary {
  margin-top: 6px;
  font-size: 12.5px;
  line-height: 1.5;
  color: var(--ink-2);
}

/* 分区切换 */
.tabs {
  display: flex;
  flex-wrap: wrap;
  gap: var(--sp-2);
  margin: var(--sp-5) 0 var(--sp-4);
}

.tab-count {
  margin-left: 6px;
  opacity: 0.6;
}

/* 问卷面板 */
.panel {
  padding: var(--sp-6) var(--sp-7);
}

.notice {
  margin-bottom: var(--sp-4);
  padding: 10px 14px;
  border-radius: var(--r-md);
  background: var(--accent-soft);
  color: var(--accent-soft-ink);
  font-size: 12.5px;
  line-height: 1.6;
}

.field {
  display: grid;
  grid-template-columns: 84px minmax(0, 1fr);
  gap: var(--sp-4);
  padding: var(--sp-4) 0;
  border-top: 1px solid var(--line);
}

.field:first-of-type {
  border-top: none;
  padding-top: 0;
}

.field-label {
  font-size: 12.5px;
  color: var(--ink-3);
  padding-top: 9px;
}

.options {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--sp-2);
}

.option {
  display: inline-flex;
  align-items: baseline;
  gap: 6px;
  height: 34px;
  padding: 0 14px;
  border-radius: var(--r-pill);
  background: var(--surface-muted);
  border: 1px solid transparent;
  font-size: 12.5px;
  color: var(--ink-1);
  transition: background-color var(--dur-fast) var(--ease),
    color var(--dur-fast) var(--ease);
}

.option:hover {
  background: #eaeaea;
}

.option.active {
  background: var(--fill-dark);
  color: var(--ink-inverse);
}

.option-desc {
  font-size: 11px;
  color: var(--ink-3);
}

.option.active .option-desc {
  color: rgba(255, 255, 255, 0.66);
}

.counter {
  margin-left: var(--sp-2);
}

.stepper {
  display: inline-flex;
  align-items: center;
  height: 34px;
  padding: 0 4px;
  border-radius: var(--r-pill);
  background: var(--surface-muted);
}

.step-btn {
  width: 28px;
  height: 28px;
  border-radius: 50%;
  font-size: 16px;
  line-height: 1;
  color: var(--ink-1);
  display: grid;
  place-items: center;
  transition: background-color var(--dur-fast) var(--ease);
}

.step-btn:hover:not(:disabled) {
  background: rgba(0, 0, 0, 0.06);
}

.step-btn:disabled {
  opacity: 0.35;
  cursor: default;
}

.step-value {
  min-width: 54px;
  text-align: center;
  font-size: 12.5px;
}

.survey-foot {
  margin-top: var(--sp-4);
  padding-top: var(--sp-4);
  border-top: 1px solid var(--line);
}

.foot-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--sp-4);
}

.foot-hint {
  min-width: 0;
}

.error-banner {
  margin: 0 0 var(--sp-3);
  padding: 10px 12px;
  border-radius: var(--r-md);
  background: rgba(192, 57, 43, 0.08);
  color: #b42318;
  font-size: 12.5px;
  line-height: 1.5;
}

/* 收藏网格 */
.fav-filters {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--sp-3);
  margin-bottom: var(--sp-3);
}

.fav-search {
  width: 240px;
  flex: none;
}

.fav-search :deep(.el-input__wrapper) {
  min-height: 34px;
  border-radius: var(--r-pill);
}

.fav-cats {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--sp-2);
}

.fav-clear {
  height: 30px;
  padding: 0 12px;
  font-size: 12.5px;
}

.fav-toolbar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--sp-2);
  margin-bottom: var(--sp-4);
}

.fav-toolbar .btn {
  height: 34px;
  padding: 0 14px;
  font-size: 12.5px;
}

.fav-toolbar .selected-count {
  margin-left: auto;
}

.fav-cell {
  position: relative;
  min-width: 0;
  transition: opacity var(--dur-base) var(--ease), transform var(--dur-base) var(--ease);
}

.fav-cell.is-removing {
  opacity: 0.35;
  transform: scale(0.97);
}

.fav-remove {
  position: absolute;
  top: 10px;
  right: 10px;
  width: 26px;
  height: 26px;
  border-radius: 50%;
  background: rgba(255, 255, 255, 0.92);
  backdrop-filter: blur(10px);
  color: var(--ink-2);
  font-size: 12px;
  display: grid;
  place-items: center;
  box-shadow: 0 1px 4px rgba(0, 0, 0, 0.12);
  transition: color var(--dur-fast) var(--ease), transform 180ms var(--ease);
}

.fav-remove:hover {
  color: var(--ink-1);
  transform: scale(1.06);
}

.fav-remove:disabled {
  opacity: 0.55;
  cursor: default;
  transform: none;
}

.poi-grid.dim {
  opacity: 0.45;
  pointer-events: none;
}

/* 评分列表 */
.ratings {
  padding: var(--sp-2) var(--sp-6) var(--sp-5);
}

.rating-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--sp-4);
  padding: var(--sp-3) 0;
  border-top: 1px solid var(--line);
}

.rating-row:first-of-type {
  border-top: none;
}

.rating-main {
  min-width: 0;
}

.rating-main .name {
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
  transition: color var(--dur-fast) var(--ease);
}

.rating-row:hover .name {
  color: var(--accent);
}

/* 已下架：不跳详情，弱化但保留记录 */
.rating-row--gone {
  cursor: default;
}

.rating-row--gone:hover .name {
  color: inherit;
}

.gone-tag {
  display: inline-block;
  margin-left: var(--sp-2);
  padding: 2px 7px;
  border-radius: var(--r-pill);
  background: var(--surface-muted);
  color: var(--ink-3);
  vertical-align: middle;
}

.rating-score {
  display: flex;
  align-items: center;
  gap: var(--sp-2);
  flex: none;
}

.rating-revoke {
  height: 28px;
  padding: 0 12px;
  border-radius: var(--r-pill);
  background: var(--surface-muted);
  font-size: 12px;
  color: var(--ink-2);
  transition: color var(--dur-fast) var(--ease), background-color var(--dur-fast) var(--ease);
}

.rating-revoke:hover:not(:disabled) {
  background: #eaeaea;
  color: var(--ink-1);
}

.rating-revoke:disabled {
  opacity: 0.5;
  cursor: default;
}

.stars {
  font-size: 14px;
  letter-spacing: 2px;
  color: #d2d2d7;
}

.stars .on {
  color: var(--accent);
}

.rating-skeletons {
  padding: var(--sp-3) 0;
}

.skeleton-row {
  height: 40px;
  border-radius: var(--r-md);
  background: var(--surface-muted);
  margin-bottom: var(--sp-3);
  animation: pulse 1.4s ease-in-out infinite;
}

/* 空态 */
.empty {
  padding: 56px 24px;
  text-align: center;
}

.empty--inline {
  padding: 40px 16px;
}

.empty-hint {
  margin: var(--sp-2) 0 var(--sp-5);
}

/* 加载骨架 */
.loading {
  margin-top: var(--sp-5);
}

.skeleton-head {
  height: 92px;
  border-radius: var(--r-card);
  background: var(--surface-muted);
  animation: pulse 1.4s ease-in-out infinite;
}

.skeleton-panel {
  height: 320px;
  margin-top: var(--sp-4);
  border-radius: var(--r-card);
  background: var(--surface-muted);
  animation: pulse 1.4s ease-in-out infinite;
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
  .panel {
    padding: var(--sp-5);
  }

  .field {
    grid-template-columns: minmax(0, 1fr);
    gap: var(--sp-2);
  }

  .field-label {
    padding-top: 0;
  }

  .foot-row {
    flex-direction: column;
    align-items: stretch;
  }

  .foot-row .btn {
    width: 100%;
  }
}

/* 触控设备：选项、步进、取消收藏按钮放大到易点按的尺寸 */
@media (pointer: coarse) {
  .option {
    height: 44px;
    padding: 0 var(--sp-4);
  }

  .stepper {
    height: 44px;
  }

  .step-btn {
    width: 38px;
    height: 38px;
  }

  .tabs .pill {
    min-height: 40px;
  }

  .fav-remove {
    width: 40px;
    height: 40px;
    font-size: 14px;
  }

  .fav-toolbar .btn {
    height: 44px;
  }

  .fav-clear {
    height: 44px;
  }

  .fav-search :deep(.el-input__wrapper) {
    min-height: 44px;
  }
}

/* 支付与权益快捷入口 */
.shortcuts {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: var(--sp-3);
  margin-bottom: var(--sp-4);
}

.shortcut {
  padding: var(--sp-4);
  display: flex;
  flex-direction: column;
  gap: 4px;
  transition: transform var(--dur-fast) var(--ease), box-shadow var(--dur-fast) var(--ease);
}

.shortcut:hover {
  transform: translateY(-2px);
  box-shadow: var(--shadow-1);
}

@media (max-width: 700px) {
  .shortcuts {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
